use std::fs::File;
use std::io::Read;
use std::path::Path;

use csv::{Reader, ReaderBuilder, StringRecord};

use crate::errors::{CsvError, CsvResult};

use crate::contracts::{CsvEncoding, CsvHeaders, CsvPosition, CsvReaderOptions, RawBatchRecord};

use crate::validation::{CsvAnomalyPolicy, CsvRecordValidator};

use super::header_resolver::CsvHeaderResolver;
use super::syntax_reader::{StrictSyntaxReader, SyntaxReaderConfig};

use crate::encoding::CsvDecodedReader;

use crate::normalization::CsvNormalizer;

pub struct CsvReader<R: Read> {
    reader: Reader<StrictSyntaxReader<CsvDecodedReader<R>>>,
    options: CsvReaderOptions,
    headers: Option<CsvHeaders>,
    buffer: StringRecord,
    expected_columns: Option<usize>,
    records_read: u64,
    next_line: u64,
    finished: bool,
    failed: bool,
}

impl<R: Read> CsvReader<R> {
    pub fn new(source: R, options: CsvReaderOptions) -> CsvResult<Self> {
        options.validate()?;

        let decoded_source = CsvDecodedReader::new(source, options.encoding)?;

        let encoding = decoded_source.encoding();
        let bom_length = decoded_source.bom_length();

        let syntax_source = StrictSyntaxReader::new(
            decoded_source,
            SyntaxReaderConfig {
                delimiter: options.delimiter,
                quote: options.quote,
                escape: options.escape,
                double_quote: options.double_quote,
                encoding,
                bom_length,
            },
        );

        let reader = ReaderBuilder::new()
            .delimiter(options.delimiter)
            .quote(options.quote)
            .escape(options.escape)
            .double_quote(options.double_quote)
            .has_headers(false)
            .flexible(true)
            .from_reader(syntax_source);

        let mut instance = Self {
            reader,
            options,
            headers: None,
            buffer: StringRecord::new(),
            expected_columns: None,
            records_read: 0,
            next_line: 1,
            finished: false,
            failed: false,
        };

        instance.initialize()?;

        Ok(instance)
    }

    fn initialize(&mut self) -> CsvResult<()> {
        if !self.options.has_headers {
            return Ok(());
        }

        if self.reader.read_record(&mut self.buffer)? {
            let syntax_position = self.reader.get_mut().take_record_position();

            let embedded_line_breaks = Self::count_embedded_line_breaks(&self.buffer);
            if let Some(position) = syntax_position {
                self.next_line = position
                    .line_start
                    .saturating_add(embedded_line_breaks)
                    .saturating_add(1);
            } else {
                self.next_line += embedded_line_breaks + 1;
            }

            let names: Vec<String> = self.buffer.iter().map(str::to_owned).collect();

            let headers = CsvHeaderResolver::resolve(names, &self.options)?;

            self.expected_columns = Some(headers.len());

            self.headers = Some(headers);
        } else {
            self.finished = true;
        }

        Ok(())
    }

    pub fn next_record(&mut self) -> CsvResult<Option<RawBatchRecord>> {
        if self.failed {
            return Err(CsvError::SessionClosed);
        }

        if self.finished {
            return Ok(None);
        }

        match self.reader.read_record(&mut self.buffer) {
            Ok(true) => match self.create_record() {
                Ok(record) => Ok(Some(record)),
                Err(error) => {
                    self.failed = true;
                    Err(error)
                }
            },

            Ok(false) => {
                self.finished = true;
                Ok(None)
            }

            Err(error) => {
                self.failed = true;
                Err(error.into())
            }
        }
    }

