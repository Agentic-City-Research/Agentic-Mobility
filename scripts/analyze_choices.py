"""Read-only descriptive analysis of choice changes; no behavioral or causal assumptions."""
import argparse
import gzip
import json
from collections import Counter, defaultdict
from pathlib import Path


def rows(path):
    if not path.exists():
        return
    opener = gzip.open if path.suffix == ".gz" else open
    with opener(path, "rt", encoding="utf-8") as stream:
        for line in stream:
            if line.strip():
                yield json.loads(line)


def resolve(folder, name):
    for candidate in (
        folder / "traveler" / (name + ".jsonl.gz"),
        folder / "traveler" / (name + ".jsonl"),
        folder / (name + ".jsonl.gz"),
        folder / (name + ".jsonl"),
    ):
        if candidate.exists():
            return candidate
    return folder / "traveler" / (name + ".jsonl.gz")


def analyze(folder):
    groups = defaultdict(Counter)
    positions = Counter()
    by_day = defaultdict(Counter)
    transitions = 0
    for row in rows(resolve(folder, "choice-transitions")):
        transitions += 1
        switched = row["switchedFromLastChoice"]
        if switched is None:
            continue
        previous = row["previousExperience"]
        labels = ["all_with_previous_choice"]
        if previous["arrivalSeconds"] is None:
            labels.append("after_unfinished_trip")
        elif previous["lateSeconds"] is not None:
            labels.append("after_late_trip" if previous["lateSeconds"] > 0 else "after_on_time_trip")
        if previous["stuck"]:
            labels.append("after_stuck_trip")
        current = {x["routeId"]: x for x in row["currentForecasts"]}
        past = {x["routeId"]: x for x in (row["previousForecasts"] or [])}
        shared = current.keys() & past.keys()
        if any(
            current[k]["estimatedMonetaryCost"] is not None
            and past[k]["estimatedMonetaryCost"] is not None
            and abs(current[k]["estimatedMonetaryCost"] - past[k]["estimatedMonetaryCost"]) > 1e-9
            for k in shared
        ):
            labels.append("after_cost_information_change")
        if any(abs(current[k]["expectedCarSeconds"] - past[k]["expectedCarSeconds"]) > 1.0 for k in shared):
            labels.append("after_driving_time_prediction_change_over_1s")
        for label in labels:
            groups[label]["decisions"] += 1
            groups[label]["switches"] += bool(switched)
        by_day[row["day"]]["decisions_with_previous"] += 1
        by_day[row["day"]]["switches"] += bool(switched)
    successful = repairs = 0
    latency_ms = 0.0
    for row in rows(resolve(folder, "llm-results")):
        successful += 1
        repairs += row["repairCount"]
        latency_ms += row["elapsedMillis"]
        order = row["candidateOrder"]
        positions[str(order.index(row["routeId"]) + 1)] += 1
    calls = failed_calls = invalid_outputs = missing_usage = 0
    prompt_tokens = completion_tokens = 0
    for row in rows(resolve(folder, "attempts")):
        calls += 1
        failed_calls += row.get("failureKind") == "call"
        invalid_outputs += row.get("failureKind") == "output"
        usage = row.get("usage")
        if usage is None:
            missing_usage += 1
        else:
            prompt_tokens += usage["promptTokens"]
            completion_tokens += usage["completionTokens"]
    memory_updates = memory_repairs = memory_chars = 0
    memory_latency = 0.0
    for row in rows(resolve(folder, "memory-updates")):
        if not row.get("committed", False):
            continue
        memory_updates += 1
        memory_repairs += row["repairCount"]
        memory_chars += len(row["memory"])
        memory_latency += row["elapsedMillis"]
    memory_calls = memory_failed = memory_invalid = memory_missing = 0
    memory_prompt_tokens = memory_completion_tokens = 0
    for row in rows(resolve(folder, "memory-attempts")):
        memory_calls += 1
        memory_failed += row.get("failureKind") == "call"
        memory_invalid += row.get("failureKind") == "output"
        usage = row.get("usage")
        if usage is None:
            memory_missing += 1
        else:
            memory_prompt_tokens += usage["promptTokens"]
            memory_completion_tokens += usage["completionTokens"]
    return {
        "interpretation": "Descriptive association only; groups overlap, no causal or human-habit inference. Display-position totals must also be interpreted against available candidate counts and order conditions.",
        "transitions": transitions,
        "conditional_switching": {
            k: dict(v, switch_fraction=v["switches"] / v["decisions"])
            for k, v in sorted(groups.items())
        },
        "daily_switching": {str(k): dict(v) for k, v in sorted(by_day.items())},
        "llm": {
            "successful_decisions": successful,
            "output_repairs": repairs,
            "client_calls": calls,
            "failed_calls": failed_calls,
            "invalid_outputs": invalid_outputs,
            "calls_without_reported_usage": missing_usage,
            "reported_prompt_tokens": prompt_tokens,
            "reported_completion_tokens": completion_tokens,
            "mean_total_decision_millis": latency_ms / successful if successful else None,
            "chosen_display_positions": dict(sorted(positions.items())),
        },
        "memory": {
            "committed_updates": memory_updates,
            "output_repairs_in_committed_updates": memory_repairs,
            "client_calls": memory_calls,
            "failed_calls": memory_failed,
            "invalid_outputs": memory_invalid,
            "calls_without_reported_usage": memory_missing,
            "reported_prompt_tokens": memory_prompt_tokens,
            "reported_completion_tokens": memory_completion_tokens,
            "mean_summary_characters": memory_chars / memory_updates if memory_updates else None,
            "mean_total_update_millis": memory_latency / memory_updates if memory_updates else None,
        },
        "total_llm_client_calls": calls + memory_calls,
        "total_reported_tokens": prompt_tokens + completion_tokens + memory_prompt_tokens + memory_completion_tokens,
        "call_scope": "Traveler choices and memories. Manager calls are recorded separately in api-usage.json.",
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--agentic", "--morning", dest="agentic", required=True, type=Path,
                        help="Completed experiment's agentic directory")
    args = parser.parse_args()
    if not resolve(args.agentic, "choice-transitions").exists():
        parser.error("choice-transitions.jsonl[.gz] not found in agentic/traveler/")
    print(json.dumps(analyze(args.agentic), ensure_ascii=False, indent=2))
