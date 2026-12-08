#!/usr/bin/env python3
"""Compute paper-aligned summary and daily metrics from a sealed agentic/ archive.

Reads agentic/panel/trip-panel.csv.gz, agentic/summary/metrics.jsonl.gz,
agentic/manifest.json, and agentic/api-usage.json using only the Python standard library.
"""
from __future__ import annotations

import argparse
import csv
import gzip
import json
from collections import Counter, defaultdict
from pathlib import Path


def resolve_archive(path: Path) -> Path:
    if (path / "panel" / "trip-panel.csv.gz").is_file():
        return path
    nested = path / "agentic"
    if (nested / "panel" / "trip-panel.csv.gz").is_file():
        return nested
    raise FileNotFoundError(f"Could not find panel/trip-panel.csv.gz under {path}")


def open_text(path: Path):
    return gzip.open(path, "rt", encoding="utf-8") if path.suffix == ".gz" else path.open("rt", encoding="utf-8")


def parse_float(value: str):
    return None if value == "" else float(value)


def parse_int(value: str):
    return None if value == "" else int(value)


def parse_bool(value: str):
    if value == "":
        return None
    return value.lower() == "true"


def mean(values):
    return sum(values) / len(values) if values else None


def summarize(archive: Path, start_day: int | None = None, end_day: int | None = None) -> dict:
    manifest = json.loads((archive / "manifest.json").read_text(encoding="utf-8"))
    status = json.loads((archive / "status.json").read_text(encoding="utf-8"))
    api_usage_path = archive / "api-usage.json"
    api_usage = json.loads(api_usage_path.read_text(encoding="utf-8")) if api_usage_path.is_file() else {}

    sim_pop = manifest.get("simulatedPopulation")
    metrics_by_day = {}
    metrics_path = archive / "summary" / "metrics.jsonl.gz"
    if metrics_path.is_file():
        with open_text(metrics_path) as handle:
            for line in handle:
                if not line.strip():
                    continue
                row = json.loads(line)
                metrics_by_day[int(row["day"])] = row

    day_acc = defaultdict(lambda: {
        "n": 0,
        "controlled": 0,
        "multi_route": 0,
        "route_switches": 0,
        "route_transitions": 0,
        "multi_route_switches": 0,
        "multi_route_transitions": 0,
        "dep_switches": 0,
        "dep_transitions": 0,
        "dep_shifts_s": [],
        "car_s": [],
        "door_s": [],
        "work_targets": 0,
        "work_late": 0,
        "completed_od": 0,
        "completed_car": 0,
        "stuck": 0,
        "toll_paid": 0.0,
        "plan_match_checked": 0,
        "plan_match_ok": 0,
        "route_match_checked": 0,
        "route_match_ok": 0,
        "repaired_decisions": 0,
        "total_repairs": 0,
        "memory_updates": 0,
        "od_route_counts": Counter(),
    })

    panel_path = archive / "panel" / "trip-panel.csv.gz"
    with open_text(panel_path) as handle:
        reader = csv.DictReader(handle)
        for row in reader:
            day = int(row["day"])
            if start_day is not None and day < start_day:
                continue
            if end_day is not None and day > end_day:
                continue
            acc = day_acc[day]
            acc["n"] += 1
            controlled = parse_bool(row["controlled"]) is True
            if controlled:
                acc["controlled"] += 1
            multi = parse_bool(row["multiRouteEligible"]) is True
            if multi:
                acc["multi_route"] += 1

            r_sw = parse_bool(row["routeSwitched"])
            if r_sw is not None:
                acc["route_transitions"] += 1
                if r_sw:
                    acc["route_switches"] += 1
                if multi:
                    acc["multi_route_transitions"] += 1
                    if r_sw:
                        acc["multi_route_switches"] += 1

            d_sw = parse_bool(row["departureSwitched"])
            if d_sw is not None:
                acc["dep_transitions"] += 1
                if d_sw:
                    acc["dep_switches"] += 1

            shift = parse_float(row["departureShiftSeconds"])
            if shift is not None:
                acc["dep_shifts_s"].append(shift)

            car_s = parse_float(row["carSeconds"])
            if car_s is not None:
                acc["car_s"].append(car_s)
            door_s = parse_float(row["doorSeconds"])
            if door_s is not None:
                acc["door_s"].append(door_s)

            if parse_bool(row["workTarget"]) is True:
                acc["work_targets"] += 1
                if parse_bool(row["workLate"]) is True:
                    acc["work_late"] += 1

            if parse_bool(row["completedOd"]) is True:
                acc["completed_od"] += 1
            if parse_bool(row["completedCar"]) is True:
                acc["completed_car"] += 1
            if parse_bool(row["stuck"]) is True:
                acc["stuck"] += 1

            toll = parse_float(row["tollPaid"])
            if toll is not None:
                acc["toll_paid"] += toll

            plan_ok = parse_bool(row["planTimeMatchesChoice"])
            if plan_ok is not None:
                acc["plan_match_checked"] += 1
                if plan_ok:
                    acc["plan_match_ok"] += 1
            route_ok = parse_bool(row["completedRouteMatches"])
            if route_ok is not None:
                acc["route_match_checked"] += 1
                if route_ok:
                    acc["route_match_ok"] += 1

            repairs = parse_int(row["llmRepairCount"])
            if repairs is not None and repairs > 0:
                acc["repaired_decisions"] += 1
                acc["total_repairs"] += repairs

            if parse_bool(row["memoryUpdatedAfterDay"]) is True:
                acc["memory_updates"] += 1

            acc["od_route_counts"][(row["odId"], row["routeFingerprint"])] += 1

    days = sorted(day_acc.keys())
    daily_rows = []
    prev_counts = None
    prev_day = None

    for day in days:
        acc = day_acc[day]
        n = acc["n"]
        overall_r = (100.0 * acc["route_switches"] / acc["route_transitions"]) if acc["route_transitions"] else None
        multi_r = (100.0 * acc["multi_route_switches"] / acc["multi_route_transitions"]) if acc["multi_route_transitions"] else None
        dep_a = (100.0 * acc["dep_switches"] / acc["dep_transitions"]) if acc["dep_transitions"] else None

        net_turnover_q = None
        if prev_counts is not None and prev_day == day - 1 and n > 0:
            keys = set(prev_counts.keys()) | set(acc["od_route_counts"].keys())
            l1 = sum(abs(acc["od_route_counts"][k] - prev_counts[k]) for k in keys)
            net_turnover_q = 100.0 * l1 / (2.0 * n)
        prev_counts = acc["od_route_counts"]
        prev_day = day

        pop_car_min = None
        m = metrics_by_day.get(day)
        if m and sim_pop:
            fd = m.get("fullDayCarTravel") or {}
            car_h = fd.get("totalCarPersonHours")
            if car_h is None:
                car_h = fd.get("completedCarPersonHours")
            if car_h is not None:
                pop_car_min = 60.0 * float(car_h) / float(sim_pop)

        target_car_min = (mean(acc["car_s"]) / 60.0) if acc["car_s"] else None
        target_door_min = (mean(acc["door_s"]) / 60.0) if acc["door_s"] else None
        work_late_pct = (100.0 * acc["work_late"] / acc["work_targets"]) if acc["work_targets"] else None
        dep_shift_min = (mean(acc["dep_shifts_s"]) / 60.0) if acc["dep_shifts_s"] else None

        daily_rows.append({
            "day": day,
            "target_trips": n,
            "daily_car_time_min_per_person": pop_car_min,
            "target_car_time_min": target_car_min,
            "target_door_time_min": target_door_min,
            "work_late_pct": work_late_pct,
            "overall_route_change_pct": overall_r,
            "multi_route_change_pct": multi_r,
            "departure_change_pct": dep_a,
            "route_flow_net_turnover_pct": net_turnover_q,
            "mean_departure_shift_min": dep_shift_min,
            "completion_rate_pct": (100.0 * acc["completed_od"] / n) if n else None,
            "stuck_trips": acc["stuck"],
            "total_target_toll_paid": acc["toll_paid"],
        })

    def window_mean(key: str):
        vals = [r[key] for r in daily_rows if r[key] is not None]
        return mean(vals)

    controlled_total = sum(day_acc[d]["controlled"] for d in days)
    repaired_total = sum(day_acc[d]["repaired_decisions"] for d in days)
    plan_checked = sum(day_acc[d]["plan_match_checked"] for d in days)
    plan_ok = sum(day_acc[d]["plan_match_ok"] for d in days)
    route_checked = sum(day_acc[d]["route_match_checked"] for d in days)
    route_ok = sum(day_acc[d]["route_match_ok"] for d in days)

    return {
        "archive": str(archive),
        "complete": status.get("complete"),
        "integrity_verified": status.get("integrityVerified"),
        "days_analyzed": len(days),
        "day_range": [days[0], days[-1]] if days else [],
        "simulated_population": sim_pop,
        "cohort_trips": manifest.get("cohortTrips"),
        "controlled_trips": manifest.get("controlledTrips"),
        "choice_policy": manifest.get("choicePolicy"),
        "manager_enabled": manifest.get("managerEnabled"),
        "window_means": {
            "daily_car_time_min_per_person": window_mean("daily_car_time_min_per_person"),
            "target_car_time_min": window_mean("target_car_time_min"),
            "target_door_time_min": window_mean("target_door_time_min"),
            "work_late_pct": window_mean("work_late_pct"),
            "overall_route_change_pct": window_mean("overall_route_change_pct"),
            "multi_route_change_pct": window_mean("multi_route_change_pct"),
            "departure_change_pct": window_mean("departure_change_pct"),
            "route_flow_net_turnover_pct": window_mean("route_flow_net_turnover_pct"),
            "mean_departure_shift_min": window_mean("mean_departure_shift_min"),
            "completion_rate_pct": window_mean("completion_rate_pct"),
            "mean_daily_target_toll_paid": window_mean("total_target_toll_paid"),
        },
        "audit": {
            "controlled_trip_days": controlled_total,
            "plan_time_matches_choice": f"{plan_ok}/{plan_checked}",
            "completed_route_matches_choice": f"{route_ok}/{route_checked}",
            "repaired_decisions": repaired_total,
            "repaired_decision_pct": (100.0 * repaired_total / controlled_total) if controlled_total else 0.0,
            "total_decision_repairs": sum(day_acc[d]["total_repairs"] for d in days),
            "memory_updates_recorded": sum(day_acc[d]["memory_updates"] for d in days),
            "total_stuck_trip_days": sum(day_acc[d]["stuck"] for d in days),
        },
        "api_usage": {
            "requests": api_usage.get("requests"),
            "attempted_total_calls": api_usage.get("attemptedTotalCalls"),
            "prompt_tokens": api_usage.get("promptTokens"),
            "completion_tokens": api_usage.get("completionTokens"),
            "total_tokens": api_usage.get("totalTokens"),
        },
        "daily": daily_rows,
    }


