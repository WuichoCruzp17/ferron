#[path = "worker/session.rs"]
mod session;

use serde::Serialize;
use session::Sender;
use std::io::{self, Write};

use std::time::{Duration, Instant};

// Measure OS-facing writes below the buffer, never individual JSON tokens.
struct Output<W> {
    inner: W,
    stats: Option<(Duration, u64)>,
}

impl<W: Write> Write for Output<W> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let Some((elapsed, bytes)) = &mut self.stats else {
            return self.inner.write(buf);
        };
        let start = Instant::now();
        let count = self.inner.write(buf)?;
        *elapsed += start.elapsed();
        *bytes += count as u64;
        Ok(count)
    }

    fn flush(&mut self) -> io::Result<()> {
        let start = self.stats.map(|_| Instant::now());
        self.inner.flush()?;
        if let (Some((elapsed, _)), Some(t)) = (&mut self.stats, start) {
            *elapsed += t.elapsed();
        }
        Ok(())
    }
}

struct JsonLines<W: Write>(io::BufWriter<Output<W>>);

impl<W: Write> Sender for JsonLines<W> {
    fn io_stats(&self) -> Option<(Duration, u64)> {
        self.0.get_ref().stats
    }

    fn send(&mut self, key: &str, value: impl Serialize) -> io::Result<()> {
        let out = &mut self.0;
        write!(out, "{{\"{key}\":")?;
        serde_json::to_writer(&mut *out, &value)?;
        writeln!(out, "}}")?;
        out.flush()
    }
}

fn run(out: &mut JsonLines<impl Write>) -> Result<(), Box<dyn std::error::Error>> {
    let mut args = std::env::args_os().skip(1);
    let path = args.next().ok_or("Missing CSV path")?;
    let format = args.next();
    if let Some(flag) = args.next() {
        if flag != "--profile" || args.next().is_some() {
            return Err("Expected --profile as final argument".into());
        }
        out.0.get_mut().stats = Some(Default::default());
    }
    let (use_rows, prefetch) = match format {
        None => (false, false),
        Some(flag) if flag == "--positional-v1" => (true, false),
        Some(flag) if flag == "--positional-v1-prefetch" => (true, true),
        _ => {
            return Err(
                "Expected CSV path and optional --positional-v1 or --positional-v1-prefetch".into(),
            );
        }
    };
    session::run(path, use_rows, prefetch, out)
}

fn main() {
    let mut out = JsonLines(io::BufWriter::new(Output {
        inner: io::stdout().lock(),
        stats: None,
    }));
    if let Err(error) = run(&mut out) {
        let _ = out.send("error", error.to_string());
        std::process::exit(1);
    }
}
