"""Multi-process CPU and RAM (MiB) resource monitor for Java, PostgreSQL, Redis, and Locust."""

from __future__ import annotations

import csv
import datetime as dt
import threading
import time
from pathlib import Path
from typing import Any, Iterable

import psutil

MIB = 1024.0 * 1024.0
PROCESS_GROUPS = ("java", "postgres", "redis", "locust")
STACK_GROUPS = ("java", "postgres", "redis")

CSV_FIELDNAMES = [
    "timestamp_utc",
    "elapsed_seconds",
    "phase",
    "java_pids",
    "java_cpu_percent",
    "java_ram_mib",
    "postgres_pids",
    "postgres_cpu_percent",
    "postgres_ram_mib",
    "redis_pids",
    "redis_cpu_percent",
    "redis_ram_mib",
    "locust_pids",
    "locust_cpu_percent",
    "locust_ram_mib",
    "total_stack_cpu_percent",
    "total_stack_ram_mib",
    "host_cpu_percent",
    "host_ram_used_mib",
    "host_ram_total_mib",
]


def classify_process(
    name: str,
    cmdline: Iterable[str] | None,
    java_pid: int | None = None,
    pid: int | None = None,
) -> str | None:
    """Classifies a process into java, postgres, redis, locust, or None."""
    if java_pid is not None and pid == java_pid:
        return "java"

    proc_name = (name or "").strip().lower()
    args = [str(part).strip() for part in (cmdline or ()) if str(part).strip()]
    exe_name = Path(args[0]).name.lower() if args else ""
    joined_cmd = " ".join(part.lower() for part in args)

    if java_pid is None and (proc_name.startswith("java") or exe_name.startswith("java")):
        if (
            "busbooking" in joined_cmd
            or ".jar" in joined_cmd
            or "com.example.busbooking" in joined_cmd
        ):
            return "java"

    if (
        proc_name in {"postgres", "postgres.exe", "postmaster"}
        or exe_name in {"postgres", "postgres.exe", "postmaster"}
        or proc_name.startswith("postgres:")
    ):
        return "postgres"

    if proc_name.startswith("redis-server") or exe_name.startswith("redis-server"):
        return "redis"

    if proc_name.startswith("locust") or exe_name.startswith("locust"):
        return "locust"

    if proc_name.startswith("python") or exe_name.startswith("python"):
        for idx, token in enumerate(args):
            lower_tok = token.lower()
            base = Path(lower_tok).name
            if base in {"locust", "locust.exe"} or base.endswith("_locust.py"):
                return "locust"
            if base.startswith("scenario_") and base.endswith(".py"):
                return "locust"
            if idx > 0 and args[idx - 1] == "-m" and lower_tok == "locust":
                return "locust"

    return None


