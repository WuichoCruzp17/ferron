#[path = "../../../crates/engine/src/bin/worker/session.rs"]
mod session;

use serde::Serialize;
use session::Sender;
use std::io::{self, Write};

const LIMIT: usize = 64 * 1024 * 1024;

#[derive(Default)]
struct Frame(Vec<u8>);

impl Write for Frame {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        if bytes.len() > LIMIT - self.0.len() {
            return Err(io::Error::other("Frame exceeds 64 MiB"));
        }
        self.0.extend_from_slice(bytes);
        Ok(bytes.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

struct Binary<W> {
    out: W,
    frame: Frame,
}

impl<W: Write> Sender for Binary<W> {
    fn send(&mut self, key: &str, value: impl Serialize) -> io::Result<()> {
        self.frame.0.clear();
        rmp_serde::encode::write_named(
            &mut self.frame,
            &std::collections::BTreeMap::from([(key, value)]),
        )
        .map_err(io::Error::other)?;
        self.out
            .write_all(&(self.frame.0.len() as u32).to_be_bytes())?;
        self.out.write_all(&self.frame.0)?;
        self.out.flush()
    }
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = std::env::args_os().skip(1);
    let path = args.next().ok_or("Missing CSV path")?;
    let prefetch = match args.next().as_deref().and_then(|arg| arg.to_str()) {
        Some("--msgpack-v1") => false,
        Some("--msgpack-v1-prefetch") => true,
        _ => return Err("Expected --msgpack-v1 or --msgpack-v1-prefetch".into()),
    };
    if args.next().is_some() {
        return Err("Unexpected argument".into());
    }
    let mut sender = Binary {
        out: io::stdout().lock(),
        frame: Frame::default(),
    };
    sender.out.write_all(b"FMP1")?;
    sender.out.flush()?;
    if let Err(error) = session::run(path, true, prefetch, &mut sender) {
        sender.send("error", error.to_string())?;
        std::process::exit(1);
    }
    Ok(())
}
