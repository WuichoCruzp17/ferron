#[path = "../../../crates/engine/src/bin/worker/session.rs"]
mod session;

mod typed;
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
    typed: bool,
    threads: usize,
}

impl<W: Write> Sender for Binary<W> {
    fn validation_threads(&self) -> usize {
        self.threads
    }
    fn send_rows(
        &mut self,
        work: &ferron_engine::engine::ClassifiedBatchChunk<session::Ordered>,
        columns: &[ferron_engine::config::BatchEntityColumn],
    ) -> io::Result<()> {
        if !self.typed {
            return self.send("work", session::positional(work, columns));
        }
        self.frame.0.clear();
        typed::encode(&mut self.frame, work, columns.len())?;
        self.flush_frame()
    }
    fn send(&mut self, key: &str, value: impl Serialize) -> io::Result<()> {
        self.frame.0.clear();
        if self.typed {
            self.frame.write_all(&[0])?;
            serde_json::to_writer(
                &mut self.frame,
                &std::collections::BTreeMap::from([(key, value)]),
            )?;
            return self.flush_frame();
        }
        rmp_serde::encode::write_named(
            &mut self.frame,
            &std::collections::BTreeMap::from([(key, value)]),
        )
        .map_err(io::Error::other)?;
        self.flush_frame()
    }
}

impl<W: Write> Binary<W> {
    fn flush_frame(&mut self) -> io::Result<()> {
        self.out
            .write_all(&(self.frame.0.len() as u32).to_be_bytes())?;
        self.out.write_all(&self.frame.0)?;
        self.out.flush()
    }
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = std::env::args_os().skip(1);
    let path = args.next().ok_or("Missing CSV path")?;
    let (prefetch, typed, threads) = match args.next().as_deref().and_then(|arg| arg.to_str()) {
        Some("--msgpack-v1") => (false, false, 1),
        Some("--msgpack-v1-prefetch") => (true, false, 1),
        Some("--typed-v1-prefetch") => (true, true, 1),
        Some("--typed-v1-prefetch-2") => (true, true, 2),
        Some("--typed-v1-prefetch-4") => (true, true, 4),
        _ => return Err("Unknown benchmark transport".into()),
    };
    if args.next().is_some() {
        return Err("Unexpected argument".into());
    }
    let mut sender = Binary {
        out: io::stdout().lock(),
        frame: Frame::default(),
        typed,
        threads,
    };
    sender
        .out
        .write_all(if typed { b"FTB1" } else { b"FMP1" })?;
    sender.out.flush()?;
    if let Err(error) = session::run(path, true, prefetch, &mut sender) {
        sender.send("error", error.to_string())?;
        std::process::exit(1);
    }
    Ok(())
}
