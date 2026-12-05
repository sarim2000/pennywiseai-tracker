#!/usr/bin/env python3
"""Launch, memory and seeding helpers for scripts/perf/ios-baseline.sh.

Launch time is read from the simulator's unified log, so it needs no change to
either app: from launchd_sim's "spawned with pid <pid>" to FrontBoard (in SpringBoard)
logging "scene content state changed: ready" for the app's scene: its first
frame is up and the launch snapshot goes away. The app's own `com.apple.app_launch_measurement`
FirstFramePresentationMetric event is recorded as a cross-check when the system
logs it, which it does on first launches only. xctrace's App Launch template
records no lifecycle on a simulator, so it can't be used here. Memory is the
host's `footprint` of the simulator process (simulator apps are host processes).

Subcommands:
  launch  measure first-launch-after-install ("cold") or relaunch ("warm") times
  seed    write synthetic transactions into the legacy SwiftUI app's database
  report  print a Markdown table from the JSON files `launch` wrote
"""

import argparse
import datetime as dt
import json
import os
import random
import sqlite3
import statistics
import subprocess
import sys
import tempfile
import time

LAUNCH_SUBSYSTEM = "com.apple.app_launch_measurement"
FIRST_FRAME = "FirstFramePresentationMetric"
# FrontBoard's line, logged the same way on iOS 26.4 and 27.2.
READY = "scene content state changed: ready"


def run(cmd, check=True):
    return subprocess.run(cmd, check=check, capture_output=True, text=True).stdout


def simctl(*args, check=True):
    return run(["xcrun", "simctl", *args], check=check)


def load_average():
    # "... load averages: 3.81 4.46 17.71" -> 3.81 (the one-minute figure)
    return float(run(["sysctl", "-n", "vm.loadavg"]).split()[1])


def percentile(values, p):
    s = sorted(values)
    k = (len(s) - 1) * p / 100
    lo, hi = int(k), min(int(k) + 1, len(s) - 1)
    return s[lo] + (s[hi] - s[lo]) * (k - lo)


def summarize(values):
    return {
        "n": len(values),
        "median": round(statistics.median(values), 1),
        "p90": round(percentile(values, 90), 1),
        "min": round(min(values), 1),
        "max": round(max(values), 1),
    }


def parse_ts(text):
    # "2026-12-05 00:55:58.916123+0300"
    return dt.datetime.strptime(text, "%Y-%m-%d %H:%M:%S.%f%z")


def launch_events(udid, bundle, pid, since):
    """(spawn, scene ready, first frame metric) timestamps; the last only on some launches."""
    scene = f"sceneID:{bundle}-default"
    predicate = (
        f'(process == "launchd_sim" AND eventMessage CONTAINS "spawned with pid {pid}") OR '
        f'(process == "SpringBoard" AND eventMessage CONTAINS "{scene}" AND eventMessage CONTAINS "{READY}") OR '
        f'(processID == {pid} AND subsystem == "{LAUNCH_SUBSYSTEM}")'
    )
    out = simctl(
        "spawn", udid, "log", "show", "--style", "ndjson", "--info", "--debug",
        "--start", since, "--predicate", predicate, check=False,
    )
    spawn = ready = first_frame = None
    for line in out.splitlines():
        if not line.startswith("{"):
            continue
        event = json.loads(line)
        if "timestamp" not in event:
            continue  # the trailing summary record
        message = event.get("eventMessage", "")
        ts = parse_ts(event["timestamp"])
        if spawn is None and f"spawned with pid {pid}" in message:
            spawn = ts
        elif spawn and ready is None and READY in message:
            ready = ts
        elif first_frame is None and FIRST_FRAME in message:
            first_frame = ts
    return spawn, ready, first_frame


def footprint_bytes(pid):
    with tempfile.NamedTemporaryFile(suffix=".json") as f:
        run(["footprint", "-p", str(pid), "-f", "bytes", "-j", f.name])
        return json.load(open(f.name))["processes"][0]["footprint"]


