"""Warm-up/measure Locust runner and unified final CSV/console statistics parser."""

from __future__ import annotations

import argparse
import csv
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path
from typing import Any, Callable

from .manifest_builder import build_manifest, check_psutil_pin, write_manifest
from .resource_monitor import MultiProcessResourceMonitor, summarize_samples
from .seat_consistency import run_seat_consistency_check

CONSOLE_REQUEST_LINE_RE = re.compile(
    r"^\s*Aggregated\s+(\d+)\s+(\d+)\(\s*([0-9.]+)%\)\s*\|\s*"
    r"([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s*\|\s*"
    r"([0-9.]+)\s+([0-9.]+)\s*$"
)
CONSOLE_PERCENTILE_LINE_RE = re.compile(
    r"^\s*Aggregated\s+"
    r"([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+"
    r"([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+"
    r"([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+(\d+)\s*$"
)

LocustRunnerFn = Callable[[list[str], dict[str, str], Path | None, str], int]
SeatCheckFn = Callable[[Path | None], dict[str, Any]]


def parse_locust_stats_csv(stats_csv_path: Path | str) -> dict[str, Any]:
    """Parses Locust's final *_stats.csv into normalized per-endpoint and Aggregated dicts."""
    path = Path(stats_csv_path)
    if not path.is_file():
        raise FileNotFoundError(f"Locust stats CSV not found: {path}")

    endpoints: list[dict[str, Any]] = []
    aggregated: dict[str, Any] | None = None

    with path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle)
        for row in reader:
            request_count = _to_int(row.get("Request Count"))
            failure_count = _to_int(row.get("Failure Count"))
            error_rate = round((failure_count / request_count) * 100.0, 4) if request_count else 0.0
            entry = {
                "type": (row.get("Type") or "").strip(),
                "name": (row.get("Name") or "").strip(),
                "request_count": request_count,
                "failure_count": failure_count,
                "error_rate_percent": error_rate,
                "rps": round(_to_float(row.get("Requests/s")), 4),
                "failures_per_sec": round(_to_float(row.get("Failures/s")), 4),
                "avg_ms": round(_to_float(row.get("Average Response Time")), 2),
                "min_ms": round(_to_float(row.get("Min Response Time")), 2),
                "max_ms": round(_to_float(row.get("Max Response Time")), 2),
                "p50_ms": round(_to_float(row.get("50%") or row.get("Median Response Time")), 2),
                "p95_ms": round(_to_float(row.get("95%")), 2),
                "p99_ms": round(_to_float(row.get("99%")), 2),
                "p999_ms": round(_to_float(row.get("99.9%")), 2),
            }
            if entry["name"] == "Aggregated":
                aggregated = entry
            else:
                endpoints.append(entry)

    if aggregated is None:
        raise ValueError(f"Missing Aggregated row in Locust stats CSV: {path}")

    return {
        "source_csv": str(path),
        "aggregated": aggregated,
        "endpoints": endpoints,
    }


def parse_locust_console_summary(console_log_path: Path | str) -> dict[str, Any] | None:
    """Extracts the final Aggregated totals and percentiles from a Locust console log."""
    path = Path(console_log_path)
    if not path.is_file():
        return None

    last_req_match: re.Match[str] | None = None
    last_pct_match: re.Match[str] | None = None
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        req_match = CONSOLE_REQUEST_LINE_RE.match(line)
        if req_match:
            last_req_match = req_match
        pct_match = CONSOLE_PERCENTILE_LINE_RE.match(line)
        if pct_match:
            last_pct_match = pct_match

    if last_req_match is None:
        return None

    summary: dict[str, Any] = {
        "request_count": int(last_req_match.group(1)),
        "failure_count": int(last_req_match.group(2)),
        "error_rate_percent": float(last_req_match.group(3)),
        "avg_ms": float(last_req_match.group(4)),
        "min_ms": float(last_req_match.group(5)),
        "max_ms": float(last_req_match.group(6)),
        "p50_ms": float(last_req_match.group(7)),
        "rps": float(last_req_match.group(8)),
        "failures_per_sec": float(last_req_match.group(9)),
    }
    if last_pct_match is not None:
        summary["p50_ms"] = float(last_pct_match.group(1))
        summary["p95_ms"] = float(last_pct_match.group(6))
        summary["p99_ms"] = float(last_pct_match.group(8))
        summary["p999_ms"] = float(last_pct_match.group(9))
    return summary


