"""Markdown comparison report compiler for Phase 2 Kaggle CPU 3-milestone benchmarks."""

from __future__ import annotations

import argparse
import json
from pathlib import Path
from typing import Any

from .chart_generator import MILESTONE_ORDER, generate_comparison_charts, load_milestone_summaries


def _fmt_num(value: Any, decimals: int = 2) -> str:
    if value is None:
        return "Pending"
    if isinstance(value, bool):
        return "PASS" if value else "FAIL"
    if isinstance(value, int):
        return f"{value:,}"
    if isinstance(value, float):
        return f"{value:,.{decimals}f}"
    return str(value)


def _speedup(before: float | None, after: float | None) -> str:
    if not before or not after or before <= 0 or after <= 0:
        return "N/A"
    return f"{after / before:.2f}x"


def _reduction_pct(before: float | None, after: float | None) -> str:
    if before is None or after is None or before <= 0:
        return "N/A"
    pct = ((before - after) / before) * 100.0
    sign = "-" if pct >= 0 else "+"
    return f"{sign}{abs(pct):.1f}%"


def _extract_stack_metrics(summary: dict[str, Any] | None) -> dict[str, Any]:
    if not summary:
        return {
            "requests": None,
            "failures": None,
            "rps": None,
            "avg_ms": None,
            "p95_ms": None,
            "p99_ms": None,
            "java_cpu": None,
            "pg_cpu": None,
            "redis_cpu": None,
            "stack_ram_mib": None,
            "inconsistent": None,
            "parity": None,
        }
    agg = summary.get("aggregated") or {}
    res_summary = summary.get("resource_summary") or {}
    groups = res_summary.get("groups") or res_summary.get("processes") or {}
    java = groups.get("java") or {}
    pg = groups.get("postgres") or {}
    redis = groups.get("redis") or {}
    total_stack = groups.get("total_stack") or {}

    def _cpu(entry: dict[str, Any]) -> Any:
        val = entry.get("avg_cpu_percent")
        return val if val is not None else entry.get("cpu_avg_percent")

    def _ram(entry: dict[str, Any]) -> Any:
        val = entry.get("max_ram_mib")
        return val if val is not None else entry.get("rss_max_mib")

    if _ram(total_stack) is not None:
        stack_ram_mib = round(float(_ram(total_stack)), 2)
    else:
        ram_parts = [float(_ram(p)) for p in (java, pg, redis) if _ram(p) is not None]
        stack_ram_mib = round(sum(ram_parts), 2) if ram_parts else None

    seat = summary.get("seat_consistency")
    if isinstance(seat, dict):
        inconsistent = seat.get("trips_with_incorrect_seat_balance")
        if inconsistent is None:
            inconsistent = seat.get("inconsistent_trip_count")
    else:
        inconsistent = None
    parity = (summary.get("csv_console_parity") or {}).get("matched")
    return {
        "requests": agg.get("request_count"),
        "failures": agg.get("failure_count"),
        "rps": agg.get("rps"),
        "avg_ms": agg.get("avg_ms"),
        "p95_ms": agg.get("p95_ms"),
        "p99_ms": agg.get("p99_ms"),
        "java_cpu": _cpu(java),
        "pg_cpu": _cpu(pg),
        "redis_cpu": _cpu(redis),
        "stack_ram_mib": stack_ram_mib,
        "inconsistent": inconsistent,
        "parity": parity,
    }


