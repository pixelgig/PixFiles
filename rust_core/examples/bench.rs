use fastfiles::{Conflict, Engine, Listener};
use std::time::Instant;
struct Meter;
impl Listener for Meter {
    fn progress(&self, _: String, _: i64, _: i64, _: i64, _: bool) {}
}
fn main() {
    let mut args = std::env::args().skip(1);
    let source = args.next().expect("source path");
    let destination = args.next().expect("empty destination folder");
    let e = Engine::new();
    let n = e.size(source.clone()).unwrap();
    let start = Instant::now();
    let result = e
        .transfer(
            vec![source],
            destination,
            false,
            Conflict::Skip,
            false,
            Box::new(Meter),
        )
        .unwrap();
    assert!(
        result.errors.is_empty() && result.skipped == 0,
        "{:?}",
        result.errors
    );
    println!("{:.2}", n as f64 / start.elapsed().as_secs_f64() / 1e6);
}
