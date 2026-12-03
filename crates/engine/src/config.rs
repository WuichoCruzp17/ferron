use ferron_csv::contracts::{CsvEncoding, CsvErrorPolicy, CsvReaderOptions, CsvTrim};
use serde::{Deserialize, Serialize};

use crate::rules::{BatchAction, BatchRule};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum BatchExecutionPolicy {
    ContinueOnError,
    FailFast,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum BatchReportMode {
    #[default]
    Full,
    Metrics,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct BatchConfig {
    pub version: u8,
    pub schema: BatchEntitySchema,
    pub rules: Vec<BatchRule>,
    pub default_action: BatchAction,
    pub chunk_size: usize,
    pub concurrency: usize,
    pub error_policy: BatchExecutionPolicy,
    #[serde(default)]
    pub report_mode: BatchReportMode,
    #[serde(default)]
    pub csv_options: BatchCsvOptions,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct BatchEntitySchema {
    pub entity_name: String,
    pub table_name: Option<String>,
    #[serde(default)]
    pub schema: Option<String>,
    pub columns: Vec<BatchEntityColumn>,
    pub primary_keys: Vec<String>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct BatchEntityColumn {
    pub property_name: String,
    pub column_name: Option<String>,
    pub data_type: String,
    pub nullable: bool,
    pub is_primary_key: bool,
    pub is_generated: bool,
    pub updatable: bool,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct BatchCsvOptions {
    pub delimiter: Option<String>,
    pub quote: Option<String>,
    pub escape: Option<String>,
    pub double_quote: Option<bool>,
    pub has_headers: Option<bool>,
    pub encoding: Option<CsvEncoding>,
    pub trim: Option<CsvTrim>,
    pub error_policy: Option<CsvErrorPolicy>,
    pub chunk_size: Option<usize>,
    pub max_columns: Option<usize>,
    pub max_field_bytes: Option<usize>,
    pub max_record_bytes: Option<usize>,
    pub max_chunk_bytes: Option<usize>,
}

impl BatchConfig {
    pub fn csv_reader_options(&self) -> Result<CsvReaderOptions, String> {
        let mut options = CsvReaderOptions::default();
        let csv = &self.csv_options;

        if let Some(delimiter) = &csv.delimiter {
            options.delimiter = parse_ascii_byte("delimiter", delimiter)?;
        }
        if let Some(quote) = &csv.quote {
            options.quote = parse_ascii_byte("quote", quote)?;
        }
        if let Some(escape) = &csv.escape {
            options.escape = Some(parse_ascii_byte("escape", escape)?);
        }
        if let Some(value) = csv.double_quote {
            options.double_quote = value;
        }
        if let Some(value) = csv.has_headers {
            options.has_headers = value;
        }
        if let Some(value) = csv.encoding {
            options.encoding = value;
        }
        if let Some(value) = csv.trim {
            options.trim = value;
        }
        if let Some(value) = csv.error_policy {
            options.error_policy = value;
        }
        if let Some(value) = csv.chunk_size {
            options.chunk_size = value;
        }
        if let Some(value) = csv.max_columns {
            options.max_columns = value;
        }
        if let Some(value) = csv.max_field_bytes {
            options.max_field_bytes = value;
        }
        if let Some(value) = csv.max_record_bytes {
            options.max_record_bytes = value;
        }
        if let Some(value) = csv.max_chunk_bytes {
            options.max_chunk_bytes = value;
        }

        options.chunk_size = options.chunk_size.min(self.chunk_size);
        options
            .validate()
            .map_err(|error| format!("Invalid CSV options: {error}"))?;

        Ok(options)
    }

    pub fn validate(&self) -> Result<(), String> {
        if self.version != 1 {
            return Err(format!(
                "Unsupported batch configuration version {}.",
                self.version
            ));
        }
        if self.schema.entity_name.is_empty()
            || self.schema.table_name.as_deref().is_some_and(str::is_empty)
        {
            return Err("The entity and table names must not be empty.".to_owned());
        }
        if self.chunk_size == 0 || self.concurrency == 0 {
            return Err("Batch chunkSize and concurrency must be positive integers.".to_owned());
        }
        if self.schema.columns.is_empty() {
            return Err("The entity schema must contain at least one column.".to_owned());
        }

        let mut properties = std::collections::HashSet::new();
        for column in &self.schema.columns {
            if column.property_name.is_empty()
                || column.column_name.as_deref().is_some_and(str::is_empty)
            {
                return Err("Column propertyName and columnName must not be empty.".to_owned());
            }
            if !properties.insert(column.property_name.as_str()) {
                return Err(format!(
                    "Duplicate entity property \"{}\" in schema.",
                    column.property_name
                ));
            }
        }

        let property_set = properties;
        let mut primary_keys = std::collections::HashSet::new();
        for primary_key in &self.schema.primary_keys {
            if !property_set.contains(primary_key.as_str()) {
                return Err(format!(
                    "Primary key \"{primary_key}\" is not a schema column."
                ));
            }
            if !primary_keys.insert(primary_key.as_str()) {
                return Err(format!("Duplicate primary key \"{primary_key}\"."));
            }
        }
        if primary_keys.is_empty()
            || self.schema.columns.iter().any(|column| {
                column.is_primary_key != primary_keys.contains(column.property_name.as_str())
            })
        {
            return Err("primaryKeys must exactly match columns marked isPrimaryKey.".to_owned());
        }

        let mut rule_ids = std::collections::HashSet::new();
        for rule in &self.rules {
            if rule.id.trim().is_empty() {
                return Err("Rule IDs must not be empty.".to_owned());
            }
            if !rule_ids.insert(rule.id.as_str()) {
                return Err(format!("Duplicate rule ID \"{}\".", rule.id));
            }
            if !property_set.contains(rule.condition.field()) {
                return Err(format!(
                    "Rule \"{}\" references unknown field \"{}\".",
                    rule.id,
                    rule.condition.field()
                ));
            }
            rule.condition.validate()?;
        }

        self.csv_reader_options()?;
        Ok(())
    }
}

fn parse_ascii_byte(name: &str, value: &str) -> Result<u8, String> {
    let bytes = value.as_bytes();
    if bytes.len() != 1 || !bytes[0].is_ascii() {
        return Err(format!("{name} must be a single ASCII character."));
    }
    Ok(bytes[0])
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchSourcePosition {
    pub record_number: String,
    pub line_start: String,
    pub line_end: String,
    pub byte_offset: String,
}
