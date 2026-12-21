use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum BatchAction {
    Insert,
    Update,
    Upsert,
    Api,
    Reject,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct BatchRule {
    pub id: String,
    pub condition: BatchRuleCondition,
    pub action: BatchAction,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(tag = "operator", rename_all = "camelCase", deny_unknown_fields)]
pub enum BatchRuleCondition {
    Equals { field: String, value: String },
    NotEquals { field: String, value: String },
    StartsWith { field: String, value: String },
    EndsWith { field: String, value: String },
    Contains { field: String, value: String },
    In { field: String, values: Vec<String> },
    NotIn { field: String, values: Vec<String> },
    Exists { field: String },
    NotExists { field: String },
    IsEmpty { field: String },
    IsNotEmpty { field: String },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum BatchRuleOperator {
    Equals,
    NotEquals,
    StartsWith,
    EndsWith,
    Contains,
    In,
    NotIn,
    Exists,
    NotExists,
    IsEmpty,
    IsNotEmpty,
}

impl BatchRuleCondition {
    pub fn field(&self) -> &str {
        match self {
            Self::Equals { field, .. }
            | Self::NotEquals { field, .. }
            | Self::StartsWith { field, .. }
            | Self::EndsWith { field, .. }
            | Self::Contains { field, .. }
            | Self::In { field, .. }
            | Self::NotIn { field, .. }
            | Self::Exists { field }
            | Self::NotExists { field }
            | Self::IsEmpty { field }
            | Self::IsNotEmpty { field } => field,
        }
    }

    pub fn validate(&self) -> Result<(), String> {
        match self {
            Self::In { values, .. } | Self::NotIn { values, .. } if values.is_empty() => {
                Err("Rule operators in and notIn require at least one value.".to_owned())
            }
            _ => Ok(()),
        }
    }

    pub fn matches(&self, fields: &std::collections::HashMap<String, String>) -> bool {
        self.matches_value(fields.get(self.field()))
    }

    pub(crate) fn matches_value(&self, value: Option<&String>) -> bool {
        match self {
            Self::Equals {
                value: expected, ..
            } => value.is_some_and(|actual| actual == expected),
            Self::NotEquals {
                value: expected, ..
            } => value.is_some_and(|actual| actual != expected),
            Self::StartsWith {
                value: expected, ..
            } => value.is_some_and(|actual| actual.starts_with(expected.as_str())),
            Self::EndsWith {
                value: expected, ..
            } => value.is_some_and(|actual| actual.ends_with(expected.as_str())),
            Self::Contains {
                value: expected, ..
            } => value.is_some_and(|actual| actual.contains(expected.as_str())),
            Self::In { values, .. } => {
                value.is_some_and(|actual| values.iter().any(|expected| actual == expected))
            }
            Self::NotIn { values, .. } => {
                value.is_some_and(|actual| values.iter().all(|expected| actual != expected))
            }
            Self::Exists { .. } => value.is_some(),
            Self::NotExists { .. } => value.is_none(),
            Self::IsEmpty { .. } => value.is_some_and(String::is_empty),
            Self::IsNotEmpty { .. } => value.is_some_and(|actual| !actual.is_empty()),
        }
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ClassifiedBatchItem<P = std::collections::BTreeMap<String, Value>> {
    pub record_index: u64,
    pub source_line: u64,
    pub source_position: super::config::BatchSourcePosition,
    pub record_identifier: Option<std::collections::BTreeMap<String, Value>>,
    pub action: BatchAction,
    pub payload: P,
    pub rule_id: Option<String>,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fields() -> std::collections::HashMap<String, String> {
        [
            ("empty".to_owned(), String::new()),
            ("value".to_owned(), "Alpha".to_owned()),
        ]
        .into_iter()
        .collect()
    }

    #[test]
    fn evaluates_rule_operators_with_exact_strings_and_distinct_missing_values() {
        let fields = fields();
        let cases = [
            (
                BatchRuleCondition::Equals {
                    field: "value".to_owned(),
                    value: "Alpha".to_owned(),
                },
                true,
            ),
            (
                BatchRuleCondition::Equals {
                    field: "value".to_owned(),
                    value: "alpha".to_owned(),
                },
                false,
            ),
            (
                BatchRuleCondition::NotEquals {
                    field: "missing".to_owned(),
                    value: "Alpha".to_owned(),
                },
                false,
            ),
            (
                BatchRuleCondition::In {
                    field: "value".to_owned(),
                    values: vec!["Alpha".to_owned(), "Beta".to_owned()],
                },
                true,
            ),
            (
                BatchRuleCondition::NotIn {
                    field: "missing".to_owned(),
                    values: vec!["Alpha".to_owned()],
                },
                false,
            ),
            (
                BatchRuleCondition::Exists {
                    field: "empty".to_owned(),
                },
                true,
            ),
            (
                BatchRuleCondition::NotExists {
                    field: "missing".to_owned(),
                },
                true,
            ),
            (
                BatchRuleCondition::IsEmpty {
                    field: "empty".to_owned(),
                },
                true,
            ),
            (
                BatchRuleCondition::IsEmpty {
                    field: "missing".to_owned(),
                },
                false,
            ),
            (
                BatchRuleCondition::IsNotEmpty {
                    field: "value".to_owned(),
                },
                true,
            ),
            (
                BatchRuleCondition::IsNotEmpty {
                    field: "empty".to_owned(),
                },
                false,
            ),
        ];
        for (condition, expected) in cases {
            assert_eq!(condition.matches(&fields), expected, "{condition:?}");
        }
    }

    #[test]
    fn matches_string_patterns_without_normalizing_or_matching_missing_fields() {
        let fields = fields();
        for (operator, matching, wrong_position) in [
            ("startsWith", "Al", "ha"),
            ("endsWith", "ha", "Al"),
            ("contains", "lp", "hl"),
        ] {
            for (field, value, expected) in [
                ("value", matching, true),
                ("value", wrong_position, false),
                ("value", &matching.to_uppercase(), false),
                ("value", "", true),
                ("empty", "", true),
                ("empty", matching, false),
                ("missing", "", false),
            ] {
                let condition: BatchRuleCondition = serde_json::from_value(serde_json::json!({
                    "operator": operator,
                    "field": field,
                    "value": value,
                }))
                .unwrap();
                assert_eq!(condition.matches(&fields), expected, "{condition:?}");
            }
        }
    }

    #[test]
    fn rejects_empty_membership_operands_and_unknown_condition_fields() {
        let empty_in = BatchRuleCondition::In {
            field: "value".to_owned(),
            values: Vec::new(),
        };
        assert!(empty_in.validate().is_err());
        assert!(
            serde_json::from_str::<BatchRuleCondition>(
                r#"{"operator":"exists","field":"value","value":"ignored"}"#
            )
            .is_err()
        );
    }
}
