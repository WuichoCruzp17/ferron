use ferron_engine::BatchAction;
use ferron_engine::config::BatchEntityColumn;
use ferron_engine::engine::ClassifiedBatchChunk;
use ferron_engine::rules::ClassifiedBatchItem;
use serde::{Serialize, Serializer};
use serde_json::Value;
use std::collections::BTreeMap;

// JNI still uses the public named engine. Serialize references without cloning cells.
pub(crate) trait RowValues {
    type Cells<'a>: Serialize
    where
        Self: 'a;
    fn cells<'a>(&'a self, columns: &[BatchEntityColumn]) -> (Self::Cells<'a>, Vec<usize>);
}

impl RowValues for BTreeMap<String, Value> {
    type Cells<'a> = Vec<Option<&'a Value>>;
    fn cells<'a>(&'a self, columns: &[BatchEntityColumn]) -> (Self::Cells<'a>, Vec<usize>) {
        let mut missing = Vec::new();
        let values = columns
            .iter()
            .enumerate()
            .map(|(i, column)| {
                let value = self.get(&column.property_name);
                if value.is_none() {
                    missing.push(i);
                }
                value
            })
            .collect();
        (values, missing)
    }
}

struct Rows<'a, P>(&'a [ClassifiedBatchItem<P>], &'a [BatchEntityColumn]);

impl<P: RowValues> Serialize for Rows<'_, P> {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        // Keep positional-v1 tuple order. Stream rows without a second batch vector.
        serializer.collect_seq(self.0.iter().map(|item| {
            let (values, missing) = item.payload.cells(self.1);
            (
                item.record_index,
                item.source_line,
                &item.source_position,
                &item.record_identifier,
                &item.rule_id,
                values,
                missing,
            )
        }))
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase", bound(serialize = "P: RowValues"))]
pub(crate) struct PositionalWork<'a, P> {
    chunk_id: &'a str,
    sequence: u64,
    action: BatchAction,
    rows: Rows<'a, P>,
}

pub(crate) fn positional<'a, P: RowValues>(
    work: &'a ClassifiedBatchChunk<P>,
    columns: &'a [BatchEntityColumn],
) -> PositionalWork<'a, P> {
    PositionalWork {
        chunk_id: &work.chunk_id,
        sequence: work.sequence,
        action: work.action,
        rows: Rows(&work.items, columns),
    }
}
