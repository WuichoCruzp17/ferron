use crate::contracts::CsvEncoding;
use std::collections::VecDeque;
use std::io::{self, Read};

#[derive(Clone, Copy, PartialEq, Eq)]
enum FieldState {
    Start,
    Unquoted,
    Quoted,
    AfterQuote,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct SyntaxRecordPosition {
    pub(crate) line_start: u64,
    pub(crate) line_end: u64,
    pub(crate) byte_start: u64,
}

pub(crate) struct SyntaxReaderConfig {
    pub(crate) delimiter: u8,
    pub(crate) quote: u8,
    pub(crate) escape: Option<u8>,
    pub(crate) double_quote: bool,
    pub(crate) encoding: CsvEncoding,
    pub(crate) bom_length: usize,
}

pub(crate) struct StrictSyntaxReader<R: Read> {
    source: R,
    encoding: CsvEncoding,
    bom_length: usize,
    delimiter: u8,
    quote: u8,
    escape: Option<u8>,
    double_quote: bool,
    field_state: FieldState,
    pending_quote: bool,
    escaped: bool,
    record_has_data: bool,
    record_start_line: u64,
    record_start_byte: u64,
    record_end_line: u64,
    line: u64,
    byte_offset: u64,
    suppress_lf: bool,
    suppress_lf_inside_quote: bool,
    source_eof: bool,
    failed: bool,
    positions: VecDeque<SyntaxRecordPosition>,
}

impl<R: Read> StrictSyntaxReader<R> {
    pub(crate) fn new(source: R, config: SyntaxReaderConfig) -> Self {
        Self {
            source,
            encoding: config.encoding,
            bom_length: config.bom_length,
            delimiter: config.delimiter,
            quote: config.quote,
            escape: config.escape,
            double_quote: config.double_quote,
            field_state: FieldState::Start,
            pending_quote: false,
            escaped: false,
            record_has_data: false,
            record_start_line: 1,
            record_start_byte: 0,
            record_end_line: 1,
            line: 1,
            byte_offset: 0,
            suppress_lf: false,
            suppress_lf_inside_quote: false,
            source_eof: false,
            failed: false,
            positions: VecDeque::new(),
        }
    }

    pub(crate) fn take_record_position(&mut self) -> Option<SyntaxRecordPosition> {
        self.positions.pop_front()
    }

    pub(crate) fn encoding(&self) -> CsvEncoding {
        self.encoding
    }

    pub(crate) fn bom_length(&self) -> usize {
        self.bom_length
    }

    pub(crate) fn has_bom(&self) -> bool {
        self.bom_length > 0
    }

    fn syntax_error(&mut self, reason: &'static str) -> io::Error {
        self.failed = true;
        io::Error::new(io::ErrorKind::InvalidData, reason)
    }

    fn finish_record(&mut self) {
        if self.record_has_data {
            self.positions.push_back(SyntaxRecordPosition {
                line_start: self.record_start_line,
                line_end: self.record_end_line,
                byte_start: self.record_start_byte,
            });
        }

        self.field_state = FieldState::Start;
        self.pending_quote = false;
        self.escaped = false;
        self.record_has_data = false;
    }

    fn finish_line(&mut self) {
        self.finish_record();
        self.line += 1;
        self.record_start_line = self.line;
        self.record_start_byte = self.byte_offset.saturating_add(1);
        self.record_end_line = self.line;
    }

    fn count_quoted_line_break(&mut self, byte: u8) {
        if byte == b'\r' {
            self.line += 1;
            self.record_end_line = self.line;
            self.suppress_lf_inside_quote = true;
        } else if byte == b'\n' {
            if self.suppress_lf_inside_quote {
                self.suppress_lf_inside_quote = false;
            } else {
                self.line += 1;
                self.record_end_line = self.line;
            }
        }
    }

