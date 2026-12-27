uniffi::setup_scaffolding!();
use std::{
    fs::{self, File},
    io::{self, Read, Write},
    os::unix::{ffi::OsStrExt, fs::MetadataExt, io::AsRawFd},
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, Ordering::*},
        Arc,
    },
    time::Instant,
};
#[derive(uniffi::Record)]
pub struct Entry {
    pub path: String,
    pub folder: bool,
    pub size: i64,
    pub modified: i64,
}
#[derive(uniffi::Record, Default)]
pub struct Report {
    pub completed: i64,
    pub skipped: i64,
    pub errors: Vec<String>,
}
#[derive(uniffi::Enum, Clone, Copy, PartialEq)]
pub enum Conflict {
    Skip,
    Both,
    Replace,
}
#[uniffi::export(callback_interface)]
pub trait Listener: Send + Sync {
    fn progress(&self, path: String, bytes: i64, total: i64, count: i64, finishing: bool);
}
#[uniffi::export(callback_interface)]
pub trait PageListener: Send + Sync {
    fn page(&self, entries: Vec<Entry>);
}
#[derive(uniffi::Object, Default)]
pub struct Engine {
    cancelled: AtomicBool,
}
#[derive(thiserror::Error, Debug, uniffi::Error)]
pub enum Failure {
    #[error("{reason}")]
    Storage { reason: String },
}
impl From<io::Error> for Failure {
    fn from(e: io::Error) -> Self {
        Self::Storage {
            reason: e.to_string(),
        }
    }
}
#[uniffi::export]
impl Engine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }
    pub fn cancel(&self) {
        self.cancelled.store(true, Release)
    }
    pub fn list(&self, path: String) -> Result<Vec<Entry>, Failure> {
        let mut entries = vec![];
        self.pages(path, |chunk| entries.extend(chunk))?;
        Ok(entries)
    }
    pub fn scan(&self, path: String, listener: Box<dyn PageListener>) -> Result<(), Failure> {
        self.pages(path, |chunk| listener.page(chunk))
    }
    pub fn size(&self, path: String) -> Result<i64, Failure> {
        Ok(self.measure(Path::new(&path))?)
    }
    pub fn transfer(
        &self,
        sources: Vec<String>,
        destination: String,
        moving: bool,
        policy: Conflict,
        verify: bool,
        listener: Box<dyn Listener>,
    ) -> Result<Report, Failure> {
        let dst = fs::canonicalize(destination)?;
        let mut job = Job {
            engine: self,
            listener,
            moving,
            policy,
            verify,
            done: 0,
            total: 0,
            last: Instant::now(),
            report: Report::default(),
            buf: vec![0; 2 << 20],
        };
        let mut items = vec![];
        for s in sources {
            let src = PathBuf::from(s);
            if src.symlink_metadata()?.is_symlink() {
                return Err(io::Error::other("Link rejected").into());
            }
            let src = src.canonicalize()?;
            let name = src.file_name().ok_or(io::Error::other("Invalid source"))?;
            let target = dst.join(name);
            if dst.starts_with(&src) || src == target && policy != Conflict::Both {
                return Err(io::Error::other("Invalid destination").into());
            }
            if !moving || src.metadata()?.dev() != dst.metadata()?.dev() || target.try_exists()? {
                job.total += self.measure(&src)?;
            }
            items.push((src, target));
        }
        for (src, target) in items {
            self.check()?;
            if let Err(e) = job.item(&src, target) {
                job.report.errors.push(format!("{}: {e}", src.display()))
            }
        }
        self.check()?;
        Ok(job.report)
    }
}
impl Engine {
    fn pages(&self, path: String, mut receive: impl FnMut(Vec<Entry>)) -> Result<(), Failure> {
        let mut v = vec![];
        for item in fs::read_dir(path)? {
            self.check()?;
            let item = item?;
            let Ok(m) = item.metadata() else { continue };
            if !m.is_dir() && !m.is_file() {
                continue;
            }
            if let Some(path) = item.path().to_str() {
                v.push(Entry {
                    path: path.into(),
                    folder: m.is_dir(),
                    size: m.len() as i64,
                    modified: m.mtime() * 1000,
                });
                if v.len() == 256 {
                    receive(std::mem::take(&mut v));
                }
            }
        }
        if !v.is_empty() {
            receive(v)
        }
        Ok(())
    }
    fn check(&self) -> io::Result<()> {
        if self.cancelled.load(Acquire) {
            Err(io::Error::other("Cancelled"))
        } else {
            Ok(())
        }
    }
    fn measure(&self, p: &Path) -> io::Result<i64> {
        self.check()?;
        let m = p.symlink_metadata()?;
        if m.is_file() {
            return Ok(m.len() as i64);
        }
        if !m.is_dir() {
            return Err(io::Error::other("Unsupported entry"));
        }
        let mut n = 0;
        for child in fs::read_dir(p)? {
            n += self.measure(&child?.path())?
        }
        Ok(n)
    }
}
struct Job<'a> {
    engine: &'a Engine,
    listener: Box<dyn Listener>,
    moving: bool,
    policy: Conflict,
    verify: bool,
    done: i64,
    total: i64,
    last: Instant,
    report: Report,
    buf: Vec<u8>,
}
struct Temp(PathBuf);
impl Drop for Temp {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}
fn publish(src: &Path, dst: &Path, replace: bool) -> io::Result<()> {
    if replace {
        return fs::rename(src, dst);
    }
    let a = std::ffi::CString::new(src.as_os_str().as_bytes())?;
    let b = std::ffi::CString::new(dst.as_os_str().as_bytes())?;
    let rc = unsafe {
        libc::syscall(
            libc::SYS_renameat2,
            libc::AT_FDCWD,
            a.as_ptr(),
            libc::AT_FDCWD,
            b.as_ptr(),
            1,
        )
    };
    if rc == 0 {
        Ok(())
    } else {
        Err(io::Error::last_os_error())
    }
}
impl Job<'_> {
    fn update(&mut self, p: &Path, finishing: bool) {
        if finishing || self.last.elapsed().as_millis() >= 150 {
            self.listener.progress(
                p.display().to_string(),
                self.done,
                self.total,
                self.report.completed,
                finishing,
            );
            self.last = Instant::now()
        }
    }
    fn item(&mut self, src: &Path, mut dst: PathBuf) -> io::Result<()> {
        self.engine.check()?;
        let m = src.symlink_metadata()?;
        if !m.is_file() && !m.is_dir() {
            return Err(io::Error::other("Unsupported entry"));
        }
        let mut replace = false;
        if dst.try_exists()? {
            let old = dst.symlink_metadata()?;
            if old.is_symlink() {
                return Err(io::Error::other("Destination link"));
            }
            match self.policy {
                Conflict::Skip => {
                    self.report.skipped += 1;
                    return Ok(());
                }
                Conflict::Both => {
                    let stem = dst.file_stem().unwrap().to_owned();
                    let ext = dst
                        .extension()
                        .map(|s| format!(".{}", s.to_string_lossy()))
                        .unwrap_or_default();
                    let mut i = 1;
                    while dst.try_exists()? {
                        self.engine.check()?;
                        dst.set_file_name(format!("{} ({i}){ext}", stem.to_string_lossy()));
                        i += 1
                    }
                }
                Conflict::Replace => {
                    if old.is_dir() != m.is_dir() || old.dev() == m.dev() && old.ino() == m.ino() {
                        return Err(io::Error::other("Incompatible destination"));
                    }
                    replace = m.is_file()
                }
            }
        }
        if self.moving
            && (!dst.try_exists()? || replace)
            && m.dev() == dst.parent().unwrap().metadata()?.dev()
        {
            match publish(src, &dst, replace) {
                Ok(()) => {
                    if m.is_file() {
                        self.done += m.len() as i64;
                    }
                    self.report.completed += 1;
                    self.update(src, false);
                    return Ok(());
                }
                Err(e) if e.raw_os_error() == Some(libc::EXDEV) => {}
                Err(e) => return Err(e),
            }
        }
        if m.is_dir() {
            if !dst.try_exists()? {
                fs::create_dir(&dst)?
            }
            let before = self.report.skipped;
            for child in fs::read_dir(src)? {
                let child = child?;
                self.item(&child.path(), dst.join(child.file_name()))?
            }
            if self.moving && before == self.report.skipped {
                fs::remove_dir(src)?
            }
            return Ok(());
        }
        // Only check space once a copy is necessary, after skips and rename.
        if m.len() > 0 {
            let parent = std::ffi::CString::new(dst.parent().unwrap().as_os_str().as_bytes())?;
            let mut stat = std::mem::MaybeUninit::<libc::statvfs>::uninit();
            if unsafe { libc::statvfs(parent.as_ptr(), stat.as_mut_ptr()) } == 0 {
                let stat = unsafe { stat.assume_init() };
                if stat.f_frsize != 0
                    && (stat.f_bavail as u64).saturating_mul(stat.f_frsize as u64) < m.len()
                {
                    return Err(io::Error::from_raw_os_error(libc::ENOSPC));
                }
            }
        }
        let mut input = File::options()
            .read(true)
            .custom_flags(libc::O_NOFOLLOW)
            .open(src)?;
        let tmp = dst.with_file_name(format!(
            ".fast-{}-{}.part",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let mut output = File::options().write(true).create_new(true).open(&tmp)?;
        let temp = Temp(tmp);
        let mut left = m.len();
        #[cfg(target_os = "android")]
        let mut kernel =
            unsafe { !libc::dlsym(libc::RTLD_DEFAULT, c"copy_file_range".as_ptr()).is_null() };
        #[cfg(not(target_os = "android"))]
        let mut kernel = true;
        if cfg!(feature = "pipeline") && left >= 4 << 20 {
            let buf = std::mem::take(&mut self.buf);
            let result = pipeline::copy(&mut input, &mut output, left, buf, self.engine, |n| {
                self.done += n as i64;
                self.update(src, false);
            });
            match result {
                Ok(buf) => self.buf = buf,
                Err(e) => {
                    self.buf = vec![0; 2 << 20];
                    return Err(e);
                }
            }
            left = 0;
        }
        while left > 0 {
            self.engine.check()?;
            let len = (left as usize).min(self.buf.len());
            let n = if kernel {
                let r = unsafe {
                    libc::syscall(
                        libc::SYS_copy_file_range,
                        input.as_raw_fd(),
                        0usize,
                        output.as_raw_fd(),
                        0usize,
                        len,
                        0,
                    )
                };
                if r <= 0 {
                    kernel = false;
                    continue;
                }
                r as usize
            } else {
                let n = input.read(&mut self.buf[..len])?;
                if n == 0 {
                    return Err(io::Error::other("Source truncated"));
                }
                output.write_all(&self.buf[..n])?;
                n
            };
            left -= n as u64;
            self.done += n as i64;
            self.update(src, false)
        }
        if self.done == self.total {
            self.update(src, true)
        }
        let _ = output.set_modified(m.modified()?);
        output.sync_all()?;
        if output.metadata()?.len() != m.len() {
            return Err(io::Error::other("Size mismatch"));
        }
        drop(output);
        if self.verify {
            let mut a = File::open(src)?;
            let mut b = File::open(&temp.0)?;
            let (x, y) = self.buf.split_at_mut(1 << 20);
            loop {
                self.engine.check()?;
                let n = a.read(x)?;
                if n == 0 {
                    break;
                }
                b.read_exact(&mut y[..n])?;
                if x[..n] != y[..n] {
                    return Err(io::Error::other("Verification failed"));
                }
            }
        }
        self.engine.check()?;
        let current = src.symlink_metadata()?;
        if current.len() != m.len()
            || current.modified()? != m.modified()?
            || current.ino() != m.ino()
        {
            return Err(io::Error::other("Source changed"));
        }
        publish(&temp.0, &dst, replace)?;
        if self.moving {
            File::open(dst.parent().unwrap())?.sync_all()?;
            fs::remove_file(src)?
        }
        self.report.completed += 1;
        Ok(())
    }
}
use std::os::unix::fs::OpenOptionsExt;
mod pipeline;
mod usb;
