#[path = "worker/session.rs"]
mod session;

use serde::Serialize;
use session::Sender;
use std::io::{self, Write};

struct JsonLines<W>(W);

impl<W: Write> Sender for JsonLines<W> {
    fn send(&mut self, key: &str, value: impl Serialize) -> io::Result<()> {
        let out = &mut self.0;
        write!(out, "{{\"{key}\":")?;
        serde_json::to_writer(&mut *out, &value)?;
        writeln!(out, "}}")?;
        out.flush()
    }
}

fn run(out: &mut impl Sender) -> Result<(), Box<dyn std::error::Error>> {
    let mut args = std::env::args_os().skip(1);
    let path = args.next().ok_or("Missing CSV path")?;
    let (use_rows, prefetch) = match (args.next(), args.next()) {
        (None, None) => (false, false),
        (Some(flag), None) if flag == "--positional-v1" => (true, false),
        (Some(flag), None) if flag == "--positional-v1-prefetch" => (true, true),
        _ => {
            return Err(
                "Expected CSV path and optional --positional-v1 or --positional-v1-prefetch".into(),
            );
        }
    };
    session::run(path, use_rows, prefetch, out)
}

fn main() {
    let mut out = JsonLines(io::BufWriter::new(io::stdout().lock()));
    if let Err(error) = run(&mut out) {
        let _ = out.send("error", error.to_string());
        std::process::exit(1);
    }
}
