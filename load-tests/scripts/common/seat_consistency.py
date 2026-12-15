"""PostgreSQL seat-balance invariant verification gate for Phase 2 write benchmarks."""

from __future__ import annotations

import datetime as dt
import os
import re
import subprocess
from pathlib import Path
from typing import Any

from .manifest_builder import sha256_file

DEFAULT_SQL_PATH = Path(__file__).resolve().with_name("seat_consistency.sql")


def parse_inconsistent_trip_count(raw_output: str) -> int:
    """Parses the scalar integer count emitted by psql -t -A -f seat_consistency.sql."""
    lines = [line.strip() for line in (raw_output or "").splitlines() if line.strip()]
    if not lines:
        raise ValueError("Seat consistency query returned empty output")
    last_line = lines[-1]
    if not re.fullmatch(r"\d+", last_line):
        raise ValueError(f"Expected non-negative integer seat balance count, got: {last_line!r}")
    return int(last_line)


def run_seat_consistency_check(
    db_url: str | None = None,
    psql_env: dict[str, str] | None = None,
    output_file: Path | str | None = None,
    sql_path: Path | str | None = None,
) -> dict[str, Any]:
    """Executes the seat consistency SQL invariant against PostgreSQL via psql."""
    resolved_sql = Path(sql_path) if sql_path is not None else DEFAULT_SQL_PATH
    if not resolved_sql.is_file():
        raise FileNotFoundError(f"Seat consistency SQL file not found: {resolved_sql}")

    cmd = ["psql", "-v", "ON_ERROR_STOP=1", "-t", "-A", "-f", str(resolved_sql)]
    if db_url:
        cmd.append(db_url)

    env = os.environ.copy()
    if psql_env:
        env.update(psql_env)

    completed = subprocess.run(
        cmd,
        env=env,
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )
    if completed.returncode != 0:
        raise RuntimeError(
            f"psql seat consistency check failed (exit {completed.returncode}): {completed.stderr.strip()}"
        )

    count = parse_inconsistent_trip_count(completed.stdout)
    passed = count == 0
    sql_sha256 = sha256_file(resolved_sql)

    saved_path: str | None = None
    if output_file is not None:
        target = Path(output_file)
        target.parent.mkdir(parents=True, exist_ok=True)
        report_lines = [
            f"timestamp_utc: {dt.datetime.now(dt.timezone.utc).isoformat()}",
            f"sql_file: {resolved_sql.as_posix()}",
            f"sql_sha256: {sql_sha256}",
            f"Trips with incorrect seat balance: {count}",
            f"status: {'PASS' if passed else 'FAIL'}",
        ]
        target.write_text("\n".join(report_lines) + "\n", encoding="utf-8")
        saved_path = str(target)

    return {
        "trips_with_incorrect_seat_balance": count,
        "passed": passed,
        "sql_file": str(resolved_sql),
        "sql_sha256": sql_sha256,
        "output_file": saved_path,
    }
