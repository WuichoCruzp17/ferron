use super::profile::{InputFile, ReaderStats};
#[cfg(feature = "alloc-profile")]
use crate::allocations::{Stage, enter};
use ferron_csv::contracts::CsvChunk;
use ferron_csv::streaming::{CsvCancellationToken, CsvSession};
use std::sync::Arc;
use std::sync::Mutex;
use std::sync::mpsc::{Receiver, sync_channel};
use std::thread::{self, JoinHandle};

type Block = Result<Option<CsvChunk>, (u64, String)>;

fn read(session: &mut CsvSession<InputFile>, stats: Option<&ReaderStats>) -> Block {
    let start = stats.map(|_| std::time::Instant::now());
    #[cfg(feature = "alloc-profile")]
    let _scope = enter(Stage::Csv);
    let result = session
        .next_chunk()
        .map_err(|err| (session.statistics().records_read, err.to_string()));
    if let (Some(stats), Some(start)) = (stats, start) {
        stats.record_block(start);
    }
    result
}

pub(super) enum Source {
    Inline(Box<CsvSession<InputFile>>),
    // Receiver is single-consumer. Keep BatchEngine Sync without locking the read path.
    Prefetch(Mutex<Prefetch>),
}

impl Source {
    pub(super) fn open(
        mut session: CsvSession<InputFile>,
        prefetch: bool,
        stats: Option<Arc<ReaderStats>>,
    ) -> std::io::Result<Self> {
        if !prefetch {
            return Ok(Self::Inline(Box::new(session)));
        }
        let cancel = session.cancellation_token();
        // Rendezvous: the reader cannot start another block until this one is consumed.
        let (tx, rx) = sync_channel(0);
        let thread = thread::Builder::new()
            .name("ferron-csv".into())
            .spawn(move || {
                loop {
                    let block = read(&mut session, stats.as_deref());
                    let done = !matches!(block, Ok(Some(_)));
                    if tx.send(block).is_err() || done {
                        break;
                    }
                }
                session.close();
            })?;
        Ok(Self::Prefetch(Mutex::new(Prefetch {
            rx: Some(rx),
            thread: Some(thread),
            cancel,
        })))
    }

    pub(super) fn next_chunk(&mut self, stats: Option<&ReaderStats>) -> Block {
        match self {
            Self::Inline(session) => read(session, stats),
            Self::Prefetch(source) => source
                .get_mut()
                .expect("exclusive receiver")
                .rx
                .as_ref()
                .unwrap()
                .recv()
                .unwrap_or_else(|_| Err((0, "CSV reader stopped unexpectedly".into()))),
        }
    }
}

pub(super) struct Prefetch {
    rx: Option<Receiver<Block>>,
    thread: Option<JoinHandle<()>>,
    cancel: CsvCancellationToken,
}

impl Drop for Prefetch {
    fn drop(&mut self) {
        self.cancel.cancel();
        // Release a sender waiting for the next request before joining it.
        drop(self.rx.take());
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}
