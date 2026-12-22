"""Headless comparison chart generator for Phase 2 M0/M1/M2 load-test results."""

from __future__ import annotations

import argparse
import json
from pathlib import Path
from typing import Any

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

MILESTONE_ORDER = ("m0", "m1", "m2")
MILESTONE_LABELS = {
    "m0": "M0 (Phase 1 Baseline)",
    "m1": "M1 (Member A: DB/SQL)",
    "m2": "M2 (A + B: +Redis Cache)",
}
MILESTONE_COLORS = {
    "m0": "#64748b",
    "m1": "#2563eb",
    "m2": "#059669",
}


def load_milestone_summaries(results_root: Path | str) -> dict[str, dict[str, dict[str, Any]]]:
    """Loads *_summary.json (+ optional *_outcomes.json / *_prometheus.json) per m0/m1/m2 dir."""
    root = Path(results_root)
    loaded: dict[str, dict[str, dict[str, Any]]] = {}
    if not root.exists():
        return loaded

    for milestone in MILESTONE_ORDER:
        m_dir = root / milestone
        if not m_dir.is_dir():
            continue
        runs: dict[str, dict[str, Any]] = {}
        for summary_path in sorted(m_dir.rglob("*_summary.json")):
            data = json.loads(summary_path.read_text(encoding="utf-8"))
            run_name = str(data.get("run_name") or summary_path.stem.replace("_summary", ""))
            entry = dict(data)
            outcomes_path = summary_path.with_name(f"{run_name}_outcomes.json")
            if outcomes_path.is_file():
                entry["outcomes"] = json.loads(outcomes_path.read_text(encoding="utf-8"))
            prom_path = summary_path.with_name(f"{run_name}_prometheus.json")
            if prom_path.is_file():
                entry["prometheus"] = json.loads(prom_path.read_text(encoding="utf-8"))
            runs[run_name] = entry
        if runs:
            loaded[milestone] = runs
    return loaded


def _ordered_runs(summaries: dict[str, dict[str, dict[str, Any]]]) -> list[str]:
    seen: list[str] = []
    for milestone in MILESTONE_ORDER:
        for run_name in sorted(summaries.get(milestone, {})):
            if run_name not in seen:
                seen.append(run_name)
    return seen


def _grouped_bar_chart(
    *,
    summaries: dict[str, dict[str, dict[str, Any]]],
    run_names: list[str],
    metric_fn: Any,
    ylabel: str,
    title: str,
    output_path: Path,
    annotate_p99: bool = False,
    log_scale: bool = False,
) -> Path:
    present_milestones = [m for m in MILESTONE_ORDER if m in summaries]
    width = 0.72 / max(1, len(present_milestones))
    x_positions = list(range(len(run_names)))

    fig, ax = plt.subplots(figsize=(max(9.5, len(run_names) * 1.55), 5.4))
    for idx, milestone in enumerate(present_milestones):
        offsets = [x + (idx - (len(present_milestones) - 1) / 2.0) * width for x in x_positions]
        values = [metric_fn(summaries[milestone].get(run, {})) for run in run_names]
        bars = ax.bar(
            offsets,
            values,
            width=width * 0.90,
            label=MILESTONE_LABELS.get(milestone, milestone.upper()),
            color=MILESTONE_COLORS.get(milestone, "#334155"),
        )
        for bar, val, run in zip(bars, values, run_names):
            if val <= 0:
                continue
            label_text = f"{val:.0f}" if (log_scale or val >= 100) else f"{val:.1f}"
            if annotate_p99:
                p99 = (summaries[milestone].get(run, {}).get("aggregated") or {}).get("p99_ms")
                if isinstance(p99, (int, float)) and p99 > 0:
                    label_text = f"{val:.0f}\n(p99:{p99:.0f})"
            ax.text(
                bar.get_x() + bar.get_width() / 2.0,
                bar.get_height() * (1.06 if log_scale else 1.01),
                label_text,
                ha="center",
                va="bottom",
                fontsize=7.2,
                rotation=35 if log_scale else 0,
            )

    if log_scale:
        ax.set_yscale("log")
        ax.set_ylim(bottom=1.0, top=max(10.0, ax.get_ylim()[1] * 2.2))

    ax.set_xticks(x_positions)
    ax.set_xticklabels(run_names, rotation=22, ha="right", fontsize=8.5)
    ax.set_ylabel(ylabel)
    ax.set_title(title)
    ax.grid(axis="y", which="both" if log_scale else "major", linestyle="--", alpha=0.35)
    ax.legend(frameon=False)
    fig.tight_layout()
    output_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(output_path, dpi=300)
    plt.close(fig)
    return output_path


