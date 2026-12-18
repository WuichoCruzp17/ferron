use std::io::{self, Read, Write};
use std::time::Instant;

fn csv(frame: &[u8], out: &mut Vec<u8>) {
    out.clear();
    let mut pos = 0;
    let mut col = 0;
    while pos < frame.len() {
        let n = i32::from_be_bytes(frame[pos..pos + 4].try_into().unwrap());
        pos += 4;
        if n >= 0 {
            out.push(b'"');
            for &b in &frame[pos..pos + n as usize] {
                if b == b'"' { out.push(b); }
                out.push(b);
            }
            out.push(b'"');
            pos += n as usize;
        }
        col = (col + 1) % 12;
        out.push(if col == 0 { b'\n' } else { b',' });
    }
    assert_eq!(col, 0);
}

fn main() -> io::Result<()> {
    let mut input = io::stdin().lock();
    let mut output = io::BufWriter::new(io::stdout().lock());
    let mut frame = Vec::new();
    let mut result = Vec::new();
    loop {
        let mut header = [0; 4];
        input.read_exact(&mut header)?;
        let size = u32::from_be_bytes(header) as usize;
        if size == 0 { return Ok(()); }
        frame.resize(size, 0);
        input.read_exact(&mut frame)?;
        let start = Instant::now();
        csv(&frame, &mut result);
        let ns = start.elapsed().as_nanos() as u64;
        output.write_all(&ns.to_be_bytes())?;
        output.write_all(&(result.len() as u32).to_be_bytes())?;
        output.write_all(&result)?;
        output.flush()?;
    }
}
