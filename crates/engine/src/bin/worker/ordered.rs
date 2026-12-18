use super::positional::RowValues;
use ferron_engine::config::BatchEntityColumn;
use ferron_engine::engine::RecordPayload;
use serde_json::Value;
use std::sync::Arc;

pub(crate) enum Cell {
    Owned(Value),
    Shared(Arc<Value>),
}

impl std::ops::Deref for Cell {
    type Target = Value;
    fn deref(&self) -> &Value {
        match self {
            Self::Owned(value) => value,
            Self::Shared(value) => value,
        }
    }
}

impl serde::Serialize for Cell {
    fn serialize<S: serde::Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        (**self).serialize(serializer)
    }
}

// None is an absent property. Some(Value::Null) is an explicit JSON null.
#[derive(Default)]
pub(crate) struct Ordered(pub(crate) Vec<Option<Cell>>);

impl RecordPayload for Ordered {
    const SHARE_JSON: bool = true;

    fn set_shared_json(&mut self, index: usize, _: &str, value: Arc<Value>) {
        self.0[index] = Some(Cell::Shared(value));
    }

    const BORROW_SINGLE_KEY: bool = true;

    fn single_key<'a>(&'a self, columns: &'a [BatchEntityColumn]) -> Option<(&'a str, &'a Value)> {
        let slot = columns.iter().position(|c| c.is_primary_key)?;
        Some((&columns[slot].property_name, self.0.get(slot)?.as_ref()?))
    }

    fn with_width(width: usize) -> Self {
        let mut values = Vec::with_capacity(width);
        values.resize_with(width, || None);
        Self(values)
    }

    fn set(&mut self, index: usize, _: &str, value: Value) {
        self.0[index] = Some(Cell::Owned(value));
    }
}

impl RowValues for Ordered {
    type Cells<'a> = &'a [Option<Cell>];
    fn cells<'a>(&'a self, _: &[BatchEntityColumn]) -> (Self::Cells<'a>, Vec<usize>) {
        let missing = self
            .0
            .iter()
            .enumerate()
            .filter_map(|(i, v)| v.is_none().then_some(i))
            .collect();
        (&self.0, missing)
    }
}