def compile_markdown_report(
    results_root: Path | str,
    output_path: Path | str | None = None,
    charts_rel_dir: str = "charts",
) -> str:
    """Compiles a Before/After M0 -> M1 -> M2 Markdown comparison report from summary JSON files."""
    root = Path(results_root)
    summaries = load_milestone_summaries(root)
    run_names: list[str] = []
    for milestone in MILESTONE_ORDER:
        for run_name in sorted(summaries.get(milestone, {})):
            if run_name not in run_names:
                run_names.append(run_name)

    lines: list[str] = [
        "# Phase 2 Load Test Comparison Report (M0 -> M1 -> M2)",
        "",
        "Generated from canonical `final_locust_stats_csv` run summaries (`*_summary.json`) and process monitors.",
        "",
        "## 1. Per-Run Throughput, Latency, Resource & Seat Consistency Matrix",
        "",
        "| Run | Milestone | Requests | Failures | RPS | Avg (ms) | p95 (ms) | p99 (ms) | Java CPU (%) | PG CPU (%) | Redis CPU (%) | Stack Peak RAM (MiB) | CSV=Console | Inconsistent Trips |",
        "|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|:---:|---:|",
    ]

    for run_name in run_names:
        for milestone in MILESTONE_ORDER:
            summary = summaries.get(milestone, {}).get(run_name)
            m = _extract_stack_metrics(summary)
            lines.append(
                f"| `{run_name}` | `{milestone.upper()}` "
                f"| {_fmt_num(m['requests'], 0)} | {_fmt_num(m['failures'], 0)} "
                f"| {_fmt_num(m['rps'])} | {_fmt_num(m['avg_ms'])} | {_fmt_num(m['p95_ms'])} | {_fmt_num(m['p99_ms'])} "
                f"| {_fmt_num(m['java_cpu'])} | {_fmt_num(m['pg_cpu'])} | {_fmt_num(m['redis_cpu'])} "
                f"| {_fmt_num(m['stack_ram_mib'])} | {_fmt_num(m['parity'])} | {_fmt_num(m['inconsistent'], 0)} |"
            )

    lines.extend([
        "",
        "## 2. Delta Summary (M0 -> M1 DB/SQL vs M1 -> M2 +Redis vs M0 -> M2 Overall)",
        "",
        "| Run | M0 RPS | M1 RPS | M2 RPS | M0->M1 Gain | M1->M2 Gain | M0->M2 Gain | M0 p95 (ms) | M2 p95 (ms) | p95 Delta |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|",
    ])

    for run_name in run_names:
        m0 = _extract_stack_metrics(summaries.get("m0", {}).get(run_name))
        m1 = _extract_stack_metrics(summaries.get("m1", {}).get(run_name))
        m2 = _extract_stack_metrics(summaries.get("m2", {}).get(run_name))
        lines.append(
            f"| `{run_name}` | {_fmt_num(m0['rps'])} | {_fmt_num(m1['rps'])} | {_fmt_num(m2['rps'])} "
            f"| {_speedup(m0['rps'], m1['rps'])} | {_speedup(m1['rps'], m2['rps'])} | {_speedup(m0['rps'], m2['rps'])} "
            f"| {_fmt_num(m0['p95_ms'])} | {_fmt_num(m2['p95_ms'])} | {_reduction_pct(m0['p95_ms'], m2['p95_ms'])} |"
        )

    m2_runs = summaries.get("m2", {})
    cache_rows: list[str] = []
    for run_name, run_data in sorted(m2_runs.items()):
        prom = run_data.get("prometheus") or {}
        if not prom.get("available"):
            continue
        caches = (prom.get("metrics") or {}).get("cache") or {}
        for cache_name, stats in sorted(caches.items()):
            cache_rows.append(
                f"| `{run_name}` | `{cache_name}` | {_fmt_num(stats.get('hits'), 0)} "
                f"| {_fmt_num(stats.get('misses'), 0)} | {float(stats.get('hit_ratio') or 0.0) * 100:.2f}% "
                f"| {_fmt_num(stats.get('evictions'), 0)} | {_fmt_num(stats.get('fallbacks'), 0)} |"
            )

    if cache_rows:
        lines.extend([
            "",
            "## 3. M2 Redis Cache Hit Ratio (`/actuator/prometheus`)",
            "",
            "| Run | Cache Namespace | Hits | Misses | Hit Ratio | Evictions | Fallbacks |",
            "|---|---|---:|---:|---:|---:|---:|",
            *cache_rows,
        ])

    outcome_rows: list[str] = []
    for milestone in MILESTONE_ORDER:
        for run_name, run_data in sorted(summaries.get(milestone, {}).items()):
            outcomes = run_data.get("outcomes")
            if isinstance(outcomes, dict) and outcomes:
                formatted = ", ".join(f"{k}={v}" for k, v in sorted(outcomes.items()))
                outcome_rows.append(f"| `{milestone.upper()}` | `{run_name}` | `{formatted}` |")

    if outcome_rows:
        lines.extend([
            "",
            "## 4. Contention, Idempotency & Rate-Limit Outcomes",
            "",
            "| Milestone | Run | Outcome Breakdown |",
            "|---|---|---|",
            *outcome_rows,
        ])

    manifest_rows: list[str] = []
    if manifest_rows is not None:
        pass
    for milestone in MILESTONE_ORDER:
        m_dir = root / milestone
        if not m_dir.is_dir():
            continue
        for manifest_path in sorted(m_dir.rglob("*_manifest.json")):
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            git_info = manifest.get("git") or {}
            runtime = manifest.get("runtime_versions") or manifest.get("runtime") or {}
            execution = manifest.get("execution") or {}
            stats_src = execution.get("stats_source") or manifest.get("stats_source", "unknown")
            manifest_rows.append(
                f"| `{milestone.upper()}` | `{manifest_path.stem.replace('_manifest', '')}` "
                f"| `{git_info.get('commit', 'unknown')}` | `{runtime.get('psutil_version', 'unknown')}` "
                f"| `{stats_src}` |"
            )

    if manifest_rows:
        lines.extend([
            "",
            "## 5. Run Provenance (`*_manifest.json`)",
            "",
            "| Milestone | Run | Git Commit | `psutil` Version | Canonical Stats Source |",
            "|---|---|---|---|---|",
            *manifest_rows,
        ])

    lines.extend([
        "",
        "## 6. Charts",
        "",
        f"![Throughput Comparison]({charts_rel_dir}/throughput_comparison.png)",
        f"![p95 Latency Comparison]({charts_rel_dir}/latency_p95_comparison.png)",
        f"![Resource CPU & RAM Comparison]({charts_rel_dir}/resource_cpu_ram_comparison.png)",
    ])
    if cache_rows:
        lines.append(f"![M2 Cache Hit Ratio]({charts_rel_dir}/cache_hit_ratio_m2.png)")

    report = "\n".join(lines) + "\n"
    if output_path is not None:
        target = Path(output_path)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(report, encoding="utf-8")
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description="Compile M0/M1/M2 benchmark Markdown report.")
    parser.add_argument("--results-dir", required=True, help="Root folder containing m0/, m1/, m2/ results")
    parser.add_argument("--output", required=True, help="Output Markdown report path")
    parser.add_argument("--generate-charts", action="store_true", help="Also generate PNG charts")
    args = parser.parse_args()

    out_path = Path(args.output)
    if args.generate_charts:
        summaries = load_milestone_summaries(args.results_dir)
        generate_comparison_charts(summaries, out_path.parent / "charts")

    compile_markdown_report(args.results_dir, out_path, charts_rel_dir="charts")
    print(f"Compiled comparison report: {out_path}")


if __name__ == "__main__":
    main()
