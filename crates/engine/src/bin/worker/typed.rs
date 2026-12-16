use super::session::Ordered;
use ferron_engine::engine::ClassifiedBatchChunk;
use serde_json::Value;
use std::io::{self, Write};

const LIMIT: usize = 64 * 1024 * 1024;

#[derive(Default)]
pub(super) struct Frame(pub(super) Vec<u8>);

impl Write for Frame {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        if bytes.len() > LIMIT - self.0.len() {
            return Err(io::Error::other("Frame exceeds 64 MiB"));
        }
        self.0.extend_from_slice(bytes);
        Ok(bytes.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

// FTB1 uses big-endian lengths and fixed-width numbers. Only PDI-visible fields
// cross the pipe. Missing and null cells both become PDI null.
fn bytes(out: &mut Frame, data: &[u8]) -> io::Result<()> {
    out.write_all(&(data.len() as u32).to_be_bytes())?;
    out.write_all(data)
}

fn cell(out: &mut Frame, value: &Value) -> io::Result<()> {
    match value {
        Value::Null => out.write_all(&[0]),
        Value::Bool(b) => out.write_all(&[1 + u8::from(*b)]),
        Value::Number(n) if n.is_i64() => {
            out.write_all(&[3])?;
            out.write_all(&n.as_i64().unwrap().to_be_bytes())
        }
        Value::Number(n) if n.is_f64() => {
            out.write_all(&[4])?;
            out.write_all(&n.as_f64().unwrap().to_be_bytes())
        }
        Value::String(s) => {
            out.write_all(&[5])?;
            bytes(out, s.as_bytes())
        }
        _ => {
            out.write_all(&[6])?;
            bytes(out, &serde_json::to_vec(value)?)
        }
    }
}

pub(super) fn encode(
    out: &mut Frame,
    work: &ClassifiedBatchChunk<Ordered>,
    width: usize,
) -> io::Result<()> {
    out.write_all(&[1])?;
    bytes(
        out,
        &serde_json::to_vec(&serde_json::json!({
            "chunkId": work.chunk_id, "sequence": work.sequence, "action": work.action
        }))?,
    )?;
    out.write_all(&(width as u32).to_be_bytes())?;
    out.write_all(&(work.items.len() as u32).to_be_bytes())?;
    for item in &work.items {
        out.write_all(&item.source_line.to_be_bytes())?;
        if let Some(id) = &item.rule_id {
            bytes(out, id.as_bytes())?;
        } else {
            out.write_all(&u32::MAX.to_be_bytes())?;
        }
        for value in &item.payload.0 {
            cell(out, value.as_ref().unwrap_or(&Value::Null))?;
        }
    }
    Ok(())
}
