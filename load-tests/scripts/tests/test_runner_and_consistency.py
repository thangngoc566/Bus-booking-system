"""Unit tests for warm-up benchmark runner, CSV-console parity, and seat consistency check."""

from __future__ import annotations

import json
import sys
import tempfile
import time
import unittest
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = Path(__file__).resolve().parents[3]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import common.benchmark_runner as benchmark_runner  # noqa: E402
from common import (  # noqa: E402
    DEFAULT_SQL_PATH,
    build_locust_command,
    load_samples_csv,
    parse_inconsistent_trip_count,
    parse_locust_console_summary,
    parse_locust_stats_csv,
    run_benchmark_step,
    verify_csv_console_parity,
)


class RunnerAndConsistencyTest(unittest.TestCase):
    def test_parse_real_phase1_baseline_stats_and_console_detects_phase1_drift(self) -> None:
        baseline_dir = REPO_ROOT / "load-tests" / "results" / "busbooking_baseline"
        csv_data = parse_locust_stats_csv(baseline_dir / "read_u20_stats.csv")
        console_data = parse_locust_console_summary(baseline_dir / "read_u20.console.log")

        self.assertIsNotNone(console_data)
        self.assertEqual(csv_data["aggregated"]["request_count"], 2834)
        self.assertAlmostEqual(csv_data["aggregated"]["rps"], 48.0085, places=3)
        self.assertEqual(console_data["request_count"], 2864)
        self.assertAlmostEqual(console_data["rps"], 48.05, places=2)

        parity = verify_csv_console_parity(csv_data["aggregated"], console_data)
        self.assertTrue(parity["console_available"])
        self.assertEqual(parity["canonical_source"], "final_locust_stats_csv")
        self.assertEqual(parity["request_delta"], -30)
        self.assertFalse(parity["matched"])

    def test_verify_csv_console_parity_matches_when_clean_shutdown(self) -> None:
        csv_agg = {"request_count": 3000, "failure_count": 0, "rps": 50.0}
        console_agg = {"request_count": 3000, "failure_count": 0, "rps": 50.01}

        parity = verify_csv_console_parity(csv_agg, console_agg)
        self.assertTrue(parity["matched"])
        self.assertEqual(parity["request_delta"], 0)
        self.assertEqual(parity["failure_delta"], 0)
        self.assertEqual(parity["canonical_source"], "final_locust_stats_csv")

    def test_build_locust_command_enforces_headless_and_stop_timeout(self) -> None:
        warmup_cmd = build_locust_command(
            locustfile="load-tests/scripts/get_trip_locust.py",
            host="http://127.0.0.1:8085",
            users=20,
            spawn_rate=5,
            run_time_seconds=20,
            stop_timeout_seconds=15,
            csv_prefix=None,
        )
        self.assertIn("--headless", warmup_cmd)
        self.assertIn("--only-summary", warmup_cmd)
        self.assertIn("20s", warmup_cmd)
        self.assertIn("--stop-timeout", warmup_cmd)
        self.assertIn("15", warmup_cmd)
        self.assertNotIn("--csv", warmup_cmd)
        self.assertNotIn("--csv-full-history", warmup_cmd)

        measure_cmd = build_locust_command(
            locustfile="load-tests/scripts/get_trip_locust.py",
            host="http://127.0.0.1:8085",
            users=20,
            spawn_rate=5,
            run_time_seconds=60,
            stop_timeout_seconds=15,
            csv_prefix="out/run_u20",
        )
        self.assertIn("--csv", measure_cmd)
        self.assertIn("--csv-full-history", measure_cmd)
        self.assertIn("60s", measure_cmd)

    def test_seat_consistency_sql_and_parser(self) -> None:
        sql_text = DEFAULT_SQL_PATH.read_text(encoding="utf-8")
        self.assertIn("trips_with_incorrect_seat_balance", sql_text)
        self.assertIn("status = 'CONFIRMED'", sql_text)
        self.assertIn("v.seat_capacity", sql_text)

        self.assertEqual(parse_inconsistent_trip_count("0\n"), 0)
        self.assertEqual(parse_inconsistent_trip_count("\n  0 \n"), 0)
        self.assertEqual(parse_inconsistent_trip_count("5"), 5)

        with self.assertRaises(ValueError):
            parse_inconsistent_trip_count("")
        with self.assertRaises(ValueError):
            parse_inconsistent_trip_count("ERROR: relation does not exist")

    def test_run_benchmark_step_executes_warmup_then_measure_and_writes_artifacts(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp_path = Path(tmp_dir)
            out_dir = tmp_path / "results"
            locustfile = tmp_path / "dummy_locust.py"
            locustfile.write_text("# dummy", encoding="utf-8")
            observed_phases: list[tuple[str, list[str]]] = []

            def fake_runner(
                cmd: list[str],
                env: dict[str, str],
                console_log: Path | None,
                phase_label: str,
            ) -> int:
                observed_phases.append((phase_label, list(cmd)))
                time.sleep(0.12)
                if phase_label == "measure":
                    csv_idx = cmd.index("--csv")
                    prefix = Path(cmd[csv_idx + 1])
                    Path(f"{prefix}_stats.csv").write_text(
                        "Type,Name,Request Count,Failure Count,Median Response Time,Average Response Time,"
                        "Min Response Time,Max Response Time,Average Content Size,Requests/s,Failures/s,"
                        "50%,66%,75%,80%,90%,95%,98%,99%,99.9%,99.99%,100%\n"
                        "GET,GET /api/trips,1200,0,4,4.2,2,15,2400,20.0,0.0,4,4,5,5,6,7,9,11,15,15,15\n"
                        ",Aggregated,1200,0,4,4.2,2,15,2400,20.0,0.0,4,4,5,5,6,7,9,11,15,15,15\n",
                        encoding="utf-8",
                    )
                    assert console_log is not None
                    console_log.write_text(
                        "Type     Name                     # reqs      # fails |    Avg     Min     Max    Med |   req/s  failures/s\n"
                        "GET      GET /api/trips             1200     0(0.00%) |      4       2      15      4 |   20.00        0.00\n"
                        "         Aggregated                 1200     0(0.00%) |      4       2      15      4 |   20.00        0.00\n"
                        "Type     Name                     50%    66%    75%    80%    90%    95%    98%    99%  99.9% 99.99%   100% # reqs\n"
                        "         Aggregated                 4      4      5      5      6      7      9     11     15     15     15   1200\n",
                        encoding="utf-8",
                    )
                return 0

            def fake_seat_check(report_path: Path | None) -> dict[str, int | bool | str | None]:
                if report_path is not None:
                    report_path.write_text("Trips with incorrect seat balance: 0\nstatus: PASS\n", encoding="utf-8")
                return {
                    "trips_with_incorrect_seat_balance": 0,
                    "passed": True,
                    "output_file": str(report_path) if report_path else None,
                }

            summary = run_benchmark_step(
                milestone="M0",
                scenario="baseline_replay",
                run_name="read_u20",
                locustfile=locustfile,
                host="http://127.0.0.1:8085",
                output_dir=out_dir,
                repo_root=REPO_ROOT,
                users=20,
                spawn_rate=5,
                warmup_seconds=15,
                measure_seconds=60,
                stop_timeout_seconds=15,
                cooldown_between_phases_seconds=0.0,
                sample_interval_seconds=0.05,
                requirements_path=REPO_ROOT / "load-tests" / "requirements.txt",
                check_seat_consistency=True,
                runner_fn=fake_runner,
                seat_check_fn=fake_seat_check,
            )

            self.assertEqual([p[0] for p in observed_phases], ["warmup", "measure"])
            self.assertNotIn("--csv", observed_phases[0][1])
            self.assertIn("--csv", observed_phases[1][1])

            self.assertTrue(summary["csv_console_parity"]["matched"])
            self.assertEqual(summary["aggregated"]["request_count"], 1200)
            self.assertEqual(summary["seat_consistency"]["trips_with_incorrect_seat_balance"], 0)
            self.assertGreaterEqual(summary["resource_summary"]["sample_count"], 1)

            raw_rows = load_samples_csv(summary["files"]["resources_raw_csv"])
            phases_recorded = {row["phase"] for row in raw_rows}
            self.assertIn("warmup", phases_recorded)
            self.assertIn("measure", phases_recorded)

            manifest_data = json.loads(Path(summary["files"]["manifest_json"]).read_text(encoding="utf-8"))
            self.assertEqual(manifest_data["execution"]["warmup_seconds"], 15)
            self.assertEqual(manifest_data["execution"]["measure_seconds"], 60)
            self.assertEqual(manifest_data["execution"]["stats_source"], "final_locust_stats_csv")
            self.assertEqual(manifest_data["seat_consistency"]["trips_with_incorrect_seat_balance"], 0)

    def test_benchmark_runner_cli_loads_config_verifies_psutil_pin_and_runs_step(self) -> None:
        from unittest.mock import patch

        with tempfile.TemporaryDirectory() as tmp_dir:
            cfg_path = Path(tmp_dir) / "step.json"
            cfg_path.write_text(
                json.dumps({
                    "milestone": "m2",
                    "scenario": "scenario_1_baseline_read",
                    "run_name": "cli_test",
                    "locustfile": "load-tests/scripts/scenario_1_baseline_replay.py",
                    "host": "http://127.0.0.1:8085",
                    "output_dir": tmp_dir,
                    "repo_root": str(REPO_ROOT),
                    "users": 1,
                    "spawn_rate": 1,
                    "requirements_path": str(REPO_ROOT / "load-tests" / "requirements.txt"),
                }),
                encoding="utf-8",
            )
            fake_summary = {
                "run_name": "cli_test",
                "aggregated": {"rps": 10.0, "p95_ms": 5.0},
                "files": {"summary_json": str(Path(tmp_dir) / "cli_test_summary.json")},
            }
            with patch.object(benchmark_runner, "run_benchmark_step", return_value=fake_summary) as mocked:
                benchmark_runner.main(["--config", str(cfg_path)])
            mocked.assert_called_once()
            self.assertEqual(mocked.call_args.kwargs["run_name"], "cli_test")


if __name__ == "__main__":
    unittest.main()
