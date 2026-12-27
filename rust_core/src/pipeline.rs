// Two buffers circulate between a reader and a writer. Dropping either
// receiver unblocks its producer even when a device is disconnected.
use super::*;
pub(super) fn copy(
    input: &mut File,
    output: &mut File,
    size: u64,
    buffer: Vec<u8>,
    engine: &Engine,
    mut update: impl FnMut(usize),
) -> io::Result<Vec<u8>> {
    use std::sync::mpsc::sync_channel;
    let (free, reuse) = sync_channel(2);
    let (send, ready) = sync_channel(1);
    free.send(vec![0; buffer.len()]).unwrap();
    free.send(buffer).unwrap();
    std::thread::scope(|scope| {
        let producer = scope.spawn(move || -> io::Result<()> {
            let mut left = size;
            while left > 0 {
                engine.check()?;
                let Ok(mut block) = reuse.recv() else {
                    return Ok(());
                };
                let n = (left as usize).min(block.len());
                input.read_exact(&mut block[..n])?;
                if send.send((block, n)).is_err() {
                    return Ok(());
                }
                left -= n as u64;
            }
            Ok(())
        });
        let mut written = 0;
        let mut last = None;
        for (block, n) in ready {
            engine.check()?;
            output.write_all(&block[..n])?;
            update(n);
            written += n as u64;
            if written == size {
                last = Some(block)
            } else {
                let _ = free.send(block);
            }
        }
        producer
            .join()
            .map_err(|_| io::Error::other("Reader failed"))??;
        last.ok_or(io::Error::other("Short copy"))
    })
}
