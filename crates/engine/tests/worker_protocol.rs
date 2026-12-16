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
    let mut child = Command::new(env!("CARGO_BIN_EXE_ferron-worker"))
        .arg(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../tests/contract/input.csv"
        ))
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