def launch_once(udid, bundle, launch_args, settle_s, pause_s, timeout_s):
    # simctl launch hands back a running instance instead of starting a new one.
    simctl("terminate", udid, bundle, check=False)
    time.sleep(pause_s)
    load = load_average()
    since = dt.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    time.sleep(1.1)  # log show's --start has one-second resolution
    out = simctl("launch", udid, bundle, *launch_args)
    pid = int(out.strip().rsplit(":", 1)[1])
    deadline = time.time() + timeout_s
    spawn = ready = first_frame = None
    time.sleep(2)
    while time.time() < deadline:
        spawn, ready, first_frame = launch_events(udid, bundle, pid, since)
        if spawn and ready:
            break
        time.sleep(1)
    if not (spawn and ready):
        raise SystemExit(f"no launch events for pid {pid} within {timeout_s}s (spawn={spawn}, ready={ready})")
    time.sleep(settle_s)
    memory = footprint_bytes(pid)
    simctl("terminate", udid, bundle, check=False)
    return {
        "ms": (ready - spawn).total_seconds() * 1000,
        # The system's own first-frame metric, logged on some launches only (a cross-check).
        "first_frame_metric_ms": (first_frame - spawn).total_seconds() * 1000 if first_frame else None,
        "footprint_mb": memory / 1024 / 1024,
        "load1": load,
    }


AX_KEYS = ("AccessibilityEnabled", "ApplicationAccessibilityEnabled", "AutomationEnabled")


def accessibility_off(udid):
    """Turns UI automation's accessibility off for the run; returns the values to restore.

    XCUITest runners (agent-device, UI tests) turn these on and they stay on, even
    across a reboot. Every app then builds its accessibility tree at launch: on
    the rebuilt app that took launch from ~360 ms to ~1.8 s and memory from 38 to 48 MB.
    """
    saved = {}
    for key in AX_KEYS:
        value = simctl("spawn", udid, "defaults", "read", "com.apple.Accessibility", key, check=False).strip()
        saved[key] = value == "1"
        if saved[key]:
            simctl("spawn", udid, "defaults", "write", "com.apple.Accessibility", key, "-bool", "NO")
    if any(saved.values()):
        print("  accessibility automation was on: off for this run, restored afterwards", file=sys.stderr)
    return saved


def restore_accessibility(udid, saved):
    for key, on in saved.items():
        if on:
            simctl("spawn", udid, "defaults", "write", "com.apple.Accessibility", key, "-bool", "YES")


def cmd_launch(a):
    saved = accessibility_off(a.udid)
    try:
        measure_launches(a)
    finally:
        restore_accessibility(a.udid, saved)


def measure_launches(a):
    launch_args = a.launch_arg or []
    runs = []
    if a.mode == "cold":
        # First launch after a fresh install: no dyld closure, launch snapshot or
        # app data yet. The closest a simulator gets to a cold start.
        for i in range(a.warmup + a.runs):
            simctl("uninstall", a.udid, a.bundle, check=False)
            simctl("install", a.udid, a.app)
            r = launch_once(a.udid, a.bundle, launch_args, a.settle, a.pause, a.timeout)
            print(f"  cold {i + 1}: {r['ms']:.0f} ms, {r['footprint_mb']:.1f} MB, load {r['load1']:.2f}", file=sys.stderr)
            if i >= a.warmup:
                runs.append(r)
    else:
        if not a.no_install:
            simctl("uninstall", a.udid, a.bundle, check=False)
            simctl("install", a.udid, a.app)
        for i in range(a.warmup + a.runs):
            r = launch_once(a.udid, a.bundle, launch_args, a.settle, a.pause, a.timeout)
            print(f"  warm {i + 1}: {r['ms']:.0f} ms, {r['footprint_mb']:.1f} MB, load {r['load1']:.2f}", file=sys.stderr)
            if i >= a.warmup:
                runs.append(r)
    result = {
        "label": a.label,
        "mode": a.mode,
        "bundle": a.bundle,
        "app": a.app,
        "launch_args": launch_args,
        "udid": a.udid,
        "warmup": a.warmup,
        "launch_ms": summarize([r["ms"] for r in runs]),
        "footprint_mb": summarize([r["footprint_mb"] for r in runs]),
        "load1": summarize([r["load1"] for r in runs]),
        "runs": runs,
        "recorded": dt.datetime.now().isoformat(timespec="seconds"),
    }
    with open(a.out, "w") as f:
        json.dump(result, f, indent=2)
    print(json.dumps({k: result[k] for k in ("label", "mode", "launch_ms", "footprint_mb", "load1")}))


