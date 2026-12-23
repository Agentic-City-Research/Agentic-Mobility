# Three-Seed Sioux Falls 2×2 Experiment Archive (`Seeds 268, 4711, 9261`)

[Experiment archives](../README.md) · [Documentation](../../../README.md) · [Figure inventory](../../../assets/README.md)

This archive records the multi-seed 2×2 dual-agent benchmark on the 10% Sioux Falls scenario (`8,411` agents, `16,822` all-day car legs/day, `5,846` controlled morning target trips) summarized on the [repository homepage](../../../../README.md#experiments).

## Protocol and Integrity Audit

All six LLM runs and six paired `Native` / `Native + Manager` baselines share the exact same sampled population (`simulatedPopulation = 8,411`, shared population SHA-256) and pass `complete = true`, `integrityVerified = true`, `unexpectedShutdown = false`, with **100% car-leg completion (0 stuck)**.

- **Traveler agents:** `Qwen3.5-9B` (`FP8`, `T = 0.6`), joint route–departure selection with historical navigation ETAs and periodic 5-day natural-language reflection.
- **Pricing manager:** `DeepSeek` (`grounded` prompt), zero-toll warm-up on simulation Days 1–20, scheduled policy reviews every 30 days (Days 21, 51, 81, 111), and 10-day reflection intervals.
- **Baselines:** Paired `Native` MATSim replanning and `Native + Manager` (`grounded`) under identical seeds and population.

| Seed | `informed` share | Horizon (`LLM / Joint`) | Warm-up D1–20 bias (`Joint − LLM`) | Valid manager policies | Complete manager reflections | Traveler JSON repair (`LLM / Joint`) | Total API calls (`LLM / Joint`) |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **268** | **0.5** (`2,923 / 2,923`) | 120d / 120d | −6.1 h (−0.06%) | 4 / 4 | 12 / 12 | 127 / 200 (0.018% / 0.029%) | 841,988 / 842,066 |
| **4711** | **1.0** (`5,846 / 0`) | 120d / 120d | −192.2 h (−1.94%) | 4 / 4 | 12 / 12 | 191 / 177 (0.027% / 0.025%) | 842,063 / 842,045 |
| **9261** | **1.0** (`5,846 / 0`) | 120d / 80d | +199.0 h (+2.03%) | 2 / 2 | 8 / 8 | 52 / 100 (0.015% / 0.029%) | 841,923 / 561,368 |
| **3-Seed Mean** | — | Common **80d** | **+0.01 ± 1.99%** | **10 / 10 (100%)** | **32 / 32 (100%)** | **~0.025%** | — |

> **Protocol note:** Because `Seed 9261` `LLM + Manager` ran through Day 80 and `Seed 268` used a 50/50 `informed`/`uninformed` split (enabling the within-run toll-transparency ablation in [`table8_seed268_informed_did.csv`](data/table8_seed268_informed_did.csv)), we report three transparent aggregations across all tables: (1) the common 3-seed window (`Days 21–80`), (2) the matched `informed = 1.0` 2-seed mean (`Seeds 4711 + 9261`, `Days 21–80`), and (3) the full 120-day 2-seed horizon (`Seeds 268 + 4711`, `Days 21–120`).

## Summary Tables

### 2×2 Core Mobility Outcomes (Common Window, Days 21–80)

Source: [`data/table1_2x2_windows.csv`](data/table1_2x2_windows.csv) (`16,822` completed daily car trips across `8,411` agents; `1 min/trip = 280.4 person-h/day`)

| Seed (`info`) | Native (min/trip) | Native + Mgr (min/trip) | Native effect | LLM (min/trip) | LLM + Mgr (min/trip) | LLM effect | DiD (`LLM − Nat`) | LLM wait change | LLM road delay | LLM on-time | Daily toll | Efficiency (`h/1k`) |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **268** (`0.5`) | 20.2 | 18.8 | −6.90% | 32.0 | **27.1** | **−15.17%** | −8.27 pp | −26.50% | −8.72% | +0.39 pp | 12,217 | 111.3 |
| **4711** (`1.0`) | 20.1 | 19.6 | −2.82% | 32.7 | **27.8** | **−15.19%** | −12.37 pp | −25.94% | −9.51% | +1.18 pp | 5,727 | **243.4** |
| **9261** (`1.0`) | 20.2 | 18.7 | −7.68% | 32.3 | **28.5** | **−11.77%** | −4.09 pp | −27.34% | −0.24% | −0.30 pp | 47,512 | 22.4 |
| **3-Seed Mean ± SD** | 20.2 | 19.0 | **−5.80 ± 2.61%** | 32.3 | **27.8** | **−14.04 ± 1.97%** | **−8.24 ± 4.14 pp** | **−26.59%** | **−6.16%** | **+0.42 pp** | 21,819 | 125.7 |
| **`info=1.0` Mean** | 20.2 | 19.1 | −5.25% | 32.5 | 28.1 | **−13.48%** | **−8.23 pp** | −26.64% | −4.88% | +0.44 pp | 26,620 | 132.9 |

*(Aggregate system totals in `person-h/day` are preserved verbatim in [`data/table1_2x2_windows.csv`](data/table1_2x2_windows.csv): 3-seed mean `Native 5,657.7 → 5,329.3 h/d`, `LLM 9,063.1 → 7,790.2 h/d`.)*

### Key Mechanism Findings

1. **AM-to-PM cascade and origin captivity** ([`table3_ampm_decomposition.csv`](data/table3_ampm_decomposition.csv)): All-day tolls consistently cut afternoon work-origin queues (`−1,196` to `−1,280 h/day`, with `50_1` down `76–84%` and `29_4` down `33–38%`). Targeted tolls (`Seeds 268, 4711`) also cut AM congestion (`−184` to `−216 h/day`), whereas `Native + Manager` worsens AM congestion in all three seeds (`+22` to `+59 h/day`). Origin link `56_8` shows persistent origin captivity (`307–320 → 286–328 h/day`) across toll levels `1.0–3.0`.
2. **Surgical vs. blanket pricing** ([`table2_manager_adaptation.csv`](data/table2_manager_adaptation.csv)): Focused 5-link pricing (`Seed 4711`, `hold → hold → hold`, `243 h / 1k toll`) achieves **11× higher time-saving efficiency** than blanket 20→27-link high pricing (`Seed 9261`, `22 h / 1k toll`), which provokes excess route switching (`4.65% → 6.66%`) and increases morning road delay (`+137 h/day`).
3. **Toll transparency reduces blind churn** ([`table8_seed268_informed_did.csv`](data/table8_seed268_informed_did.csv)): Under expanded dynamic pricing (`Days 81–120`, 19 tolled links), `Informed` (`n = 2,345`) and `Uninformed` (`n = 2,342`) exposed travelers pay identical daily tolls (`1.981` vs. `1.991`), yet `Informed` travelers experience **3.55 min shorter car time** and **2.14 pp lower lateness** by avoiding trial-and-error switching (`ΔrSw +0.26` vs. `+1.13 pp`).
4. **Persona heterogeneity** ([`table6_profile_heterogeneity.csv`](data/table6_profile_heterogeneity.csv)): Decision style (`AGGRESSIVE` vs. `CONSERVATIVE`) and work timeliness (`MUST_ON_TIME` → `EARLY_ARRIVAL` → `SLIGHT_LATE`) stratify departure timing and lateness monotonically across all three seeds, while income-tier toll differences remain mild under network-wide congestion and origin captivity.

## Data Files

| File | Description |
| :--- | :--- |
| [`data/table1_2x2_windows.csv`](data/table1_2x2_windows.csv) | 2×2 performance and DiD across warm-up, per-cycle, 80-day, and 120-day windows for all three seeds. |
| [`data/table2_manager_adaptation.csv`](data/table2_manager_adaptation.csv) | Manager policy schedule, link counts, entry-queue overlap, Jaccard similarity, and per-cycle efficiency. |
| [`data/table3_ampm_decomposition.csv`](data/table3_ampm_decomposition.csv) | AM vs. PM entry-waiting and in-network road delay decomposition, plus `56_8`, `29_4`, `50_1`, `50_2` queue totals. |
| [`data/table4_traveler_cohort.csv`](data/table4_traveler_cohort.csv) | Controlled morning cohort car time, entry wait, departure shift, route/departure switch rates, and lateness. |
| [`data/table5_exposed_unexposed.csv`](data/table5_exposed_unexposed.csv) | Exposed vs. unexposed subgroup outcomes and toll incidence (Days 21–80). |
| [`data/table6_profile_heterogeneity.csv`](data/table6_profile_heterogeneity.csv) | 3-seed breakdown across synthetic `income`, `decisionStyle`, and `workTimeliness` profiles. |
| [`data/table7_revenue_split.csv`](data/table7_revenue_split.csv) | Daily toll revenue split between controlled morning LLM trips and afternoon/background trips. |
| [`data/table8_seed268_informed_did.csv`](data/table8_seed268_informed_did.csv) | Seed 268 paired within-run `Informed` vs. `Uninformed` contrast across all five policy phases. |

## Associated Figures

- [`multiseed_outcomes.png`](../../../assets/figures/multiseed_outcomes.png) ([SVG](../../../assets/figures/multiseed_outcomes.svg)) — 3-seed daily trajectories (`Days 1–80`) and aligned AM/PM peak congestion bars.
- [`multiseed_mechanisms.png`](../../../assets/figures/multiseed_mechanisms.png) ([SVG](../../../assets/figures/multiseed_mechanisms.svg)) — Seed 268 toll-transparency ablation and 3-seed traveler profile heterogeneity.
- [`seed4711_day100_am_comparison.gif`](../../../assets/figures/seed4711_day100_am_comparison.gif) — Seed 4711 Day 100 morning-peak (`06:00–09:30`) QSim replay animation.
