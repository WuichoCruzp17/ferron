#[path = "worker/session.rs"]
mod session;
#[path = "worker/typed.rs"]
mod typed;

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

struct Binary<'a, W: Write> {
    out: &'a mut Output<W>,
    frame: typed::Frame,
}

impl<W: Write> Binary<'_, W> {
    fn flush_frame(&mut self) -> io::Result<()> {
        self.out
            .write_all(&(self.frame.0.len() as u32).to_be_bytes())?;
        self.out.write_all(&self.frame.0)?;
        self.out.flush()
    }
}

impl<W: Write> Sender for Binary<'_, W> {
    fn io_stats(&self) -> Option<(Duration, u64)> {
        self.out.stats
    }

    fn send_rows(
        &mut self,
        work: &ferron_engine::engine::ClassifiedBatchChunk<session::Ordered>,
        columns: &[ferron_engine::config::BatchEntityColumn],
    ) -> io::Result<()> {
        self.frame.0.clear();
        typed::encode(&mut self.frame, work, columns.len())?;
        self.flush_frame()
    }

    fn send(&mut self, key: &str, value: impl Serialize) -> io::Result<()> {
        self.frame.0.clear();
        self.frame.write_all(&[0])?;
        serde_json::to_writer(
            &mut self.frame,
            &std::collections::BTreeMap::from([(key, value)]),
        )?;
        self.flush_frame()
    }
}

// Inspect a single bounded block using the same CSV reader as a real job.
// No rules, dispatch, acknowledgements or writes to a destination.
fn sample(
    path: std::ffi::OsString,
    out: &mut impl Sender,
) -> Result<(), Box<dyn std::error::Error>> {
    let mut line = String::new();
    io::stdin().read_line(&mut line)?;
    let config: ferron_engine::BatchConfig = serde_json::from_str(&line)?;
    let mut options = config.csv_reader_options()?;
    options.chunk_size = 200;
    let mut reader = ferron_csv::streaming::CsvSession::new(std::fs::File::open(path)?, options)?;
    let mut rows = Vec::new();
    if let Some(block) = reader.next_chunk()? {
        for record in block.records {
            if !record.is_valid() {
                return Err(
                    format!("Invalid CSV record at line {}", record.position.line_start).into(),
                );
            }
            rows.push(record.values);
        }
    }
    #[derive(Serialize)]
    struct Sample<'a> {
        headers: Option<&'a [String]>,
        rows: Vec<Vec<String>>,
    }
    out.send(
        "sample",
        Sample {
            headers: reader.headers(),
            rows,
        },
    )?;
    Ok(())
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
        Some(flag) if flag == "--sample-v1" => return sample(path, out),
        Some(flag) if flag == "--typed-v1" || flag == "--typed-v1-prefetch" => {
            let mut binary = Binary {
                out: out.0.get_mut(),
                frame: typed::Frame::default(),
            };
            binary.out.write_all(b"FTB1")?;
            if let Err(error) = session::run(path, true, flag == "--typed-v1-prefetch", &mut binary)
            {
                let _ = binary.send("error", error.to_string());
                std::process::exit(1);
            }
            return Ok(());
        }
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

#[cfg(feature = "alloc-profile")]
#[global_allocator]
static ALLOC: ferron_engine::allocations::Tracked = ferron_engine::allocations::Tracked;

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
