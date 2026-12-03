use ferron_csv::*;

#[test]
fn should_reject_unclosed_quote_at_eof() {
    let data = "id,name\n1,\"Luis";

    let mut reader = CsvReader::new(data.as_bytes(), CsvReaderOptions::default()).unwrap();

    assert!(matches!(reader.next_record(), Err(CsvError::Parser(_)),));
}

#[test]
fn should_reject_quote_inside_unquoted_field() {
    let data = "id,name\n1,Lu\"is\n";

    assert!(matches!(
        CsvReader::new(data.as_bytes(), CsvReaderOptions::default()),
        Err(CsvError::Parser(_)),
    ));
}

#[test]
fn should_reject_character_after_closed_quote() {
    let data = "id,name\n1,\"Luis\"suffix\n";

    assert!(matches!(
        CsvReader::new(data.as_bytes(), CsvReaderOptions::default()),
        Err(CsvError::Parser(_)),
    ));
}

#[test]
fn should_accept_doubled_quotes() {
    let data = "id,name\n1,\"Lu\"\"is\"\n";

    let mut reader = CsvReader::new(data.as_bytes(), CsvReaderOptions::default()).unwrap();

    let record = reader.next_record().unwrap().unwrap();

    assert_eq!(record.values[1], "Lu\"is");
}

#[test]
fn should_accept_escaped_quotes() {
    let options = CsvReaderOptions {
        escape: Some(b'\\'),
        ..Default::default()
    };
    let data = "id,name\n1,\"Lu\\\"is\"\n";

    let mut reader = CsvReader::new(data.as_bytes(), options).unwrap();

    let record = reader.next_record().unwrap().unwrap();

    assert_eq!(record.values[1], "Lu\"is");
}

#[test]
fn should_track_blank_line_position() {
    let data = "id,name\n\n1,Luis\n";

    let mut reader = CsvReader::new(data.as_bytes(), CsvReaderOptions::default()).unwrap();

    let record = reader.next_record().unwrap().unwrap();

    assert_eq!(record.position.line_start, 3);
    assert_eq!(record.position.byte_offset, 9);
}
