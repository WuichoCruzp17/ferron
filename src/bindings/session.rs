use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use napi::bindgen_prelude::AsyncTask;
use napi::{Env, Error, Result, Task};
use napi_derive::napi;

use ferron_engine::engine::{BatchEngine, BatchEngineError, BatchWorkCompletion};

#[derive(Clone)]
pub struct BatchSessionHandle {
    engine: Arc<Mutex<Option<BatchEngine>>>,
    cancellation: Arc<AtomicBool>,
}

impl BatchSessionHandle {
    fn open(path: PathBuf, config_json: String) -> Result<Self> {
        let cancellation = Arc::new(AtomicBool::new(false));
        let engine =
            BatchEngine::open(path, &config_json, cancellation.clone()).map_err(|error| {
                let (prefix, message) = match error {
                    BatchEngineError::InvalidConfiguration(message) => {
                        ("FERRON_BATCH_CONFIGURATION_ERROR:", message)
                    }
                    BatchEngineError::Source(message) => ("FERRON_BATCH_SOURCE_ERROR:", message),
                    BatchEngineError::Protocol(message) => {
                        ("FERRON_BATCH_PROTOCOL_ERROR:", message)
                    }
                };
                Error::from_reason(format!("{prefix}{message}"))
            })?;
        Ok(Self {
            engine: Arc::new(Mutex::new(Some(engine))),
            cancellation,
        })
    }

    fn with_engine<T>(&self, operation: impl FnOnce(&mut BatchEngine) -> Result<T>) -> Result<T> {
        let mut engine = self
            .engine
            .lock()
            .map_err(|_| Error::from_reason("Batch session mutex is poisoned"))?;
        let engine = engine
            .as_mut()
            .ok_or_else(|| Error::from_reason("Batch session is closed"))?;
        operation(engine)
    }

    fn cancel(&self) -> Result<()> {
        self.cancellation.store(true, Ordering::Release);
        self.with_engine(|engine| {
            engine.cancel();
            Ok(())
        })
    }

    fn close(&self) -> Result<()> {
        self.cancellation.store(true, Ordering::Release);
        let engine = self
            .engine
            .lock()
            .map_err(|_| Error::from_reason("Batch session mutex is poisoned"))?
            .take();
        drop(engine);
        Ok(())
    }
}

#[napi]
pub struct NativeBatchSession {
    handle: BatchSessionHandle,
}

impl NativeBatchSession {
    fn from_handle(handle: BatchSessionHandle) -> Self {
        Self { handle }
    }
}

#[napi]
impl NativeBatchSession {
    #[napi(ts_return_type = "Promise<NativeBatchSession>")]
    pub fn open(path: String, config_json: String) -> AsyncTask<OpenBatchSessionTask> {
        AsyncTask::new(OpenBatchSessionTask::new(PathBuf::from(path), config_json))
    }

    #[napi(ts_return_type = "Promise<string>")]
    pub fn next_work(&self) -> AsyncTask<NextBatchWorkTask> {
        AsyncTask::new(NextBatchWorkTask::new(self.handle.clone()))
    }

    #[napi(ts_return_type = "Promise<void>")]
    pub fn complete_work(&self, completion_json: String) -> AsyncTask<CompleteBatchWorkTask> {
        AsyncTask::new(CompleteBatchWorkTask::new(
            self.handle.clone(),
            completion_json,
        ))
    }

    #[napi(ts_return_type = "Promise<string>")]
    pub fn report(&self) -> AsyncTask<BatchReportTask> {
        AsyncTask::new(BatchReportTask::new(self.handle.clone()))
    }

    #[napi(ts_return_type = "Promise<void>")]
    pub fn fail_job(&self, code: String, message: String) -> AsyncTask<FailBatchJobTask> {
        AsyncTask::new(FailBatchJobTask::new(self.handle.clone(), code, message))
    }

    #[napi(ts_return_type = "Promise<void>")]
    pub fn cancel(&self) -> AsyncTask<CancelBatchTask> {
        self.handle.cancellation.store(true, Ordering::Release);
        AsyncTask::new(CancelBatchTask::new(self.handle.clone()))
    }

    #[napi(ts_return_type = "Promise<void>")]
    pub fn close(&self) -> AsyncTask<CloseBatchSessionTask> {
        self.handle.cancellation.store(true, Ordering::Release);
        AsyncTask::new(CloseBatchSessionTask::new(self.handle.clone()))
    }
}

pub struct OpenBatchSessionTask {
    path: PathBuf,
    config_json: String,
}

impl OpenBatchSessionTask {
    fn new(path: PathBuf, config_json: String) -> Self {
        Self { path, config_json }
    }
}

