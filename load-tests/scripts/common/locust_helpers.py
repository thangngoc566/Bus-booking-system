"""Shared environment parsing and API response helpers for Phase 2 Locust scenarios."""

from __future__ import annotations

import json
import os
import threading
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


def parse_env_str_list(var_name: str, default: list[str] | None = None) -> list[str]:
    """Parses string tokens from <var_name>_FILE (JSON or lines), inline JSON/CSV, or default."""
    file_path = os.environ.get(f"{var_name}_FILE")
    if file_path and file_path.strip():
        content = Path(file_path.strip()).read_text(encoding="utf-8").strip()
        if not content:
            return []
        if content.startswith("["):
            return [str(item).strip() for item in json.loads(content) if str(item).strip()]
        return [line.strip() for line in content.splitlines() if line.strip()]

    raw = os.environ.get(var_name)
    if raw is None or not raw.strip():
        return list(default) if default is not None else []

    stripped = raw.strip()
    if stripped.startswith("["):
        return [str(item).strip() for item in json.loads(stripped) if str(item).strip()]
    return [part.strip() for part in stripped.split(",") if part.strip()]


class TokenPool:
    """Thread-safe round-robin pool assigning distinct USER JWTs to virtual users."""

    def __init__(self, tokens: list[str]) -> None:
        self._tokens = [str(token).strip() for token in tokens if str(token).strip()]
        self._lock = threading.Lock()
        self._index = 0

    @classmethod
    def from_env(
        cls,
        tokens_var: str = "BUSBOOKING_USER_TOKENS",
        fallback_var: str = "BUSBOOKING_TEST_JWT",
    ) -> TokenPool:
        """Builds a TokenPool from a multi-token env var/file, falling back to a single JWT."""
        tokens = parse_env_str_list(tokens_var)
        if not tokens and fallback_var:
            fallback = os.environ.get(fallback_var, "").strip()
            if fallback:
                tokens = [fallback]
        return cls(tokens)

    def __len__(self) -> int:
        return len(self._tokens)

    def acquire(self) -> tuple[int, str]:
        """Returns (1-based user_index, jwt_token) in round-robin order."""
        with self._lock:
            if not self._tokens:
                raise RuntimeError(
                    "No user JWT tokens configured (set BUSBOOKING_USER_TOKENS or BUSBOOKING_TEST_JWT)"
                )
            slot = self._index % len(self._tokens)
            self._index += 1
            return slot + 1, self._tokens[slot]


class OutcomeCounter:
    """Thread-safe business outcome counter for contention, idempotency, and rate-limit runs."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._counts: dict[str, int] = {}

    def inc(self, key: str, delta: int = 1) -> int:
        """Increments key by delta and returns the updated total."""
        with self._lock:
            updated = self._counts.get(key, 0) + int(delta)
            self._counts[key] = updated
            return updated

    def snapshot(self) -> dict[str, int]:
        """Returns a shallow sorted copy of recorded counts."""
        with self._lock:
            return {k: self._counts[k] for k in sorted(self._counts)}

    def reset(self) -> None:
        """Clears all recorded counts."""
        with self._lock:
            self._counts.clear()

    def write_json(self, output_path: Path | str) -> Path:
        """Persists recorded outcome counts as UTF-8 JSON."""
        target = Path(output_path)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(json.dumps(self.snapshot(), indent=2) + "\n", encoding="utf-8")
        return target
