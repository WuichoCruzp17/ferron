use ferron_engine::config::{BatchEntityColumn, BatchSourcePosition};
use ferron_engine::engine::ClassifiedBatchChunk;
use ferron_engine::{BatchAction, BatchConfig, BatchEngine, BatchNextWork};
use serde::Serialize;
use serde_json::Value;
use std::collections::BTreeMap;
use std::io::{self, BufRead};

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

pub trait Sender {
    fn send(&mut self, key: &str, value: impl Serialize) -> io::Result<()>;
}

pub fn run(
    path: std::ffi::OsString,
    use_rows: bool,
    out: &mut impl Sender,
) -> Result<(), Box<dyn std::error::Error>> {
    let mut lines = io::stdin().lock().lines();
    let config = lines.next().ok_or("Missing configuration")??;
    let mut engine = BatchEngine::open(path, &config, Default::default())?;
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
