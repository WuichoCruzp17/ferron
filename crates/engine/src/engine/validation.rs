use super::*;
use std::sync::{
    Mutex,
    mpsc::{Receiver, SyncSender, sync_channel},
};
use std::thread::{self, JoinHandle};

pub(super) type Outcome<P> = (Option<ClassifiedBatchItem<P>>, Vec<BatchStructuredError>);
type Results<P> = (u64, Vec<Outcome<P>>);

pub(super) struct Worker<P> {
    input: Option<SyncSender<Vec<RawBatchRecord>>>,
    output: Mutex<Receiver<Results<P>>>,
    handle: Option<JoinHandle<()>>,
}

impl<P: RecordPayload + Send + 'static> Engine<P> {
    /// Experimental CPU parallelism within a single CSV block, independent of dispatch concurrency.
    pub fn set_validation_threads(&mut self, count: usize) -> Result<(), BatchEngineError> {
        if !(1..=4).contains(&count) || (count > 1 && self.profile.is_some()) {
            return Err(BatchEngineError::InvalidConfiguration(
                "Use 1 to 4 validation threads. Detailed profiling requires 1.".into(),
            ));
        }
        let mut workers = Vec::new();
        for i in 1..count {
            let config = self.config.clone();
            let columns = self.column_indices.clone();
            let rules = self.rule_indices.clone();
            let (input, jobs) = sync_channel::<Vec<RawBatchRecord>>(1);
            // One outstanding job per helper. A buffered result also lets Drop join
            // a helper if the consumer exits before receiving the last result.
            let (results, output) = sync_channel(1);
            let handle = thread::Builder::new()
                .name(format!("ferron-validation-{i}"))
                .spawn(move || {
                    let mut json_cache = JsonCache::default();
                    while let Ok(records) = jobs.recv() {
                        let mut valid = 0;
                        let rows = records
                            .into_iter()
                            .map(|mut record| {
                                Self::classify_record(
                                    &config,
                                    &columns,
                                    &rules,
                                    &mut None,
                                    &mut valid,
                                    &mut json_cache,
                                    &mut record,
                                )
                            })
                            .collect();
                        if results.send((valid, rows)).is_err() {
                            break;
                        }
                    }
                })
                .map_err(|e| BatchEngineError::Source(e.to_string()))?;
            workers.push(Worker {
                input: Some(input),
                output: Mutex::new(output),
                handle: Some(handle),
            });
        }
        self.validators = workers;
        Ok(())
    }
}

impl<P> Worker<P> {
    pub(super) fn submit(&self, records: Vec<RawBatchRecord>) -> Result<(), BatchEngineError> {
        self.input
            .as_ref()
            .unwrap()
            .send(records)
            .map_err(|_| stopped())
    }

    pub(super) fn receive(&mut self) -> Result<Results<P>, BatchEngineError> {
        self.output.get_mut().unwrap().recv().map_err(|_| stopped())
    }
}

fn stopped() -> BatchEngineError {
    BatchEngineError::Source("Validation thread exited unexpectedly".into())
}

impl<P> Drop for Worker<P> {
    fn drop(&mut self) {
        drop(self.input.take());
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
    }
}
