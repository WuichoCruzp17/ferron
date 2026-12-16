from dataclasses import dataclass
from enum import Enum
from typing import Any, Sequence


class Format(str, Enum):
    OBJECTS = "objects"
    POSITIONAL_V1 = "positional-v1"


@dataclass(frozen=True)
class Column:
    property_name: str
    data_type: str
    primary_key: bool = False
    nullable: bool = False
    generated: bool = False
    updatable: bool | None = None
    column_name: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "propertyName": self.property_name,
            "dataType": self.data_type,
            "isPrimaryKey": self.primary_key,
            "nullable": self.nullable,
            "isGenerated": self.generated,
            "updatable": (not self.primary_key if self.updatable is None else self.updatable),
            **({"columnName": self.column_name} if self.column_name is not None else {}),
        }


@dataclass(frozen=True)
class Schema:
    entity_name: str
    columns: Sequence[Column]

    def to_dict(self) -> dict[str, Any]:
        return {
            "entityName": self.entity_name,
            "columns": [column.to_dict() for column in self.columns],
            "primaryKeys": [column.property_name for column in self.columns if column.primary_key],
        }


@dataclass(frozen=True)
class Chunk:
    chunk_id: str
    sequence: int
    action: str
    items: list[dict[str, Any]]

    @property
    def records(self) -> list[dict[str, Any]]:
        """Payloads only. Use items for keys, rules and source positions."""
        return [item["payload"] for item in self.items]


@dataclass(frozen=True)
class Report:
    status: str
    duration_ms: int
    metrics: dict[str, int]
    items: list[dict[str, Any]]
    errors: list[dict[str, Any]]
    chunks: list[dict[str, Any]]
