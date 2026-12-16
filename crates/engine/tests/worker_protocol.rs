use serde_json::{Value, json};
use std::io::Write;
use std::process::{Command, Stdio};

fn config() -> Value {
    serde_json::from_str(include_str!("../../../tests/contract/config.json")).unwrap()
}

fn exchange(messages: &[Value], success: bool) -> Vec<Value> {
    let mut child = Command::new(env!("CARGO_BIN_EXE_ferron-worker"))
        .arg(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../tests/contract/input.csv"
        ))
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
