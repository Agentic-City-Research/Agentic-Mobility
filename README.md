<div align="center">

<h1>AgenticMobility</h1>

<p><strong>Exploring how individual AI decisions shape collective mobility.</strong></p>

<p>
  <a href="https://arxiv.org/abs/2611.01918"><img src="https://img.shields.io/badge/arXiv-2611.01918-b31b1b?style=flat" alt="arXiv:2611.01918"></a>
  <a href="#quickstart"><img src="https://img.shields.io/badge/Java-25-blue?style=flat" alt="Requires Java 25"></a>
  <a href="https://www.matsim.org/"><img src="https://img.shields.io/badge/Simulator-MATSim-orange?style=flat" alt="Powered by MATSim"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--2.0-blue?style=flat" alt="License: GPL-2.0"></a>
</p>

Part of [AgenticCity](https://github.com/Agentic-City-Research), **AgenticMobility** is an open-source research platform coupling LLM agents with MATSim to study how AI travelers adapt over time, interact through shared traffic networks, respond to pricing and information, and collectively shape mobility patterns.

[📚 Paper](https://arxiv.org/abs/2611.01918) · [🔬 Mobility Dynamics](#exploring-mobility-dynamics) · [🧩 How It Works](#how-it-works) · [🚀 Quickstart](#quickstart) · [🧪 Benchmarks](#experiments) · [📖 Docs](#documentation) · [💬 Discussions](https://github.com/Agentic-City-Research/Agentic-Mobility/discussions)

</div>

---

<a id="exploring-mobility-dynamics"></a>

## 🎬 See it in action

### Traffic replay

In the [five-configuration experiment](#experiments), compare **MATSim agents**, **LLM traveler agents**, and **LLM traveler agents with a pricing manager** at three simulation days. Each animation follows the same 500 sampled travelers from the 16,822-person population. Quantitative results use the full population relevant to each metric.

**Final day — simulation Day 100**

<p align="center">
  <img src="docs/assets/figures/Day100.gif"
       alt="Traffic replay on simulation Day 100: comparison of three configurations"
       width="80%">
</p>

<details>
<summary>View the initial and intermediate snapshots</summary>

#### Initial snapshot — simulation Day 1

<p align="center">
  <img src="docs/assets/figures/Day1.gif"
       alt="Traffic replay on simulation Day 1: comparison of three configurations"
       width="80%">
</p>

#### Intermediate snapshot — simulation Day 51

<p align="center">
  <img src="docs/assets/figures/Day50.gif"
       alt="Traffic replay on simulation Day 51: comparison of three configurations"
       width="80%">
</p>

</details>

---

<a id="how-it-works"></a>
## 🧩 How It Works

Each simulated day closes a logged loop connecting **bounded observation → structured decision & validation → MATSim QSim execution → personal & system feedback**. Model weights remain fixed during simulation; LLMs control selected target trips while non-target trips follow MATSim behavior.

![AgenticMobility framework](docs/assets/framework/agenticmobility_framework_siouxfalls.svg)

| Dimension | What you can configure | What you can audit & inspect |
| :--- | :--- | :--- |
| 🗳️ **Traveler policies** | Native MATSim, constrained MNL, rule baselines, or LLM travelers | Chosen vs. executed routes, departure slots, rationales, and arrival outcomes |
| 🧠 **Memory & profiles** | Synthetic income/risk/punctuality profiles, factual history window, reflection schedule | Continuous day-to-day summaries, prompt hashes, and semantic consistency |
| ℹ️ **Information access** | Announcement visibility (`informed` vs. `uninformed`), static vs. personal estimates | Exact pre-departure context logs, tolled-link use, and payment receipts |
| 💰 **Pricing & replay** | No tolls or periodic LLM pricing manager; single-day counterfactual QSim replay | Link delay, pre-network entry queues, background spillovers, and unilateral gains |

See [Methods & protocols](docs/architecture/methods-and-protocols.md) and [Agent prompts](docs/architecture/agent-prompts.md) for formal constraints, validation/repair rules, and exact prompt schemas.

---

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
[API setup →](docs/guides/quickstart.md#5-connect-an-existing-model-service) · [Outputs & evaluation →](docs/guides/operating-guide.md#outputs-and-evaluation) · [Troubleshooting →](docs/guides/quickstart.md#troubleshooting)


<a id="experiments"></a>
## 🧪 Experiments

The following historical experiment connects individual decisions with outcomes across a shared mobility system.

### Five configurations over 100 simulation days

**Historical results:** these figures describe the recorded experiment builds and settings. Consult the [experiment record](docs/experiments/archives/seed268-paper/README.md) for reproduction.

We compare five configurations of the enriched Sioux Falls scenario over **Days 1–100**, using **simulation seed 268**. All share the same scenario inputs, sampled population and target-trip cohort. Constrained MNL and both LLM traveler configurations share fixed route and departure-time options. Traveler agents use `qwen3.5-9b`; pricing agents use `deepseek-flash`.

| Configuration | Traveler decisions | Pricing agent |
| :--- | :--- | :--- |
| MATSim agents | MATSim replanning | None |
| Constrained MNL | MNL over fixed route–departure options | None |
| LLM traveler agents | LLM route–departure choices | None |
| Manager | MATSim replanning | Enabled; tolls from simulation Day 21 |
| Joint | LLM route–departure choices | Enabled; positive tolls from simulation Day 51 |

For the MNL configuration implementation, see [MNL setup](docs/architecture/baselines.md).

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

[![Five configurations: mobility outcomes over Days 1–100](docs/assets/figures/outcomes.png)](docs/assets/figures/outcomes.svg)

Thin lines show daily values; thick lines show trailing seven-day means. Positive tolls begin on simulation Day 21 for Manager and Day 51 for Joint. A review occurs on Day 81 and MATSim route/time innovation stops on Day 91. Existing-plan selection continues after the cutoff. The original figure axis uses zero-based log days; add 1 to obtain the simulation day.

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

Traveler `20336_4` keeps the original **07:49:58** departure across simulation Days **22–27**, with a **09:00** arrival target. The traveler belongs to the uninformed group. This sequence precedes positive Joint charging.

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

[Case records and execution checks →](docs/experiments/archives/seed268-paper/individual-cases.md)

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

**[Experiment settings, data, and validation →](docs/experiments/archives/seed268-paper/README.md)** · **[Mechanisms, stability, and single-traveler QSim replay →](docs/experiments/mechanism-and-replay.md)**


<br>

<a id="documentation"></a>
## 📖 Documentation

Start at the [documentation index](docs/README.md) for a path tailored to new users, researchers, or reproducers.

| I want to… | Read | What it covers |
| :--- | :--- | :--- |
| Install and run my first simulation | [Quickstart](docs/guides/quickstart.md) | Requirements, diagnostic baseline, model API setup, and troubleshooting |
| Choose data and set the simulation scale | [Scenarios & data](docs/guides/scenarios-and-data.md) | Scenario inputs, data provenance, population sampling, and road capacity |
| Understand how the agents work | [Methods & protocols](docs/architecture/methods-and-protocols.md) | Agent roles, information access, decisions, memory, and pricing |
| Inspect agent prompts | [Agent prompts](docs/architecture/agent-prompts.md) | System prompts, dynamic inputs, and request logs |
| Design and evaluate an experiment | [Experiments & evaluation](docs/experiments/design-and-evaluation.md) | Configuration templates, baselines, request budgets, and run records |
| Inspect the five-configuration experiment | [Experiment record](docs/experiments/archives/seed268-paper/README.md) | Settings, results, provenance, and available data |
| Inspect archived evidence | [Experiment archives](docs/experiments/archives/README.md) | Run settings, data, and provenance |
| Find detailed operating instructions | [Operating guide](docs/guides/operating-guide.md) | Execution options, deployment, outputs, and troubleshooting |

<a id="community--contributing"></a>

## 🤝 Community & Contributing

AgenticMobility is an open research platform for exploring how
AI agents interact with mobility systems. We welcome researchers,
developers, and students interested in:

- Traveler behavior and AI-agent decision-making
- Mobility simulation and urban systems
- Information access and transport policy experiments
- New scenarios, evaluation methods, and visualization tools

💬 [Share an idea or ask a question](https://github.com/Agentic-City-Research/Agentic-Mobility/discussions)
· 🛠️ [Contribute to the project](CONTRIBUTING.md)
· 🐛 [Report an issue](https://github.com/Agentic-City-Research/Agentic-Mobility/issues)

⭐ If you find Agentic Mobility useful, consider starring the repository.

## 📚 Citation & License

If you use Agentic Mobility in research, please cite the [paper](https://arxiv.org/abs/2611.01918) and report the exact code version, scenario, model, and experimental settings.

```bibtex
@article{xiao2026agenticmobility,
  title   = {AgenticMobility: An Open-Source Platform for Multi-AI-Agent Mobility Dynamics},
  author  = {Xiao, Jiaheng and Han, Jiangtao and Wang, Jiachen and Li, Honghai and Sun, Lijun and Axhausen, Kay and Liu, Chang and He, Zhengbing},
  journal = {arXiv preprint arXiv:2611.01918},
  year    = {2026},
  url     = {https://arxiv.org/abs/2611.01918}
}
```

Code is licensed under [GPL-2.0](LICENSE). Third-party code and data retain their documented terms in [THIRD_PARTY.md](THIRD_PARTY.md). Built on MATSim and its example-project lineage.
