use std::fs::File;
use std::io::{self, Read};
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::time::{Duration, Instant};

#[derive(Default)]
pub(super) struct ReaderStats {
    bytes: AtomicU64,
    file_ns: AtomicU64,
    csv_ns: AtomicU64,
}

impl ReaderStats {
    pub(super) fn record_block(&self, start: Instant) {
        self.csv_ns
            .fetch_add(start.elapsed().as_nanos() as u64, Relaxed);
    }
}

// Read calls may run on the prefetch thread. No per-record atomic updates.
pub(super) struct InputFile(pub File, pub Option<Arc<ReaderStats>>);

impl Read for InputFile {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let Some(stats) = &self.1 else {
            return self.0.read(buf);
        };
        let start = Instant::now();
        let count = self.0.read(buf)?;
        stats
            .file_ns
            .fetch_add(start.elapsed().as_nanos() as u64, Relaxed);
        stats.bytes.fetch_add(count as u64, Relaxed);
        Ok(count)
    }
}

#[derive(Default)]
struct Conversion {
    calls: u64,
    elapsed: Duration,
}

// Fixed buckets avoid allocating or retaining field names and values in the hot loop.
const TYPES: [&str; 8] = [
    "string", "integer", "float", "boolean", "date", "json", "vector", "other",
];

#[derive(Default)]
pub(super) struct Conversions([[Conversion; 2]; TYPES.len()]);

impl Conversions {
    pub fn record(&mut self, kind: &str, failed: bool, elapsed: Duration) {
        let slot = TYPES
            .iter()
            .position(|t| *t == kind)
            .unwrap_or(TYPES.len() - 1);
        let entry = &mut self.0[slot][usize::from(failed)];
        entry.calls += 1;
        entry.elapsed += elapsed;
    }

    fn snapshot(&self) -> serde_json::Value {
        let mut result = serde_json::json!({});
        for (kind, [ok, err]) in TYPES.iter().zip(&self.0) {
            if ok.calls + err.calls > 0 {
                result[*kind] = serde_json::json!({
                    "ok": ok.calls, "okNs": ok.elapsed.as_nanos() as u64,
                    "errors": err.calls, "errorNs": err.elapsed.as_nanos() as u64
                });
            }
        }
        result
    }
}

#[derive(Default)]
pub(super) struct Profile {
    pub reader: Arc<ReaderStats>,
    pub source: Duration,
    pub process: Duration,
    pub classify: Duration,
    pub rules: Duration,
    pub fields: Duration,
    pub conversions: Option<Box<Conversions>>,
}

impl Profile {
    pub fn enabled() -> Self {
        let detailed =
            std::env::var_os("FERRON_PROFILE_FIELDS").as_deref() == Some(std::ffi::OsStr::new("1"));
        Self {
            conversions: detailed.then(Box::default),
            ..Self::default()
        }
    }

    pub fn snapshot(&self) -> serde_json::Value {
        let file = Duration::from_nanos(self.reader.file_ns.load(Relaxed));
        let csv = Duration::from_nanos(self.reader.csv_ns.load(Relaxed));
        let mut result = serde_json::json!({
            "fileBytes": self.reader.bytes.load(Relaxed),
            "fileReadMs": file.as_millis(),
            "csvParseMs": csv.saturating_sub(file).as_millis(),
            "sourceNextMs": self.source.as_millis(),
            "rulesMs": self.rules.as_millis(),
            "validateConvertMs": self.fields.as_millis(),
            "recordOtherMs": self.classify.saturating_sub(self.rules + self.fields).as_millis(),
            "groupAndQueueMs": self.process.saturating_sub(self.classify).as_millis()
        });
        if let Some(stats) = &self.conversions {
            result["conversionByType"] = stats.snapshot();
        }
        result
    }
}
