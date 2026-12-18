use serde_json::{Value, json};
use std::io::Write;
use std::process::{Command, Stdio};

fn config() -> Value {
    serde_json::from_str(include_str!("../../../tests/contract/config.json")).unwrap()
}

fn exchange(messages: &[Value], success: bool) -> Vec<Value> {
    exchange_with_args(messages, success, &[])
}

fn exchange_with_args(messages: &[Value], success: bool, args: &[&str]) -> Vec<Value> {
    let path =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../tests/contract/input.csv");
    exchange_on(&path, messages, success, args)
}

fn exchange_on(
    path: &std::path::Path,
    messages: &[Value],
    success: bool,
    args: &[&str],
) -> Vec<Value> {
    exchange_fields(path, messages, success, args, false)
}

fn exchange_fields(
    path: &std::path::Path,
    messages: &[Value],
    success: bool,
    args: &[&str],
    fields: bool,
) -> Vec<Value> {
    let mut child = Command::new(env!("CARGO_BIN_EXE_ferron-worker"))
        .env("FERRON_PROFILE_FIELDS", if fields { "1" } else { "0" })
        .arg(path)
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut input = child.stdin.take().unwrap();
    for message in messages {
        writeln!(input, "{message}").unwrap();
    }
    drop(input);
    let output = child.wait_with_output().unwrap();
    assert_eq!(output.status.success(), success, "{output:?}");
    String::from_utf8(output.stdout)
        .unwrap()
        .lines()
        .map(|line| serde_json::from_str(line).unwrap())
        .collect()
}

#[test]
fn api_completion_returns_a_report() {
    let mut request = config();
    request["defaultAction"] = json!("API");
    let reply = json!({"chunkId":"chunk-1","started":true,"succeeded":true,"resultCount":2});
    let messages = exchange(&[request, reply], true);
    assert_eq!(messages.len(), 2);
    let work = &messages[0]["work"];
    assert_eq!(work["chunkId"], "chunk-1");
    assert_eq!(work["action"], "API");
    assert_eq!(work["items"][0]["sourcePosition"]["recordNumber"], "1");
    assert_eq!(messages[1]["report"]["metrics"]["apiDispatchedCount"], 2);
}

#[test]
fn unsupported_configuration_fails_before_dispatch() {
    let mut request = config();
    request["version"] = json!(2);
    let messages = exchange(&[request], false);
    assert_eq!(messages.len(), 1);
    assert!(messages[0]["error"].is_string());
}

#[test]
fn lost_or_mismatched_confirmation_cannot_produce_a_report() {
    let wrong = json!({"chunkId":"wrong","started":true,"succeeded":true,"affectedRows":2});
    for input in [vec![config()], vec![config(), wrong]] {
        let messages = exchange(&input, false);
        assert_eq!(messages.len(), 2);
        assert!(messages[0]["work"].is_object());
        assert!(messages[1]["error"].is_string());
    }
}

#[test]
fn positional_header_once_and_ordered_payloads() {
    let mut request = config();
    request["chunkSize"] = json!(1);
    request["schema"]["columns"]
        .as_array_mut()
        .unwrap()
        .reverse();
    let reply = |id| json!({"chunkId":id,"started":true,"succeeded":true,"affectedRows":1});
    let messages = exchange_with_args(
        &[request, reply("chunk-1"), reply("chunk-2")],
        true,
        &["--positional-v1"],
    );
    assert_eq!(messages.len(), 4);
    assert_eq!(
        messages[0],
        json!({"positionalV1":[["note","string"],["name","string"],["id","integer"]]})
    );
    let row = &messages[1]["work"]["rows"][0];
    assert_eq!(row[3], json!({"id":1}));
    assert_eq!(row[5], json!(["", "José", 1]));
    assert_eq!(row[6], json!([]));
    assert_eq!(
        messages[2]["work"]["rows"][0][5],
        json!(["東京", "Lin, Ana", 2])
    );
    assert_eq!(messages[3]["report"]["metrics"]["rejectedCount"], 1);
}

#[test]
fn unknown_format_does_not_dispatch() {
    let messages = exchange_with_args(&[], false, &["--positional-v2"]);
    assert_eq!(messages.len(), 1);
    assert!(messages[0]["error"].is_string());
}

