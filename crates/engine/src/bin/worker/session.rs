mod positional;
use ferron_engine::{BatchConfig, BatchEngine, BatchNextWork};
use positional::positional;
use serde::Serialize;
use std::io::{self, BufRead};

pub trait Sender {
    fn send(&mut self, key: &str, value: impl Serialize) -> io::Result<()>;
}

pub fn run(
    path: std::ffi::OsString,
    use_rows: bool,
    prefetch: bool,
    out: &mut impl Sender,
) -> Result<(), Box<dyn std::error::Error>> {
    let mut lines = io::stdin().lock().lines();
    let config = lines.next().ok_or("Missing configuration")??;
    let mut engine = BatchEngine::open_with_prefetch(path, &config, Default::default(), prefetch)?;
    let columns = if use_rows {
        let columns = serde_json::from_str::<BatchConfig>(&config)?.schema.columns;
        let fields: Vec<_> = columns
            .iter()
            .map(|c| (&c.property_name, &c.data_type))
            .collect();
        out.send("positionalV1", fields)?;
        Some(columns)
    } else {
        None
    };
    loop {
        match engine.next_work()? {
            BatchNextWork::Work { work } => {
                if let Some(columns) = &columns {
                    out.send("work", positional(&work, columns))?;
                } else {
                    out.send("work", work)?;
                }
                let reply = lines.next().ok_or("Missing completion")??;
                engine.complete_work(serde_json::from_str(&reply)?)?;
            }
            BatchNextWork::Complete => return Ok(out.send("report", engine.report())?),
            BatchNextWork::Waiting => return Err("Unexpected pending work".into()),
        }
    }
}
