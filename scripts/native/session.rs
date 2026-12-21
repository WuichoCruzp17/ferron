use ferron_engine::{BatchEngine, BatchNextWork};
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};

static ACTIVE: AtomicUsize = AtomicUsize::new(0);

pub fn active() -> usize {
    ACTIVE.load(Ordering::Relaxed)
}

pub struct Session {
    engine: BatchEngine,
}

pub enum Response {
    Work(Vec<u8>),
    Report(Vec<u8>),
}

impl Session {
    pub fn open(path: PathBuf, config: &str) -> Result<Self, String> {
        let engine =
            BatchEngine::open(path, config, Default::default()).map_err(|e| e.to_string())?;
        ACTIVE.fetch_add(1, Ordering::Relaxed);
        Ok(Self { engine })
    }

    pub fn next(&mut self) -> Result<Response, String> {
        self.next_with(|work| serde_json::to_vec(work))
    }

    pub fn next_with(
        &mut self,
        encode: impl FnOnce(&ferron_engine::engine::ClassifiedBatchChunk) -> serde_json::Result<Vec<u8>>,
    ) -> Result<Response, String> {
        match self.engine.next_work().map_err(|e| e.to_string())? {
            BatchNextWork::Work { work } => encode(&work).map(Response::Work),
            BatchNextWork::Complete => {
                serde_json::to_vec(&self.engine.report()).map(Response::Report)
            }
            BatchNextWork::Waiting => return Err("Unexpected outstanding work".into()),
        }
        .map_err(|e| e.to_string())
    }

    pub fn complete(&mut self, reply: &[u8]) -> Result<(), String> {
        let completion = serde_json::from_slice(reply).map_err(|e| e.to_string())?;
        self.engine
            .complete_work(completion)
            .map_err(|e| e.to_string())
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        ACTIVE.fetch_sub(1, Ordering::Relaxed);
    }
}