#[test]
fn prefetch_preserves_order_reports_and_fail_fast_boundaries() {
    let mut request = config();
    request["chunkSize"] = json!(1);
    request["reportMode"] = json!("full");
    let first = json!({"chunkId":"chunk-1","started":true,"succeeded":true,"affectedRows":1});
    let second = json!({"chunkId":"chunk-2","started":true,"succeeded":true,"affectedRows":1});
    let failed = json!({"chunkId":"chunk-1","started":true,"succeeded":false});
    for replies in [
        vec![request.clone(), first, second],
        vec![request.clone(), failed],
    ] {
        let run = |flag| {
            let mut messages = exchange_with_args(&replies, true, &[flag]);
            let report = messages.last_mut().unwrap()["report"]
                .as_object_mut()
                .unwrap();
            report.remove("durationMs");
            messages
        };
        let normal = run("--positional-v1");
        let ahead = run("--positional-v1-prefetch");
        assert_eq!(ahead, normal);
        if replies.len() == 2 {
            assert_eq!(ahead.last().unwrap()["report"]["metrics"]["totalRead"], 1);
        }
    }
    let lost = exchange_with_args(&[request], false, &["--positional-v1-prefetch"]);
    assert!(lost.last().unwrap()["error"].is_string());
}

#[test]
fn worker_profiling_is_opt_in_and_preserves_payloads_and_reports() {
    let request = config();
    let replies = [
        request,
        json!({"chunkId":"chunk-1","started":true,"succeeded":true,"affectedRows":2}),
    ];
    for format in ["--positional-v1", "--positional-v1-prefetch"] {
        let mut normal = exchange_with_args(&replies, true, &[format]);
        let mut measured = exchange_with_args(&replies, true, &[format, "--profile"]);
        let report = measured.last_mut().unwrap()["report"]
            .as_object_mut()
            .unwrap();
        let stats = report.remove("rustProfile").unwrap();
        for name in [
            "workerLoopMs",
            "nextWorkMs",
            "fileReadMs",
            "csvParseMs",
            "sourceNextMs",
            "validateConvertMs",
            "rulesMs",
            "recordOtherMs",
            "groupAndQueueMs",
            "encodeMs",
            "pipeWriteMs",
            "ackWaitMs",
            "ackProcessMs",
            "releaseMs",
        ] {
            assert!(stats[name].is_u64(), "{name}: {stats}");
        }
        assert!(stats.get("conversionByType").is_none());
        #[cfg(not(feature = "alloc-profile"))]
        assert!(stats.get("allocations").is_none());
        #[cfg(feature = "alloc-profile")]
        {
            let memory = &stats["allocations"];
            let stages = memory["stages"].as_object().unwrap();
            let live: i128 = stages
                .values()
                .map(|s| {
                    let n = |key: &str| s[key].as_u64().unwrap() as i128;
                    n("bytes") + n("growth") - n("freed") - n("shrink")
                })
                .sum();
            assert_eq!(live, memory["liveBytes"].as_u64().unwrap() as i128);
            assert!(live > 0 && live <= memory["peakBytes"].as_u64().unwrap() as i128);
            for stage in ["csv", "payload"] {
                assert!(stages[stage]["allocs"].as_u64().unwrap() > 0, "{stage}");
            }
            assert!(stages["release"]["frees"].as_u64().unwrap() > 0);
            for stage in ["keyClone", "keyInsert"] {
                assert_eq!(stages[stage]["allocs"], 0, "{stage}");
            }
            assert_eq!(stages["integer"]["allocs"], 0);
        }
        assert_eq!(stats["rulesMs"], 0);
        assert_eq!(
            stats["fileBytes"],
            include_bytes!("../../../tests/contract/input.csv").len()
        );
        assert!(stats["workBytes"].as_u64().unwrap() > 0);
        let parts: u64 = [
            "nextWorkMs",
            "encodeMs",
            "pipeWriteMs",
            "ackWaitMs",
            "ackProcessMs",
            "releaseMs",
        ]
        .iter()
        .map(|name| stats[*name].as_u64().unwrap())
        .sum();
        assert!(parts <= stats["workerLoopMs"].as_u64().unwrap());
        for messages in [&mut normal, &mut measured] {
            let body = messages.last_mut().unwrap()["report"]
                .as_object_mut()
                .unwrap();
            assert!(!body.contains_key("rustProfile"));
            body.remove("durationMs");
        }
        assert_eq!(normal, measured);
    }
}

