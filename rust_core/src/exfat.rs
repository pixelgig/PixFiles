// Read-only exFAT. Validate every extent and checksum before exposing file data.
use super::*;
use std::collections::HashSet;
use std::io::{Read, Seek, SeekFrom};
fn u16at(b: &[u8], n: usize) -> u16 {
    u16::from_le_bytes(b[n..n + 2].try_into().unwrap())
}
fn u32at(b: &[u8], n: usize) -> u32 {
    u32::from_le_bytes(b[n..n + 4].try_into().unwrap())
}
fn u64at(b: &[u8], n: usize) -> u64 {
    u64::from_le_bytes(b[n..n + 8].try_into().unwrap())
}
struct Stream {
    first: u32,
    contiguous: bool,
    valid: u64,
    size: u64,
}
struct Volume {
    heap: u64,
    fat: u64,
    bytes: u64,
    count: u32,
}
impl Volume {
    fn walk(
        &self,
        r: &mut BufReader<Disk>,
        s: &Stream,
        mut write: impl FnMut(&[u8]) -> ResultBox<()>,
    ) -> ResultBox<()> {
        let mut cluster = s.first;
        let mut seen = HashSet::new();
        let mut pos = 0;
        let mut buf = vec![0; 65536];
        let root = s.size == u64::MAX;
        while pos < s.size {
            if cluster < 2
                || cluster - 2 >= self.count
                || !seen.insert(cluster)
                || seen.len() > 4_194_304
            {
                return Err("Invalid exFAT chain".into());
            }
            r.seek(SeekFrom::Start(
                self.heap + (cluster - 2) as u64 * self.bytes,
            ))?;
            let mut left = self.bytes.min(s.size - pos);
            while left > 0 {
                let len = left.min(65536) as usize;
                let initialized = s.valid.saturating_sub(pos).min(len as u64) as usize;
                r.read_exact(&mut buf[..initialized])?;
                buf[initialized..len].fill(0);
                write(&buf[..len])?;
                left -= len as u64;
                pos += len as u64;
            }
            if pos >= s.size {
                break;
            }
            if s.contiguous {
                cluster += 1
            } else {
                r.seek(SeekFrom::Start(self.fat + cluster as u64 * 4))?;
                let mut next = [0; 4];
                r.read_exact(&mut next)?;
                cluster = u32::from_le_bytes(next);
                if root && cluster >= 0xfffffff8 {
                    break;
                }
            }
        }
        Ok(())
    }
}
fn parse(bytes: &[u8]) -> ResultBox<Vec<(Entry, Stream)>> {
    let mut list = vec![];
    let mut p = 0;
    while p + 32 <= bytes.len() {
        let kind = bytes[p];
        if kind == 0 {
            break;
        }
        if kind != 0x85 {
            p += 32;
            continue;
        }
        let end = p + (1 + bytes[p + 1] as usize) * 32;
        if end > bytes.len() || end < p + 96 || bytes[p + 32] != 0xc0 {
            return Err("Invalid exFAT entry set".into());
        }
        let set = &bytes[p..end];
        p = end;
        let mut sum = 0u16;
        for (i, b) in set.iter().enumerate() {
            if i != 2 && i != 3 {
                sum = sum.rotate_right(1).wrapping_add(*b as u16)
            }
        }
        if sum != u16at(set, 2) {
            return Err("Invalid exFAT entry checksum".into());
        }
        let ext = &set[32..64];
        let n = ext[3] as usize;
        let mut units = vec![];
        for part in set[64..].chunks_exact(32).filter(|b| b[0] == 0xc1) {
            for i in (2..32).step_by(2) {
                units.push(u16at(part, i))
            }
        }
        let name = String::from_utf16(units.get(..n).ok_or("Invalid exFAT name")?)?;
        let stream = Stream {
            first: u32at(ext, 20),
            valid: u64at(ext, 8),
            size: u64at(ext, 24),
            contiguous: ext[1] & 2 != 0,
        };
        if stream.valid > stream.size || stream.size > i64::MAX as u64 {
            return Err("Invalid exFAT length".into());
        }
        list.push((entry(name, u16at(set, 4) & 16 != 0, stream.size)?, stream))
    }
    Ok(list)
}
pub(super) fn open(
    mut r: BufReader<Disk>,
    b: &[u8],
    mut parts: Vec<String>,
    out: Option<&mut File>,
) -> ResultBox<Vec<Entry>> {
    if !(9..=12).contains(&b[108]) || b[109] > 25 - b[108] || b[110] != 1 || u16at(b, 106) & 6 != 0
    {
        return Err("Unsupported or dirty exFAT volume".into());
    }
    let sector = 1u64 << b[108];
    let v = Volume {
        heap: sector * u32at(b, 88) as u64,
        fat: sector * u32at(b, 80) as u64,
        bytes: sector << b[109],
        count: u32at(b, 92),
    };
    if v.count == 0
        || v.count > 0xfffffff5
        || v.heap + v.bytes * v.count as u64 > r.get_ref().size
        || v.fat + (v.count as u64 + 2) * 4 > v.heap
    {
        return Err("Bad exFAT geometry".into());
    }
    let mut stream = Stream {
        first: u32at(b, 96),
        size: u64::MAX,
        valid: u64::MAX,
        contiguous: false,
    };
    let export = if out.is_some() {
        Some(parts.pop().ok_or("No name")?)
    } else {
        None
    };
    let mut iter = parts.into_iter();
    loop {
        let mut data = vec![];
        v.walk(&mut r, &stream, |block| {
            if data.len() + block.len() > 32 << 20 {
                return Err("Directory too large".into());
            }
            data.extend_from_slice(block);
            Ok(())
        })?;
        let entries = parse(&data)?;
        if let Some(name) = iter.next() {
            stream = entries
                .into_iter()
                .find(|(e, _)| e.folder && e.path == name)
                .ok_or("Missing directory")?
                .1;
        } else {
            if let (Some(name), Some(file)) = (export, out) {
                let file_stream = entries
                    .into_iter()
                    .find(|(e, _)| !e.folder && e.path == name)
                    .ok_or("Missing file")?
                    .1;
                v.walk(&mut r, &file_stream, |block| Ok(file.write_all(block)?))?;
                return Ok(vec![]);
            }
            return Ok(entries.into_iter().map(|(e, _)| e).collect());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    struct Image(Vec<u8>);
    impl Blocks for Image {
        fn fetch(&self, pos: i64, len: i32) -> Vec<u8> {
            self.0[pos as usize..pos as usize + len as usize].to_vec()
        }
    }
    #[test]
    fn inactive_entry_and_partial_cluster() {
        let mut bytes = vec![0; 512 * 6];
        bytes[3..11].copy_from_slice(b"EXFAT   ");
        bytes[80] = 1;
        bytes[88] = 2;
        bytes[92] = 4;
        bytes[96] = 2;
        bytes[108] = 9;
        bytes[110] = 1;
        bytes[520..524].fill(255);
        bytes[1024] = 0x20;
        let set = &mut bytes[1056..1152];
        set[0] = 0x85;
        set[1] = 2;
        set[32] = 0xc0;
        set[33] = 3;
        set[35] = 1;
        set[40] = 3;
        set[52] = 3;
        set[56] = 5;
        set[64] = 0xc1;
        set[66] = b'x';
        let mut sum = 0u16;
        for (i, b) in set.iter().enumerate() {
            if i != 2 && i != 3 {
                sum = sum.rotate_right(1).wrapping_add(*b as u16)
            }
        }
        set[2..4].copy_from_slice(&sum.to_le_bytes());
        bytes[1536..1541].copy_from_slice(b"abcXY");
        let disk = || Disk {
            size: bytes.len() as u64,
            pos: 0,
            reader: Box::new(Image(bytes.clone())),
        };
        assert_eq!(access(disk(), vec![], None).unwrap()[0].path, "x");
        let path = std::env::temp_dir().join(format!("exfat-test-{}", std::process::id()));
        let mut file = File::create_new(&path).unwrap();
        let tmp = Temp(path);
        access(disk(), vec!["x".into()], Some(&mut file)).unwrap();
        assert_eq!(fs::read(&tmp.0).unwrap(), b"abc\0\0");
        bytes[1058] ^= 1;
        assert!(parse(&bytes[1024..1536]).is_err());
    }
}