class MultiProcessResourceMonitor:
    """Samples per-second CPU% and RSS MiB for Java, PostgreSQL, Redis, Locust, and host."""

    def __init__(
        self,
        output_csv: Path | str,
        interval_seconds: float = 1.0,
        java_pid: int | None = None,
        initial_phase: str = "warmup",
    ) -> None:
        self.output_csv = Path(output_csv)
        self.interval_seconds = max(0.05, float(interval_seconds))
        self.java_pid = java_pid
        self._phase = initial_phase
        self._lock = threading.Lock()
        self._stop_event = threading.Event()
        self._thread: threading.Thread | None = None
        self._tracked: dict[int, tuple[str, psutil.Process]] = {}
        self._samples: list[dict[str, Any]] = []
        self._csv_file: Any = None
        self._csv_writer: csv.DictWriter[str] | None = None
        self._start_monotonic: float = 0.0

    @property
    def phase(self) -> str:
        with self._lock:
            return self._phase

    def set_phase(self, phase: str) -> None:
        """Switches the active measurement phase label (e.g., warmup -> measure)."""
        with self._lock:
            self._phase = phase

    def __enter__(self) -> MultiProcessResourceMonitor:
        self.start()
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        self.stop()

    def start(self) -> None:
        """Primes CPU counters, opens resources_raw.csv, and starts background sampling."""
        self.output_csv.parent.mkdir(parents=True, exist_ok=True)
        psutil.cpu_percent(interval=None)
        self._prime_processes()
        self._start_monotonic = time.monotonic()
        self._stop_event.clear()

        self._csv_file = self.output_csv.open("w", encoding="utf-8", newline="")
        self._csv_writer = csv.DictWriter(self._csv_file, fieldnames=CSV_FIELDNAMES)
        self._csv_writer.writeheader()
        self._csv_file.flush()

        self._thread = threading.Thread(
            target=self._run_loop,
            name="busbooking-resource-monitor",
            daemon=True,
        )
        self._thread.start()

    def stop(self) -> list[dict[str, Any]]:
        """Stops sampling cleanly, closes CSV, and returns all recorded rows."""
        self._stop_event.set()
        if self._thread is not None:
            self._thread.join(timeout=max(2.0, self.interval_seconds * 3.0))
            self._thread = None

        with self._lock:
            if self._csv_file is not None:
                self._csv_file.flush()
                self._csv_file.close()
                self._csv_file = None
                self._csv_writer = None
            return list(self._samples)

    def sample_once(self, elapsed_seconds: float | None = None) -> dict[str, Any]:
        """Captures one multi-process resource sample and appends it to CSV if started."""
        elapsed = (
            max(0.0, time.monotonic() - self._start_monotonic)
            if elapsed_seconds is None
            else float(elapsed_seconds)
        )
        group_pids: dict[str, list[int]] = {g: [] for g in PROCESS_GROUPS}
        group_cpu: dict[str, float] = {g: 0.0 for g in PROCESS_GROUPS}
        group_ram: dict[str, float] = {g: 0.0 for g in PROCESS_GROUPS}

        seen_pids: set[int] = set()
        for proc in psutil.process_iter(["pid", "name", "cmdline"]):
            try:
                info = proc.info
                pid = int(info["pid"])
                group = classify_process(
                    info.get("name") or "",
                    info.get("cmdline") or (),
                    java_pid=self.java_pid,
                    pid=pid,
                )
            except (psutil.NoSuchProcess, psutil.AccessDenied, psutil.ZombieProcess):
                continue

            if group is None:
                continue

            seen_pids.add(pid)
            tracked = self._tracked.get(pid)
            if tracked is None or tracked[0] != group:
                try:
                    proc.cpu_percent(interval=None)
                    rss_bytes = proc.memory_info().rss
                except (psutil.NoSuchProcess, psutil.AccessDenied, psutil.ZombieProcess):
                    continue
                self._tracked[pid] = (group, proc)
                cpu_pct = 0.0
            else:
                tracked_proc = tracked[1]
                try:
                    cpu_pct = float(tracked_proc.cpu_percent(interval=None))
                    rss_bytes = tracked_proc.memory_info().rss
                except (psutil.NoSuchProcess, psutil.AccessDenied, psutil.ZombieProcess):
                    self._tracked.pop(pid, None)
                    continue

            group_pids[group].append(pid)
            group_cpu[group] += cpu_pct
            group_ram[group] += rss_bytes / MIB

        stale_pids = [pid for pid in self._tracked if pid not in seen_pids]
        for pid in stale_pids:
            self._tracked.pop(pid, None)

        host_cpu = float(psutil.cpu_percent(interval=None))
        vm = psutil.virtual_memory()

        total_stack_cpu = sum(group_cpu[g] for g in STACK_GROUPS)
        total_stack_ram = sum(group_ram[g] for g in STACK_GROUPS)

        with self._lock:
            current_phase = self._phase
            row: dict[str, Any] = {
                "timestamp_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
                "elapsed_seconds": round(elapsed, 2),
                "phase": current_phase,
                "java_pids": ";".join(str(p) for p in sorted(group_pids["java"])),
                "java_cpu_percent": round(group_cpu["java"], 2),
                "java_ram_mib": round(group_ram["java"], 2),
                "postgres_pids": ";".join(str(p) for p in sorted(group_pids["postgres"])),
                "postgres_cpu_percent": round(group_cpu["postgres"], 2),
                "postgres_ram_mib": round(group_ram["postgres"], 2),
                "redis_pids": ";".join(str(p) for p in sorted(group_pids["redis"])),
                "redis_cpu_percent": round(group_cpu["redis"], 2),
                "redis_ram_mib": round(group_ram["redis"], 2),
                "locust_pids": ";".join(str(p) for p in sorted(group_pids["locust"])),
                "locust_cpu_percent": round(group_cpu["locust"], 2),
                "locust_ram_mib": round(group_ram["locust"], 2),
                "total_stack_cpu_percent": round(total_stack_cpu, 2),
                "total_stack_ram_mib": round(total_stack_ram, 2),
                "host_cpu_percent": round(host_cpu, 2),
                "host_ram_used_mib": round(vm.used / MIB, 2),
                "host_ram_total_mib": round(vm.total / MIB, 2),
            }
            self._samples.append(row)
            if self._csv_writer is not None and self._csv_file is not None:
                self._csv_writer.writerow(row)
                self._csv_file.flush()
            return row

    def _prime_processes(self) -> None:
        for proc in psutil.process_iter(["pid", "name", "cmdline"]):
            try:
                info = proc.info
                pid = int(info["pid"])
                group = classify_process(
                    info.get("name") or "",
                    info.get("cmdline") or (),
                    java_pid=self.java_pid,
                    pid=pid,
                )
                if group is not None:
                    proc.cpu_percent(interval=None)
                    self._tracked[pid] = (group, proc)
            except (psutil.NoSuchProcess, psutil.AccessDenied, psutil.ZombieProcess):
                continue

    def _run_loop(self) -> None:
        while not self._stop_event.wait(self.interval_seconds):
            self.sample_once()


