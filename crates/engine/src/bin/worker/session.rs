#[cfg(feature = "alloc-profile")]
use ferron_engine::allocations::{Stage, enter};
mod ordered;
mod positional;
use ferron_engine::engine::{ClassifiedBatchChunk, Engine, RecordPayload};
use ferron_engine::{BatchConfig, BatchEngine, BatchNextWork};
pub(crate) use ordered::Ordered;
pub(crate) use positional::positional;
use serde::Serialize;
use std::io::{self, BufRead};
use std::time::{Duration, Instant};

pub trait Sender {
    fn validation_threads(&self) -> usize {
        1
    }
    fn io_stats(&self) -> Option<(Duration, u64)> {
        None
    }
    fn send_rows(
        &mut self,
        work: &ClassifiedBatchChunk<Ordered>,
        columns: &[ferron_engine::config::BatchEntityColumn],
    ) -> io::Result<()> {
        self.send("work", positional(work, columns))
    }
    fn send(&mut self, key: &str, value: impl Serialize) -> io::Result<()>;
}

pub fn run(
    path: std::ffi::OsString,
    use_rows: bool,
    prefetch: bool,
    out: &mut impl Sender,
) -> Result<(), Box<dyn std::error::Error>> {
    let mut lines = io::stdin().lock().lines();
    let config = lines.next().ok_or("Missing configuration")??;
    let enabled = out.io_stats().is_some();
    if use_rows {
        let mut engine = Engine::<Ordered>::open_with_profiling(
            path,
            &config,
            Default::default(),
            prefetch,
            enabled,
        )?;
        if out.validation_threads() > 1 {
            engine.set_validation_threads(out.validation_threads())?;
        }
        let columns = serde_json::from_str::<BatchConfig>(&config)?.schema.columns;
        let fields: Vec<_> = columns
            .iter()
            .map(|c| (&c.property_name, &c.data_type))
            .collect();
        out.send("positionalV1", fields)?;
        drive(engine, lines, out, |out, work| {
            out.send_rows(work, &columns)
        })
    } else {
        let engine =
            BatchEngine::open_with_profiling(path, &config, Default::default(), prefetch, enabled)?;
        drive(engine, lines, out, |out, work| out.send("work", work))
    }
}

fn drive<P: RecordPayload, S: Sender>(
    mut engine: Engine<P>,
    mut lines: impl Iterator<Item = io::Result<String>>,
    out: &mut S,
    send_work: impl Fn(&mut S, &ClassifiedBatchChunk<P>) -> io::Result<()>,
) -> Result<(), Box<dyn std::error::Error>> {
    let enabled = out.io_stats().is_some();
    let mut send = Duration::ZERO;
    let mut wait = Duration::ZERO;
    let mut complete = Duration::ZERO;
    let initial = out.io_stats();
    let loop_start = enabled.then(Instant::now);
    let mut next_work = Duration::ZERO;
    let mut release = Duration::ZERO;
    loop {
        let start = enabled.then(Instant::now);
        let next = engine.next_work()?;
        if let Some(t) = start {
            next_work += t.elapsed();
        }
        match next {
            BatchNextWork::Work { work } => {
                let start = enabled.then(Instant::now);
                {
                    #[cfg(feature = "alloc-profile")]
                    let _scope = enter(Stage::Encode);
                    send_work(out, &work)?;
                }
                if let Some(t) = start {
                    send += t.elapsed();
                }
                let start = enabled.then(Instant::now);
                let reply = lines.next().ok_or("Missing completion")??;
                if let Some(t) = start {
                    wait += t.elapsed();
                }
                let start = enabled.then(Instant::now);
                engine.complete_work(serde_json::from_str(&reply)?)?;
                if let Some(t) = start {
                    complete += t.elapsed();
                }
                let start = enabled.then(Instant::now);
                {
                    #[cfg(feature = "alloc-profile")]
                    let _scope = enter(Stage::Release);
                    drop(work);
                }
                if let Some(t) = start {
                    release += t.elapsed();
                }
            }
            BatchNextWork::Complete => {
                let elapsed = loop_start.map(|start| start.elapsed());
                #[cfg(feature = "alloc-profile")]
                let memory = enabled.then(ferron_engine::allocations::snapshot);
                let report = engine.report();
                if let (
                    Some(mut profile),
                    Some((base, header)),
                    Some((writes, bytes)),
                    Some(elapsed),
                ) = (engine.profile_snapshot(), initial, out.io_stats(), elapsed)
                {
                    #[cfg(feature = "alloc-profile")]
                    if let Some(stats) = memory {
                        profile["allocations"] = stats;
                    }
                    let pipe = writes - base;
                    profile["workerLoopMs"] = serde_json::json!(elapsed.as_millis());
                    profile["nextWorkMs"] = serde_json::json!(next_work.as_millis());
                    profile["releaseMs"] = serde_json::json!(release.as_millis());
                    profile["workBytes"] = (bytes - header).into();
                    profile["encodeMs"] = serde_json::json!(send.saturating_sub(pipe).as_millis());
                    profile["pipeWriteMs"] = serde_json::json!(pipe.as_millis());
                    profile["ackWaitMs"] = serde_json::json!(wait.as_millis());
                    profile["ackProcessMs"] = serde_json::json!(complete.as_millis());
                    let mut result = serde_json::to_value(report)?;
                    result["rustProfile"] = profile;
                    return Ok(out.send("report", result)?);
                }
                return Ok(out.send("report", report)?);
            }
            BatchNextWork::Waiting => return Err("Unexpected pending work".into()),
        }
    }
}
