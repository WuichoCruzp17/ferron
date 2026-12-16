use ferron_engine::BatchAction;
use ferron_engine::config::{BatchEntityColumn, BatchSourcePosition};
use ferron_engine::engine::ClassifiedBatchChunk;
use serde::Serialize;
use serde_json::Value;
use std::collections::BTreeMap;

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
pub(crate) struct PositionalWork<'a> {
    chunk_id: &'a str,
    sequence: u64,
    action: BatchAction,
    rows: Vec<Row<'a>>,
}

pub(crate) fn positional<'a>(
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
