use ferron_engine::{engine::BatchWorkCompletion, BatchAction, BatchEngine, BatchNextWork};
use serde_json::json;
use std::{env, fs, time::Instant};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = env::args_os().skip(1);
    let csv = args.next().ok_or("Expected CSV path")?;
    let options = fs::read(args.next().ok_or("Expected PDI JSON options")?)?;
    let mut config: serde_json::Value = serde_json::from_slice(&options)?;
    config["version"] = json!(1);
    config["reportMode"] = json!("metrics");
    config["concurrency"] = json!(1);
    config["errorPolicy"] = json!("FAIL_FAST");
    let obj = config.as_object_mut().ok_or("Expected options object")?;
    obj.entry("defaultAction").or_insert(json!("API"));
    obj.entry("chunkSize").or_insert(json!(1000));
    obj.entry("rules").or_insert(json!([]));
    for column in config["schema"]["columns"]
        .as_array_mut()
        .ok_or("Expected columns")?
    {
        column
            .as_object_mut()
            .ok_or("Expected column")?
            .remove("format");
    }
    let config = config.to_string();
    let start = Instant::now();
    let mut engine = BatchEngine::open(csv, &config, Default::default())?;
    loop {
        match engine.next_work()? {
            BatchNextWork::Work { work } => {
                // Acknowledge locally without serializing rows or performing I/O.
                let size = work.items.len() as u64;
                let api = matches!(work.action, BatchAction::Api);
                engine.complete_work(BatchWorkCompletion {
                    chunk_id: work.chunk_id,
                    started: true,
                    succeeded: true,
                    affected_rows: (!api).then_some(size),
                    result_count: api.then_some(size),
                    error: None,
                })?;
            }
            BatchNextWork::Complete => break,
            BatchNextWork::Waiting => return Err("Unexpected pending work".into()),
        }
    }
    let elapsed = start.elapsed();
    let report = engine.report();
    println!(
        "elapsedMs={} metrics={}",
        elapsed.as_millis(),
        serde_json::to_string(&report.metrics)?
    );
    if !report.errors.is_empty()
        || report.metrics.rejected_count != 0
        || report.metrics.failed_count != 0
    {
        return Err("Check input and validation errors before comparing timings".into());
    }
    Ok(())
}
