use fastfiles::*;
use std::{fs, path::PathBuf};
struct Silent;
impl Listener for Silent {
    fn progress(&self, _: String, _: i64, _: i64, _: i64, _: bool) {}
}
struct Fixture(PathBuf);
impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}
impl Fixture {
    fn new() -> Self {
        let p = std::env::temp_dir().join(format!(
            "fast-{}-{}",
            std::process::id(),
            std::thread::current().name().unwrap()
        ));
        fs::create_dir(&p).unwrap();
        fs::create_dir(p.join("out")).unwrap();
        fs::write(p.join("a.txt"), b"original").unwrap();
        Self(p)
    }
    fn run(&self, name: &str, mv: bool, policy: Conflict) -> Report {
        Engine::new()
            .transfer(
                vec![self.0.join(name).display().to_string()],
                self.0.join("out").display().to_string(),
                mv,
                policy,
                true,
                Box::new(Silent),
            )
            .unwrap()
    }
}
#[test]
fn conflict() {
    let f = Fixture::new();
    let p = f.0.join("out/a.txt");
    fs::write(&p, "existing").unwrap();
    assert_eq!(f.run("a.txt", true, Conflict::Skip).skipped, 1);
    assert_eq!(f.run("a.txt", false, Conflict::Both).completed, 1);
    assert_eq!(fs::read(&p).unwrap(), b"existing");
    assert_eq!(fs::read(f.0.join("out/a (1).txt")).unwrap(), b"original");
    assert_eq!(f.run("a.txt", false, Conflict::Replace).completed, 1);
    assert_eq!(fs::read(p).unwrap(), b"original");
}
#[test]
fn atomic_move() {
    use std::os::unix::fs::MetadataExt;
    let f = Fixture::new();
    let p = f.0.join("a.txt");
    let ino = p.metadata().unwrap().ino();
    assert_eq!(f.run("a.txt", true, Conflict::Skip).completed, 1);
    assert!(!p.exists());
    assert_eq!(ino, f.0.join("out/a.txt").metadata().unwrap().ino());
}
#[test]
fn tree() {
    let f = Fixture::new();
    fs::create_dir_all(f.0.join("tree/empty")).unwrap();
    fs::write(f.0.join("tree/雪"), vec![3; 5000001]).unwrap();
    assert_eq!(f.run("tree", false, Conflict::Skip).completed, 1);
    assert!(f.0.join("out/tree/empty").is_dir());
    assert_eq!(fs::read(f.0.join("out/tree/雪")).unwrap(), vec![3; 5000001]);
}
#[test]
fn invalid() {
    let f = Fixture::new();
    let e = Engine::new();
    let p = f.0.display().to_string();
    assert!(e
        .transfer(
            vec![p.clone()],
            format!("{p}/out"),
            false,
            Conflict::Skip,
            false,
            Box::new(Silent)
        )
        .is_err());
    e.cancel();
    assert!(e.list(p).is_err());
}
struct Interrupt(std::sync::Arc<Engine>);
impl Listener for Interrupt {
    fn progress(&self, _: String, _: i64, _: i64, _: i64, _: bool) {
        self.0.cancel()
    }
}
#[test]
fn cancelled_replacement() {
    let f = Fixture::new();
    let dst = f.0.join("out/a.txt");
    fs::write(&dst, "previous").unwrap();
    let engine = Engine::new();
    assert!(engine
        .transfer(
            vec![f.0.join("a.txt").display().to_string()],
            f.0.join("out").display().to_string(),
            false,
            Conflict::Replace,
            false,
            Box::new(Interrupt(engine.clone()))
        )
        .is_err());
    assert_eq!(fs::read(dst).unwrap(), b"previous");
    assert_eq!(fs::read_dir(f.0.join("out")).unwrap().count(), 1);
}
#[test]
fn rejects_links() {
    let f = Fixture::new();
    std::os::unix::fs::symlink(f.0.join("a.txt"), f.0.join("link")).unwrap();
    assert!(Engine::new()
        .size(f.0.join("link").display().to_string())
        .is_err());
}
struct Pages(std::sync::Arc<std::sync::Mutex<Vec<usize>>>);
impl PageListener for Pages {
    fn page(&self, entries: Vec<Entry>) {
        self.0.lock().unwrap().push(entries.len())
    }
}
#[test]
fn paginated_scan() {
    let f = Fixture::new();
    for i in 0..261 {
        fs::write(f.0.join(i.to_string()), []).unwrap()
    }
    let pages = std::sync::Arc::new(std::sync::Mutex::new(vec![]));
    Engine::new()
        .scan(f.0.display().to_string(), Box::new(Pages(pages.clone())))
        .unwrap();
    assert_eq!(*pages.lock().unwrap(), vec![256, 7]);
}
