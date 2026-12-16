"""Prometheus text-exposition parser and scraper for Actuator metrics snapshots."""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

METRIC_LINE_RE = re.compile(
    r"^([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{([^}]*)\})?\s+([-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?|NaN|[+-]?Inf)\s*$"
)
LABEL_PAIR_RE = re.compile(r'([a-zA-Z_][a-zA-Z0-9_]*)="((?:\\.|[^"\\])*)"')


def _parse_labels(raw: str | None) -> dict[str, str]:
    if not raw:
        return {}
    labels: dict[str, str] = {}
    for key, val in LABEL_PAIR_RE.findall(raw):
        labels[key] = val.replace('\\"', '"').replace("\\\\", "\\")
    return labels


def parse_prometheus_text(text: str) -> dict[str, Any]:
    """Parses Prometheus exposition text into cache, rate-limit, HikariCP, and HTTP summaries."""
    cache: dict[str, dict[str, Any]] = {}
    ratelimit: dict[str, dict[str, float]] = {}
    hikaricp: dict[str, float] = {
        "active": 0.0,
        "idle": 0.0,
        "pending": 0.0,
        "max": 0.0,
        "timeout_total": 0.0,
    }
    http_requests_total = 0.0
    http_duration_sum_seconds = 0.0

    def _cache_bucket(name: str) -> dict[str, Any]:
        return cache.setdefault(
            name,
            {
                "hits": 0.0,
                "misses": 0.0,
                "hit_ratio": 0.0,
                "evictions": 0.0,
                "fallbacks": 0.0,
            },
        )

    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        match = METRIC_LINE_RE.match(line)
        if not match:
            continue
        metric_name, raw_labels, raw_value = match.groups()
        try:
            value = float(raw_value)
        except ValueError:
            continue
        if value != value:  # NaN check
            continue

        labels = _parse_labels(raw_labels)

        if metric_name in {"busbooking_cache_requests_total", "busbooking_cache_requests"}:
            cache_name = labels.get("cache", "unknown")
            result = labels.get("result", "")
            bucket = _cache_bucket(cache_name)
            if result == "hit":
                bucket["hits"] += value
            elif result == "miss":
                bucket["misses"] += value
        elif metric_name == "busbooking_cache_hit_ratio":
            cache_name = labels.get("cache", "unknown")
            _cache_bucket(cache_name)["hit_ratio"] = value
        elif metric_name in {"busbooking_cache_evictions_total", "busbooking_cache_evictions"}:
            cache_name = labels.get("cache", "unknown")
            _cache_bucket(cache_name)["evictions"] += value
        elif metric_name in {"busbooking_cache_fallbacks_total", "busbooking_cache_fallbacks"}:
            cache_name = labels.get("cache", "unknown")
            _cache_bucket(cache_name)["fallbacks"] += value
        elif metric_name in {"busbooking_ratelimit_requests_total", "busbooking_ratelimit_requests"}:
            endpoint = labels.get("endpoint", "unknown")
            result = labels.get("result", "unknown")
            ep_bucket = ratelimit.setdefault(endpoint, {})
            ep_bucket[result] = ep_bucket.get(result, 0.0) + value
        elif metric_name == "hikaricp_connections_active":
            hikaricp["active"] += value
        elif metric_name == "hikaricp_connections_idle":
            hikaricp["idle"] += value
        elif metric_name == "hikaricp_connections_pending":
            hikaricp["pending"] += value
        elif metric_name == "hikaricp_connections_max":
            hikaricp["max"] = max(hikaricp["max"], value)
        elif metric_name in {"hikaricp_connections_timeout_total", "hikaricp_connections_timeout"}:
            hikaricp["timeout_total"] += value
        elif metric_name == "http_server_requests_seconds_count":
            http_requests_total += value
        elif metric_name == "http_server_requests_seconds_sum":
            http_duration_sum_seconds += value

    for bucket in cache.values():
        total = bucket["hits"] + bucket["misses"]
        if total > 0 and bucket["hit_ratio"] == 0.0 and bucket["hits"] > 0:
            bucket["hit_ratio"] = round(bucket["hits"] / total, 6)
        else:
            bucket["hit_ratio"] = round(bucket["hit_ratio"], 6)

    return {
        "cache": dict(sorted(cache.items())),
        "ratelimit": dict(sorted(ratelimit.items())),
        "hikaricp": hikaricp,
        "http": {
            "requests_total": round(http_requests_total, 4),
            "duration_sum_seconds": round(http_duration_sum_seconds, 6),
        },
    }


def scrape_prometheus_metrics(
    base_url: str,
    admin_token: str | None = None,
    output_path: Path | str | None = None,
    timeout_seconds: float = 5.0,
) -> dict[str, Any]:
    """Fetches /actuator/prometheus gracefully (returns available=False on M0 or errors)."""
    import requests  # Deferred so importing common before locust never triggers gevent ssl patch errors.

    url = f"{base_url.rstrip('/')}/actuator/prometheus"
    headers: dict[str, str] = {}
    if admin_token:
        headers["Authorization"] = f"Bearer {admin_token}"

    result: dict[str, Any]
    try:
        response = requests.get(url, headers=headers, timeout=timeout_seconds)
        if response.status_code == 200:
            result = {
                "available": True,
                "url": url,
                "status_code": 200,
                "metrics": parse_prometheus_text(response.text),
            }
        else:
            result = {
                "available": False,
                "url": url,
                "status_code": response.status_code,
                "reason": f"HTTP {response.status_code}",
            }
    except requests.RequestException as exc:
        result = {
            "available": False,
            "url": url,
            "status_code": None,
            "reason": str(exc),
        }

    if output_path is not None:
        target = Path(output_path)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return result
