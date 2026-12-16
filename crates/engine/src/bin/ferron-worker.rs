use ferron_engine::config::{BatchEntityColumn, BatchSourcePosition};
use ferron_engine::engine::ClassifiedBatchChunk;
use ferron_engine::{BatchAction, BatchConfig, BatchEngine, BatchNextWork};
use serde::Serialize;
use serde_json::Value;
use std::collections::BTreeMap;
use std::io::{self, BufRead, Write};

fn send(out: &mut impl Write, key: &str, value: impl Serialize) -> io::Result<()> {
    write!(out, "{{\"{key}\":")?;
    serde_json::to_writer(&mut *out, &value)?;
    writeln!(out, "}}")?;
    out.flush()
}

// The tuple layout is part of positional-v1. Missing indices disambiguate JSON null.
#[derive(Serialize)]
struct Row<'a>(
    u64,
    u64,
    &'a BatchSourcePosition,
    &'a Option<BTreeMap<String, Value>>,
    &'a Option<String>,
    Vec<Option<&'a Value>>,
    Vec<usize>,
);

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PositionalWork<'a> {
    chunk_id: &'a str,
    sequence: u64,
    action: BatchAction,
    rows: Vec<Row<'a>>,
}

fn positional<'a>(
    work: &'a ClassifiedBatchChunk,
    columns: &[BatchEntityColumn],
) -> PositionalWork<'a> {
    let rows = work
        .items
        .iter()
        .map(|item| {
            let mut missing = Vec::new();
            let values = columns
                .iter()
                .enumerate()
                .map(|(index, column)| {
                    let value = item.payload.get(&column.property_name);
                    if value.is_none() {
                        missing.push(index);
                    }
                    value
                })
                .collect();
            Row(
                item.record_index,
                item.source_line,
                &item.source_position,
                &item.record_identifier,
                &item.rule_id,
                values,
                missing,
            )
        })
        .collect();
    PositionalWork {
        chunk_id: &work.chunk_id,
        sequence: work.sequence,
        action: work.action,
        rows,
    }
}

fn run(out: &mut impl Write) -> Result<(), Box<dyn std::error::Error>> {
    let mut args = std::env::args_os().skip(1);
    let path = args.next().ok_or("Missing CSV path")?;
    let use_rows = match (args.next(), args.next()) {
        (None, None) => false,
        (Some(flag), None) if flag == "--positional-v1" => true,
        _ => return Err("Expected CSV path and optional --positional-v1".into()),
    };
    let mut lines = io::stdin().lock().lines();
    let config = lines.next().ok_or("Missing configuration")??;
    let mut engine = BatchEngine::open(path, &config, Default::default())?;
    let columns = if use_rows {
        let columns = serde_json::from_str::<BatchConfig>(&config)?.schema.columns;
        let fields: Vec<_> = columns
            .iter()
            .map(|c| (&c.property_name, &c.data_type))
            .collect();
        send(out, "positionalV1", fields)?;
        Some(columns)
    } else {
        None
    };
    loop {
        match engine.next_work()? {
            BatchNextWork::Work { work } => {
                if let Some(columns) = &columns {
                    send(out, "work", positional(&work, columns))?;
                } else {
                    send(out, "work", work)?;
                }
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
