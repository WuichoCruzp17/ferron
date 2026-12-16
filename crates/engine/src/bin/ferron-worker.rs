use ferron_engine::{BatchEngine, BatchNextWork};
use serde::Serialize;
use std::io::{self, BufRead, Write};

fn send(out: &mut impl Write, key: &str, value: impl Serialize) -> io::Result<()> {
    write!(out, "{{\"{key}\":")?;
    serde_json::to_writer(&mut *out, &value)?;
    writeln!(out, "}}")?;
    out.flush()
}

fn run(out: &mut impl Write) -> Result<(), Box<dyn std::error::Error>> {
    let path = std::env::args_os().nth(1).ok_or("Missing CSV path")?;
    let mut lines = io::stdin().lock().lines();
    let config = lines.next().ok_or("Missing configuration")??;
    let mut engine = BatchEngine::open(path, &config, Default::default())?;
    loop {
        match engine.next_work()? {
            BatchNextWork::Work { work } => {
                send(out, "work", work)?;
                let reply = lines.next().ok_or("Missing completion")??;
                engine.complete_work(serde_json::from_str(&reply)?)?;
            }
            BatchNextWork::Complete => return Ok(send(out, "report", engine.report())?),
            BatchNextWork::Waiting => return Err("Unexpected pending work".into()),
        }
    }
}

fn main() {
    let mut out = io::BufWriter::new(io::stdout().lock());
    if let Err(error) = run(&mut out) {
        let _ = send(&mut out, "error", error.to_string());
        std::process::exit(1);
    }
}
