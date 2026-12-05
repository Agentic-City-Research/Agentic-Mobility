# Mechanisms, network stability, and single-traveler QSim replay

[Documentation](../README.md) · [Experiment design](design-and-evaluation.md) · [Experiment archives](archives/README.md)

The [homepage experiments](../../README.md#experiments) connect individual decisions to system outcomes. The diagnostics track changes in individual choices, traffic across consecutive windows, and opportunities for one traveler to improve a trip while other plans stay fixed.

## What to measure in a new run

| Question | Keep and compare |
| --- | --- |
| When do travelers choose to leave? | Compare the selected offset from the original schedule with the realized car-leg departure. Report the distribution across time slots, actual departures, and waiting before network entry. |
| Where do changes appear? | Compare complete-link delay by link-entry hour with trip time that includes pre-entry waiting. Report target and background car time separately. |
| Is the system becoming more stable? | Use adjacent windows with the same effective policy and native plan-innovation rules. Compare all-day car time, completed-link delay, and the distribution of road-entry flows. |
| Can a traveler improve within the candidate set? | In a frozen single-day QSim replay, vary only that traveler's target action. Verify the original day before evaluating deviations. |

Report scenario, demand, capacity, seeds, policy activation, selection rules, window boundaries, and denominators. Record model-service calls separately from traffic simulation. The [methods guide](../architecture/methods-and-protocols.md) defines the choice, feedback, and execution interfaces.

## Archived seed-268 paper comparison

The [paper archive](archives/seed268-paper/README.md) covers five 100-day runs with one shared simulation seed and 16,822 people. Its historical action sets and outputs belong to the recorded executables. Rates below come from the [run-summary CSV](archives/seed268-paper/data/run-summary.csv), over 99 adjacent-day transitions.

| Configuration | Route changes | Route changes among multi-route targets | Departure changes | Target route-flow turnover |
| --- | ---: | ---: | ---: | ---: |
| MATSim | 5.26% | — | 20.05% | 3.88% |
| Constrained MNL | 48.55% | 63.52% | 85.24% | 23.47% |
| LLM Traveler | 3.08% | 4.03% | 29.45% | 2.21% |
| MATSim + Manager | 5.43% | — | 20.28% | 4.04% |
| LLM Traveler + Manager | 2.19% | 2.86% | 28.04% | 1.68% |

Overall rates use 11,793 targets. The multi-route measure uses 9,013 eligible targets and applies to fixed-candidate policies. Turnover is half the sum of absolute OD-route count changes divided by the target count. The selected case narratives trace choices and QSim execution for specific trips. See the [individual cases](archives/seed268-paper/individual-cases.md) and the [paper's collective dynamics and measurement sections](https://arxiv.org/html/2611.01918v1).

The paper's Joint pricing opportunities occurred on simulation Days 21, 51, and 81. Positive charging began on simulation Day 51. Native route and time innovation stopped on simulation Day 91. Distinguish those events when reading changes in route use or travel time.

## Supplementary mechanism and stability snapshots

The tables below summarize separate archived historical-build runs and the November 30–December 1, 2026 diagnostics. Seed 4711 used a 20% sample (16,822 people, 11,793 targets). The longer seed-268 run used a 10% sample (8,411 people, 5,846 targets). All days in this section are zero-based log days. The 10% seed-268 run and the 20% seed-268 paper demonstration have different inputs and windows.

### Departure time, congestion, and background travel

In the no-toll Traveler runs, 56.05% of seed-4711 targets and 55.82% of seed-268 targets selected the earliest available departure slot on Day 0. In Days 50–89, the proportions were 49.06% and 49.24%. In that later window, early, original, and latest slots together accounted for 91.37% and 90.16% of selected target departures, respectively.

| Seed, Days 50–89 | Native → Traveler targets starting a car leg at 06:00–07:00, per day | Target entry wait in that hour, min | Completed-link delay entered at 06:00–07:00, vehicle-hours/day | Completed-link delay entered at 08:00–09:00, vehicle-hours/day | Share of added all-day car time on background trips |
| --- | ---: | ---: | ---: | ---: | ---: |
| 4711 | 962 → 4,666 | 0.14 → 8.57 | 3.8 → 303.7 | 1,698.9 → 1,454.8 | 73.2% |
| 268 | 484 → 2,338 | 0.34 → 8.09 | 4.6 → 162.4 | 826.4 → 698.0 | 70.3% |

The full 06:00–09:00 link-delay window increased 6.04% and 5.01%, respectively. Summaries using only 07:00–09:00 omit the earlier peak. Background trips include the other legs of controlled travelers. The timing shifts and delay differences are observed configuration contrasts.

### Adjacent-window stability

| Configuration | Log day windows | All-day car time change | Completed-link delay change | Network link-flow share total variation |
| --- | --- | ---: | ---: | ---: |
| 4711 Traveler | 80–89 → 90–99 | −0.93% | −0.14% | 0.16% |
| 4711 Joint | 80–89 → 90–99 | −0.82% | −0.08% | 0.23% |
| 268 long Traveler | 95–114 → 115–134 | −3.56% | −4.37% | 0.22% |
| 268 long Joint | 95–114 → 115–134 | −3.55% | −2.22% | 0.30% |

The last column is half the summed absolute difference in each directed link's share of entries. Seed 4711's Day 90 cutoff stopped native creation of new routes and times. In the two five-day windows after that cutoff, Traveler car time changed +0.17% and delay −0.58%, and Joint car time changed −0.48% and delay −1.34%. Both seed-268 long-run windows allowed native innovation. Small changes in flow shares can coexist with continued reductions in time and delay. These windows characterize short-run behavior under their operating rules.


## Single-traveler QSim replay

1. Freeze one day's selected plans, network, facilities, capacity, executed toll policy, and simulation seed. Disable replanning, policy updates, and model calls.
2. Replay the original day and match completed legs, route sequences, departure times, traffic entry, and arrival against the recorded events.
3. In each independent branch, change one traveler's target route, departure time, or both. QSim recalculates the resulting traffic and queues. Verify the changed action and completion before scoring the branch.
4. Compare the original action's replayed cost with the minimum cost among the tested actions, including the original. Report the eligible set, tested set, replay failures, and the gain distribution.

The supplementary no-toll study used door-to-door minutes plus twice the minutes late, half the absolute difference between actual and original departure in minutes, and 1.55 equivalent minutes per kilometer. These weights define the comparison metric. The illustrative tolerance was 2 equivalent minutes. The study sampled two travelers from each of four strata defined by actual departure during or outside 07:00–09:00 and a single or multiple available routes. Seed 268 re-tested the same eight travelers on both dates.

| Snapshot | Travelers | Branches (alternatives) | Car legs exactly matched in original replay |
| --- | ---: | ---: | ---: |
| Seed 4711, Day 99 | 8 | 102 (94) | 33,644 / 33,644 |
| Seed 268, Day 100 | 8 | 120 (112) | 16,822 / 16,822 |
| Seed 268, Day 149 | 8 | 120 (112) | 16,822 / 16,822 |

| Best gain in equivalent minutes | 4711 Day 99 | 268 Day 100 | 268 Day 149 |
| --- | ---: | ---: | ---: |
| Mean, route change only | 0.12 | 4.28 | 3.08 |
| Mean, departure change only | 24.33 | 12.00 | 21.28 |
| Mean, joint choice | 24.33 | 17.31 | 25.25 |
| Median, joint choice | 24.40 | 15.25 | 26.48 |
| P90, joint choice | 33.83 | 33.55 | 31.14 |
| Maximum, joint choice | 34.72 | 42.54 | 31.23 |
| Joint gain above tolerance | 8/8 | 6/8 | 8/8 |

| Sensitivity check | 4711 Day 99 | 268 Day 100 | 268 Day 149 |
| --- | ---: | ---: | ---: |
| Remove the departure-shift penalty, mean gain | 12.51 | 7.65 | 8.05 |
| Door-to-door time only, mean gain in minutes | 13.63 | 8.32 | 8.73 |
| Travelers with a higher-scoring MATSim daily plan | 7/8 | 8/8 | 8/8 |

Between the two seed-268 snapshots, mean network car-leg time fell from 24.99 to 22.33 minutes and entry waiting fell from 11.88 to 10.29 minutes per leg. Mean best gain rose from 17.31 to 25.25 under the primary cost, while the two door-to-door-only gains stayed close. The snapshots straddle a native-innovation rule change on Day 135. The sample identifies realized improvement opportunities for a given day, action set, and cost. Estimating population prevalence or expected gains across days requires larger samples and independent snapshots.

These tables summarize the original baseline audits and branch-cost analyses from the supplementary runs. The full matching plans, events, runtime, and QSim replay harness were kept with those runs. The public [`MorningReplay` implementation](../../src/main/java/org/matsim/agentic/MorningReplay.java) repeats model choices from saved contexts. It leaves traffic unrun. See [saved-context replay](design-and-evaluation.md#saved-context-replay) for that separate diagnostic.