#[napi]
impl Task for OpenBatchSessionTask {
    type Output = BatchSessionHandle;
    type JsValue = NativeBatchSession;

    fn compute(&mut self) -> Result<Self::Output> {
        BatchSessionHandle::open(self.path.clone(), self.config_json.clone())
    }

    fn resolve(&mut self, _env: Env, output: Self::Output) -> Result<Self::JsValue> {
        Ok(NativeBatchSession::from_handle(output))
    }
}

pub struct NextBatchWorkTask {
    handle: BatchSessionHandle,
}

impl NextBatchWorkTask {
    fn new(handle: BatchSessionHandle) -> Self {
        Self { handle }
    }
}

#[napi]
impl Task for NextBatchWorkTask {
    type Output = String;
    type JsValue = String;

    fn compute(&mut self) -> Result<Self::Output> {
        self.handle.with_engine(|engine| {
            let work = engine
                .next_work()
                .map_err(|error| Error::from_reason(error.to_string()))?;
            serde_json::to_string(&work).map_err(|error| {
                Error::from_reason(format!("Unable to encode batch work: {error}"))
            })
        })
    }

    fn resolve(&mut self, _env: Env, output: Self::Output) -> Result<Self::JsValue> {
        Ok(output)
    }
}

pub struct CompleteBatchWorkTask {
    handle: BatchSessionHandle,
    completion_json: String,
}

impl CompleteBatchWorkTask {
    fn new(handle: BatchSessionHandle, completion_json: String) -> Self {
        Self {
            handle,
            completion_json,
        }
    }
}

#[napi]
impl Task for CompleteBatchWorkTask {
    type Output = ();
    type JsValue = ();

    fn compute(&mut self) -> Result<Self::Output> {
        let completion: BatchWorkCompletion = serde_json::from_str(&self.completion_json)
            .map_err(|error| Error::from_reason(format!("Invalid batch completion: {error}")))?;
        self.handle.with_engine(|engine| {
            engine
                .complete_work(completion)
                .map_err(|error| Error::from_reason(error.to_string()))
        })
    }

    fn resolve(&mut self, _env: Env, _output: Self::Output) -> Result<Self::JsValue> {
        Ok(())
    }
}

pub struct BatchReportTask {
    handle: BatchSessionHandle,
}

pub struct FailBatchJobTask {
    handle: BatchSessionHandle,
    code: String,
    message: String,
}

impl FailBatchJobTask {
    fn new(handle: BatchSessionHandle, code: String, message: String) -> Self {
        Self {
            handle,
            code,
            message,
        }
    }
}

#[napi]
impl Task for FailBatchJobTask {
    type Output = ();
    type JsValue = ();

    fn compute(&mut self) -> Result<Self::Output> {
        self.handle.with_engine(|engine| {
            engine.fail_job(self.code.clone(), self.message.clone());
            Ok(())
        })
    }

    fn resolve(&mut self, _env: Env, _output: Self::Output) -> Result<Self::JsValue> {
        Ok(())
    }
}

impl BatchReportTask {
    fn new(handle: BatchSessionHandle) -> Self {
        Self { handle }
    }
}

#[napi]
impl Task for BatchReportTask {
    type Output = String;
    type JsValue = String;

    fn compute(&mut self) -> Result<Self::Output> {
        self.handle.with_engine(|engine| {
            serde_json::to_string(&engine.report()).map_err(|error| {
                Error::from_reason(format!("Unable to encode batch report: {error}"))
            })
        })
    }

    fn resolve(&mut self, _env: Env, output: Self::Output) -> Result<Self::JsValue> {
        Ok(output)
    }
}

pub struct CancelBatchTask {
    handle: BatchSessionHandle,
}

impl CancelBatchTask {
    fn new(handle: BatchSessionHandle) -> Self {
        Self { handle }
    }
}

#[napi]
impl Task for CancelBatchTask {
    type Output = ();
    type JsValue = ();

    fn compute(&mut self) -> Result<Self::Output> {
        self.handle.cancel()
    }

    fn resolve(&mut self, _env: Env, _output: Self::Output) -> Result<Self::JsValue> {
        Ok(())
    }
}

pub struct CloseBatchSessionTask {
    handle: BatchSessionHandle,
}

impl CloseBatchSessionTask {
    fn new(handle: BatchSessionHandle) -> Self {
        Self { handle }
    }
}

#[napi]
impl Task for CloseBatchSessionTask {
    type Output = ();
    type JsValue = ();

    fn compute(&mut self) -> Result<Self::Output> {
        self.handle.close()
    }

    fn resolve(&mut self, _env: Env, _output: Self::Output) -> Result<Self::JsValue> {
        Ok(())
    }
}
