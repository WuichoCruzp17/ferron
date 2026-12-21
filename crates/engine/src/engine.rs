#[cfg(feature = "alloc-profile")]
use crate::allocations::{Stage, enter};
mod profile;
mod source;
mod validation;
use profile::{InputFile, Profile};
use source::Source;
use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Instant;

use ferron_csv::contracts::{CsvChunk, RawBatchRecord};
use ferron_csv::streaming::CsvSession;
use serde::{Deserialize, Serialize};
use serde_json::{Number, Value};
use thiserror::Error;

use crate::config::{BatchConfig, BatchEntityColumn, BatchReportMode, BatchSourcePosition};
use crate::rules::{BatchAction, ClassifiedBatchItem};

const REPORT_SAMPLE_LIMIT: usize = 100;

#[derive(Debug, Error)]
pub enum BatchEngineError {
    #[error("Invalid batch configuration: {0}")]
    InvalidConfiguration(String),
    #[error("Batch protocol error: {0}")]
    Protocol(String),
    #[error("Batch source error: {0}")]
    Source(String),
}

#[derive(Debug, Serialize)]
#[serde(tag = "state", rename_all = "camelCase")]
pub enum BatchNextWork<P = BTreeMap<String, Value>> {
    Work { work: ClassifiedBatchChunk<P> },
    Waiting,
    Complete,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ClassifiedBatchChunk<P = BTreeMap<String, Value>> {
    pub chunk_id: String,
    pub sequence: u64,
    pub action: BatchAction,
    pub items: Vec<ClassifiedBatchItem<P>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct BatchWorkCompletion {
    pub chunk_id: String,
    pub started: bool,
    pub succeeded: bool,
    pub affected_rows: Option<u64>,
    pub result_count: Option<u64>,
    pub error: Option<BatchCompletionError>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct BatchCompletionError {
    pub code: String,
    pub message: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchExecutionReport {
    pub status: BatchExecutionStatus,
    pub duration_ms: u64,
    pub metrics: BatchExecutionMetrics,
    pub items: Vec<BatchItemOutcome>,
    pub errors: Vec<BatchExecutionError>,
    pub chunks: Vec<BatchChunkOutcome>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum BatchExecutionStatus {
    Completed,
    PartialSuccess,
    Failed,
    Cancelled,
}

#[derive(Debug, Clone, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchExecutionMetrics {
    pub total_read: u64,
    pub valid_count: u64,
    pub inserted_count: u64,
    pub updated_count: u64,
    pub upserted_count: u64,
    pub api_dispatched_count: u64,
    pub rejected_count: u64,
    pub failed_count: u64,
    pub unknown_count: u64,
    pub undispatched_count: u64,
    pub undelivered_source_count: u64,
    pub chunks_processed: u64,
    pub chunks_succeeded: u64,
    pub chunks_failed: u64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum BatchItemOutcomeStatus {
    Succeeded,
    Failed,
    Rejected,
    Undispatched,
    Unknown,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchItemOutcome {
    pub record_index: u64,
    pub source_line: u64,
    pub source_position: BatchSourcePosition,
    pub record_identifier: Option<BTreeMap<String, Value>>,
    pub action: Option<BatchAction>,
    pub status: BatchItemOutcomeStatus,
    pub errors: Vec<BatchStructuredError>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum BatchFailureStage {
    SourceIngestion,
    BusinessRule,
    DbExecution,
    ApiExecution,
    Job,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchStructuredError {
    pub stage: BatchFailureStage,
    pub code: String,
    pub message: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchExecutionError {
    pub scope: &'static str,
    pub stage: BatchFailureStage,
    pub code: String,
    pub message: String,
    pub chunk_id: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum BatchChunkOutcomeStatus {
    Succeeded,
    Unknown,
    Undispatched,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchChunkOutcome {
    pub chunk_id: String,
    pub action: BatchAction,
    pub status: BatchChunkOutcomeStatus,
    pub item_count: usize,
    pub affected_rows: Option<u64>,
    pub result_count: Option<u64>,
}

struct PendingChunk<P> {
    chunk: ClassifiedBatchChunk<P>,
}

// Completion needs counts and report metadata, never the dispatched payloads.
struct InFlightChunk {
    action: BatchAction,
    item_count: usize,
    items: Vec<BatchItemOutcome>,
}

/// Storage for a validated row. The default engine keeps the named payload API.
pub trait RecordPayload: Default {
    /// Ordered workers can borrow a single key from the payload. Named callers
    /// continue to receive an owned record_identifier on every dispatched item.
    const BORROW_SINGLE_KEY: bool = false;

    fn single_key<'a>(
        &'a self,
        _columns: &'a [crate::config::BatchEntityColumn],
    ) -> Option<(&'a str, &'a Value)> {
        None
    }

    // Only payloads with immutable shared cells opt in. Primary keys always
    // use the owned conversion path to preserve identifier construction.
    const SHARE_JSON: bool = false;
    fn set_shared_json(&mut self, index: usize, name: &str, value: Arc<Value>) {
        self.set(index, name, (*value).clone());
    }

    fn with_width(width: usize) -> Self;
    fn set(&mut self, index: usize, name: &str, value: Value);
}

impl RecordPayload for BTreeMap<String, Value> {
    fn with_width(_: usize) -> Self {
        Self::new()
    }
    fn set(&mut self, _: usize, name: &str, value: Value) {
        self.insert(name.to_owned(), value);
    }
}

pub type BatchEngine = Engine<BTreeMap<String, Value>>;

// One entry per validation thread, scoped to this import. Consecutive
// equal documents can share their tree even across chunk boundaries.
#[derive(Default)]
struct JsonCache(Option<(String, Arc<Value>)>);

impl JsonCache {
    fn parse(&mut self, raw: &mut String) -> Result<Arc<Value>, String> {
        #[cfg(feature = "alloc-profile")]
        let _scope = enter(Stage::field("json"));
        if let Some((text, value)) = &self.0 {
            if text == raw {
                return Ok(Arc::clone(value));
            }
        }
        let value =
            Arc::new(serde_json::from_str(raw).map_err(|_| "Expected valid JSON.".to_owned())?);
        self.0 = Some((std::mem::take(raw), Arc::clone(&value)));
        Ok(value)
    }
}

pub struct Engine<P> {
    json_cache: JsonCache,
    validators: Vec<validation::Worker<P>>,
    profile: Option<Profile>,
    config: BatchConfig,
    source: Option<Source>,
    column_indices: Vec<Option<usize>>,
    rule_indices: Vec<Option<usize>>,
    pending: VecDeque<PendingChunk<P>>,
    in_flight: HashMap<String, InFlightChunk>,
    next_chunk_sequence: u64,
    metrics: BatchExecutionMetrics,
    items: Vec<BatchItemOutcome>,
    errors: Vec<BatchExecutionError>,
    chunks: Vec<BatchChunkOutcome>,
    stop_scheduling: bool,
    cancelled: bool,
    fatal: bool,
    cancellation: Arc<AtomicBool>,
    started_at: Instant,
}

impl<P: RecordPayload> Engine<P> {
    pub fn open(
        path: impl AsRef<Path>,
        config_json: &str,
        cancellation: Arc<AtomicBool>,
    ) -> Result<Self, BatchEngineError> {
        Self::open_with_prefetch(path, config_json, cancellation, false)
    }

    /// Optionally read one CSV block ahead. Only consumed blocks affect the report.
    pub fn open_with_prefetch(
        path: impl AsRef<Path>,
        config_json: &str,
        cancellation: Arc<AtomicBool>,
        prefetch: bool,
    ) -> Result<Self, BatchEngineError> {
        Self::open_with_profiling(path, config_json, cancellation, prefetch, false)
    }

    /// Enables opt-in stage timings without changing the normal batch report.
    pub fn open_with_profiling(
        path: impl AsRef<Path>,
        config_json: &str,
        cancellation: Arc<AtomicBool>,
        prefetch: bool,
        enabled: bool,
    ) -> Result<Self, BatchEngineError> {
        let config: BatchConfig = serde_json::from_str(config_json)
            .map_err(|error| BatchEngineError::InvalidConfiguration(error.to_string()))?;
        config
            .validate()
            .map_err(BatchEngineError::InvalidConfiguration)?;
        let reader_options = config
            .csv_reader_options()
            .map_err(BatchEngineError::InvalidConfiguration)?;
        let profile = enabled.then(Profile::enabled);
        let stats = profile.as_ref().map(|p| p.reader.clone());
        let file = std::fs::File::open(path)
            .map_err(ferron_csv::errors::CsvError::from)
            .map_err(|error| BatchEngineError::Source(error.to_string()))?;
        let start = enabled.then(Instant::now);
        let source = CsvSession::new(InputFile(file, stats.clone()), reader_options)
            .map_err(|error| BatchEngineError::Source(error.to_string()))?;
        if let (Some(stats), Some(start)) = (&stats, start) {
            stats.record_block(start);
        }
        let headers = if let Some(headers) = source.headers() {
            headers.to_vec()
        } else {
            config
                .schema
                .columns
                .iter()
                .map(|column| column.property_name.clone())
                .collect()
        };
        Self::validate_headers(&config, &headers)?;
        // Header order can differ from schema order, and optional columns may be absent.
        let positions: HashMap<_, _> = headers
            .iter()
            .enumerate()
            .map(|(i, name)| (name.as_str(), i))
            .collect();
        let column_indices = config
            .schema
            .columns
            .iter()
            .map(|column| positions.get(column.property_name.as_str()).copied())
            .collect();

        let rule_indices = config
            .rules
            .iter()
            .map(|rule| positions.get(rule.condition.field()).copied())
            .collect();
        Ok(Self {
            validators: Vec::new(),
            json_cache: JsonCache::default(),
            profile,
            rule_indices,
            config,
            source: Some(
                Source::open(source, prefetch, stats)
                    .map_err(|e| BatchEngineError::Source(e.to_string()))?,
            ),
            column_indices,
            pending: VecDeque::new(),
            in_flight: HashMap::new(),
            next_chunk_sequence: 1,
            metrics: BatchExecutionMetrics::default(),
            items: Vec::new(),
            errors: Vec::new(),
            chunks: Vec::new(),
            stop_scheduling: false,
            cancelled: false,
            fatal: false,
            cancellation,
            started_at: Instant::now(),
        })
    }

    fn validate_headers(config: &BatchConfig, headers: &[String]) -> Result<(), BatchEngineError> {
        let schema_properties: HashSet<&str> = config
            .schema
            .columns
            .iter()
            .map(|column| column.property_name.as_str())
            .collect();
        let mut seen = HashSet::new();
        for header in headers {
            if !seen.insert(header.as_str()) {
                return Err(BatchEngineError::InvalidConfiguration(format!(
                    "Duplicate input header \"{header}\"."
                )));
            }
            if !schema_properties.contains(header.as_str()) {
                return Err(BatchEngineError::InvalidConfiguration(format!(
                    "Input header \"{header}\" does not match an entity property."
                )));
            }
        }
        Ok(())
    }

    pub fn next_work(&mut self) -> Result<BatchNextWork<P>, BatchEngineError> {
        self.observe_cancellation();

        if self.stop_scheduling {
            return Ok(if self.in_flight.is_empty() {
                BatchNextWork::Complete
            } else {
                BatchNextWork::Waiting
            });
        }
        if self.in_flight.len() >= self.config.concurrency {
            return Ok(BatchNextWork::Waiting);
        }

        loop {
            self.observe_cancellation();
            if self.stop_scheduling {
                return Ok(if self.in_flight.is_empty() {
                    BatchNextWork::Complete
                } else {
                    BatchNextWork::Waiting
                });
            }

            if let Some(pending) = self.pending.pop_front() {
                let chunk = pending.chunk;
                let tracked = InFlightChunk {
                    action: chunk.action,
                    item_count: chunk.items.len(),
                    items: self.report_items(&chunk.items),
                };
                if self
                    .in_flight
                    .insert(chunk.chunk_id.clone(), tracked)
                    .is_some()
                {
                    let chunk_id = &chunk.chunk_id;
                    return Err(BatchEngineError::Protocol(format!(
                        "Duplicate in-flight chunk ID \"{chunk_id}\"."
                    )));
                }
                return Ok(BatchNextWork::Work { work: chunk });
            }

            let Some(source) = self.source.as_mut() else {
                return Ok(self.end_of_source());
            };
            let start = self.profile.as_ref().map(|_| Instant::now());
            let next = source.next_chunk(self.profile.as_ref().map(|p| p.reader.as_ref()));
            if let (Some(p), Some(start)) = (&mut self.profile, start) {
                p.source += start.elapsed();
            }
            match next {
                Ok(Some(chunk)) => self.process_csv_chunk(chunk)?,
                Ok(None) => {
                    self.source = None;
                    return Ok(self.end_of_source());
                }
                Err((source_read, error)) => {
                    if self.cancellation.load(Ordering::Acquire) {
                        self.observe_cancellation();
                        return Ok(self.end_of_source());
                    }
                    self.metrics.undelivered_source_count =
                        source_read.saturating_sub(self.metrics.total_read);
                    self.metrics.total_read = self.metrics.total_read.max(source_read);
                    self.add_job_error(
                        BatchFailureStage::SourceIngestion,
                        "SOURCE_INGESTION_FAILED",
                        error,
                    );
                    self.stop_scheduling = true;
                    self.fatal = true;
                    self.mark_pending_undispatched();
                    self.source = None;
                    return Ok(self.end_of_source());
                }
            }
        }
    }

    pub fn complete_work(
        &mut self,
        completion: BatchWorkCompletion,
    ) -> Result<(), BatchEngineError> {
        let Some(chunk) = self.in_flight.remove(&completion.chunk_id) else {
            return Err(BatchEngineError::Protocol(format!(
                "Chunk \"{}\" is not in flight.",
                completion.chunk_id
            )));
        };
        let item_count = chunk.item_count;
        if !completion.started {
            self.metrics.undispatched_count += item_count as u64;
            self.record_chunk_items(chunk.items, BatchItemOutcomeStatus::Undispatched);
            if self.sample_capacity(self.chunks.len()) > 0 {
                self.chunks.push(BatchChunkOutcome {
                    chunk_id: completion.chunk_id,
                    action: chunk.action,
                    status: BatchChunkOutcomeStatus::Undispatched,
                    item_count,
                    affected_rows: None,
                    result_count: None,
                });
            }
            return Ok(());
        }

        self.metrics.chunks_processed += 1;

        if completion.succeeded {
            self.metrics.chunks_succeeded += 1;
            self.register_action_success(chunk.action, chunk.item_count as u64);
            if self.config.report_mode == BatchReportMode::Full {
                self.record_chunk_items(chunk.items, BatchItemOutcomeStatus::Succeeded);
                self.chunks.push(BatchChunkOutcome {
                    chunk_id: completion.chunk_id,
                    action: chunk.action,
                    status: BatchChunkOutcomeStatus::Succeeded,
                    item_count,
                    affected_rows: completion.affected_rows,
                    result_count: completion.result_count,
                });
            }
        } else {
            self.metrics.chunks_failed += 1;
            self.metrics.unknown_count += chunk.item_count as u64;
            let stage = match chunk.action {
                BatchAction::Api => BatchFailureStage::ApiExecution,
                _ => BatchFailureStage::DbExecution,
            };
            let error = completion.error.unwrap_or(BatchCompletionError {
                code: "DISPATCH_FAILED".to_owned(),
                message: "The dispatcher rejected the chunk without a structured error.".to_owned(),
            });
            if self.sample_capacity(self.errors.len()) > 0 {
                self.errors.push(BatchExecutionError {
                    scope: "CHUNK",
                    stage,
                    code: error.code,
                    message: error.message,
                    chunk_id: Some(completion.chunk_id.clone()),
                });
            }
            self.record_chunk_items(chunk.items, BatchItemOutcomeStatus::Unknown);
            if self.sample_capacity(self.chunks.len()) > 0 {
                self.chunks.push(BatchChunkOutcome {
                    chunk_id: completion.chunk_id,
                    action: chunk.action,
                    status: BatchChunkOutcomeStatus::Unknown,
                    item_count,
                    affected_rows: None,
                    result_count: None,
                });
            }
            if self.config.error_policy == crate::config::BatchExecutionPolicy::FailFast {
                self.stop_scheduling = true;
                self.mark_pending_undispatched();
                self.source = None;
            }
        }
        Ok(())
    }

    pub fn cancel(&mut self) {
        self.cancellation.store(true, Ordering::Release);
        self.observe_cancellation();
    }

    pub fn fail_job(&mut self, code: String, message: String) {
        self.add_job_error(BatchFailureStage::Job, &code, message);
        self.fatal = true;
        self.stop_scheduling = true;
        self.mark_pending_undispatched();
        self.source = None;
    }

    pub fn close(&mut self) {
        self.source = None;
    }

    pub fn report(&self) -> BatchExecutionReport {
        let status = if self.cancelled {
            BatchExecutionStatus::Cancelled
        } else if self.fatal {
            BatchExecutionStatus::Failed
        } else if !self.errors.is_empty()
            || self.metrics.rejected_count > 0
            || self.metrics.undispatched_count > 0
            || self.metrics.unknown_count > 0
        {
            BatchExecutionStatus::PartialSuccess
        } else {
            BatchExecutionStatus::Completed
        };
        BatchExecutionReport {
            status,
            duration_ms: self.started_at.elapsed().as_millis().min(u64::MAX as u128) as u64,
            metrics: BatchExecutionMetrics {
                total_read: self.metrics.total_read,
                valid_count: self.metrics.valid_count,
                inserted_count: self.metrics.inserted_count,
                updated_count: self.metrics.updated_count,
                upserted_count: self.metrics.upserted_count,
                api_dispatched_count: self.metrics.api_dispatched_count,
                rejected_count: self.metrics.rejected_count,
                failed_count: self.metrics.failed_count,
                unknown_count: self.metrics.unknown_count,
                undispatched_count: self.metrics.undispatched_count,
                undelivered_source_count: self.metrics.undelivered_source_count,
                chunks_processed: self.metrics.chunks_processed,
                chunks_succeeded: self.metrics.chunks_succeeded,
                chunks_failed: self.metrics.chunks_failed,
            },
            items: self.items.clone(),
            errors: self.errors.clone(),
            chunks: self.chunks.clone(),
        }
    }

    pub fn profile_snapshot(&self) -> Option<Value> {
        self.profile.as_ref().map(Profile::snapshot)
    }

    fn process_csv_chunk(&mut self, csv_chunk: CsvChunk) -> Result<(), BatchEngineError> {
        let start = self.profile.as_ref().map(|_| Instant::now());
        let mut groups = Vec::new();
        let mut records = csv_chunk.records;
        let count = records.len();
        let lanes = (self.validators.len() + 1).min(count.max(1));
        // Give helpers contiguous suffixes. The caller validates the first range.
        for i in (1..lanes).rev() {
            self.validators[i - 1].submit(records.split_off(count * i / lanes))?;
        }
        self.metrics.total_read += count as u64;
        // Only reclaim storage still owned by the input after conversion.
        // Strings moved to pending work are empty here. Bound each return
        // batch by row count and total field capacity, even for wide CSVs.
        let mut recycled = Vec::with_capacity(records.len().min(1024));
        let mut remaining = 1024 * 1024usize;
        for mut record in records {
            let classify = self.profile.as_ref().map(|_| Instant::now());
            let result = Self::classify_record(
                &self.config,
                &self.column_indices,
                &self.rule_indices,
                &mut self.profile,
                &mut self.metrics.valid_count,
                &mut self.json_cache,
                &mut record,
            );
            if let (Some(p), Some(t)) = (&mut self.profile, classify) {
                p.classify += t.elapsed();
            }
            self.collect_record(&mut groups, result);
            if recycled.len() < 1024 && remaining > 0 {
                let bytes = record.values.capacity() * std::mem::size_of::<String>()
                    + record.values.iter().map(String::capacity).sum::<usize>();
                if bytes <= remaining {
                    remaining -= bytes;
                    recycled.push(record.values);
                }
            }
        }
        if let Some(source) = self.source.as_mut() {
            source.recycle(recycled);
        }
        // Merge by input range, never by completion time.
        for i in 1..lanes {
            let (valid, results) = self.validators[i - 1].receive()?;
            self.metrics.valid_count += valid;
            for result in results {
                self.collect_record(&mut groups, result);
            }
        }
        for (action, items) in groups {
            // csv_reader_options caps the source block at chunk_size. Grouping by
            // action can only shrink it, so transfer ownership of the entire vector.
            debug_assert!(items.len() <= self.config.chunk_size);
            let sequence = self.next_chunk_sequence;
            self.next_chunk_sequence += 1;
            self.pending.push_back(PendingChunk {
                chunk: ClassifiedBatchChunk {
                    chunk_id: format!("chunk-{sequence}"),
                    sequence,
                    action,
                    items,
                },
            });
        }
        if let (Some(p), Some(t)) = (&mut self.profile, start) {
            p.process += t.elapsed();
        }
        Ok(())
    }

    fn report_key(&self, payload: &P) -> Option<BTreeMap<String, Value>> {
        if !P::BORROW_SINGLE_KEY || self.config.schema.primary_keys.len() != 1 {
            return None;
        }
        let (name, value) = payload.single_key(&self.config.schema.columns)?;
        Some(BTreeMap::from([(name.to_owned(), value.clone())]))
    }

    fn collect_record(
        &mut self,
        groups: &mut Vec<(BatchAction, Vec<ClassifiedBatchItem<P>>)>,
        (item, validation_errors): validation::Outcome<P>,
    ) {
        if let Some(item) = item {
            if item.action == BatchAction::Reject {
                self.metrics.rejected_count += 1;
                if self.sample_capacity(self.items.len()) > 0 {
                    self.items.push(BatchItemOutcome {
                        record_index: item.record_index,
                        source_line: item.source_line,
                        source_position: item.source_position,
                        record_identifier: item
                            .record_identifier
                            .or_else(|| self.report_key(&item.payload)),
                        action: Some(BatchAction::Reject),
                        status: BatchItemOutcomeStatus::Rejected,
                        errors: validation_errors,
                    });
                }
                return;
            }
            if let Some((_, items)) = groups.iter_mut().find(|(action, _)| *action == item.action) {
                items.push(item);
            } else {
                groups.push((item.action, vec![item]));
            }
        }
    }

    fn classify_record(
        config: &BatchConfig,
        column_indices: &[Option<usize>],
        rule_indices: &[Option<usize>],
        profile: &mut Option<Profile>,
        valid: &mut u64,
        json_cache: &mut JsonCache,
        record: &mut RawBatchRecord,
    ) -> (Option<ClassifiedBatchItem<P>>, Vec<BatchStructuredError>) {
        let record_index = record.position.record_number;
        let source_position = BatchSourcePosition {
            record_number: record.position.record_number.to_string(),
            line_start: record.position.line_start.to_string(),
            line_end: record.position.line_end.to_string(),
            byte_offset: record.position.byte_offset.to_string(),
        };
        if !record.is_valid() {
            let errors = record
                .anomalies
                .drain(..)
                .filter(|anomaly| {
                    matches!(
                        anomaly.severity,
                        ferron_csv::contracts::AnomalySeverity::Error
                            | ferron_csv::contracts::AnomalySeverity::Fatal
                    )
                })
                .map(|anomaly| BatchStructuredError {
                    stage: BatchFailureStage::SourceIngestion,
                    code: format!("{:?}", anomaly.code),
                    message: anomaly.message,
                })
                .collect();
            return (
                Some(ClassifiedBatchItem {
                    record_index,
                    source_line: record.position.line_start,
                    source_position,
                    record_identifier: None,
                    action: BatchAction::Reject,
                    payload: P::default(),
                    rule_id: None,
                }),
                errors,
            );
        }

        // Rules compare original CSV text before conversion moves strings into the payload.
        let rules = (profile.is_some() && !config.rules.is_empty()).then(Instant::now);
        let matching_rule = config
            .rules
            .iter()
            .zip(rule_indices)
            .find(|(rule, index)| {
                rule.condition
                    .matches_value(index.and_then(|i| record.values.get(i)))
            })
            .map(|(rule, _)| rule);
        if let (Some(p), Some(t)) = (profile.as_mut(), rules) {
            p.rules += t.elapsed();
        }
        let fields = profile.as_ref().map(|_| Instant::now());
        let mut payload = {
            #[cfg(feature = "alloc-profile")]
            let _scope = enter(Stage::Payload);
            P::with_width(column_indices.len())
        };
        let mut identifier = BTreeMap::new();
        let borrow_key = P::BORROW_SINGLE_KEY && config.schema.primary_keys.len() == 1;
        let mut has_borrowed_key = false;
        let mut issues = Vec::new();
        for (slot, (column, index)) in config.schema.columns.iter().zip(column_indices).enumerate()
        {
            let Some(raw_value) = index.and_then(|i| record.values.get_mut(i)) else {
                if !column.nullable && !column.is_generated {
                    issues.push(field_error(
                        &column.property_name,
                        "MISSING_REQUIRED_FIELD",
                        "Required field is absent.",
                    ));
                }
                continue;
            };
            if raw_value.is_empty() && !column.nullable && !column.is_generated {
                issues.push(field_error(
                    &column.property_name,
                    "MISSING_REQUIRED_FIELD",
                    "Required field is empty.",
                ));
                continue;
            }
            // Bound retained input and avoid wrapping scalars and large documents.
            if P::SHARE_JSON
                && !column.is_primary_key
                && column.data_type == "json"
                && raw_value.capacity() <= 4096
                && raw_value.starts_with(['{', '['])
            {
                let stats = profile.as_mut().and_then(|p| p.conversions.as_deref_mut());
                let start = stats.as_ref().map(|_| Instant::now());
                let result = json_cache.parse(raw_value);
                if let (Some(stats), Some(start)) = (stats, start) {
                    stats.record("json", result.is_err(), start.elapsed());
                }
                match result {
                    Ok(value) => payload.set_shared_json(slot, &column.property_name, value),
                    Err(message) => issues.push(field_error(
                        &column.property_name,
                        "INVALID_FIELD_TYPE",
                        &message,
                    )),
                }
                continue;
            }
            let converted =
                if let Some(stats) = profile.as_mut().and_then(|p| p.conversions.as_deref_mut()) {
                    let start = Instant::now();
                    let result = convert_value(column, raw_value);
                    let elapsed = start.elapsed();
                    stats.record(&column.data_type, result.is_err(), elapsed);
                    result
                } else {
                    convert_value(column, raw_value)
                };
            match converted {
                Ok(value) => {
                    // Config validation guarantees that these flags match primaryKeys.
                    if column.is_primary_key && borrow_key {
                        has_borrowed_key = true;
                    } else if column.is_primary_key {
                        let pair = {
                            #[cfg(feature = "alloc-profile")]
                            let _scope = enter(Stage::KeyClone);
                            (column.property_name.clone(), value.clone())
                        };
                        #[cfg(feature = "alloc-profile")]
                        let _scope = enter(Stage::KeyInsert);
                        identifier.insert(pair.0, pair.1);
                    }
                    #[cfg(feature = "alloc-profile")]
                    let _scope = enter(Stage::Store);
                    payload.set(slot, &column.property_name, value);
                }
                Err(message) => issues.push(field_error(
                    &column.property_name,
                    "INVALID_FIELD_TYPE",
                    &message,
                )),
            }
        }

        if let (Some(p), Some(t)) = (profile.as_mut(), fields) {
            p.fields += t.elapsed();
        }
        let record_identifier =
            (identifier.len() == config.schema.primary_keys.len()).then_some(identifier);
        if !issues.is_empty() {
            return (
                Some(ClassifiedBatchItem {
                    record_index,
                    source_line: record.position.line_start,
                    source_position,
                    record_identifier,
                    action: BatchAction::Reject,
                    payload,
                    rule_id: None,
                }),
                issues,
            );
        }
        *valid += 1;

        let (action, rule_id) = match matching_rule {
            Some(rule) => (rule.action, Some(rule.id.clone())),
            None => (config.default_action, None),
        };

        if action == BatchAction::Reject {
            return (
                Some(ClassifiedBatchItem {
                    record_index,
                    source_line: record.position.line_start,
                    source_position,
                    record_identifier,
                    action,
                    payload,
                    rule_id,
                }),
                vec![BatchStructuredError {
                    stage: BatchFailureStage::BusinessRule,
                    code: "EXPLICIT_REJECT".to_owned(),
                    message: format!(
                        "Record explicitly rejected by rule \"{}\".",
                        matching_rule.map_or("default", |rule| rule.id.as_str())
                    ),
                }],
            );
        }

        if matches!(action, BatchAction::Update | BatchAction::Upsert)
            && !has_borrowed_key
            && record_identifier.is_none()
        {
            return (
                Some(ClassifiedBatchItem {
                    record_index,
                    source_line: record.position.line_start,
                    source_position,
                    record_identifier,
                    action: BatchAction::Reject,
                    payload,
                    rule_id,
                }),
                vec![field_error(
                    "primaryKeys",
                    "MISSING_PRIMARY_KEY",
                    "UPDATE and UPSERT records require every primary-key value.",
                )],
            );
        }

        (
            Some(ClassifiedBatchItem {
                record_index,
                source_line: record.position.line_start,
                source_position,
                record_identifier,
                action,
                payload,
                rule_id,
            }),
            Vec::new(),
        )
    }

    fn register_action_success(&mut self, action: BatchAction, count: u64) {
        match action {
            BatchAction::Insert => self.metrics.inserted_count += count,
            BatchAction::Update => self.metrics.updated_count += count,
            BatchAction::Upsert => self.metrics.upserted_count += count,
            BatchAction::Api => self.metrics.api_dispatched_count += count,
            BatchAction::Reject => {}
        }
    }

    fn observe_cancellation(&mut self) {
        if !self.cancelled && self.cancellation.load(Ordering::Acquire) {
            self.cancelled = true;
            self.stop_scheduling = true;
            self.mark_pending_undispatched();
            self.source = None;
        }
    }

    fn mark_pending_undispatched(&mut self) {
        while let Some(PendingChunk { chunk }) = self.pending.pop_front() {
            let item_count = chunk.items.len();
            self.metrics.undispatched_count += item_count as u64;
            self.record_chunk_items(
                self.report_items(&chunk.items),
                BatchItemOutcomeStatus::Undispatched,
            );
            if self.sample_capacity(self.chunks.len()) > 0 {
                self.chunks.push(BatchChunkOutcome {
                    chunk_id: chunk.chunk_id,
                    action: chunk.action,
                    status: BatchChunkOutcomeStatus::Undispatched,
                    item_count,
                    affected_rows: None,
                    result_count: None,
                });
            }
        }
    }

    fn report_items(&self, items: &[ClassifiedBatchItem<P>]) -> Vec<BatchItemOutcome> {
        items
            .iter()
            .take(self.sample_capacity(self.items.len()))
            .map(|item| BatchItemOutcome {
                record_index: item.record_index,
                source_line: item.source_line,
                source_position: item.source_position.clone(),
                record_identifier: item
                    .record_identifier
                    .clone()
                    .or_else(|| self.report_key(&item.payload)),
                action: Some(item.action),
                status: BatchItemOutcomeStatus::Unknown,
                errors: Vec::new(),
            })
            .collect()
    }

    fn record_chunk_items(&mut self, items: Vec<BatchItemOutcome>, status: BatchItemOutcomeStatus) {
        // Other chunks may have completed since this one was dispatched.
        let remaining = self.sample_capacity(self.items.len());
        self.items
            .extend(items.into_iter().take(remaining).map(|mut item| {
                item.status = status.clone();
                item
            }));
    }

    fn sample_capacity(&self, retained: usize) -> usize {
        match self.config.report_mode {
            BatchReportMode::Full => usize::MAX,
            BatchReportMode::Metrics => REPORT_SAMPLE_LIMIT.saturating_sub(retained),
        }
    }

    fn add_job_error(&mut self, stage: BatchFailureStage, code: &str, message: String) {
        if self.sample_capacity(self.errors.len()) == 0 {
            return;
        }
        self.errors.push(BatchExecutionError {
            scope: "JOB",
            stage,
            code: code.to_owned(),
            message,
            chunk_id: None,
        });
    }

    fn end_of_source(&mut self) -> BatchNextWork<P> {
        if self.in_flight.is_empty() {
            BatchNextWork::Complete
        } else {
            BatchNextWork::Waiting
        }
    }
}

fn field_error(property_name: &str, code: &str, detail: &str) -> BatchStructuredError {
    BatchStructuredError {
        stage: BatchFailureStage::BusinessRule,
        code: code.to_owned(),
        message: format!("Field \"{property_name}\": {detail}"),
    }
}

// A valid vector is flat. Count separators in a bounded prefix so malformed
// or very large inputs cannot trigger an oversized initial allocation.
struct VectorVisitor(usize);

impl<'de> serde::de::Visitor<'de> for VectorVisitor {
    type Value = Value;

    fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("a JSON array")
    }

    fn visit_seq<A: serde::de::SeqAccess<'de>>(self, mut seq: A) -> Result<Value, A::Error> {
        let mut values = Vec::with_capacity(self.0);
        while let Some(item) = seq.next_element::<Value>()? {
            values.push(item);
        }
        Ok(Value::Array(values))
    }
}

fn parse_vector(input: &str) -> Result<Value, String> {
    let invalid = |_| "Expected valid JSON.".to_owned();
    let parsed: Value = if input.trim_start().starts_with('[') {
        let width = 1 + input
            .as_bytes()
            .iter()
            .take(256)
            .filter(|&&b| b == b',')
            .count();
        let mut decoder = serde_json::Deserializer::from_str(input);
        let result = serde::Deserializer::deserialize_seq(&mut decoder, VectorVisitor(width))
            .map_err(invalid)?;
        decoder.end().map_err(invalid)?;
        result
    } else {
        serde_json::from_str(input).map_err(invalid)?
    };
    if !parsed.as_array().is_some_and(|values| {
        values
            .iter()
            .all(|item| item.as_f64().is_some_and(f64::is_finite))
    }) {
        return Err("Expected a JSON array of finite numbers.".to_owned());
    }
    Ok(parsed)
}

fn convert_value(column: &BatchEntityColumn, value: &mut String) -> Result<Value, String> {
    #[cfg(feature = "alloc-profile")]
    let _scope = enter(Stage::field(&column.data_type));
    match column.data_type.as_str() {
        "integer" => {
            let number = value
                .parse::<i64>()
                .map_err(|_| "Expected a base-10 integer.".to_owned())?;
            if number.unsigned_abs() > 9_007_199_254_740_991 {
                return Err("Integer exceeds the JavaScript safe integer range.".to_owned());
            }
            Ok(Value::Number(Number::from(number)))
        }
        "float" => {
            let number = value
                .parse::<f64>()
                .map_err(|_| "Expected a finite decimal number.".to_owned())?;
            Number::from_f64(number)
                .map(Value::Number)
                .ok_or_else(|| "Expected a finite decimal number.".to_owned())
        }
        "boolean" => match value.as_str() {
            "true" => Ok(Value::Bool(true)),
            "false" => Ok(Value::Bool(false)),
            _ => Err("Expected exactly \"true\" or \"false\".".to_owned()),
        },
        "json" => serde_json::from_str(value).map_err(|_| "Expected valid JSON.".to_owned()),
        "vector" => parse_vector(value),
        _ => Ok(Value::String(std::mem::take(value))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    #[test]
    fn vector_capacity_preserves_json_numbers_and_validation() {
        let wide = serde_json::to_string(&(0..500).collect::<Vec<_>>()).unwrap();
        for input in ["[]", " [1, -0.0, 1e-8, 18446744073709551615] ", &wide] {
            let expected: Value = serde_json::from_str(input).unwrap();
            let actual = parse_vector(input).unwrap();
            assert_eq!(actual.to_string(), expected.to_string());
        }
        for input in ["[1,]", "[", "[2] 3", "[1e999]", "[false,"] {
            assert_eq!(parse_vector(input).unwrap_err(), "Expected valid JSON.");
        }
        for input in ["false", "{}", "[[1]]", "[null]", r#"[1,"x"]"#] {
            assert_eq!(
                parse_vector(input).unwrap_err(),
                "Expected a JSON array of finite numbers."
            );
        }
    }

    fn config_json() -> &'static str {
        r#"{
          "version":1,
          "schema":{
            "entityName":"User",
            "tableName":"users",
            "columns":[
              {"propertyName":"id","columnName":"user_id","dataType":"integer","nullable":false,"isPrimaryKey":true,"isGenerated":false,"updatable":false},
              {"propertyName":"name","columnName":"user_name","dataType":"string","nullable":false,"isPrimaryKey":false,"isGenerated":false,"updatable":true},
              {"propertyName":"operation","columnName":"operation","dataType":"string","nullable":true,"isPrimaryKey":false,"isGenerated":false,"updatable":true}
            ],
            "primaryKeys":["id"]
          },
          "rules":[
            {"id":"api-rule","condition":{"operator":"equals","field":"operation","value":"API"},"action":"API"},
            {"id":"reject-rule","condition":{"operator":"isEmpty","field":"operation"},"action":"REJECT"}
          ],
          "defaultAction":"UPSERT",
          "chunkSize":2,
          "concurrency":2,
          "errorPolicy":"CONTINUE_ON_ERROR"
        }"#
    }

    fn open_engine(contents: &str, config: &str) -> (tempfile::TempDir, BatchEngine) {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("input.csv");
        fs::write(&path, contents).unwrap();
        let engine = BatchEngine::open(&path, config, Arc::new(AtomicBool::new(false))).unwrap();
        (directory, engine)
    }

    #[test]
    fn reordered_headers_preserve_raw_rule_text_and_missing_columns() {
        let mut config: Value = serde_json::from_str(config_json()).unwrap();
        config["rules"][0]["condition"] =
            serde_json::json!({"operator":"equals","field":"id","value":"001"});
        let (_dir, mut engine) = open_engine("name,id\nAlice,001\n", &config.to_string());
        let BatchNextWork::Work { work } = engine.next_work().unwrap() else {
            panic!()
        };
        assert_eq!(work.action, BatchAction::Api);
        assert_eq!(work.items[0].payload["id"], 1);
        assert_eq!(work.items[0].payload["name"], "Alice");
        assert!(!work.items[0].payload.contains_key("operation"));
    }

    #[test]
    fn metrics_limit_is_shared_by_out_of_order_failures() {
        let mut config: Value = serde_json::from_str(config_json()).unwrap();
        config["reportMode"] = serde_json::json!("metrics");
        config["chunkSize"] = serde_json::json!(80);
        let mut csv = String::from("id,name,operation\n");
        for id in 1..=160 {
            csv.push_str(&format!("{id},Alice,API\n"));
        }
        let (_dir, mut engine) = open_engine(&csv, &config.to_string());
        let BatchNextWork::Work { work: first } = engine.next_work().unwrap() else {
            panic!()
        };
        let BatchNextWork::Work { work: second } = engine.next_work().unwrap() else {
            panic!()
        };
        for chunk in [second, first] {
            engine
                .complete_work(BatchWorkCompletion {
                    chunk_id: chunk.chunk_id,
                    started: true,
                    succeeded: false,
                    affected_rows: None,
                    result_count: None,
                    error: None,
                })
                .unwrap();
        }
        let report = engine.report();
        assert_eq!(report.metrics.unknown_count, 160);
        assert_eq!(report.items.len(), REPORT_SAMPLE_LIMIT);
        assert_eq!(
            report.items[0].record_identifier.as_ref().unwrap()["id"],
            81
        );
        assert_eq!(report.items[80].source_line, 2);
    }

    #[test]
    fn parallel_validation_preserves_groups_errors_and_partial_blocks() {
        fn run(threads: usize) -> (Vec<Value>, Value) {
            let mut cfg: Value = serde_json::from_str(config_json()).unwrap();
            cfg["chunkSize"] = 7.into();
            cfg["reportMode"] = "full".into();
            let (_dir, mut engine) = open_engine(
                "name,operation,id\nA,API,1\nB,UPSERT,2\nC,,3\nD,API,bad\nE,API,5\nF,UPSERT,6\n,API,7\nH,API,8\nI,,9\n",
                &cfg.to_string(),
            );
            engine.set_validation_threads(threads).unwrap();
            let mut batches = Vec::new();
            while let BatchNextWork::Work { work } = engine.next_work().unwrap() {
                batches.push(serde_json::to_value(&work).unwrap());
                let api = work.action == BatchAction::Api;
                let count = work.items.len() as u64;
                engine
                    .complete_work(BatchWorkCompletion {
                        chunk_id: work.chunk_id,
                        started: true,
                        succeeded: true,
                        affected_rows: (!api).then_some(count),
                        result_count: api.then_some(count),
                        error: None,
                    })
                    .unwrap();
            }
            let report = engine.report();
            assert_eq!(report.metrics.total_read, 9);
            assert_eq!(report.metrics.valid_count, 7);
            assert_eq!(report.metrics.rejected_count, 4);
            assert_eq!(batches.len(), 3);
            let mut report = serde_json::to_value(report).unwrap();
            report.as_object_mut().unwrap().remove("durationMs");
            (batches, report)
        }
        let expected = run(1);
        for n in 2..=4 {
            assert_eq!(run(n), expected);
        }
    }

    #[test]
    fn validation_threads_are_bounded_and_can_be_disabled() {
        let (_dir, mut engine) = open_engine("id,name,operation\n1,A,API\n", config_json());
        assert!(engine.set_validation_threads(0).is_err());
        assert!(engine.set_validation_threads(5).is_err());
        engine.set_validation_threads(4).unwrap();
        assert_eq!(engine.validators.len(), 3);
        engine.set_validation_threads(1).unwrap();
        assert!(engine.validators.is_empty());
    }

    #[test]
    fn cancelling_prefetch_does_not_admit_unconfirmed_rows() {
        for threads in [1, 4] {
            fn assert_send_sync<T: Send + Sync>() {}
            assert_send_sync::<BatchEngine>();
            let dir = tempfile::tempdir().unwrap();
            let path = dir.path().join("cancel.csv");
            fs::write(
                &path,
                "id,name,operation\n1,A,API\n2,B,API\n3,C,API\n4,D,API\n",
            )
            .unwrap();
            let mut engine =
                BatchEngine::open_with_prefetch(&path, config_json(), Default::default(), true)
                    .unwrap();
            engine.set_validation_threads(threads).unwrap();
            let BatchNextWork::Work { work } = engine.next_work().unwrap() else {
                panic!()
            };
            engine.cancel();
            assert!(matches!(
                engine.next_work().unwrap(),
                BatchNextWork::Waiting
            ));
            engine
                .complete_work(BatchWorkCompletion {
                    chunk_id: work.chunk_id,
                    started: true,
                    succeeded: true,
                    affected_rows: None,
                    result_count: Some(2),
                    error: None,
                })
                .unwrap();
            assert!(matches!(
                engine.next_work().unwrap(),
                BatchNextWork::Complete
            ));
            let report = engine.report();
            assert!(matches!(report.status, BatchExecutionStatus::Cancelled));
            assert_eq!(report.metrics.total_read, 2);
            assert_eq!(report.metrics.chunks_processed, 1);
            fs::remove_file(path).unwrap();
        }
    }

    #[test]
    fn smaller_of_csv_and_dispatch_limits_bounds_each_action_group() {
        for (read, dispatch) in [(2, 5), (5, 2)] {
            let mut config: Value = serde_json::from_str(config_json()).unwrap();
            config["chunkSize"] = serde_json::json!(dispatch);
            config["csvOptions"] = serde_json::json!({"chunkSize":read});
            let (_dir, mut engine) = open_engine(
                "id,name,operation\n1,A,API\n2,B,API\n3,C,API\n4,D,API\n5,E,API\n",
                &config.to_string(),
            );
            for (sequence, expected) in [(1, vec![1, 2]), (2, vec![3, 4]), (3, vec![5])] {
                let BatchNextWork::Work { work } = engine.next_work().unwrap() else {
                    panic!("expected batch");
                };
                assert_eq!(work.sequence, sequence);
                let ids: Vec<_> = work
                    .items
                    .iter()
                    .map(|i| i.payload["id"].as_i64().unwrap())
                    .collect();
                assert_eq!(ids, expected);
                engine
                    .complete_work(BatchWorkCompletion {
                        chunk_id: work.chunk_id,
                        started: true,
                        succeeded: true,
                        affected_rows: None,
                        result_count: Some(work.items.len() as u64),
                        error: None,
                    })
                    .unwrap();
            }
            assert!(matches!(
                engine.next_work().unwrap(),
                BatchNextWork::Complete
            ));
        }
    }

    #[test]
    fn reads_csv_directly_and_emits_classified_bounded_chunks() {
        let (_directory, mut engine) = open_engine(
            "id,name,operation\n1,Alice,API\n2,Bob,UPSERT\n3,Cara,UPSERT\n",
            config_json(),
        );

        let BatchNextWork::Work { work: first } = engine.next_work().unwrap() else {
            panic!("expected first work chunk");
        };
        assert_eq!(first.action, BatchAction::Api);
        assert_eq!(first.items[0].payload["id"], 1);
        assert_eq!(first.items[0].source_position.line_start, "2");
        engine
            .complete_work(BatchWorkCompletion {
                chunk_id: first.chunk_id,
                started: true,
                succeeded: true,
                affected_rows: Some(1),
                result_count: None,
                error: None,
            })
            .unwrap();

        let BatchNextWork::Work { work: second } = engine.next_work().unwrap() else {
            panic!("expected second work chunk");
        };
        assert_eq!(second.action, BatchAction::Upsert);
        assert_eq!(second.items.len(), 1);
        let BatchNextWork::Work { work: third } = engine.next_work().unwrap() else {
            panic!("expected third work chunk");
        };
        assert_eq!(third.action, BatchAction::Upsert);
        assert_eq!(third.items.len(), 1);
        assert!(matches!(
            engine.next_work().unwrap(),
            BatchNextWork::Waiting
        ));
        engine
            .complete_work(BatchWorkCompletion {
                chunk_id: second.chunk_id,
                started: true,
                succeeded: true,
                affected_rows: Some(1),
                result_count: None,
                error: None,
            })
            .unwrap();

        assert!(matches!(
            engine.next_work().unwrap(),
            BatchNextWork::Waiting
        ));
        engine
            .complete_work(BatchWorkCompletion {
                chunk_id: third.chunk_id,
                started: true,
                succeeded: true,
                affected_rows: Some(1),
                result_count: None,
                error: None,
            })
            .unwrap();

        assert!(matches!(
            engine.next_work().unwrap(),
            BatchNextWork::Complete
        ));
        let report = engine.report();
        assert_eq!(report.metrics.total_read, 3);
        assert_eq!(report.metrics.api_dispatched_count, 1);
        assert_eq!(report.metrics.upserted_count, 2);
        assert_eq!(report.status, BatchExecutionStatus::Completed);
    }

    #[test]
    fn rejects_schema_invalid_and_explicitly_rejected_records_without_dispatch_failure() {
        let (_directory, mut engine) =
            open_engine("id,name,operation\n1,,\n2,Bob,\n", config_json());

        assert!(matches!(
            engine.next_work().unwrap(),
            BatchNextWork::Complete
        ));
        let report = engine.report();
        assert_eq!(report.metrics.rejected_count, 2);
        assert_eq!(report.metrics.failed_count, 0);
        assert!(
            report
                .items
                .iter()
                .all(|item| { matches!(item.status, BatchItemOutcomeStatus::Rejected) })
        );
        assert_eq!(report.status, BatchExecutionStatus::PartialSuccess);
    }

    #[test]
    fn records_chunk_failure_as_unknown_and_stops_admitting_work_in_fail_fast() {
        let config = config_json().replace("CONTINUE_ON_ERROR", "FAIL_FAST");
        let (_directory, mut engine) = open_engine(
            "id,name,operation\n1,Alice,UPSERT\n2,Bob,UPSERT\n3,Cara,UPSERT\n4,Dan,UPSERT\n",
            &config,
        );
        let BatchNextWork::Work { work: first } = engine.next_work().unwrap() else {
            panic!("expected initial chunk");
        };
        let BatchNextWork::Work { work: second } = engine.next_work().unwrap() else {
            panic!("expected concurrent chunk");
        };
        engine
            .complete_work(BatchWorkCompletion {
                chunk_id: first.chunk_id,
                started: true,
                succeeded: false,
                affected_rows: None,
                result_count: None,
                error: Some(BatchCompletionError {
                    code: "DB_ERROR".to_owned(),
                    message: "rejected".to_owned(),
                }),
            })
            .unwrap();

        assert!(matches!(
            engine.next_work().unwrap(),
            BatchNextWork::Waiting
        ));
        engine
            .complete_work(BatchWorkCompletion {
                chunk_id: second.chunk_id,
                started: true,
                succeeded: true,
                affected_rows: Some(2),
                result_count: None,
                error: None,
            })
            .unwrap();

        assert!(matches!(
            engine.next_work().unwrap(),
            BatchNextWork::Complete
        ));
        let report = engine.report();
        assert_eq!(report.metrics.unknown_count, 2);
        assert_eq!(report.metrics.upserted_count, 2);
        assert_eq!(report.metrics.undispatched_count, 0);
        assert_eq!(report.metrics.chunks_failed, 1);
    }
}