#[test]
fn positional_single_key_matches_named_work_and_rejections() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("keys.csv");
    std::fs::write(&path, "name,id,note\n001,1,A\nB,2,B\nC,bad,C\n,4,D\n").unwrap();
    for action in ["UPDATE", "UPSERT"] {
        let mut request = config();
        request["defaultAction"] = json!(action);
        request["reportMode"] = json!("full");
        request["schema"]["primaryKeys"] = json!(["name"]);
        request["schema"]["columns"][0]["isPrimaryKey"] = json!(false);
        request["schema"]["columns"][0]["updatable"] = json!(true);
        request["schema"]["columns"][1]["isPrimaryKey"] = json!(true);
        request["schema"]["columns"][1]["updatable"] = json!(false);
        let input = [
            request,
            json!({"chunkId":"chunk-1","started":true,"succeeded":true,"affectedRows":2}),
        ];
        let named = exchange_on(&path, &input, true, &[]);
        let expected = &named[1]["report"];
        assert_eq!(expected["metrics"]["rejectedCount"], 2);
        assert_eq!(expected["items"].as_array().unwrap().len(), 4);
        for flag in ["--positional-v1", "--positional-v1-prefetch"] {
            let output = exchange_on(&path, &input, true, &[flag]);
            let rows = &output[1]["work"]["rows"];
            assert_eq!(rows[0][3], json!({"name":"001"}));
            for i in 0..2 {
                assert_eq!(rows[i][3], named[0]["work"]["items"][i]["recordIdentifier"]);
            }
            assert_eq!(output[2]["report"]["items"], expected["items"]);
            assert_eq!(output[2]["report"]["metrics"], expected["metrics"]);
        }
    }
}

#[test]
fn positional_rows_keep_missing_distinct_from_null_and_preserve_composite_keys() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("cells.csv");
    std::fs::write(&path, "note,name,id\nnull,A,001\n[1],B,2\ninvalid,C,3\n").unwrap();
    let mut request = config();
    request["reportMode"] = json!("full");
    request["schema"]["primaryKeys"] = json!(["name", "id"]);
    request["schema"]["columns"][1]["isPrimaryKey"] = json!(true);
    request["schema"]["columns"][2]["dataType"] = json!("json");
    let mut absent = request["schema"]["columns"][2].clone();
    absent["propertyName"] = json!("absent");
    request["schema"]["columns"]
        .as_array_mut()
        .unwrap()
        .insert(1, absent);
    let reply = json!({"chunkId":"chunk-1","started":true,"succeeded":true,"affectedRows":2});
    let input = [request, reply];
    let objects = exchange_on(&path, &input, true, &[]);
    let items = &objects[0]["work"]["items"];
    assert_eq!(items[0]["payload"], json!({"id":1,"name":"A","note":null}));
    for flag in ["--positional-v1", "--positional-v1-prefetch"] {
        let output = exchange_on(&path, &input, true, &[flag]);
        let rows = &output[1]["work"]["rows"];
        assert_eq!(rows[0][5], json!([1, null, "A", null]));
        assert_eq!(rows[1][5], json!([2, null, "B", [1]]));
        for i in 0..2 {
            assert_eq!(rows[i][6], json!([1]));
            assert_eq!(rows[i][3], items[i]["recordIdentifier"]);
        }
        assert_eq!(rows[0][3], json!({"id":1,"name":"A"}));
        let report = &output[2]["report"];
        assert_eq!(report["metrics"]["rejectedCount"], 1);
        assert_eq!(report["items"], objects[1]["report"]["items"]);
        assert_eq!(report["metrics"], objects[1]["report"]["metrics"]);
    }
}

