// Read-only USB adapter. The host callback cannot issue writes.
use super::*;
#[path = "exfat.rs"]
mod exfat;
use ntfs::{indexes::NtfsFileNameIndex, Ntfs, NtfsReadSeek};
use std::io::{BufReader, Seek, SeekFrom};
#[uniffi::export(callback_interface)]
pub trait Blocks: Send + Sync {
    fn fetch(&self, offset: i64, length: i32) -> Vec<u8>;
}
struct Disk {
    pos: u64,
    size: u64,
    reader: Box<dyn Blocks>,
}
impl Read for Disk {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        let n = out.len().min(65536).min((self.size - self.pos) as usize);
        if n == 0 {
            return Ok(0);
        }
        let bytes = self.reader.fetch(self.pos as i64, n as i32);
        if bytes.len() != n {
            return Err(io::Error::other("USB read failed"));
        }
        out[..n].copy_from_slice(&bytes);
        self.pos += n as u64;
        Ok(n)
    }
}
impl Seek for Disk {
    fn seek(&mut self, to: SeekFrom) -> io::Result<u64> {
        let p = match to {
            SeekFrom::Start(n) => n as i128,
            SeekFrom::Current(n) => self.pos as i128 + n as i128,
            SeekFrom::End(n) => self.size as i128 + n as i128,
        };
        if p < 0 || p > self.size as i128 {
            return Err(io::Error::other("Outside partition"));
        }
        self.pos = p as u64;
        Ok(self.pos)
    }
}
type ResultBox<T> = Result<T, Box<dyn std::error::Error>>;
fn entry(name: String, folder: bool, len: u64) -> ResultBox<Entry> {
    if name.is_empty() || name.contains('/') || name.contains('\0') || name == "." || name == ".." {
        return Err("Invalid name".into());
    }
    Ok(Entry {
        path: name,
        folder,
        size: len as i64,
        modified: 0,
    })
}
fn access(d: Disk, parts: Vec<String>, output: Option<&mut File>) -> ResultBox<Vec<Entry>> {
    let mut reader = BufReader::with_capacity(65536, d);
    let mut boot = [0; 512];
    reader.read_exact(&mut boot)?;
    reader.rewind()?;
    let mut result = vec![];
    match &boot[3..11] {
        b"EXFAT   " => return exfat::open(reader, &boot, parts, output),
        b"NTFS    " => {
            let mut nt = Ntfs::new(&mut reader)?;
            nt.read_upcase_table(&mut reader)?;
            let mut file = nt.root_directory(&mut reader)?;
            for name in parts {
                let index = file.directory_index(&mut reader)?;
                let mut finder = index.finder();
                let found = NtfsFileNameIndex::find(&mut finder, &nt, &mut reader, &name)
                    .ok_or("Missing entry")??;
                file = found.to_file(&nt, &mut reader)?;
            }
            if let Some(out) = output {
                let data = file.data(&mut reader, "").ok_or("Missing data")??;
                let attr = data.to_attribute()?;
                let mut stream = attr.value(&mut reader)?;
                let mut buf = vec![0; 65536];
                let mut left = stream.len();
                while left != 0 {
                    let n = stream.read(&mut reader, &mut buf)?;
                    if n == 0 || n as u64 > left {
                        return Err("Incomplete file".into());
                    }
                    out.write_all(&buf[..n])?;
                    left -= n as u64;
                }
            } else {
                let index = file.directory_index(&mut reader)?;
                let mut iter = index.entries();
                while let Some(e) = iter.next(&mut reader) {
                    let key = e?.key().ok_or("Missing name")??;
                    let name = key.name().to_string_lossy();
                    if name != "." && name != ".." && !name.starts_with('$') {
                        result.push(entry(name, key.is_directory(), key.data_size())?)
                    }
                }
            }
        }
        _ => return Err("Unsupported filesystem".into()),
    }
    Ok(result)
}
#[uniffi::export]
pub fn usb_read(
    reader: Box<dyn Blocks>,
    size: i64,
    parts: Vec<String>,
    export: Option<String>,
) -> Result<Vec<Entry>, Failure> {
    if size < 512 {
        return Err(io::Error::other("Invalid partition").into());
    }
    let disk = Disk {
        pos: 0,
        size: size as u64,
        reader,
    };
    let mut out = if let Some(path) = export {
        Some(File::options().write(true).create_new(true).open(path)?)
    } else {
        None
    };
    let result = access(disk, parts, out.as_mut()).map_err(|e| Failure::Storage {
        reason: e.to_string(),
    })?;
    if let Some(file) = out {
        file.sync_all()?
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    struct Memory(Vec<u8>);
    impl Blocks for Memory {
        fn fetch(&self, offset: i64, length: i32) -> Vec<u8> {
            self.0
                .get(offset as usize..offset as usize + length as usize)
                .unwrap_or_default()
                .to_vec()
        }
    }
    #[test]
    #[ignore = "requires EXFAT_IMAGE pointing to a fresh empty exFAT filesystem"]
    fn exfat_image() {
        let bytes = fs::read(std::env::var("EXFAT_IMAGE").unwrap()).unwrap();
        let disk = Disk {
            size: bytes.len() as u64,
            reader: Box::new(Memory(bytes)),
            pos: 0,
        };
        assert!(access(disk, vec![], None).unwrap().is_empty());
    }
    #[test]
    fn rejects_short_reads_and_bad_seeks() {
        let mut disk = Disk {
            reader: Box::new(Memory(vec![1; 512])),
            size: 1024,
            pos: 0,
        };
        assert!(disk.seek(SeekFrom::Current(-1)).is_err());
        assert!(disk.seek(SeekFrom::Start(1025)).is_err());
        assert!(disk.read(&mut [0; 1024]).is_err());
        assert!(access(disk, vec![], None).is_err());
    }
    #[test]
    #[ignore = "requires NTFS_IMAGE pointing at ntfs 0.4 testdata/testfs1"]
    fn ntfs_image() {
        let bytes = fs::read(std::env::var("NTFS_IMAGE").unwrap()).unwrap();
        let disk = || Disk {
            size: bytes.len() as u64,
            reader: Box::new(Memory(bytes.clone())),
            pos: 0,
        };
        let entries = access(disk(), vec![], None).unwrap();
        assert!(entries.iter().any(|e| e.path == "file-with-12345"));
        assert!(
            access(disk(), vec!["many_subdirs".into()], None)
                .unwrap()
                .len()
                >= 512
        );
        let path = std::env::temp_dir().join(format!("extracted-{}", std::process::id()));
        let mut file = File::create_new(&path).unwrap();
        let tmp = Temp(path);
        access(disk(), vec!["1000-bytes-file".into()], Some(&mut file)).unwrap();
        assert_eq!(fs::read(&tmp.0).unwrap(), b"12345".repeat(200));
    }
}
