"""Shared environment parsing and API response helpers for Phase 2 Locust scenarios."""

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any


def parse_env_bool(var_name: str, default: bool = False) -> bool:
    """Parses a boolean environment variable safely."""
    raw = os.environ.get(var_name)
    if raw is None or not raw.strip():
        return default
    normalized = raw.strip().lower()
    if normalized in {"1", "true", "yes", "on"}:
        return True
    if normalized in {"0", "false", "no", "off"}:
        return False
    raise ValueError(f"Invalid boolean value for {var_name}: {raw!r}")


def parse_env_float(var_name: str, default: float) -> float:
    """Parses a float environment variable safely."""
    raw = os.environ.get(var_name)
    if raw is None or not raw.strip():
        return default
    return float(raw.strip())


def parse_env_int(var_name: str, default: int) -> int:
    """Parses an integer environment variable safely."""
    raw = os.environ.get(var_name)
    if raw is None or not raw.strip():
        return default
    return int(raw.strip())


def parse_env_json(var_name: str, default: Any = None) -> Any:
    """Parses JSON from <var_name>_FILE if provided, else from <var_name>, else default."""
    file_path = os.environ.get(f"{var_name}_FILE")
    if file_path and file_path.strip():
        path = Path(file_path.strip())
        return json.loads(path.read_text(encoding="utf-8"))

    raw = os.environ.get(var_name)
    if raw is None or not raw.strip():
        return default
    return json.loads(raw)


def parse_env_int_list(var_name: str, default: list[int] | None = None) -> list[int]:
    """Parses a list of integers from <var_name>_FILE, JSON array, or comma-separated string."""
    file_path = os.environ.get(f"{var_name}_FILE")
    if file_path and file_path.strip():
        parsed = json.loads(Path(file_path.strip()).read_text(encoding="utf-8"))
        return [int(item) for item in parsed]

    raw = os.environ.get(var_name)
    if raw is None or not raw.strip():
        return list(default) if default is not None else []

    stripped = raw.strip()
    if stripped.startswith("["):
        parsed = json.loads(stripped)
        return [int(item) for item in parsed]
    return [int(part.strip()) for part in stripped.split(",") if part.strip()]


def extract_items_from_response(payload: Any) -> list[Any]:
    """Extracts items from either Phase 1 raw JSON lists or Phase 2 paginated page objects."""
    if isinstance(payload, list):
        return payload
    if isinstance(payload, dict):
        for key in ("items", "content", "data", "results"):
            value = payload.get(key)
            if isinstance(value, list):
                return value
    raise ValueError(f"Unsupported list/page response payload type: {type(payload).__name__}")


def build_trip_search_params(
    route_filter: dict[str, Any] | None = None,
    *,
    enable_pagination: bool = False,
    page: int = 0,
    size: int = 20,
) -> dict[str, Any]:
    """Builds GET /api/trips query parameters with optional Phase 2 pagination params."""
    params: dict[str, Any] = {}
    if route_filter:
        for key in ("originId", "destinationId", "departureDate"):
            value = route_filter.get(key)
            if value is not None and value != "":
                params[key] = value
    if enable_pagination:
        params["page"] = int(page)
        params["size"] = int(size)
    return params