def _resource_chart(
    summaries: dict[str, dict[str, dict[str, Any]]],
    run_names: list[str],
    output_path: Path,
) -> Path:
    present_milestones = [m for m in MILESTONE_ORDER if m in summaries]
    x_positions = list(range(len(run_names)))
    width = 0.72 / max(1, len(present_milestones))

    fig, (ax_cpu, ax_ram) = plt.subplots(1, 2, figsize=(max(11.0, len(run_names) * 1.9), 5.0))
    for idx, milestone in enumerate(present_milestones):
        offsets = [x + (idx - (len(present_milestones) - 1) / 2.0) * width for x in x_positions]
        java_cpu = []
        pg_cpu = []
        redis_cpu = []
        total_ram = []
        for run in run_names:
            res_summary = summaries[milestone].get(run, {}).get("resource_summary") or {}
            groups = res_summary.get("groups") or res_summary.get("processes") or {}

            def _cpu(group_name: str) -> float:
                entry = groups.get(group_name) or {}
                val = entry.get("avg_cpu_percent")
                if val is None:
                    val = entry.get("cpu_avg_percent")
                return float(val or 0.0)

            def _ram(group_name: str) -> float:
                entry = groups.get(group_name) or {}
                val = entry.get("max_ram_mib")
                if val is None:
                    val = entry.get("rss_max_mib")
                return float(val or 0.0)

            j_cpu = _cpu("java")
            p_cpu = _cpu("postgres")
            r_cpu = _cpu("redis")
            total_entry = groups.get("total_stack") or {}
            if total_entry.get("max_ram_mib") is not None:
                stack_ram = float(total_entry["max_ram_mib"])
            else:
                stack_ram = round(_ram("java") + _ram("postgres") + _ram("redis"), 2)
            java_cpu.append(j_cpu)
            pg_cpu.append(p_cpu)
            redis_cpu.append(r_cpu)
            total_ram.append(round(stack_ram, 2))

        color = MILESTONE_COLORS.get(milestone, "#334155")
        label = MILESTONE_LABELS.get(milestone, milestone.upper())
        ax_cpu.bar(offsets, java_cpu, width=width * 0.9, color=color, label=f"{label} Java")
        ax_cpu.bar(offsets, pg_cpu, bottom=java_cpu, width=width * 0.9, color=color, alpha=0.55)
        bottom_redis = [j + p for j, p in zip(java_cpu, pg_cpu)]
        ax_cpu.bar(offsets, redis_cpu, bottom=bottom_redis, width=width * 0.9, color=color, alpha=0.3)

        ax_ram.bar(offsets, total_ram, width=width * 0.9, color=color, label=label)

    for ax, ylabel, title in (
        (ax_cpu, "Average CPU % (Java + PostgreSQL + Redis)", "Multi-Process CPU Avg (%)"),
        (ax_ram, "Peak RSS (MiB)", "Combined Stack Peak RAM (MiB)"),
    ):
        ax.set_xticks(x_positions)
        ax.set_xticklabels(run_names, rotation=22, ha="right", fontsize=8)
        ax.set_ylabel(ylabel)
        ax.set_title(title)
        ax.grid(axis="y", linestyle="--", alpha=0.35)
        ax.legend(fontsize=7.5, frameon=False)

    fig.tight_layout()
    output_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(output_path, dpi=300)
    plt.close(fig)
    return output_path