def summarize_samples(
    samples: list[dict[str, Any]],
    phase: str = "measure",
) -> dict[str, Any]:
    """Computes avg/max CPU% and MiB RAM aggregates over samples of a single phase."""
    filtered = [row for row in samples if row.get("phase") == phase]
    if not filtered:
        return {
            "phase": phase,
            "sample_count": 0,
            "ram_unit": "MiB",
            "groups": {},
        }

    groups_summary: dict[str, dict[str, float]] = {}
    for group in (*PROCESS_GROUPS, "total_stack"):
        cpu_vals = [float(row.get(f"{group}_cpu_percent", 0.0)) for row in filtered]
        ram_vals = [float(row.get(f"{group}_ram_mib", 0.0)) for row in filtered]
        groups_summary[group] = {
            "avg_cpu_percent": round(sum(cpu_vals) / len(cpu_vals), 2),
            "max_cpu_percent": round(max(cpu_vals), 2),
            "avg_ram_mib": round(sum(ram_vals) / len(ram_vals), 2),
            "max_ram_mib": round(max(ram_vals), 2),
        }

    host_cpus = [float(row.get("host_cpu_percent", 0.0)) for row in filtered]
    host_rams = [float(row.get("host_ram_used_mib", 0.0)) for row in filtered]
    return {
        "phase": phase,
        "sample_count": len(filtered),
        "ram_unit": "MiB",
        "groups": groups_summary,
        "host": {
            "avg_cpu_percent": round(sum(host_cpus) / len(host_cpus), 2),
            "max_cpu_percent": round(max(host_cpus), 2),
            "max_ram_used_mib": round(max(host_rams), 2),
        },
    }


def load_samples_csv(csv_path: Path | str) -> list[dict[str, Any]]:
    """Loads resources_raw.csv back into typed dictionaries."""
    path = Path(csv_path)
    float_keys = {
        key
        for key in CSV_FIELDNAMES
        if key.endswith("_percent") or key.endswith("_mib") or key == "elapsed_seconds"
    }
    rows: list[dict[str, Any]] = []
    with path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle)
        for raw_row in reader:
            typed_row: dict[str, Any] = dict(raw_row)
            for key in float_keys:
                if key in typed_row and typed_row[key] != "":
                    typed_row[key] = float(typed_row[key])
            rows.append(typed_row)
    return rows
