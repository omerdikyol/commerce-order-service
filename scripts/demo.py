#!/usr/bin/env python3
"""Place an order while Redpanda is paused, unpause it, then print the trace and the ledger.

Run with `make demo` (needs the compose services up). Exits non-zero if the order does not
confirm, the trace never reaches the inventory step, or the ledger does not reconcile.
"""
import json
import os
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

API = "http://localhost:8080"
JAEGER = "http://localhost:16686"
ADMIN_PASSWORD = os.environ.get("APP_DEMO_ADMIN_PASSWORD") or "DemoSandbox123!"  # same default as compose.yaml
OUTAGE_SECONDS = 8  # well short of the relay's retry budget, after which events are dead-lettered


def call(url, method="GET", body=None, headers=None):
    req = urllib.request.Request(
        url,
        method=method,
        data=None if body is None else json.dumps(body).encode(),
        headers={"Content-Type": "application/json", **(headers or {})},
    )
    with urllib.request.urlopen(req, timeout=10) as res:
        return json.load(res)


def wait_for(what, seconds, probe):
    deadline = time.time() + seconds
    while time.time() < deadline:
        try:
            value = probe()
            if value:
                return value
        except (urllib.error.URLError, ConnectionError, TimeoutError):
            pass
        time.sleep(1)
    sys.exit(f"timed out after {seconds}s waiting for {what}")


def compose(*args):
    subprocess.run(["docker", "compose", *args], check=True, capture_output=True)


def main():
    wait_for("the app", 120, lambda: call(f"{API}/actuator/health")["status"] == "UP")
    token = call(f"{API}/api/auth/login", "POST",
                 {"username": "demo", "password": ADMIN_PASSWORD})["accessToken"]
    auth = {"Authorization": f"Bearer {token}"}
    get = lambda path: call(API + path, headers=auth)
    # The fixed key makes re-runs reuse the first top-up instead of adding money.
    call(f"{API}/api/wallet/topup", "POST", {"amount": 2500},
         {**auth, "Idempotency-Key": "make-demo-funding"})
    product = next((p for p in get("/api/products") if p["stockQuantity"] > 0), None)
    if not product:
        product = call(f"{API}/api/products", "POST",
                       {"name": "demo item", "price": 149, "stockQuantity": 40}, auth)

    trace_id = secrets.token_hex(16)
    print("1. pause Redpanda")
    compose("pause", "redpanda")
    try:
        order = call(
            f"{API}/api/orders",
            "POST",
            {"items": [{"productId": product["id"], "quantity": 1}]},
            {**auth, "Idempotency-Key": str(uuid.uuid4()),
             "traceparent": f"00-{trace_id}-{secrets.token_hex(8)}-01"},
        )
        print(f"2. POST /api/orders with the broker down -> order {order['id']}, {order['status']}")
        time.sleep(OUTAGE_SECONDS)
        status = get(f"/api/orders/{order['id']}")["status"]
        pending = get("/api/admin/outbox/stats")["pending"]
        print(f"3. {OUTAGE_SECONDS}s later: order is {status}, {pending} event(s) waiting in the outbox")
        if status != "PENDING":
            sys.exit("expected the order to still be PENDING while the broker is paused")
    finally:
        compose("unpause", "redpanda")

    print("4. unpause Redpanda")
    start = time.time()

    def finished():
        o = get(f"/api/orders/{order['id']}")
        return o if o["status"] in ("CONFIRMED", "CANCELLED") else None

    final = wait_for("the order to finish", 120, finished)
    print(f"5. order {order['id']} is {final['status']} after {time.time() - start:.0f}s")
    if final["status"] != "CONFIRMED":
        sys.exit(f"expected CONFIRMED, got {final['status']} ({final.get('failureReason')})")

    def trace():
        spans = call(f"{JAEGER}/api/traces/{trace_id}")["data"][0]["spans"]
        names = {s["operationName"] for s in spans}
        return spans if "saga.inventory.reserve" in names else None

    spans = wait_for("the trace in Jaeger", 60, trace)
    time.sleep(3)  # let the last spans flush
    spans = sorted(trace(), key=lambda s: s["startTime"])
    t0 = spans[0]["startTime"]
    print(f"\ntrace {trace_id}  ({len(spans)} spans, {JAEGER}/trace/{trace_id})")
    for s in spans:
        print(f"  +{(s['startTime'] - t0) / 1e6:6.1f}s  {s['operationName']}")

    tb = get("/api/admin/ledger/trial-balance")
    print("\ntrial balance")
    for a in tb["accounts"]:
        print(f"  {a['code']:<28} {a['currency']}  {a['balance']:>10.2f}")
    print(f"  {'net':<28}      {tb['netBalance']:>10.2f}")
    report = get("/api/admin/ledger/reconcile")
    print(f"\nreconciliation: balanced={str(report['balanced']).lower()}, "
          f"unbalanced transactions={report['unbalancedTransactions']}, "
          f"drifted accounts={report['driftedAccounts']}")
    if not (tb["balanced"] and report["balanced"]):
        sys.exit("the ledger does not reconcile")


if __name__ == "__main__":
    main()