    fn create_record(&mut self) -> CsvResult<RawBatchRecord> {
        let position = self.buffer.position().ok_or_else(|| CsvError::Internal {
            reason: "CSV record position is unavailable".to_string(),
        })?;

        let syntax_position = self.reader.get_mut().take_record_position();

        let byte_offset = syntax_position
            .map(|value| value.byte_start)
            .unwrap_or_else(|| position.byte());

        let embedded_line_breaks = Self::count_embedded_line_breaks(&self.buffer);

        let line_start = syntax_position
            .map(|value| value.line_start)
            .unwrap_or(self.next_line);

        let line_end = syntax_position
            .map(|value| value.line_end)
            .unwrap_or(line_start + embedded_line_breaks);
        self.next_line = line_end.saturating_add(1);

        self.records_read += 1;

        let values: Vec<String> = self.buffer.iter().map(str::to_owned).collect();

        if self.expected_columns.is_none() {
            self.expected_columns = Some(values.len());
        }

        let anomalies = CsvRecordValidator::validate(&values, self.expected_columns, &self.options);

        let mut record = RawBatchRecord {
            position: CsvPosition {
                record_number: self.records_read,
                line_start,
                line_end,
                byte_offset,
            },
            values,
            anomalies,
        };

        CsvAnomalyPolicy::evaluate(&record, self.options.error_policy)?;

        CsvNormalizer::normalize_fields(&mut record.values, self.options.trim);

        Ok(record)
    }

    fn count_embedded_line_breaks(record: &StringRecord) -> u64 {
        record
            .iter()
            .map(|field| {
                let bytes = field.as_bytes();
                let mut breaks = 0u64;
                let mut index = 0;

                while index < bytes.len() {
                    if bytes[index] == b'\n' {
                        breaks += 1;
                        index += 1;
                    } else if bytes[index] == b'\r' {
                        breaks += 1;
                        if bytes.get(index + 1) == Some(&b'\n') {
                            index += 2;
                        } else {
                            index += 1;
                        }
                    } else {
                        index += 1;
                    }
                }

                breaks
            })
            .sum()
    }

    pub fn headers(&self) -> Option<&[String]> {
        self.headers.as_ref().map(CsvHeaders::names)
    }

    pub fn header_metadata(&self) -> Option<&CsvHeaders> {
        self.headers.as_ref()
    }

    pub fn column_index(&self, name: &str) -> Option<usize> {
        self.headers
            .as_ref()
            .and_then(|headers| headers.get_index(name))
    }

    pub fn column_name(&self, index: usize) -> Option<&str> {
        self.headers
            .as_ref()
            .and_then(|headers| headers.get_name(index))
    }

    pub fn column_count(&self) -> Option<usize> {
        self.headers.as_ref().map(CsvHeaders::len)
    }

    pub fn has_column(&self, name: &str) -> bool {
        self.column_index(name).is_some()
    }

    pub fn options(&self) -> &CsvReaderOptions {
        &self.options
    }

    pub fn records_read(&self) -> u64 {
        self.records_read
    }

    pub fn is_finished(&self) -> bool {
        self.finished
    }

    pub fn is_failed(&self) -> bool {
        self.failed
    }

    pub fn detected_encoding(&self) -> CsvEncoding {
        self.reader.get_ref().encoding()
    }

    pub fn has_bom(&self) -> bool {
        self.reader.get_ref().has_bom()
    }

    pub fn bom_length(&self) -> usize {
        self.reader.get_ref().bom_length()
    }

    pub fn expected_columns(&self) -> Option<usize> {
        self.expected_columns
    }

    pub fn original_headers(&self) -> Option<&[String]> {
        self.headers.as_ref().map(CsvHeaders::original_names)
    }

    pub fn headers_were_normalized(&self) -> bool {
        self.headers
            .as_ref()
            .is_some_and(CsvHeaders::was_normalized)
    }

    pub fn normalized_header_count(&self) -> usize {
        self.headers
            .as_ref()
            .map_or(0, CsvHeaders::normalized_count)
    }
}

impl CsvReader<File> {
    pub fn from_path(path: impl AsRef<Path>, options: CsvReaderOptions) -> CsvResult<Self> {
        options.validate()?;

        let file = File::open(path)?;

        Self::new(file, options)
    }
}
