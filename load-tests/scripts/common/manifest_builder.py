"""Manifest, Git metadata, runtime version, and SHA-256 artifact builder for Phase 2 benchmarks."""

from __future__ import annotations

import datetime as dt
import hashlib
import json
import os
import platform
import re
import subprocess
import sys
from pathlib import Path
from typing import Any

import psutil

from .resource_monitor import MIB


def sha256_file(path: Path | str) -> str:
    """Computes the lowercase SHA-256 hex digest of a file."""
    target = Path(path)
    digest = hashlib.sha256()
    with target.open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def parse_pinned_package(requirements_path: Path | str, package_name: str) -> str | None:
    """Extracts an exact == version pin for package_name from requirements.txt."""
    path = Path(requirements_path)
    if not path.is_file():
        return None
    pattern = re.compile(
        rf"^\s*{re.escape(package_name)}\s*==\s*([A-Za-z0-9._+-]+)",
        re.IGNORECASE,
    )
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.split("#", 1)[0].strip()
        if not stripped:
            continue
        match = pattern.match(stripped)
        if match:
            return match.group(1)
    return None


def check_psutil_pin(requirements_path: Path | str) -> dict[str, Any]:
    """Verifies whether runtime psutil.__version__ matches the pinned version."""
    expected = parse_pinned_package(requirements_path, "psutil")
    actual = psutil.__version__
    return {
        "expected_version": expected,
        "actual_version": actual,
        "matched": expected == actual if expected is not None else False,
    }


def collect_git_metadata(repo_root: Path | str) -> dict[str, Any]:
    """Collects Git commit hash, branch, and working-tree cleanliness safely."""
    root = Path(repo_root)
    commit = _run_command(["git", "rev-parse", "HEAD"], cwd=root)
    short_commit = _run_command(["git", "rev-parse", "--short", "HEAD"], cwd=root)
    branch = _run_command(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=root)
    porcelain = _run_command(["git", "status", "--porcelain"], cwd=root)

    if commit is None:
        return {
            "commit": "unknown",
            "short_commit": "unknown",
            "branch": "unknown",
            "dirty": None,
        }

    return {
        "commit": commit,
        "short_commit": short_commit or commit[:7],
        "branch": branch or "unknown",
        "dirty": bool(porcelain) if porcelain is not None else None,
    }


def collect_runtime_versions(requirements_path: Path | str | None = None) -> dict[str, Any]:
    """Collects exact versions of Python, psutil, Locust, Java, PostgreSQL, and Redis."""
    versions: dict[str, Any] = {
        "python_version": sys.version.split()[0],
        "psutil_version": psutil.__version__,
        "locust_version": _detect_locust_version(),
        "java_version": _run_first_line(["java", "-version"], use_stderr=True) or "unavailable",
        "postgres_client_version": _run_first_line(["psql", "--version"]) or "unavailable",
        "redis_server_version": _run_first_line(["redis-server", "--version"]) or "unavailable",
    }
    if requirements_path is not None:
        versions["psutil_pin"] = check_psutil_pin(requirements_path)
    return versions


def collect_hardware_profile() -> dict[str, Any]:
    """Collects fixed hardware attributes (CPU model, core counts, total RAM)."""
    vm = psutil.virtual_memory()
    return {
        "platform": platform.platform(),
        "cpu_model": _detect_cpu_model(),
        "logical_cpus": os.cpu_count() or 0,
        "physical_cpus": psutil.cpu_count(logical=False) or 0,
        "ram_total_mib": round(vm.total / MIB, 2),
        "ram_total_gb": round(vm.total / (1024.0 ** 3), 2),
    }


def hash_artifacts(
    artifacts: dict[str, Path | str],
    base_dir: Path | str | None = None,
) -> dict[str, dict[str, Any]]:
    """Computes SHA-256 and byte sizes for JAR, seed SQL, and benchmark scripts."""
    base = Path(base_dir).resolve() if base_dir is not None else None
    result: dict[str, dict[str, Any]] = {}
    for label, raw_path in artifacts.items():
        path = Path(raw_path)
        if not path.is_file():
            result[label] = {
                "filename": path.name,
                "path": str(path),
                "exists": False,
                "size_bytes": None,
                "sha256": None,
            }
            continue

        resolved = path.resolve()
        display_path = str(resolved)
        if base is not None:
            try:
                display_path = resolved.relative_to(base).as_posix()
            except ValueError:
                display_path = str(resolved)

        result[label] = {
            "filename": path.name,
            "path": display_path,
            "exists": True,
            "size_bytes": path.stat().st_size,
            "sha256": sha256_file(path),
        }
    return result


def build_manifest(
    *,
    milestone: str,
    scenario: str,
    repo_root: Path | str,
    artifacts: dict[str, Path | str],
    warmup_seconds: int,
    measure_seconds: int,
    virtual_users: int,
    spawn_rate: float,
    stats_source: str = "final_locust_stats_csv",
    requirements_path: Path | str | None = None,
    resource_summary: dict[str, Any] | None = None,
    seat_consistency: dict[str, Any] | None = None,
    extra: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Builds a reproducible JSON manifest tying benchmark results to commit and file hashes."""
    manifest: dict[str, Any] = {
        "schema_version": "phase2-v1",
        "timestamp_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "milestone": milestone,
        "scenario": scenario,
        "git": collect_git_metadata(repo_root),
        "runtime_versions": collect_runtime_versions(requirements_path),
        "hardware": collect_hardware_profile(),
        "execution": {
            "warmup_seconds": warmup_seconds,
            "measure_seconds": measure_seconds,
            "virtual_users": virtual_users,
            "spawn_rate": spawn_rate,
            "stats_source": stats_source,
        },
        "artifacts": hash_artifacts(artifacts, base_dir=repo_root),
    }
    if resource_summary is not None:
        manifest["resource_summary"] = resource_summary
    if seat_consistency is not None:
        manifest["seat_consistency"] = seat_consistency
    if extra:
        manifest["extra"] = extra
    return manifest


def write_manifest(manifest: dict[str, Any], output_path: Path | str) -> Path:
    """Writes manifest JSON cleanly with UTF-8 encoding."""
    target = Path(output_path)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return target


def _detect_locust_version() -> str:
    try:
        import locust

        return str(locust.__version__)
    except Exception:
        return _run_first_line(["locust", "--version"]) or "unavailable"


def _detect_cpu_model() -> str:
    cpuinfo = Path("/proc/cpuinfo")
    if cpuinfo.is_file():
        for line in cpuinfo.read_text(encoding="utf-8", errors="ignore").splitlines():
            if line.lower().startswith("model name"):
                _, _, value = line.partition(":")
                if value.strip():
                    return value.strip()
    return platform.processor() or platform.machine() or "unknown"


def _run_command(args: list[str], cwd: Path | None = None) -> str | None:
    try:
        completed = subprocess.run(
            args,
            cwd=str(cwd) if cwd is not None else None,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if completed.returncode != 0:
            return None
        return completed.stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return None


def _run_first_line(args: list[str], use_stderr: bool = False) -> str | None:
    try:
        completed = subprocess.run(
            args,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        output = (completed.stderr if use_stderr else completed.stdout) or completed.stdout or completed.stderr
        lines = [line.strip() for line in output.splitlines() if line.strip()]
        return lines[0] if lines else None
    except (OSError, subprocess.SubprocessError):
        return None
