#!/usr/bin/env python3
"""
Concurrent load test for commerce-order-service (zero external dependencies).
Exercises authenticated POST /api/orders (with unique Idempotency-Key) and
prints exact p50 / p90 / p95 / p99 / max latencies and throughput.
"""

import argparse
import concurrent.futures
import json
import math
import statistics
import time
import urllib.error
import urllib.request
import uuid


def http_json(method: str, url: str, body=None, headers=None, timeout: float = 15.0):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req_headers = {"Content-Type": "application/json"}
    if headers:
        req_headers.update(headers)
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            elapsed_ms = (time.perf_counter() - t0) * 1000.0
            return resp.status, json.loads(raw) if raw else None, elapsed_ms
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8")
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        return err.code, raw, elapsed_ms


def percentile(sorted_vals, pct: float) -> float:
    if not sorted_vals:
        return 0.0
    k = (len(sorted_vals) - 1) * (pct / 100.0)
    f = math.floor(k)
    c = math.ceil(k)
    if f == c:
        return sorted_vals[int(k)]
    return sorted_vals[f] + (sorted_vals[c] - sorted_vals[f]) * (k - f)


def main():
    parser = argparse.ArgumentParser(description="Load test commerce-order-service")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--requests", type=int, default=300)
    parser.add_argument("--concurrency", type=int, default=25)
    parser.add_argument("--items-per-order", type=int, default=5)
    parser.add_argument("--product-ids", default="1,2,3,4,5")
    parser.add_argument("--mode", choices=["create", "list"], default="create")
    args = parser.parse_args()

    base = args.base_url.rstrip("/")
    product_ids = [int(x.strip()) for x in args.product_ids.split(",") if x.strip()]
    suffix = uuid.uuid4().hex[:8]
    username = f"loaduser_{suffix}"
    password = "Password123!"

    status, reg, _ = http_json(
        "POST",
        f"{base}/api/auth/register",
        {"username": username, "password": password, "email": f"{username}@loadtest.local"},
    )
    if status not in (200, 201):
        raise RuntimeError(f"Register failed: {status} {reg}")

    if isinstance(reg, dict) and "accessToken" in reg:
        token = reg["accessToken"]
    else:
        status, auth, _ = http_json(
            "POST",
            f"{base}/api/auth/login",
            {"username": username, "password": password},
        )
        if status != 200:
            raise RuntimeError(f"Login failed: {status} {auth}")
        token = auth["accessToken"]
    auth_headers = {"Authorization": f"Bearer {token}"}

    # Fund wallet generously for the load test
    status, wallet, _ = http_json(
        "POST",
        f"{base}/api/wallet/topup",
        {"amount": 500000.00, "description": "Load test funding"},
        headers={**auth_headers, "Idempotency-Key": f"load-topup-{suffix}"},
    )
    if status != 200:
        raise RuntimeError(f"Wallet top-up failed: {status} {wallet}")

    items_payload = [
        {"productId": product_ids[i % len(product_ids)], "quantity": 1}
        for i in range(args.items_per_order)
    ]

    # Warmup
    for i in range(10):
        http_json(
            "POST",
            f"{base}/api/orders",
            {"items": items_payload},
            headers={**auth_headers, "Idempotency-Key": f"warmup-{suffix}-{i}"},
        )

    latencies = []
    errors = 0

    def worker(idx: int):
        if args.mode == "create":
            code, _, ms = http_json(
                "POST",
                f"{base}/api/orders",
                {"items": items_payload},
                headers={**auth_headers, "Idempotency-Key": f"load-{suffix}-{idx}"},
            )
            return code in (200, 201), ms, code
        else:
            code, _, ms = http_json("GET", f"{base}/api/orders", headers=auth_headers)
            return code == 200, ms, code

    t_start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as pool:
        for ok, ms, code in pool.map(worker, range(args.requests)):
            if ok:
                latencies.append(ms)
            else:
                errors += 1
    total_s = time.perf_counter() - t_start

    latencies.sort()
    summary = {
        "mode": args.mode,
        "requests": args.requests,
        "concurrency": args.concurrency,
        "items_per_order": args.items_per_order,
        "succeeded": len(latencies),
        "errors": errors,
        "duration_s": round(total_s, 3),
        "throughput_rps": round(len(latencies) / total_s, 2) if total_s > 0 else 0.0,
        "p50_ms": round(percentile(latencies, 50), 2),
        "p90_ms": round(percentile(latencies, 90), 2),
        "p95_ms": round(percentile(latencies, 95), 2),
        "p99_ms": round(percentile(latencies, 99), 2),
        "max_ms": round(latencies[-1], 2) if latencies else 0.0,
        "mean_ms": round(statistics.mean(latencies), 2) if latencies else 0.0,
    }
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
