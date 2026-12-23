<div align="center">

<h1>AgenticMobility</h1>

<p><strong>Exploring how individual AI decisions shape collective mobility.</strong></p>

<p>
  <a href="https://arxiv.org/abs/2611.01918"><img src="https://img.shields.io/badge/arXiv-2611.01918-b31b1b?style=flat" alt="arXiv:2611.01918"></a>
  <a href="#quickstart"><img src="https://img.shields.io/badge/Java-25-blue?style=flat" alt="Requires Java 25"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--2.0-blue?style=flat" alt="License: GPL-2.0"></a>
</p>

Part of [AgenticCity](https://github.com/Agentic-City-Research), **AgenticMobility** is an open-source research platform coupling LLM-powered **traveler agents** and **pricing manager agents** with MATSim to study how AI agents adapt over time, interact through shared road networks, and collectively shape urban mobility.

[📚 Paper](https://arxiv.org/abs/2611.01918) · [🧩 How It Works](#how-it-works) · [🚀 Quickstart](#quickstart) · [🧪 Results](#experiments) · [📖 Docs](#documentation) · [💬 Discussions](https://github.com/Agentic-City-Research/Agentic-Mobility/discussions)

</div>


<a id="see-it-in-action"></a>
## 🎬 See AgenticMobility in Action

> **What happens when thousands of AI travelers share one road network — and an AI manager prices it?**

Below is a Sioux Falls morning-peak (`06:00–09:30`) simulation replay on **Day 100** comparing **LLM Traveler agents (No Toll)** against **LLM Travelers + Grounded Pricing Manager (5 tolled links @ 1.0)**, with synchronized congestion load and cumulative AM link delay (`−10.9%`).

<p align="center">
  <img src="docs/assets/figures/seed4711_day100_am_comparison.gif"
       alt="Sioux Falls Day 100 morning-peak traffic replay comparing LLM Traveler (No Toll) vs LLM + Manager (5 Tolled Links)"
       width="92%">
</p>


<a id="highlights"></a>
## ✨ Highlights

- **City-scale dual-agent coupling** — 5,846 LLM morning commuters (`Qwen3.5-9B`) and an autonomous LLM pricing manager (`DeepSeek`) on Sioux Falls (`8,411` agents, `16,822` daily car legs, 100% trip completion, 0 stuck).
- **Consistent congestion relief across 3 seeds** — `LLM + Manager` cuts mean car trip time by **−14.0 ± 2.0%** (**32.3 → 27.8 min/trip**, −4.5 min/trip) over Days 21–80 (`−15.6 ± 0.6%` over 120 days), exceeding `Native + Manager` by **−8.2 pp** DiD.
- **Emergent pricing economics** — a surgical 5-link toll (`Seed 4711`) delivers **11× higher time savings per toll unit** (`243` vs. `22 h / 1k toll`) than an over-expanded 27-link blanket toll (`Seed 9261`), which triggers morning detour backfire.
- **Toll transparency eliminates churn, not payments** — in the Seed 268 paired ablation, informed and uninformed travelers pay identical tolls (`1.98` vs. `1.99`), yet informed travelers travel **3.55 min faster** by avoiding blind trial-and-error switching.


<a id="how-it-works"></a>
## 🧩 How It Works

Each simulated day closes a fully logged loop connecting **bounded observation → structured decision & validation → MATSim QSim execution → personal & system feedback**. Model weights remain fixed during simulation; LLMs control designated morning target trips and periodic pricing reviews.

[![AgenticMobility framework](docs/assets/framework/agenticmobility_framework_siouxfalls.png)](docs/assets/framework/agenticmobility_framework_siouxfalls.svg)


### Two Core Agent Roles

| Agent role | Core capabilities | Bounded inputs & controls | Auditable outputs |
| :--- | :--- | :--- | :--- |
| 🚗 **Traveler Agents** | Jointly choose a **route** and **departure-time slot** each day from a fixed candidate set, then periodically synthesize personal experiences into a bounded long-term memory summary. | Persistent identity & synthetic profile (income, decision style, timeliness), historical navigation ETAs from completed past days (driving, entry wait, arrival & schedule shifts), recent executed trips, self-written summary, and configurable toll visibility (`informed` vs. `uninformed`). No current-day live traffic view. | Validated structured JSON decisions, natural-language rationales, continuous day-to-day memory chains, and realized door-to-door/queue/toll logs. |
| 🏛️ **Manager Agent** | Periodically monitors aggregate network conditions and updates **link-level toll policies** on a configurable review schedule, maintaining its own cross-day policy memory. | Aggregate link delays, volumes, congestion summaries, and past toll history; bounded action grammar and rate limits. | Validated pricing policy decisions, daily manager summaries, toll announcements (visible only to `informed` travelers), and link-level revenue/queue shifts. |

The platform also includes **exact zero-LLM counterfactual QSim replay** for evaluating single-traveler unilateral deviations. See [Methods & protocols](docs/architecture/methods-and-protocols.md), [Traveler navigation & memory](docs/architecture/traveler-navigation-and-memory.md), and [Agent prompts](docs/architecture/agent-prompts.md) for full schemas and constraints.


<a id="quickstart"></a>
## 🚀 Quickstart

**Requirements:** Git and JDK 25 (`java` and `javac` on your `PATH`). The Maven Wrapper downloads build dependencies automatically. MATSim runs on CPU; LLM runs require any OpenAI Chat Completions–compatible API endpoint.

### 1. Clone and build

```bash
git clone https://github.com/Agentic-City-Research/Agentic-Mobility.git
cd Agentic-Mobility
sh ./mvnw -B clean package    # Windows PowerShell: .\mvnw.cmd -B clean package
```

This builds `agentic-mobility-0.3.0-SNAPSHOT.jar`. Run the commands below from the repository root.

### 2. Verify installation without an LLM (100 people, 2 days)

```bash
java -Xmx4g -jar agentic-mobility-0.3.0-SNAPSHOT.jar \
  --config scenarios/SiouxFalls-public/config.xml \
  --policy mnl --llm-agents 0 \
  --demand 100 --sample-persons 100 --days 2 \
  --population-seed 4711 --seed 4711 \
  --output output/quickstart
```

<details>
<summary>Windows PowerShell command</summary>

```powershell
java -Xmx4g -jar agentic-mobility-0.3.0-SNAPSHOT.jar `
  --config scenarios/SiouxFalls-public/config.xml `
  --policy mnl --llm-agents 0 `
  --demand 100 --sample-persons 100 --days 2 `
  --population-seed 4711 --seed 4711 `
  --output output/quickstart
```

</details>

Check `output/quickstart/agentic/status.json` for `complete: true`, `daysCompleted: 2`, and `integrityVerified: true`. For research-scale runs, see [sampling and capacity guidance](docs/guides/scenarios-and-data.md#sampling-and-capacity).

### 3. Run your first LLM traveler simulation (3 LLM travelers, 7 days)

```bash
export AGENTIC_BASE_URL='https://YOUR_API_HOST/v1'
export AGENTIC_MODEL='YOUR_MODEL_ID'
export AGENTIC_API_KEY='YOUR_API_KEY'

java -Xmx8g -jar agentic-mobility-0.3.0-SNAPSHOT.jar \
  --config scenarios/SiouxFalls-public/config.xml \
  --demand 100 --sample-rate 0.1 \
  --population-seed 4711 --seed 4711 --days 7 \
  --policy llm --llm-agents 3 --concurrency 3 \
  --thinking omit --response-format omit --max-requests 500 \
  --output output/first-llm-travelers
```

<details>
<summary>Windows PowerShell command</summary>

```powershell
$env:AGENTIC_BASE_URL = 'https://YOUR_API_HOST/v1'
$env:AGENTIC_MODEL = 'YOUR_MODEL_ID'
$env:AGENTIC_API_KEY = 'YOUR_API_KEY'

java -Xmx8g -jar agentic-mobility-0.3.0-SNAPSHOT.jar `
  --config scenarios/SiouxFalls-public/config.xml `
  --demand 100 --sample-rate 0.1 `
  --population-seed 4711 --seed 4711 --days 7 `
  --policy llm --llm-agents 3 --concurrency 3 `
  --thinking omit --response-format omit --max-requests 500 `
  --output output/first-llm-travelers
```

</details>

Inspect accepted choices in `agentic/traveler/decisions.jsonl.gz`, realized trips in `agentic/panel/trip-panel.csv.gz`, and daily aggregates in `agentic/summary/metrics.jsonl.gz`.
[API setup →](docs/guides/quickstart.md#4-connect-an-existing-model-service) · [Outputs & evaluation →](docs/guides/operating-guide.md#outputs-and-evaluation) · [Troubleshooting →](docs/guides/quickstart.md#troubleshooting)


<a id="experiments"></a>
## 🧪 Experiments

### Experimental setup (2×2 multi-seed benchmark)

We evaluate a **2×2 factorial design** across **three independent random seeds (`268`, `4711`, `9261`)** on the 10% Sioux Falls scenario (`8,411` agents, shared population SHA-256, `16,822` all-day car legs/day, `5,846` controlled morning target trips). Traveler agents run `Qwen3.5-9B` (`FP8`, `T=0.6`) and the pricing manager runs `DeepSeek` (`grounded` prompt) with zero-toll warm-up on Days 1–20 and scheduled policy reviews every 30 days from Day 21 onward. Built-in `--policy mnl` baselines are documented separately in [Baselines](docs/architecture/baselines.md).

| | No pricing manager | LLM pricing manager (from Day 21) |
| :--- | :--- | :--- |
| **MATSim agents** | `Native` (MATSim replanning) | `Native + Manager` |
| **LLM travelers** | `LLM` (route–departure + memory) | `LLM + Manager` |

### Main results (common policy window, Days 21–80)

Across all three seeds, coupling LLM travelers with the grounded pricing manager reduces mean all-day car trip time by **11.8% to 15.2%** (**32.3 → 27.8 min/trip**, **−14.0 ± 2.0%** mean, saving **4.5 min/trip** or **1,273 person-h/day**), outperforming `Native + Manager` (**20.2 → 19.0 min/trip**, **−5.8 ± 2.6%**) by **−8.2 ± 4.1 pp** in difference-in-differences (DiD) while cutting pre-traffic entry waiting by **−26.6%**.

| Seed (`informed`) | Native → Native + Mgr (min/trip) | **LLM → LLM + Mgr (min/trip)** | **DiD (`LLM − Nat`)** | Time saved per 1k toll |
| :--- | ---: | ---: | ---: | ---: |
| **268** (`0.5`) | 20.2 → 18.8 (−6.9%) | 32.0 → **27.1 (−15.2%)** | **−8.3 pp** | 111 h |
| **4711** (`1.0`) | 20.1 → 19.6 (−2.8%) | 32.7 → **27.8 (−15.2%)** | **−12.4 pp** | **243 h** |
| **9261** (`1.0`) | 20.2 → 18.7 (−7.7%) | 32.3 → **28.5 (−11.8%)** | **−4.1 pp** | 22 h |
| **3-Seed Mean ± SD** | **20.2 → 19.0 (−5.8 ± 2.6%)** | **32.3 → 27.8 (−14.0 ± 2.0%)** | **−8.2 ± 4.1 pp** | **126 h** |

<sub>**Protocol note:** Mean car trip time (`min/trip`) covers all `16,822` completed daily car legs across `8,411` agents (`100%` completion in every run; `1 min/trip = 280.4 person-h/day`, total person-hours archived in the [multi-seed archive](docs/experiments/archives/siouxfalls-multiseed/README.md)). The headline table reports the common 80-day policy window (`Days 21–80`) shared by all three seeds (`Seed 9261` `LLM + Manager` ran for 80 days; `Seeds 268` and `4711` ran for 120 days). `Seed 268` uses a 50/50 `informed`/`uninformed` split (enabling the transparency ablation below), whereas `Seeds 4711` and `9261` use `100%` informed; the matched `informed = 1.0` 2-seed mean (`4711 + 9261`) is **−13.5%** (`DiD −8.2 pp`), closely aligned with the 3-seed mean.</sub>

[![Multi-seed 2x2 daily mean car trip time trajectories (Days 1-80) and AM/PM peak congestion breakdown](docs/assets/figures/multiseed_outcomes.png)](docs/assets/figures/multiseed_outcomes.svg)

*Figure 1. **a**, Daily mean car trip time (`min/trip`) over the common 80-day horizon across all three seeds (5-day causal means over faint daily traces; vertical dotted lines mark Day 21 pricing onset). **b**, Corresponding AM and PM peak congestion (Days 21–80 mean) comparing `LLM Traveler` vs. `LLM + Manager`, showing consistent ~40% PM queue relief alongside AM gains in Seeds 268 & 4711 and AM detour backfire (`+2.9%`) under Seed 9261's blanket pricing.*

<details>
<summary>120-day horizon and per-cycle progression (Seeds 268 &amp; 4711)</summary>

| Window | Seed | Native effect | **LLM effect** | **DiD** | LLM entry wait | Controlled AM car time | Work on-time | Daily toll | Efficiency (`h/1k`) |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **D21–50 (Cycle 1)** | 268 | −6.2% | **−16.0%** | −9.8 pp | −25.5% | 49.7 → 46.4 m | +1.58 pp | 9,379 | 153 h |
| | 4711 | −3.3% | **−14.2%** | −10.9 pp | −23.7% | 50.7 → 49.0 m | +1.21 pp | 5,853 | 221 h |
| | 9261 | −6.5% | **−10.8%** | −4.2 pp | −24.5% | 49.7 → 51.7 m | −1.02 pp | 33,295 | 29 h |
| **D51–80 (Cycle 2)** | 268 | −7.6% | **−14.4%** | −6.7 pp | −27.6% | 51.8 → 51.4 m | −0.81 pp | 15,054 | 85 h |
| | 4711 | −2.4% | **−16.2%** | −13.8 pp | −28.2% | 54.0 → 51.5 m | +1.15 pp | 5,601 | 267 h |
| | 9261 | −8.8% | **−12.8%** | −4.0 pp | −30.3% | 52.0 → 53.0 m | +0.42 pp | 61,729 | 19 h |
| **D21–120 (Full 120d)** | 268 | −6.3% | **−15.2%** | −9.0 pp | −27.8% | 51.5 → 49.9 m | +0.87 pp | 16,695 | 81 h |
| | 4711 | −2.2% | **−16.1%** | −13.9 pp | −27.7% | 53.5 → 51.0 m | +1.24 pp | 5,630 | 261 h |
| | **2-Seed Mean** | **−4.2%** | **−15.6 ± 0.6%** | **−11.4 pp** | **−27.8%** | **−2.0 m** | **+1.06 pp** | 11,163 | **171 h** |
| **D91–120 (Last 30d)** | 268 | −4.6% | **−15.4%** | −10.8 pp | −30.4% | 52.7 → 51.5 m | +1.64 pp | 23,812 | 56 h |
| | 4711 | −0.9% | **−17.5%** | −16.5 pp | −30.6% | 55.3 → 52.1 m | +1.42 pp | 5,468 | 288 h |

</details>

### What drives the result

<details>
<summary>Where the savings come from: AM-to-PM cascade &amp; origin captivity (Days 21–80)</summary>

| Seed | Arm pair | AM net change (h/d) | PM net change (h/d) | `56_8` origin wait (h/d) | `29_4` PM wait (h/d) | `50_1` PM wait (h/d) |
| ---: | :--- | ---: | ---: | ---: | ---: | ---: |
| **268** | `Native → Native + Mgr` | +48.5 | −466.5 | 16 → 10 | 552 → 508 | 318 → 34 |
| | `LLM → LLM + Mgr` | **−184.2** | **−1,196.1** | 320 → 328 | 763 → **500** | 600 → **95** |
| **4711** | `Native → Native + Mgr` | +22.3 | −187.0 | 13 → 20 | 541 → 487 | 335 → 279 |
| | `LLM → LLM + Mgr` | **−216.3** | **−1,203.6** | 320 → 299 | 765 → **510** | 597 → **141** |
| **9261** | `Native → Native + Mgr` | +59.4 | −534.7 | 15 → 17 | 524 → 459 | 352 → 42 |
| | `LLM → LLM + Mgr` | +129.3 | **−1,280.0** | 307 → 286 | 788 → **490** | 586 → **95** |

- **AM-to-PM cascade accounts for most total savings:** Across all three seeds, `−1,196` to `−1,280 h/day` comes from all-day tolls relieving afternoon work-origin entry queues (`50_1` down **76–84%**, `29_4` down **33–38%**), lowering PM waiting below even the unpriced `Native` baseline (`~1,550` vs. `~1,943 h/day`).
- **AM win-win requires targeted tolls:** `Native + Manager` worsens morning congestion in `3/3` seeds (`+22` to `+59 h/day`), whereas targeted `LLM + Manager` (`268`, `4711`) saves `−184` to `−216 h/day` in the morning as well.
- **Origin captivity on `56_8`:** Even when the manager tolls `56_8` at `1.0`, `2.0`, or `3.0`, its morning entry queue stays virtually unchanged (`307–320 → 286–328 h/day`) because commuters starting on `56_8` cannot reroute around their own origin link and flat all-day tolls cannot be avoided by shifting departure time.

</details>

<details>
<summary>Surgical vs. blanket pricing: same manager, 11× efficiency gap</summary>

| Seed | Policy trajectory (`LLM + Mgr`) | Daily toll revenue | AM route switching (`rSw`) | All-day effect (D21–80) | Efficiency (`h / 1k toll`) |
| ---: | :--- | ---: | ---: | ---: | ---: |
| **4711** | `test` 5 links @ `1.0` → `hold → hold → hold` | **5,727** | 4.98% → 5.05% | **−15.2%** (AM −216 h) | **243 h** |
| **268** | `test` 4 EQ links @ `1–2` → expanded 11 → 19 links | 12,217 | 4.48% → 5.08% | **−15.2%** (AM −184 h) | 111 h |
| **9261** | `test` 20 links @ `2.0` → `adjust` 27 links @ `2–3` | **47,512** | 4.65% → **6.66%** | −11.8% (AM **+129 h**) | **22 h** |

Without any hardcoded corridor cap, the same `grounded` manager discovered three distinct pricing regimes across seeds. Focused bottleneck pricing (`Seed 4711`, and `Seed 268` Cycle 1) achieves the strongest congestion relief, higher work on-time rates, and **11× higher welfare efficiency** than blanket high-toll coverage (`Seed 9261`), which taxes `60.9%` of morning trips (`8.3×` higher revenue), provokes excess detour switching, and degrades morning road delay by `+137 h/day`.

</details>

<details>
<summary>Toll transparency &amp; traveler heterogeneity (Seed 268 ablation + 3-seed profiles)</summary>

[![Toll transparency ablation on Seed 268 and 3-seed traveler profile heterogeneity](docs/assets/figures/multiseed_mechanisms.png)](docs/assets/figures/multiseed_mechanisms.svg)

*Figure 2. **a**, Paired within-run travel-time change (`Joint − LLM`) for exposed `Informed` (`n = 2,345`) vs. `Uninformed` (`n = 2,342`) travelers in Seed 268 across policy phases (number of active tolled links in parentheses). **b**, 3-seed mean earlier departure shift and work late-arrival rate by synthetic persona (Days 21–80; black whiskers denote 3-seed min–max range).*

- **Transparency reduces churn, not toll payments (Seed 268):** Once dynamic pricing expands to 11–19 links (Days 51–120), `Informed` and `Uninformed` exposed travelers pay virtually identical daily tolls (`1.981` vs. `1.991` on Days 81–120). Yet `Informed` travelers travel **3.55 min faster** (`−2.57` vs. `+0.98 min`) and cut lateness by an extra **2.14 pp**, because real-time announcements prevent blind trial-and-error route switching (`ΔrSw +0.26` vs. `+1.13 pp`) and entry-queue spikes. *(Paired within-run contrast on a coupled network.)*
- **Consistent persona stratification (3-seed mean, Days 21–80):** `AGGRESSIVE` commuters depart earlier (`−25.6` vs. `−19.5 min`) with lower lateness (`19.0%` vs. `23.2%`) than `CONSERVATIVE` commuters; timeliness profiles order monotonically from `MUST_ON_TIME` (`−24.7 min`, `18.4%` late) through `EARLY_ARRIVAL` (`−23.6 min`, `20.1%`) to `SLIGHT_LATE` (`−19.2 min`, `24.8%`). Income-tier toll elasticity is modest on congested Sioux Falls (`HIGH 4.63` vs. `LOW 4.43` even under Seed 9261) due to origin captivity and broad toll coverage.

</details>

<details>
<summary>Zoom in: one traveler's toll-onset adaptation (Seed 4711, Days 20–22)</summary>

Traveler `27957_2/0` (`LOW` income, `AGGRESSIVE` style, `SLIGHT_LATE` timeliness; `09:00:00` work deadline) in `Seed 4711` (`LLM + Manager`, informed group). Tolls activate on Simulation Day 21 (`5` links `@ 1.0`).

| Day | Selected choice | Recorded rationale (verbatim) | Realized outcome |
| ---: | :--- | :--- | :--- |
| **20** (no toll) | `c0` at `07:07` | *"C0 offers the lowest cost and a proven history of reliability despite occasional waits."* | **124.7 min** car time (`121.5 min` entry wait); arrived `09:25` (**25.8 min late**), toll `0.0` |
| **21** (tolls on) | **`c2` at `06:52`** | *"I choose route c2 at 06:52 to arrive early with zero cost, avoiding c0's unpredictable waits and other routes' tolls."* | **30.8 min** car time (`7.8 min` wait); arrived `07:36` (**on time**), toll `0.0` |
| **22** (tolls on) | **`c2` at `06:52`** | *"I choose route c2 at 06:52 to arrive early with zero toll cost, fitting my low budget while avoiding the high entry waits on c0."* | **35.1 min** car time (`7.9 min` wait); arrived `07:41` (**on time**), toll `0.0` |

All three choices matched executed routes and departures in MATSim QSim; shared network traffic also varied across days.

</details>

### Validation and limitations

- **Execution integrity & stability:** Every run passes `complete = true` and `integrityVerified = true` with **100% leg completion (0 stuck)**. Across `>4.8M` LLM requests, manager decisions achieved **`10/10` valid policies and `32/32` full reflections (`0` fallbacks)**, traveler JSON repair stayed at **`~0.025%`**, and warm-up Days 1–20 showed unbiased parity (`+0.01 ± 1.99%`). Without pricing, the three independent seeds converge tightly (`CV = 1.2%` across `8,963 / 9,178 / 9,048 h/day`) with healthy non-deadlocked switching (`4.5–5.0%` route, `7.6–8.2%` departure).
- **Why the LLM baseline exceeds Native MATSim (`~9,063` vs. `~5,658 h/day`):** Unlike the earlier preprint configuration, LLM commuters under realistic historical ETAs exhibit stronger lateness aversion and depart **~23 min earlier** on average than their original plans. This concentrates morning peak waves and, through fixed activity durations, creates heavy afternoon work-origin entry queues (`~2,656` vs. `~1,944 h/day` in `Native`), which also explains why all-day bottleneck pricing yields a larger net reduction on the LLM system (`−14.0%` vs. `−5.8%`).
- **Scope & causal caveats:** Travelers within a run share a coupled QSim network, so within-run group contrasts (`Informed` vs. `Uninformed`, exposed vs. unexposed) are descriptive paired comparisons rather than independent i.i.d. trials. Three seeds characterize cross-run variance well for a city-scale LLM benchmark, but broader generalization across networks and model families remains ongoing work.

**[Full multi-seed record, CSV data, and protocol details →](docs/experiments/archives/siouxfalls-multiseed/README.md)**
<br><sub>Looking for the earlier single-seed five-configuration study (`16,822` agents) reported in the initial preprint? See the [Seed-268 preprint archive](docs/experiments/archives/seed268-paper/README.md).</sub>


<br>


<a id="documentation"></a>
## 📖 Documentation

New to the project? Start with [Quickstart](docs/guides/quickstart.md) or browse the full [Documentation index](docs/README.md).

| I want to… | Read | What it covers |
| :--- | :--- | :--- |
| Install and run my first simulation | [Quickstart](docs/guides/quickstart.md) | Requirements, diagnostic baseline, model API setup, and troubleshooting |
| Run full experiments & HPC jobs | [Operating guide](docs/guides/operating-guide.md) | CLI options, model services, outputs, and batch/HPC execution |
| Choose data and set simulation scale | [Scenarios & data](docs/guides/scenarios-and-data.md) | Scenario inputs, data provenance, population sampling, and road capacity |
| Understand traveler & manager protocols | [Methods & protocols](docs/architecture/methods-and-protocols.md) | Agent roles, information access, decisions, memory, and pricing |
| Explore navigation ETA & memory rules | [Traveler navigation & memory](docs/architecture/traveler-navigation-and-memory.md) | Historical ETA estimation, schedule consequences, and reflection rules |
| Inspect agent prompts & baselines | [Agent prompts](docs/architecture/agent-prompts.md) · [Baselines](docs/architecture/baselines.md) | System/user prompt schemas, validation logs, and MNL/rule baselines |
| Design and evaluate an experiment | [Experiment design](docs/experiments/design-and-evaluation.md) | Configuration templates, request budgets, and evaluation metrics |
| Read mechanism, stability & replay studies | [Mechanism & replay](docs/experiments/mechanism-and-replay.md) | Departure shifts, background spillovers, stability, pricing decoupling, and QSim replay |
| Inspect archived experiments & figures | [Experiment archives](docs/experiments/archives/README.md) · [Figure inventory](docs/assets/README.md) | Multi-seed Sioux Falls tables, earlier preprint records, CSV/JSON exports, and figures |



<a id="community--contributing"></a>
## 🤝 Community & Contributing

Working on multi-AI-agent mobility, travel behavior, or urban simulation?

- Join [GitHub Discussions](https://github.com/Agentic-City-Research/Agentic-Mobility/discussions) to ask questions, share findings, and connect with the community.
- Propose new features, scenarios, or open research directions through an [idea issue](https://github.com/Agentic-City-Research/Agentic-Mobility/issues/new?template=02-idea.yml).
- Share a replication, benchmark, or ablation study via an [experiment issue](https://github.com/Agentic-City-Research/Agentic-Mobility/issues/new?template=03-experiment.yml).
- Report bugs or reproducibility problems with a [bug report](https://github.com/Agentic-City-Research/Agentic-Mobility/issues/new?template=01-bug.yml).
- Start contributing with the [contribution guide](CONTRIBUTING.md).
- Explore related projects across the [AgenticCity](https://github.com/Agentic-City-Research) organization.

If AgenticMobility looks useful to your research, please give it a ⭐ — it helps the community discover and contribute to the project.



<a id="citation--license"></a>
## 📚 Citation & License

If you use AgenticMobility in research, please cite the [paper](https://arxiv.org/abs/2611.01918) and report the exact code version/commit, scenario, model, departure grid, and evaluation window.

```bibtex
@article{xiao2026agenticmobility,
  title   = {AgenticMobility: An Open-Source Platform for Multi-AI-Agent Mobility Dynamics},
  author  = {Xiao, Jiaheng and Han, Jiangtao and Wang, Jiachen and Li, Honghai and Sun, Lijun and Axhausen, Kay and Liu, Chang and He, Zhengbing},
  journal = {arXiv preprint arXiv:2611.01918},
  year    = {2026},
  url     = {https://arxiv.org/abs/2611.01918}
}
```

Citation metadata is also provided in [CITATION.cff](CITATION.cff). Code is licensed under [GPL-2.0](LICENSE). Third-party code and data retain their documented terms in [THIRD_PARTY.md](THIRD_PARTY.md). Built on [MATSim](https://www.matsim.org/) and its example-project lineage.
