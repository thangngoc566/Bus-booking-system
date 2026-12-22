"""Unit tests for Prometheus snapshot parser, chart generator, report compiler, and Kaggle notebook."""

from __future__ import annotations

import ast
import json
import sys
import tempfile
import unittest
from pathlib import Path
from typing import Any
from unittest.mock import patch

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = Path(__file__).resolve().parents[3]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from common import (  # noqa: E402
    compile_markdown_report,
    generate_comparison_charts,
    load_milestone_summaries,
    parse_prometheus_text,
    scrape_prometheus_metrics,
)

SAMPLE_PROMETHEUS_TEXT = """# HELP busbooking_cache_requests_total Cache lookup outcomes
# TYPE busbooking_cache_requests_total counter
busbooking_cache_requests_total{application="busbooking",cache="trip_search",result="hit"} 920.0
busbooking_cache_requests_total{application="busbooking",cache="trip_search",result="miss"} 80.0
busbooking_cache_requests_total{application="busbooking",cache="auth_user",result="hit"} 450.0
busbooking_cache_requests_total{application="busbooking",cache="auth_user",result="miss"} 50.0
# TYPE busbooking_cache_hit_ratio gauge
busbooking_cache_hit_ratio{application="busbooking",cache="trip_search"} 0.92
busbooking_cache_hit_ratio{application="busbooking",cache="auth_user"} 0.90
# TYPE busbooking_cache_evictions_total counter
busbooking_cache_evictions_total{application="busbooking",cache="trip_search"} 14.0
# TYPE busbooking_cache_fallbacks_total counter
busbooking_cache_fallbacks_total{application="busbooking",cache="trip_search"} 0.0
# TYPE busbooking_ratelimit_requests_total counter
busbooking_ratelimit_requests_total{application="busbooking",endpoint="/api/bookings",result="allowed"} 15.0
busbooking_ratelimit_requests_total{application="busbooking",endpoint="/api/bookings",result="blocked"} 10.0
# TYPE hikaricp_connections_active gauge
hikaricp_connections_active{pool="HikariPool-1"} 3.0
hikaricp_connections_idle{pool="HikariPool-1"} 9.0
hikaricp_connections_pending{pool="HikariPool-1"} 0.0
hikaricp_connections_max{pool="HikariPool-1"} 12.0
hikaricp_connections_timeout_total{pool="HikariPool-1"} 0.0
http_server_requests_seconds_count{method="GET",uri="/api/trips"} 1000.0
http_server_requests_seconds_sum{method="GET",uri="/api/trips"} 2.5
"""


def _write_synthetic_run(
    root: Path,
    milestone: str,
    run_name: str,
    *,
    rps: float,
    p95: float,
    p99: float,
    java_cpu: float,
    pg_cpu: float,
    redis_cpu: float,
    ram_total_mib: float,
    include_prom: bool = False,
    outcomes: dict[str, int] | None = None,
) -> None:
    m_dir = root / milestone
    m_dir.mkdir(parents=True, exist_ok=True)
    summary = {
        "milestone": milestone,
        "scenario": "synthetic",
        "run_name": run_name,
        "aggregated": {
            "request_count": int(rps * 60),
            "failure_count": 0,
            "error_rate_percent": 0.0,
            "rps": rps,
            "avg_ms": round(p95 * 0.55, 2),
            "p50_ms": round(p95 * 0.5, 2),
            "p95_ms": p95,
            "p99_ms": p99,
        },
        "csv_console_parity": {"matched": True, "canonical_source": "final_locust_stats_csv"},
        "resource_summary": {
            "phase": "measure",
            "sample_count": 60,
            "ram_unit": "MiB",
            "groups": {
                "java": {"avg_cpu_percent": java_cpu, "max_ram_mib": round(ram_total_mib * 0.7, 2)},
                "postgres": {"avg_cpu_percent": pg_cpu, "max_ram_mib": round(ram_total_mib * 0.25, 2)},
                "redis": {"avg_cpu_percent": redis_cpu, "max_ram_mib": round(ram_total_mib * 0.05, 2)},
                "total_stack": {"avg_cpu_percent": round(java_cpu + pg_cpu + redis_cpu, 2), "max_ram_mib": ram_total_mib},
            },
        },
        "seat_consistency": {"trips_with_incorrect_seat_balance": 0, "passed": True},
    }
    (m_dir / f"{run_name}_summary.json").write_text(json.dumps(summary), encoding="utf-8")

    manifest = {
        "schema_version": "phase2-v1",
        "milestone": milestone,
        "git": {"commit": f"commit-{milestone}"},
        "runtime_versions": {"psutil_version": "7.2.2"},
        "execution": {"stats_source": "final_locust_stats_csv"},
    }
    (m_dir / f"{run_name}_manifest.json").write_text(json.dumps(manifest), encoding="utf-8")

    if outcomes is not None:
        (m_dir / f"{run_name}_outcomes.json").write_text(json.dumps(outcomes), encoding="utf-8")

    if include_prom:
        prom = {"available": True, "status_code": 200, "metrics": parse_prometheus_text(SAMPLE_PROMETHEUS_TEXT)}
        (m_dir / f"{run_name}_prometheus.json").write_text(json.dumps(prom), encoding="utf-8")


