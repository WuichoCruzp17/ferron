use ferron_csv::contracts::CsvChunk;
use ferron_csv::streaming::{CsvCancellationToken, CsvSession};
use std::fs::File;
use std::sync::Mutex;
use std::sync::mpsc::{Receiver, sync_channel};
use std::thread::{self, JoinHandle};

type Block = Result<Option<CsvChunk>, (u64, String)>;

fn read(session: &mut CsvSession<File>) -> Block {
    session
        .next_chunk()
        .map_err(|err| (session.statistics().records_read, err.to_string()))
}

pub(super) enum Source {
    Inline(Box<CsvSession<File>>),
    // Receiver is single-consumer. Keep BatchEngine Sync without locking the read path.
    Prefetch(Mutex<Prefetch>),
}

impl Source {
    pub(super) fn open(mut session: CsvSession<File>, prefetch: bool) -> std::io::Result<Self> {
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
                    let block = read(&mut session);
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

    pub(super) fn next_chunk(&mut self) -> Block {
        match self {
            Self::Inline(session) => read(session),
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