    fn process_byte(&mut self, byte: u8) -> io::Result<()> {
        self.record_end_line = self.line;

        if self.pending_quote {
            if self.double_quote && byte == self.quote {
                self.pending_quote = false;
                self.field_state = FieldState::Quoted;
                return Ok(());
            }

            self.pending_quote = false;
            self.field_state = FieldState::AfterQuote;
        }

        match self.field_state {
            FieldState::Quoted => {
                self.record_has_data = true;

                if self.escaped {
                    self.escaped = false;
                    if matches!(byte, b'\r' | b'\n') {
                        self.count_quoted_line_break(byte);
                    }
                    return Ok(());
                }

                if let Some(escape) = self.escape
                    && byte == escape
                {
                    self.escaped = true;
                    return Ok(());
                }

                if byte == self.quote {
                    if self.double_quote {
                        self.pending_quote = true;
                    } else {
                        self.field_state = FieldState::AfterQuote;
                    }
                    return Ok(());
                }

                if matches!(byte, b'\r' | b'\n') {
                    self.count_quoted_line_break(byte);
                }

                Ok(())
            }

            FieldState::AfterQuote => {
                if byte == self.delimiter {
                    self.field_state = FieldState::Start;
                    Ok(())
                } else if byte == b'\r' {
                    self.finish_line();
                    self.suppress_lf = true;
                    Ok(())
                } else if byte == b'\n' {
                    if self.suppress_lf {
                        self.suppress_lf = false;
                        self.record_start_byte = self.byte_offset.saturating_add(1);
                    } else {
                        self.finish_line();
                    }
                    Ok(())
                } else if byte == self.quote {
                    Err(self.syntax_error("Unexpected quote after closing quote"))
                } else {
                    Err(self.syntax_error("Unexpected character after closing quote"))
                }
            }

            FieldState::Start => {
                if byte == self.quote {
                    self.field_state = FieldState::Quoted;
                    self.record_has_data = true;
                    Ok(())
                } else if byte == self.delimiter {
                    self.record_has_data = true;
                    Ok(())
                } else if byte == b'\r' {
                    self.finish_line();
                    self.suppress_lf = true;
                    Ok(())
                } else if byte == b'\n' {
                    if self.suppress_lf {
                        self.suppress_lf = false;
                        self.record_start_byte = self.byte_offset.saturating_add(1);
                    } else {
                        self.finish_line();
                    }
                    Ok(())
                } else {
                    self.field_state = FieldState::Unquoted;
                    self.record_has_data = true;
                    Ok(())
                }
            }

            FieldState::Unquoted => {
                if byte == self.delimiter {
                    self.field_state = FieldState::Start;
                    Ok(())
                } else if byte == b'\r' {
                    self.finish_line();
                    self.suppress_lf = true;
                    Ok(())
                } else if byte == b'\n' {
                    if self.suppress_lf {
                        self.suppress_lf = false;
                        self.record_start_byte = self.byte_offset.saturating_add(1);
                    } else {
                        self.finish_line();
                    }
                    Ok(())
                } else if byte == self.quote {
                    Err(self.syntax_error("Unexpected quote in an unquoted field"))
                } else {
                    Ok(())
                }
            }
        }
    }

    fn validate_eof(&mut self) -> io::Result<()> {
        if matches!(self.field_state, FieldState::Quoted) || self.escaped {
            return Err(self.syntax_error("Unclosed quoted field"));
        }

        if self.pending_quote {
            self.pending_quote = false;
            self.field_state = FieldState::AfterQuote;
        }

        if self.record_has_data {
            self.positions.push_back(SyntaxRecordPosition {
                line_start: self.record_start_line,
                line_end: self.record_end_line,
                byte_start: self.record_start_byte,
            });
            self.record_has_data = false;
        }

        Ok(())
    }
}

impl<R: Read> Read for StrictSyntaxReader<R> {
    fn read(&mut self, destination: &mut [u8]) -> io::Result<usize> {
        if destination.is_empty() {
            return Ok(0);
        }

        if self.failed {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "CSV syntax validation is in a failed state",
            ));
        }

        let count = self.source.read(destination)?;

        if count == 0 {
            if !self.source_eof {
                self.source_eof = true;
                self.validate_eof()?;
            }
            return Ok(0);
        }

        for &byte in &destination[..count] {
            self.process_byte(byte)?;
            self.byte_offset = self.byte_offset.saturating_add(1);
            if matches!(byte, b'\r' | b'\n') && self.field_state == FieldState::Quoted {
                // Quoted line accounting is handled in process_byte.
            }
        }

        Ok(count)
    }
}