def verify_csv_console_parity(
    csv_agg: dict[str, Any],
    console_agg: dict[str, Any] | None,
    rps_tolerance: float = 0.05,
) -> dict[str, Any]:
    """Checks that final *_stats.csv matches Locust's final console Aggregated summary."""
    if console_agg is None:
        return {
            "canonical_source": "final_locust_stats_csv",
            "console_available": False,
            "matched": False,
            "request_delta": None,
            "failure_delta": None,
            "rps_delta": None,
        }

    request_delta = int(csv_agg["request_count"]) - int(console_agg["request_count"])
    failure_delta = int(csv_agg["failure_count"]) - int(console_agg["failure_count"])
    rps_delta = round(float(csv_agg["rps"]) - float(console_agg["rps"]), 4)
    matched = (
        request_delta == 0
        and failure_delta == 0
        and abs(rps_delta) <= rps_tolerance
    )
    return {
        "canonical_source": "final_locust_stats_csv",
        "console_available": True,
        "matched": matched,
        "request_delta": request_delta,
        "failure_delta": failure_delta,
        "rps_delta": rps_delta,
        "csv_requests": int(csv_agg["request_count"]),
        "console_requests": int(console_agg["request_count"]),
        "csv_rps": float(csv_agg["rps"]),
        "console_rps": float(console_agg["rps"]),
    }


def build_locust_command(
    *,
    locustfile: Path | str,
    host: str,
    users: int,
    spawn_rate: float,
    run_time_seconds: int,
    stop_timeout_seconds: int = 15,
    csv_prefix: Path | str | None = None,
    extra_args: list[str] | None = None,
) -> list[str]:
    """Builds a headless Locust CLI invocation with clean shutdown wait (--stop-timeout)."""
    cmd = [
        sys.executable,
        "-m",
        "locust",
        "-f",
        str(locustfile),
        "--headless",
        "--host",
        host,
        "-u",
        str(users),
        "-r",
        str(spawn_rate),
        "--run-time",
        f"{run_time_seconds}s",
        "--stop-timeout",
        str(stop_timeout_seconds),
        "--only-summary",
    ]
    if csv_prefix is not None:
        cmd.extend(["--csv", str(csv_prefix), "--csv-full-history"])
    if extra_args:
        cmd.extend(extra_args)
    return cmd