def _cache_hit_ratio_chart(
    summaries: dict[str, dict[str, dict[str, Any]]],
    output_path: Path,
) -> Path | None:
    m2_runs = summaries.get("m2", {})
    weighted_totals: dict[str, list[float]] = {}
    fallback_ratios: dict[str, list[float]] = {}
    for run_data in m2_runs.values():
        prom = run_data.get("prometheus") or {}
        if not prom.get("available"):
            continue
        caches = (prom.get("metrics") or {}).get("cache") or {}
        for cache_name, stats in caches.items():
            hits = float(stats.get("hits") or 0.0)
            misses = float(stats.get("misses") or 0.0)
            ratio = float(stats.get("hit_ratio") or 0.0)
            if hits + misses > 0:
                bucket = weighted_totals.setdefault(cache_name, [0.0, 0.0])
                bucket[0] += hits
                bucket[1] += hits + misses
            elif ratio > 0:
                fallback_ratios.setdefault(cache_name, []).append(ratio * 100.0)

    if not weighted_totals and not fallback_ratios:
        return None

    names = sorted(set(weighted_totals) | set(fallback_ratios))
    avg_ratios = []
    for name in names:
        if name in weighted_totals and weighted_totals[name][1] > 0:
            avg_ratios.append(round((weighted_totals[name][0] / weighted_totals[name][1]) * 100.0, 2))
        else:
            vals = fallback_ratios[name]
            avg_ratios.append(round(sum(vals) / len(vals), 2))

    fig, ax = plt.subplots(figsize=(7.8, 4.3))
    bars = ax.barh(names, avg_ratios, color="#059669", height=0.55)
    for bar, ratio in zip(bars, avg_ratios):
        ax.text(
            min(ratio + 1.0, 100.5),
            bar.get_y() + bar.get_height() / 2.0,
            f"{ratio:.2f}%",
            va="center",
            fontsize=9,
        )
    ax.set_xlim(0, 112)
    ax.set_xlabel("Weighted Cache Hit Ratio (%)")
    ax.set_title("M2 Redis Cache Hit Ratio by Namespace (/actuator/prometheus)")
    ax.grid(axis="x", linestyle="--", alpha=0.35)
    fig.tight_layout()
    output_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(output_path, dpi=300)
    plt.close(fig)
    return output_path


def generate_comparison_charts(
    summaries: dict[str, dict[str, dict[str, Any]]],
    output_dir: Path | str,
) -> list[Path]:
    """Renders M0/M1/M2 throughput, p95 latency, CPU/RAM, and M2 cache hit-ratio PNG charts."""
    out_dir = Path(output_dir)
    run_names = _ordered_runs(summaries)
    if not run_names:
        return []

    generated: list[Path] = []
    generated.append(
        _grouped_bar_chart(
            summaries=summaries,
            run_names=run_names,
            metric_fn=lambda run: float((run.get("aggregated") or {}).get("rps") or 0.0),
            ylabel="Throughput (Requests / sec)",
            title="Phase 2 Benchmark: Throughput (RPS) Across M0 -> M1 -> M2",
            output_path=out_dir / "throughput_comparison.png",
        )
    )
    generated.append(
        _grouped_bar_chart(
            summaries=summaries,
            run_names=run_names,
            metric_fn=lambda run: float((run.get("aggregated") or {}).get("p95_ms") or 0.0),
            ylabel="p95 Latency (ms, log scale)",
            title="Phase 2 Benchmark: p95 Response Time (ms, Log Scale) Across M0 -> M1 -> M2",
            output_path=out_dir / "latency_p95_comparison.png",
            annotate_p99=False,
            log_scale=True,
        )
    )
    generated.append(_resource_chart(summaries, run_names, out_dir / "resource_cpu_ram_comparison.png"))
    cache_chart = _cache_hit_ratio_chart(summaries, out_dir / "cache_hit_ratio_m2.png")
    if cache_chart is not None:
        generated.append(cache_chart)
    return generated


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate M0/M1/M2 comparison PNG charts.")
    parser.add_argument("--results-dir", required=True, help="Root folder containing m0/, m1/, m2/ results")
    parser.add_argument("--output-dir", required=True, help="Directory to write generated PNG charts")
    args = parser.parse_args()

    summaries = load_milestone_summaries(args.results_dir)
    paths = generate_comparison_charts(summaries, args.output_dir)
    for path in paths:
        print(f"Generated chart: {path}")


if __name__ == "__main__":
    main()