def cmd_seed(a):
    container = simctl("get_app_container", a.udid, a.bundle, "data").strip()
    path = os.path.join(container, "Documents", "pennywise_shared.db")
    if not os.path.exists(path):
        raise SystemExit(f"{path} is missing: launch the legacy app once (past onboarding) first")
    db = sqlite3.connect(path)
    cols = {row[1]: row for row in db.execute("PRAGMA table_info(shared_transactions)")}
    try:
        categories = [r[0] for r in db.execute("SELECT name FROM shared_categories WHERE name != ''")]
    except sqlite3.Error:
        categories = []
    categories = categories or ["Food & Dining", "Groceries", "Transportation", "Shopping", "Entertainment"]
    db.execute("DELETE FROM shared_transactions WHERE transaction_hash LIKE 'perf-seed-%'")
    rng = random.Random(42)
    now = int(time.time() * 1000)
    day = 86_400_000
    merchants = ["Demo Market", "Sample Cafe", "Example Fuel", "Test Pharmacy", "Mock Books", "Placeholder Rail"]
    currencies = ["INR", "INR", "INR", "USD", "AED"]  # every amount carries its own currency
    rows = []
    for i in range(a.rows):
        occurred = now - rng.randrange(a.days * day)
        income = i % 25 == 0
        row = {
            "amount_minor": rng.randrange(500, 500_000),
            "merchant_name": "Placeholder Salary" if income else rng.choice(merchants),
            "category": "Salary" if income else rng.choice(categories),
            "transaction_type": "INCOME" if income else "EXPENSE",
            "occurred_at_epoch_millis": occurred,
            "currency": rng.choice(currencies),
            "transaction_hash": f"perf-seed-{i}",
            "is_deleted": 0,
            "created_at_epoch_millis": occurred,
            "updated_at_epoch_millis": occurred,
            "is_refund": 0,
            "excluded_from_analytics": 0,
            "is_transfer_in": 0,
        }
        if "profile_id" in cols:
            row["profile_id"] = cols["profile_id"][4] or ""
        rows.append({k: v for k, v in row.items() if k in cols})
    keys = list(rows[0])
    db.executemany(
        f"INSERT INTO shared_transactions ({', '.join(keys)}) VALUES ({', '.join('?' for _ in keys)})",
        [tuple(r[k] for k in keys) for r in rows],
    )
    db.commit()
    total = db.execute("SELECT COUNT(*) FROM shared_transactions WHERE is_deleted = 0").fetchone()[0]
    db.close()
    print(f"seeded {a.rows} synthetic rows over {a.days} days; {total} live rows in {path}")


def cmd_report(a):
    print("| App | Launch | Median ms | p90 ms | Footprint median MB | Runs | Load (1 min) median |")
    print("|---|---|---|---|---|---|---|")
    for path in a.files:
        r = json.load(open(path))
        lm, fp, ld = r["launch_ms"], r["footprint_mb"], r["load1"]
        print(f"| {r['label']} | {r['mode']} | {lm['median']:.0f} | {lm['p90']:.0f} | {fp['median']:.1f} | {lm['n']} | {ld['median']:.2f} |")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("launch")
    p.add_argument("--udid", required=True)
    p.add_argument("--bundle", required=True)
    p.add_argument("--app", required=True, help="the .app to install")
    p.add_argument("--label", required=True)
    p.add_argument("--mode", choices=["cold", "warm"], required=True)
    p.add_argument("--runs", type=int, default=5)
    p.add_argument("--warmup", type=int, default=1)
    p.add_argument("--settle", type=float, default=5, help="seconds after the first frame before reading memory")
    p.add_argument("--pause", type=float, default=3, help="seconds of quiet before each launch")
    p.add_argument("--timeout", type=float, default=60)
    p.add_argument("--no-install", action="store_true", help="warm: keep the installed app and its data")
    p.add_argument("--launch-arg", action="append", help="repeat for each argument, e.g. --launch-arg=-pwMockRows")
    p.add_argument("--out", required=True)
    p.set_defaults(func=cmd_launch)

    p = sub.add_parser("seed")
    p.add_argument("--udid", required=True)
    p.add_argument("--bundle", default="com.pennywiseai.iosApp")
    p.add_argument("--rows", type=int, default=10_000)
    p.add_argument("--days", type=int, default=365)
    p.set_defaults(func=cmd_seed)

    p = sub.add_parser("report")
    p.add_argument("files", nargs="+")
    p.set_defaults(func=cmd_report)

    a = ap.parse_args()
    a.func(a)


if __name__ == "__main__":
    main()
