<div align="center">

<h1>AgenticMobility</h1>

<p><strong>Exploring how individual AI decisions shape collective mobility.</strong></p>

<p>
  <a href="https://arxiv.org/abs/2611.01918"><img src="https://img.shields.io/badge/arXiv-2611.01918-b31b1b?style=flat" alt="arXiv:2611.01918"></a>
  <a href="#quickstart"><img src="https://img.shields.io/badge/Java-25-blue?style=flat" alt="Requires Java 25"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--2.0-blue?style=flat" alt="License: GPL-2.0"></a>
</p>

Part of [AgenticCity](https://github.com/Agentic-City-Research), **AgenticMobility** is an open-source research platform coupling LLM-powered **traveler agents** and **pricing manager agents** with MATSim to study how AI agents adapt over time, interact through shared road networks, and collectively shape urban mobility.

[📚 Paper](https://arxiv.org/abs/2611.01918) · [🧩 How It Works](#how-it-works) · [🔬 Mobility Dynamics](#exploring-mobility-dynamics) · [🚀 Quickstart](#quickstart) · [🧪 Benchmarks](#experiments) · [📖 Docs](#documentation) · [💬 Discussions](https://github.com/Agentic-City-Research/Agentic-Mobility/discussions)

</div>



<a id="see-it-in-action"></a>
## 🎬 See AgenticMobility in Action

> **What happens when thousands of AI travelers share the same road network and shift their departures?**

Below is a Sioux Falls traffic replay preview comparing **MATSim agents**, **LLM traveler agents**, and **LLM travelers with a pricing manager** on simulation Day 100.

<p align="center">
  <img src="docs/assets/figures/Day100.gif"
       alt="Sioux Falls traffic replay on simulation Day 100 comparing MATSim, LLM Travelers, and Joint"
       width="82%">
</p>

<details>
<summary>View earlier replay snapshots (simulation Day 1 and Day 50)</summary>

#### Simulation Day 1
<p align="center">
  <img src="docs/assets/figures/Day1.gif"
       alt="Sioux Falls traffic replay on simulation Day 1"
       width="80%">
</p>

#### Simulation Day 50
<p align="center">
  <img src="docs/assets/figures/Day50.gif"
       alt="Sioux Falls traffic replay on simulation Day 50"
       width="80%">
</p>

</details>


<a id="how-it-works"></a>
## 🧩 How It Works

Each simulated day closes a fully logged loop connecting **bounded observation → structured decision & validation → MATSim QSim execution → personal & system feedback**. Model weights remain fixed during simulation; LLMs control designated morning target trips and periodic pricing reviews.

![AgenticMobility framework](docs/assets/framework/agenticmobility_framework_siouxfalls.png)
<p align="center"><sub>Architecture overview on the Sioux Falls network &nbsp;·&nbsp; <a href="docs/assets/framework/agenticmobility_framework_siouxfalls.svg">View vector SVG</a></sub></p>

### Two Core Agent Roles

| Agent role | Core capabilities | Bounded inputs & controls | Auditable outputs |
| :--- | :--- | :--- | :--- |
| 🚗 **Traveler Agents** | Jointly choose a **route** and **departure-time slot** each day from a fixed candidate set, then periodically synthesize personal experiences into a bounded long-term memory summary. | Persistent identity & synthetic profile (income, decision style, timeliness), historical navigation ETAs from completed past days (driving, entry wait, arrival & schedule shifts), recent executed trips, self-written summary, and configurable toll visibility (`informed` vs. `uninformed`). No current-day live traffic view. | Validated structured JSON decisions, natural-language rationales, continuous day-to-day memory chains, and realized door-to-door/queue/toll logs. |
| 🏛️ **Manager Agent** | Periodically monitors aggregate network conditions and updates **link-level toll policies** on a configurable review schedule, maintaining its own cross-day policy memory. | Aggregate link delays, volumes, congestion summaries, and past toll history; bounded action grammar and rate limits. | Validated pricing policy decisions, daily manager summaries, toll announcements (visible only to `informed` travelers), and link-level revenue/queue shifts. |

The platform also includes **exact zero-LLM counterfactual QSim replay** for evaluating single-traveler unilateral deviations. See [Methods & protocols](docs/architecture/methods-and-protocols.md), [Traveler navigation & memory](docs/architecture/traveler-navigation-and-memory.md), and [Agent prompts](docs/architecture/agent-prompts.md) for full schemas and constraints.


<a id="exploring-mobility-dynamics"></a>
## 🔬 Exploring Mobility Dynamics

AgenticMobility connects **micro-level agent adaptation** to **macro-level traffic patterns and policy trade-offs**:

<p align="center"><strong>Individual Decisions &nbsp;→&nbsp; Collective Traffic Patterns &nbsp;→&nbsp; System Evolution &amp; Equilibrium &nbsp;→&nbsp; Pricing Interaction</strong></p>


<a id="quickstart"></a>
## 🚀 Quickstart

**Requirements:** Git and JDK 25 (`java` and `javac` on your `PATH`). The Maven Wrapper downloads build dependencies automatically. MATSim runs on CPU; LLM runs require any OpenAI Chat Completions–compatible API endpoint.

### 1. Clone and build

```bash
git clone https://github.com/Agentic-City-Research/Agentic-Mobility.git
cd Agentic-Mobility
sh ./mvnw -B clean package    # Windows PowerShell: .\mvnw.cmd -B clean package
```

This builds `matsim-example-project-0.0.1-SNAPSHOT.jar`. Run the commands below from the repository root.

### 2. Verify installation without an LLM (100 people, 2 days)

```bash
java -Xmx4g -cp matsim-example-project-0.0.1-SNAPSHOT.jar org.matsim.agentic.MorningExperiment \
  --config scenarios/SiouxFalls-public/config.xml \
  --mode hybrid --policy mnl --llm-agents 0 \
  --demand 100 --sample-persons 100 --days 2 \
  --population-seed 4711 --seed 4711 \
  --output output/quickstart
```

<details>
<summary>Windows PowerShell command</summary>

```powershell
java -Xmx4g -cp matsim-example-project-0.0.1-SNAPSHOT.jar org.matsim.agentic.MorningExperiment `
  --config scenarios/SiouxFalls-public/config.xml `
  --mode hybrid --policy mnl --llm-agents 0 `
  --demand 100 --sample-persons 100 --days 2 `
  --population-seed 4711 --seed 4711 `
  --output output/quickstart
```

</details>

Check `output/quickstart/morning/status.json` for `complete: true`, `daysCompleted: 2`, and `integrityVerified: true`. For research-scale runs, see [sampling and capacity guidance](docs/guides/scenarios-and-data.md#sampling-and-capacity).

### 3. Run your first LLM traveler simulation (3 LLM travelers, 7 days)

```bash
export AGENTIC_BASE_URL='https://YOUR_API_HOST/v1'
export AGENTIC_MODEL='YOUR_MODEL_ID'
export AGENTIC_API_KEY='YOUR_API_KEY'

java -Xmx8g -cp matsim-example-project-0.0.1-SNAPSHOT.jar org.matsim.agentic.MorningExperiment \
  --config scenarios/SiouxFalls-public/config.xml \
  --mode hybrid --demand 100 --sample-rate 0.1 \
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

java -Xmx8g -cp matsim-example-project-0.0.1-SNAPSHOT.jar org.matsim.agentic.MorningExperiment `
  --config scenarios/SiouxFalls-public/config.xml `
  --mode hybrid --demand 100 --sample-rate 0.1 `
  --population-seed 4711 --seed 4711 --days 7 `
  --policy llm --llm-agents 3 --concurrency 3 `
  --thinking omit --response-format omit --max-requests 500 `
  --output output/first-llm-travelers
```

</details>

Inspect accepted choices in `morning/decisions.jsonl.gz` and realized trips in `morning/trips.jsonl.gz`.
[API setup →](docs/guides/quickstart.md#4-connect-an-existing-model-service) · [Outputs & evaluation →](docs/guides/operating-guide.md#outputs-and-evaluation) · [Troubleshooting →](docs/guides/quickstart.md#troubleshooting)


<a id="experiments"></a>
## 🧪 Experiments 

The following historical experiment connects individual decisions with outcomes across a shared mobility system.

### Five configurations over 100 simulation days

**Historical results:** these figures describe the recorded experiment builds and settings. Consult the [experiment record](docs/assets/data/seed268/seed268-experiments.md) for reproduction.

We compare five configurations of the enriched Sioux Falls scenario over **Days 1–100**, using **simulation seed 268**. All share the same scenario inputs, sampled population and target-trip cohort. Constrained MNL and both LLM traveler configurations share fixed route and departure-time options. Traveler agents use `qwen3.5-9b`; pricing agents use `deepseek-flash`.

| Configuration | Traveler decisions | Pricing agent |
| :--- | :--- | :--- |
| MATSim agents | MATSim replanning | None |
| Constrained MNL | MNL over fixed route–departure options | None |
| LLM traveler agents | LLM route–departure choices | None |
| Manager | MATSim replanning | Enabled; tolls from simulation Day 21 |
| Joint | LLM route–departure choices | Enabled; tolls from simulation Day 21 |

For the MNL configuration implementation, see [MNL setup](docs/mnl-joint.md).

### Individual and system outcomes

**LLM traveler agents record the lowest all-day car time, 19.90% below MATSim agents. Joint records the shortest target-trip time and lowest work late-arrival rate.**

| Configuration | Daily car time (min/person/day) | Change vs. MATSim agents | Target-trip car time (min/trip) | Work late-arrival rate |
| :--- | ---: | ---: | ---: | ---: |
| MATSim agents | 44.34 | — | 29.32 | 19.97% |
| Constrained MNL | 61.35 | +38.37% | 53.19 | 31.25% |
| LLM traveler agents | **35.52** | −19.90% | 17.40 | 5.61% |
| Manager | 45.16 | +1.86% | 29.64 | 20.42% |
| Joint | 40.71 | −8.18% | **16.25** | **3.73%** |

All-day car time is normalized to min/person by dividing the daily person-hours total by the 16,822 simulated travelers and converting to minutes. 

Daily means cover **11,793 target trips**, including **11,332 work trips with arrival deadlines**, and **33,644 all-day car legs** across **16,822 people**.
All car legs completed, with no stuck agents. Car time includes waiting before network entry; target trips cover multiple activity purposes. Contrasts use unrounded means.

[![Five configurations: mobility outcomes over Days 1–100](docs/assets/figures/outcomes.png)](docs/assets/figures//outcomes.svg)

Thin lines show daily values; thick lines show trailing seven-day means. Positive tolls begin on simulation Day 21 for Manager and Joint; a review occurs on Day 81 and MATSim route/time innovation stops on Day 91. Existing-plan selection continues after the cutoff. The original figure axis uses zero-based log days; add 1 to obtain the simulation day.

Compared with LLM traveler agents alone, **Joint has 6.63% shorter target-trip time and 1.87 percentage points less work lateness, alongside 14.62% more all-day car time**.

<details>
<summary>Behavioral patterns and outcome breakdowns</summary>

Target trips save 226.73 person-hours/day, while other car trips add 1,682.97. Across individual targets, 60.65% have lower 100-day mean car time in Joint and 39.28% have higher time.

Route persistence coexists with schedule adjustment: LLM traveler agents and Joint change routes in **3.08% / 2.19%** of adjacent-day target decisions, but change departure times in **29.45% / 28.04%**. Their mean departures are **34.96 / 39.65 minutes earlier** than the original plans.

</details>

### Zoom in on individual decisions

Two recorded examples connect available information, selected actions, generated rationales and realized outcomes.

<details>
<summary>LLM traveler agent: switching routes after a late arrival</summary>

Traveler `1005_1`, simulation Day 66; LLM traveler agents configuration.

| Stage | Recorded example |
| :--- | :--- |
| Available information | Four routes, nine departure times, a 09:00 arrival target, and personal trips from simulation Days 63–65; no network traffic information. |
| Selected action | `c1` at **08:12:47**, the same departure time as the previous day. |
| Recorded rationale | “I chose route c1 to avoid the inconsistency of c0 while ensuring I meet the 09:00 deadline on time.” |
| Realized outcome | **7.85 min** car time; destination arrival **08:41:33**. The previous day's `c0` trip took **31.28 min**, arriving **4 min 59 s late**. |

Both choices were executed as recorded. Shared conditions also varied between days.

</details>

<details>
<summary>Joint: trying different routes after delays</summary>

Traveler `20336_4` keeps the original **07:49:58** departure across simulation Days **22–27**, with a **09:00** arrival target. The traveler belongs to the uninformed group. This sequence precedes Joint toll activation.

| Simulation day | Route | Car time (min:sec) | Destination arrival | Arrival status |
| :--- | :--- | ---: | :--- | :--- |
| 22 | c0 | 14:17 | 08:16:59 | On time |
| 23 | c0 | 65:35 | 09:08:17 | 8:17 late |
| 24 | c1 | 97:43 | 09:40:25 | 40:25 late |
| 25 | c2 | 37:55 | 08:40:37 | On time |
| 26 | c2 | 87:52 | 09:30:34 | 30:34 late |
| 27 | c0 | 64:00 | 09:06:42 | 6:42 late |

After a late `c0` trip, the traveler tries `c1` and arrives later still. On simulation Day 25, the recorded rationale describes `c0` as unreliable and `c1` as too slow; the selected `c2` trip arrives on time. The next `c2` trip is late, followed by a return to `c0` that is also late.

All six selected routes and departure times match execution. Simulation Day 27's rationale calls `c0` “untested”, although it was used earlier. Car time includes pre-network waiting; this sequence shows changing choices and outcomes, without isolating a route or memory effect.

</details>

[Case records and execution checks →](docs/assets/data/seed268/seed268-individual-cases.md)

### Current toll information and route choice

In Joint, **5,897 travelers receive current toll announcements and 5,896 do not**; both groups receive personal trip feedback, and neither receives network-wide traffic information. After charging starts, use of the two tolled links falls from **6.67% to 2.49%** among informed travelers, versus **6.54% to 6.94%** among uninformed travelers. Informed travelers pay **64.15% less per target trip**, while uninformed travelers depart earlier and record shorter travel times.

<details>
<summary>Information-group outcomes and route-use trajectories</summary>

| Measure | Informed | Uninformed |
| :--- | ---: | ---: |
| Use of subsequently tolled links, Days 1–50 | 6.67% | 6.54% |
| Use of tolled links, Days 51–100 | 2.49% | 6.94% |
| Mean target payment, Days 51–100 (scenario units/trip) | 0.075 | 0.208 |
| Target car time, Days 51–100 (min/trip) | 17.02 | 15.17 |
| Work late-arrival rate, Days 51–100 | 3.81% | 2.50% |

[![Use of subsequently tolled links by information group, in Joint and the no-toll traveler configuration](docs/assets/figures/information_route_response.png)](docs/assets/figures/information_route_response.svg)

Links are identified retrospectively before charging and in the no-toll comparison. Payments include zero-payment trips. The original figure uses zero-based log days, so its Day 50 is simulation Day 51. Group time differences already exist before charging; these observations do not isolate a toll-information treatment effect.

</details>

**Interpretation.** The main comparison contains one run per configuration. MNL uses uncalibrated homogeneous parameters, and some executable builds differ. Shared traffic and pre-existing differences limit causal attribution and claims of traveler–pricing synergy.

**[Experiment settings, data, behavioral results and validation →](docs/assets/data/seed268/seed268-experiments.md)**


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
| Inspect archived experiments & figures | [Experiment archives](docs/experiments/archives/README.md) · [Figure inventory](docs/assets/README.md) | Archived Seed 268 paper records, CSV/JSON exports, and media sources |



<a id="open-research-questions"></a>
<a id="community--contributing"></a>
## 🤝 Open Research Questions & Community

AgenticMobility is an open research testbed. We welcome collaborations, replications, and extensions around the following open questions:

| Open Research Question | Relevant Communities | Starting Point |
| :--- | :--- | :--- |
| **Why do LLM travelers cluster at the earliest departure slot on Day 1?** *(grid bounds, list order, vs. implicit arrival risk)* | Behavioral modeling, LLM evaluation | Frozen-context prompt ablations on Day 1 inputs |
| **Do different LLMs develop distinct commuting habits and memory biases?** | Multi-agent AI, agent memory researchers | Swap `--model` under fixed seeds & candidate sets |
| **When do macro-stable AI traffic systems approach (or stay far from) dynamic user equilibrium?** | Traffic assignment, game theory, complex systems | Multi-day held-out unilateral QSim replay |
| **Can AI pricing managers reduce peak congestion without shifting queues to network entry?** | Traffic flow theory, transport policy | Coupled link-delay + entry-queue + equity metrics |
| **How faithfully do LLM mobility dynamics align with empirical human travel data?** | Travel behavior & econometrics | Calibration against stated/revealed preference datasets |
| **Do these collective patterns persist across larger, multi-modal city networks?** | MATSim users, urban computing teams | Contributing new MATSim scenarios & modes |

💬 [Join Discussions & propose a study](https://github.com/Agentic-City-Research/Agentic-Mobility/discussions) · 🛠️ [Contribution guide](CONTRIBUTING.md) · 🐛 [Report an issue](https://github.com/Agentic-City-Research/Agentic-Mobility/issues)

⭐ If AgenticMobility is useful to your research, consider starring the repository.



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