#[test]
fn sampling_uses_csv_settings_and_never_dispatches() {
    let mut file = tempfile::NamedTempFile::new().unwrap();
    writeln!(file, "id;name").unwrap();
    for i in 0..205 {
        writeln!(file, "{i};\"A;B\"").unwrap();
    }
    let mut options = config();
    options["csvOptions"] = json!({"delimiter":";"});
    let result = exchange_on(file.path(), &[options.clone()], true, &["--sample-v1"]);
    assert_eq!(result.len(), 1);
    assert_eq!(result[0]["sample"]["headers"], json!(["id", "name"]));
    let rows = result[0]["sample"]["rows"].as_array().unwrap();
    assert_eq!(rows.len(), 200);
    assert_eq!(rows[199], json!(["199", "A;B"]));
    options["csvOptions"]["hasHeaders"] = json!(false);
    let result = exchange_on(file.path(), &[options], true, &["--sample-v1"]);
    assert!(result[0]["sample"]["headers"].is_null());
    assert_eq!(result[0]["sample"]["rows"][0], json!(["id", "name"]));
}

#[test]
fn conversion_profile_counts_attempts_and_preserves_rows() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("profile.csv");
    std::fs::write(
        &path,
        "id,name,note\n1,one,2026-01-01\n2,two,2026-01-02\nbad,,2026-01-03\n",
    )
    .unwrap();
    let mut request = config();
    request["schema"]["columns"][2]["dataType"] = json!("date");
    let input = [
        request,
        json!({"chunkId":"chunk-1","started":true,"succeeded":true,"affectedRows":2}),
    ];
    let mut plain = exchange_fields(&path, &input, true, &["--positional-v1"], true);
    let mut detailed =
        exchange_fields(&path, &input, true, &["--positional-v1", "--profile"], true);
    let report = detailed.last_mut().unwrap()["report"]
        .as_object_mut()
        .unwrap();
    let stats = report.remove("rustProfile").unwrap();
    let types = &stats["conversionByType"];
    assert_eq!(types["integer"]["ok"], 2);
    assert_eq!(types["integer"]["errors"], 1);
    assert!(types["integer"]["errorNs"].is_u64());
    assert_eq!(types["string"]["ok"], 2);
    assert_eq!(types["string"]["errors"], 0);
    assert_eq!(types["date"]["ok"], 3);
    assert!(types["date"]["okNs"].is_u64());
    assert!(types.get("vector").is_none());
    report.remove("durationMs");
    plain.last_mut().unwrap()["report"]
        .as_object_mut()
        .unwrap()
        .remove("durationMs");
    assert_eq!(plain, detailed);
}

#[test]
fn shared_json_preserves_order_values_and_invalid_rows() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("shared.csv");
    let mut csv = String::from("id,name,note\n");
    let large = format!("[{}0]", "1,".repeat(2200));
    for (i, text) in [
        r#"{"k":1}"#,
        r#"{"k":1}"#,
        "{",
        r#"{"k":2}"#,
        "[3]",
        "[3]",
        "null",
        &large,
    ]
    .iter()
    .enumerate()
    {
        csv.push_str(&format!("{},A,\"{}\"\n", i + 1, text.replace('"', "\"\"")));
    }
    std::fs::write(&path, csv).unwrap();
    let mut request = config();
    request["reportMode"] = json!("full");
    request["chunkSize"] = json!(10);
    request["schema"]["columns"][2]["dataType"] = json!("json");
    let input = [
        request,
        json!({"chunkId":"chunk-1","started":true,"succeeded":true,"affectedRows":7}),
    ];
    let named = exchange_on(&path, &input, true, &[]);
    assert_eq!(named[1]["report"]["metrics"]["rejectedCount"], 1);
    for flag in ["--positional-v1", "--positional-v1-prefetch"] {
        let output = exchange_on(&path, &input, true, &[flag]);
        let rows = output[1]["work"]["rows"].as_array().unwrap();
        assert_eq!(rows.len(), 7);
        for (i, row) in rows.iter().enumerate() {
            assert_eq!(row[5][2], named[0]["work"]["items"][i]["payload"]["note"]);
        }
        assert_eq!(output[2]["report"]["items"], named[1]["report"]["items"]);
        assert_eq!(
            output[2]["report"]["metrics"],
            named[1]["report"]["metrics"]
        );
    }
}