def fmt(value, digits=2):
    return "n/a" if value is None else f"{value:.{digits}f}"


def print_table(result: dict) -> None:
    wm = result["window_means"]
    au = result["audit"]
    print(f"Archive: {result['archive']}")
    print(f"Days: {result['days_analyzed']} ({result['day_range']}) | Complete: {result['complete']} | Integrity: {result['integrity_verified']}")
    print(f"Policy: {result['choice_policy']} | Manager: {result['manager_enabled']} | Pop: {result['simulated_population']} | Cohort: {result['cohort_trips']}")
    print()
    print("| Metric | Window Mean |")
    print("| :--- | ---: |")
    print(f"| Daily car time (min/person, Eq. 3) | {fmt(wm['daily_car_time_min_per_person'])} |")
    print(f"| Target car time (min/trip) | {fmt(wm['target_car_time_min'])} |")
    print(f"| Work late-arrival rate (%) | {fmt(wm['work_late_pct'])} |")
    print(f"| Overall route changes (%, Eq. 1) | {fmt(wm['overall_route_change_pct'])} |")
    print(f"| Multi-route changes (%, Eq. 1) | {fmt(wm['multi_route_change_pct'])} |")
    print(f"| Departure-time changes (%, Eq. 1) | {fmt(wm['departure_change_pct'])} |")
    print(f"| OD route-flow net turnover (%, Eq. 2) | {fmt(wm['route_flow_net_turnover_pct'])} |")
    print(f"| Mean departure shift (min) | {fmt(wm['mean_departure_shift_min'])} |")
    print(f"| Completion rate (%) | {fmt(wm['completion_rate_pct'])} |")
    print()
    print(f"Execution audit: plan={au['plan_time_matches_choice']}, route={au['completed_route_matches_choice']}, "
          f"repairs={au['repaired_decisions']} ({fmt(au['repaired_decision_pct'], 3)}%), "
          f"memory_updates={au['memory_updates_recorded']}, stuck={au['total_stuck_trip_days']}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run_or_agentic_dir", type=Path, help="Path to run output directory or its agentic/ subdirectory")
    parser.add_argument("--start-day", type=int, default=None, help="Inclusive 0-based start day filter")
    parser.add_argument("--end-day", type=int, default=None, help="Inclusive 0-based end day filter")
    parser.add_argument("--table", action="store_true", help="Print a Markdown summary table instead of JSON")
    parser.add_argument("--include-daily", action="store_true", help="Include per-day array in JSON stdout")
    parser.add_argument("--daily-csv", type=Path, default=None, help="Optional output CSV path for per-day series")
    args = parser.parse_args()

    archive = resolve_archive(args.run_or_agentic_dir)
    result = summarize(archive, args.start_day, args.end_day)
    if args.daily_csv is not None:
        args.daily_csv.parent.mkdir(parents=True, exist_ok=True)
        daily = result["daily"]
        if daily:
            with args.daily_csv.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=list(daily[0].keys()))
                writer.writeheader()
                writer.writerows(daily)
    if args.table:
        print_table(result)
    else:
        output = dict(result)
        if not args.include_daily:
            output.pop("daily", None)
        print(json.dumps(output, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