class ReportingAndPrometheusTest(unittest.TestCase):
    def test_parse_prometheus_text_extracts_cache_ratelimit_hikari_and_http_metrics(self) -> None:
        parsed = parse_prometheus_text(SAMPLE_PROMETHEUS_TEXT)
        self.assertEqual(parsed["cache"]["trip_search"]["hits"], 920.0)
        self.assertEqual(parsed["cache"]["trip_search"]["misses"], 80.0)
        self.assertAlmostEqual(parsed["cache"]["trip_search"]["hit_ratio"], 0.92, places=4)
        self.assertEqual(parsed["cache"]["auth_user"]["hits"], 450.0)
        self.assertEqual(parsed["ratelimit"]["/api/bookings"]["blocked"], 10.0)
        self.assertEqual(parsed["hikaricp"]["max"], 12.0)
        self.assertEqual(parsed["http"]["requests_total"], 1000.0)

    def test_scrape_prometheus_metrics_handles_unavailable_or_error_gracefully(self) -> None:
        import requests

        with tempfile.TemporaryDirectory() as tmp_dir:
            out_path = Path(tmp_dir) / "prom.json"

            class _Resp404:
                status_code = 404
                text = ""

            with patch.object(requests, "get", return_value=_Resp404()):
                res = scrape_prometheus_metrics("http://127.0.0.1:8085", output_path=out_path)
            self.assertFalse(res["available"])
            self.assertEqual(res["status_code"], 404)
            self.assertTrue(out_path.is_file())

            with patch.object(requests, "get", side_effect=requests.ConnectionError("refused")):
                err = scrape_prometheus_metrics("http://127.0.0.1:8085")
            self.assertFalse(err["available"])
            self.assertIn("refused", err["reason"])

    def test_chart_generator_and_report_compiler_produce_complete_m0_m1_m2_outputs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            results_root = Path(tmp_dir) / "phase2"
            _write_synthetic_run(
                results_root, "m0", "s2_read_u20",
                rps=40.0, p95=45.0, p99=80.0, java_cpu=25.0, pg_cpu=75.0, redis_cpu=0.0, ram_total_mib=680.0,
            )
            _write_synthetic_run(
                results_root, "m1", "s2_read_u20",
                rps=160.0, p95=12.0, p99=22.0, java_cpu=42.0, pg_cpu=30.0, redis_cpu=0.0, ram_total_mib=720.0,
            )
            _write_synthetic_run(
                results_root, "m2", "s2_read_u20",
                rps=320.0, p95=5.0, p99=9.0, java_cpu=38.0, pg_cpu=8.0, redis_cpu=6.0, ram_total_mib=760.0,
                include_prom=True,
                outcomes={"created_201": 10, "rate_limited_429": 5},
            )

            loaded = load_milestone_summaries(results_root)
            self.assertEqual(set(loaded.keys()), {"m0", "m1", "m2"})

            charts_dir = results_root / "charts"
            charts = generate_comparison_charts(loaded, charts_dir)
            self.assertEqual(len(charts), 4)
            for chart_path in charts:
                self.assertTrue(chart_path.is_file())
                self.assertGreater(chart_path.stat().st_size, 1024)

            report_path = results_root / "comparison_report.md"
            report_text = compile_markdown_report(results_root, output_path=report_path, charts_rel_dir="charts")
            self.assertIn("4.00x", report_text)  # M0->M1 gain
            self.assertIn("2.00x", report_text)  # M1->M2 gain
            self.assertIn("8.00x", report_text)  # M0->M2 overall gain
            self.assertIn("92.00%", report_text)
            self.assertIn("7.2.2", report_text)
            self.assertIn("cache_hit_ratio_m2.png", report_text)

    def test_kaggle_phase2_notebook_has_valid_json_and_ast_clean_python_cells(self) -> None:
        nb_path = REPO_ROOT / "load-tests" / "notebook" / "busbooking-kaggle-phase2-benchmark.ipynb"
        self.assertTrue(nb_path.is_file(), f"Missing notebook: {nb_path}")
        nb: dict[str, Any] = json.loads(nb_path.read_text(encoding="utf-8"))
        self.assertEqual(nb.get("nbformat"), 4)
        code_cells = [c for c in nb.get("cells", []) if c.get("cell_type") == "code"]
        self.assertGreaterEqual(len(code_cells), 8)

        combined_code = []
        for idx, cell in enumerate(code_cells):
            src = "".join(cell.get("source", []))
            ast.parse(src, filename=f"{nb_path.name}#cell-{idx}")
            combined_code.append(src)

        joined = "\n".join(combined_code)
        for token in (
            '"m0"',
            '"m1"',
            '"m2"',
            "--app.redis.enabled=",
            "redis-server",
            "run_seat_consistency_check",
            "scrape_prometheus_metrics",
            "--auth.rate-limit.booking-limit=15",
            "base64.b64encode",
            "amazon-corretto-21",
            "pg_lsclusters",
            "JAVA_HOME",
            "common.benchmark_runner",
            "run_step_isolated",
        ):
            self.assertIn(token, joined)


if __name__ == "__main__":
    unittest.main()
