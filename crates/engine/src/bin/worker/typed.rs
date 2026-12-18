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

// Stream into the bounded frame and fill in the byte length once known.
// LIMIT is below u32::MAX, including for escaped and multibyte strings.
fn json_bytes(out: &mut Frame, value: &Value) -> io::Result<()> {
    let prefix = out.0.len();
    out.write_all(&[0; 4])?;
    let start = out.0.len();
    serde_json::to_writer(&mut *out, value)?;
    let len = (out.0.len() - start) as u32;
    out.0[prefix..start].copy_from_slice(&len.to_be_bytes());
    Ok(())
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
            json_bytes(out, value)
        }
    }
}

pub(super) fn encode(
    out: &mut Frame,
    work: &ClassifiedBatchChunk<Ordered>,
    width: usize,
) -> io::Result<()> {
    out.write_all(&[1])?;
    json_bytes(
        out,
        &serde_json::json!({
            "chunkId": work.chunk_id, "sequence": work.sequence, "action": work.action
        }),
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
            cell(out, value.as_deref().unwrap_or(&Value::Null))?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn json_cells_match_length_prefixed_encoding() {
        let mut frame = Frame(vec![42]);
        let mut expected = Frame(vec![42]);
        for value in [
            serde_json::json!({"nested":[null, true, "A\n\"\u{00f1}", -0.5]}),
            serde_json::json!([1, 2, 3]),
            serde_json::json!(u64::MAX),
            serde_json::json!({"large":"x".repeat(65536)}),
        ] {
            cell(&mut frame, &value).unwrap();
            expected.write_all(&[6]).unwrap();
            bytes(&mut expected, &serde_json::to_vec(&value).unwrap()).unwrap();
        }
        assert_eq!(frame.0, expected.0);
    }

    #[test]
    fn json_bytes_respects_frame_limit() {
        let mut frame = Frame(vec![0; LIMIT - 6]);
        json_bytes(&mut frame, &serde_json::json!([])).unwrap();
        assert_eq!(frame.0.len(), LIMIT);
        frame.0.truncate(LIMIT - 5);
        assert!(json_bytes(&mut frame, &serde_json::json!([])).is_err());
        assert!(frame.0.len() <= LIMIT);
    }
}
