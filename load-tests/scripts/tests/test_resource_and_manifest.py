"""Unit tests for Phase 2 multi-process resource monitor and manifest builder."""

from __future__ import annotations

import hashlib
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

from common import (  # noqa: E402
    CSV_FIELDNAMES,
    MultiProcessResourceMonitor,
    build_manifest,
    check_psutil_pin,
    classify_process,
    hash_artifacts,
    load_samples_csv,
    sha256_file,
    summarize_samples,
    write_manifest,
)


class ResourceAndManifestTest(unittest.TestCase):
    def test_classify_process_groups_and_ignores_unrelated(self) -> None:
        self.assertEqual(
            classify_process("java.exe", ["java", "-jar", "app.jar"], java_pid=4242, pid=4242),
            "java",
        )
        self.assertEqual(
            classify_process(
                "java.exe",
                ["java.exe", "-jar", "target/busbooking-0.0.1-SNAPSHOT.jar"],
                java_pid=4242,
                pid=9999,
            ),
            "java",
        )
        self.assertEqual(
            classify_process(
                "java",
                ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "target/busbooking-0.0.1-SNAPSHOT.jar"],
            ),
            "java",
        )
        self.assertEqual(
            classify_process("postgres", ["/usr/lib/postgresql/16/bin/postgres", "-D", "/var/lib/pg"]),
            "postgres",
        )
        self.assertEqual(
            classify_process("postgres: busbooking_user busbooking_test idle", []),
            "postgres",
        )
        self.assertIsNone(classify_process("psql", ["psql", "-U", "busbooking_test"]))
        self.assertEqual(
            classify_process("redis-server", ["redis-server", "*:6379"]),
            "redis",
        )
        self.assertEqual(
            classify_process("python3", ["python3", "-m", "locust", "-f", "scenario_read.py"]),
            "locust",
        )
        self.assertEqual(
            classify_process("python.exe", ["python.exe", "load-tests/scripts/get_trip_locust.py"]),
            "locust",
        )
        self.assertIsNone(classify_process("python.exe", ["python.exe", "-m", "unittest"]))
        self.assertIsNone(classify_process("bash", ["bash"]))

    def test_summarize_samples_filters_by_phase_and_computes_stack_totals(self) -> None:
        samples = [
            {
                "phase": "warmup",
                "java_cpu_percent": 99.0,
                "java_ram_mib": 900.0,
                "postgres_cpu_percent": 50.0,
                "postgres_ram_mib": 200.0,
                "redis_cpu_percent": 10.0,
                "redis_ram_mib": 50.0,
                "locust_cpu_percent": 20.0,
                "locust_ram_mib": 80.0,
                "total_stack_cpu_percent": 159.0,
                "total_stack_ram_mib": 1150.0,
                "host_cpu_percent": 80.0,
                "host_ram_used_mib": 2048.0,
            },
            {
                "phase": "measure",
                "java_cpu_percent": 30.0,
                "java_ram_mib": 400.0,
                "postgres_cpu_percent": 10.0,
                "postgres_ram_mib": 100.0,
                "redis_cpu_percent": 4.0,
                "redis_ram_mib": 20.0,
                "locust_cpu_percent": 8.0,
                "locust_ram_mib": 60.0,
                "total_stack_cpu_percent": 44.0,
                "total_stack_ram_mib": 520.0,
                "host_cpu_percent": 20.0,
                "host_ram_used_mib": 1500.0,
            },
            {
                "phase": "measure",
                "java_cpu_percent": 50.0,
                "java_ram_mib": 450.0,
                "postgres_cpu_percent": 20.0,
                "postgres_ram_mib": 120.0,
                "redis_cpu_percent": 6.0,
                "redis_ram_mib": 24.0,
                "locust_cpu_percent": 12.0,
                "locust_ram_mib": 64.0,
                "total_stack_cpu_percent": 76.0,
                "total_stack_ram_mib": 594.0,
                "host_cpu_percent": 30.0,
                "host_ram_used_mib": 1600.0,
            },
        ]

        summary = summarize_samples(samples, phase="measure")
        self.assertEqual(summary["phase"], "measure")
        self.assertEqual(summary["sample_count"], 2)
        self.assertEqual(summary["ram_unit"], "MiB")
        self.assertEqual(summary["groups"]["java"]["avg_cpu_percent"], 40.0)
        self.assertEqual(summary["groups"]["java"]["max_ram_mib"], 450.0)
        self.assertEqual(summary["groups"]["postgres"]["avg_cpu_percent"], 15.0)
        self.assertEqual(summary["groups"]["redis"]["max_ram_mib"], 24.0)
        self.assertEqual(summary["groups"]["total_stack"]["avg_cpu_percent"], 60.0)
        self.assertEqual(summary["groups"]["total_stack"]["max_ram_mib"], 594.0)
        self.assertEqual(summary["host"]["max_ram_used_mib"], 1600.0)

    def test_monitor_writes_resources_raw_csv_and_switches_phase(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            csv_path = Path(tmp_dir) / "resources_raw.csv"
            monitor = MultiProcessResourceMonitor(
                output_csv=csv_path,
                interval_seconds=0.05,
                initial_phase="warmup",
            )
            monitor.start()
            try:
                time.sleep(0.18)
                monitor.set_phase("measure")
                time.sleep(0.18)
            finally:
                recorded = monitor.stop()

            self.assertGreaterEqual(len(recorded), 2)
            self.assertTrue(csv_path.is_file())
            reloaded = load_samples_csv(csv_path)
            self.assertEqual(len(reloaded), len(recorded))
            for field in CSV_FIELDNAMES:
                self.assertIn(field, reloaded[0])

            phases = {row["phase"] for row in reloaded}
            self.assertIn("warmup", phases)
            self.assertIn("measure", phases)
            self.assertGreater(reloaded[-1]["host_ram_total_mib"], 0.0)

    def test_sha256_and_hash_artifacts(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp_path = Path(tmp_dir)
            seed_file = tmp_path / "seed.sql"
            seed_file.write_bytes(b"SELECT 1;\n")
            missing_file = tmp_path / "missing.jar"

            expected_sha = hashlib.sha256(b"SELECT 1;\n").hexdigest()
            self.assertEqual(sha256_file(seed_file), expected_sha)

            hashed = hash_artifacts(
                {"seed_sql": seed_file, "jar": missing_file},
                base_dir=tmp_path,
            )
            self.assertEqual(hashed["seed_sql"]["sha256"], expected_sha)
            self.assertEqual(hashed["seed_sql"]["size_bytes"], 10)
            self.assertEqual(hashed["seed_sql"]["path"], "seed.sql")
            self.assertTrue(hashed["seed_sql"]["exists"])
            self.assertFalse(hashed["jar"]["exists"])
            self.assertIsNone(hashed["jar"]["sha256"])

    def test_psutil_pin_matches_requirements_txt(self) -> None:
        pin_info = check_psutil_pin(REPO_ROOT / "load-tests" / "requirements.txt")
        self.assertEqual(pin_info["expected_version"], "7.2.2")
        self.assertTrue(pin_info["matched"], msg=f"psutil pin mismatch: {pin_info}")

    def test_build_and_write_manifest_includes_git_hashes_and_runtime_versions(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp_path = Path(tmp_dir)
            seed_file = tmp_path / "busbooking_seed.sql"
            seed_file.write_text("-- seed", encoding="utf-8")
            manifest_path = tmp_path / "manifest.json"

            manifest = build_manifest(
                milestone="M0",
                scenario="baseline_replay",
                repo_root=REPO_ROOT,
                artifacts={
                    "seed_sql": seed_file,
                    "requirements": REPO_ROOT / "load-tests" / "requirements.txt",
                },
                warmup_seconds=20,
                measure_seconds=60,
                virtual_users=20,
                spawn_rate=5.0,
                requirements_path=REPO_ROOT / "load-tests" / "requirements.txt",
                resource_summary={"sample_count": 60, "ram_unit": "MiB"},
                seat_consistency={"trips_with_incorrect_seat_balance": 0},
            )
            write_manifest(manifest, manifest_path)

            loaded = json.loads(manifest_path.read_text(encoding="utf-8"))
            self.assertEqual(loaded["milestone"], "M0")
            self.assertRegex(loaded["git"]["commit"], r"^[0-9a-f]{40}$")
            self.assertTrue(loaded["runtime_versions"]["psutil_pin"]["matched"])
            self.assertGreater(loaded["hardware"]["logical_cpus"], 0)
            self.assertEqual(
                loaded["artifacts"]["seed_sql"]["sha256"],
                sha256_file(seed_file),
            )
            self.assertEqual(loaded["seat_consistency"]["trips_with_incorrect_seat_balance"], 0)


if __name__ == "__main__":
    unittest.main()