def run_benchmark_step(
    *,
    milestone: str,
    scenario: str,
    run_name: str,
    locustfile: Path | str,
    host: str,
    output_dir: Path | str,
    repo_root: Path | str,
    users: int,
    spawn_rate: float,
    warmup_seconds: int = 20,
    measure_seconds: int = 60,
    stop_timeout_seconds: int = 15,
    cooldown_between_phases_seconds: float = 2.0,
    sample_interval_seconds: float = 1.0,
    java_pid: int | None = None,
    extra_env: dict[str, str] | None = None,
    artifacts: dict[str, Path | str] | None = None,
    requirements_path: Path | str | None = None,
    check_seat_consistency: bool = False,
    db_url: str | None = None,
    psql_env: dict[str, str] | None = None,
    runner_fn: LocustRunnerFn | None = None,
    seat_check_fn: SeatCheckFn | None = None,
) -> dict[str, Any]:
    """Executes warm-up + measured Locust run, samples resources, checks parity & seat invariant."""
    if users <= 0 or spawn_rate <= 0:
        raise ValueError("users and spawn_rate must be positive")
    if warmup_seconds < 0:
        raise ValueError("warmup_seconds must be >= 0")
    if measure_seconds <= 0:
        raise ValueError("measure_seconds must be positive")
    if stop_timeout_seconds < 1:
        raise ValueError("stop_timeout_seconds must be >= 1")

    out_dir = Path(output_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    run_env = os.environ.copy()
    if extra_env:
        run_env.update(extra_env)

    execute = runner_fn if runner_fn is not None else _default_locust_runner
    resources_csv = out_dir / f"{run_name}_resources_raw.csv"
    csv_prefix = out_dir / run_name
    console_log = out_dir / f"{run_name}.console.log"
    stats_csv = out_dir / f"{run_name}_stats.csv"

    initial_phase = "warmup" if warmup_seconds > 0 else "measure"
    monitor = MultiProcessResourceMonitor(
        output_csv=resources_csv,
        interval_seconds=sample_interval_seconds,
        java_pid=java_pid,
        initial_phase=initial_phase,
    )

    monitor.start()
    try:
        if warmup_seconds > 0:
            warmup_cmd = build_locust_command(
                locustfile=locustfile,
                host=host,
                users=users,
                spawn_rate=spawn_rate,
                run_time_seconds=warmup_seconds,
                stop_timeout_seconds=stop_timeout_seconds,
                csv_prefix=None,
            )
            warmup_code = execute(warmup_cmd, run_env, None, "warmup")
            if warmup_code != 0:
                raise RuntimeError(f"Locust warmup failed with exit code {warmup_code}")
            if cooldown_between_phases_seconds > 0:
                time.sleep(cooldown_between_phases_seconds)

        monitor.set_phase("measure")
        monitor.sample_once()

        measure_cmd = build_locust_command(
            locustfile=locustfile,
            host=host,
            users=users,
            spawn_rate=spawn_rate,
            run_time_seconds=measure_seconds,
            stop_timeout_seconds=stop_timeout_seconds,
            csv_prefix=csv_prefix,
        )
        measure_code = execute(measure_cmd, run_env, console_log, "measure")
        if measure_code != 0:
            raise RuntimeError(f"Locust measure failed with exit code {measure_code}")
    finally:
        samples = monitor.stop()

    resource_summary = summarize_samples(samples, phase="measure")
    parsed_stats = parse_locust_stats_csv(stats_csv)
    console_summary = parse_locust_console_summary(console_log)
    parity = verify_csv_console_parity(parsed_stats["aggregated"], console_summary)

    seat_consistency: dict[str, Any] | None = None
    if check_seat_consistency:
        seat_report_path = out_dir / f"{run_name}_seat_consistency.txt"
        if seat_check_fn is not None:
            seat_consistency = seat_check_fn(seat_report_path)
        else:
            seat_consistency = run_seat_consistency_check(
                db_url=db_url,
                psql_env=psql_env,
                output_file=seat_report_path,
            )

    artifact_map: dict[str, Path | str] = {"locustfile": Path(locustfile)}
    if artifacts:
        artifact_map.update(artifacts)

    manifest = build_manifest(
        milestone=milestone,
        scenario=scenario,
        repo_root=repo_root,
        artifacts=artifact_map,
        warmup_seconds=warmup_seconds,
        measure_seconds=measure_seconds,
        virtual_users=users,
        spawn_rate=spawn_rate,
        stats_source=parity["canonical_source"],
        requirements_path=requirements_path,
        resource_summary=resource_summary,
        seat_consistency=seat_consistency,
        extra={
            "run_name": run_name,
            "stop_timeout_seconds": stop_timeout_seconds,
            "csv_console_parity": parity,
        },
    )
    manifest_path = write_manifest(manifest, out_dir / f"{run_name}_manifest.json")

    summary = {
        "milestone": milestone,
        "scenario": scenario,
        "run_name": run_name,
        "users": users,
        "warmup_seconds": warmup_seconds,
        "measure_seconds": measure_seconds,
        "canonical_source": parity["canonical_source"],
        "aggregated": parsed_stats["aggregated"],
        "endpoints": parsed_stats["endpoints"],
        "csv_console_parity": parity,
        "resource_summary": resource_summary,
        "seat_consistency": seat_consistency,
        "files": {
            "stats_csv": str(stats_csv),
            "console_log": str(console_log),
            "resources_raw_csv": str(resources_csv),
            "manifest_json": str(manifest_path),
        },
    }
    summary_path = out_dir / f"{run_name}_summary.json"
    summary_path.write_text(json.dumps(summary, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    summary["files"]["summary_json"] = str(summary_path)
    return summary


def _default_locust_runner(
    cmd: list[str],
    env: dict[str, str],
    console_log_path: Path | None,
    phase_label: str,
) -> int:
    completed = subprocess.run(
        cmd,
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        check=False,
    )
    if console_log_path is not None:
        console_log_path.parent.mkdir(parents=True, exist_ok=True)
        console_log_path.write_text(completed.stdout or "", encoding="utf-8")
    return completed.returncode


def _to_float(raw: Any) -> float:
    if raw is None:
        return 0.0
    text = str(raw).strip()
    if not text or text.upper() == "N/A":
        return 0.0
    return float(text)


def _to_int(raw: Any) -> int:
    return int(round(_to_float(raw)))


def load_cli_config(config_path: Path | str) -> dict[str, Any]:
    """Loads a JSON config dict for benchmark_runner CLI execution."""
    return json.loads(Path(config_path).read_text(encoding="utf-8"))


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description="Execute a single warmup+measure benchmark step.")
    parser.add_argument("--config", required=True, help="Path to JSON file containing run_benchmark_step args")
    args = parser.parse_args(argv)

    cfg = load_cli_config(args.config)
    req_path = cfg.get("requirements_path")
    if req_path:
        pin = check_psutil_pin(req_path)
        if not pin["matched"]:
            raise RuntimeError(f"Subprocess psutil pin mismatch: {pin}")

    summary = run_benchmark_step(**cfg)
    print(json.dumps({
        "run_name": summary["run_name"],
        "rps": summary["aggregated"]["rps"],
        "p95_ms": summary["aggregated"]["p95_ms"],
        "summary_json": summary["files"]["summary_json"],
    }, ensure_ascii=False))


if __name__ == "__main__":
    main()
