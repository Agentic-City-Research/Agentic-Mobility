# Figure and media inventory

[Documentation](../README.md) · [Experiment archives](../experiments/archives/README.md) · [Multi-seed data files](../experiments/archives/siouxfalls-multiseed/README.md#data-files) · [Seed-268 preprint data](../experiments/archives/seed268-paper/README.md#data-files)

## Framework and experiment displays

| Asset | Meaning and scope |
| :-------------------------------------------------------------------------------------------------------------------- | :----------------------------------------------------------------------------------------------------------------------------------------------- |
| [Framework SVG](framework/agenticmobility_framework_siouxfalls.svg), [PNG](framework/agenticmobility_framework_siouxfalls.png) | Role-specific observations/actions, shared execution, persistent state, and a research archive separate from agent memory |
| [multiseed_outcomes.svg](figures/multiseed_outcomes.svg), [PNG](figures/multiseed_outcomes.png) | Three-seed 2×2 daily all-day car travel (`Days 1–80`, Seeds `268`, `4711`, `9261`) and aligned AM/PM peak congestion breakdown (`Days 21–80`) |
| [multiseed_mechanisms.svg](figures/multiseed_mechanisms.svg), [PNG](figures/multiseed_mechanisms.png) | Seed 268 paired toll-transparency ablation (`Informed` vs. `Uninformed`, exposed travelers) and 3-seed persona heterogeneity (`Days 21–80`) |
| [outcomes.svg](figures/outcomes.svg), [PNG](figures/outcomes.png) | Archived five-configuration 100-day display from the initial preprint (`Seed 268`, 16,822 agents) |
| [information_route_response.svg](figures/information_route_response.svg), [PNG](figures/information_route_response.png) | Archived 100-day route-use display by announcement group from the initial preprint |

The outcome display uses denominators of 16,822 people, 11,793 target trips, and 11,332 work targets. Mean daily car time per person is `60 × total car person-hours / 16,822`. Thin time-series lines show daily values; thick lines show trailing seven-day means. Positive charging begins on simulation Days 21 and 51 in Manager and Joint, respectively; Day 91 is the MATSim innovation cutoff. Policy opportunities occur on simulation Days 21, 51, and 81. The original figure axes use zero-based log days; add 1 to read a simulation day.

The manuscript's canonical PDF figures and source diagrams are not included in this repository. The available displays are linked in the table above; the additional route-use display does not expand the manuscript's evidence claims.

The [100-day aggregate exports](../experiments/archives/seed268-paper/README.md#data-files) supply the unsmoothed daily outcomes and behavior measures. Full individual records remain in the external run archive; selected case excerpts are documented separately in the data inventory. The extra information-group route-use display requires its own group-specific source records beyond these outcome/behavior columns. Pre-pricing differences prevent interpreting Joint–Traveler contrasts as an isolated manager effect, and people sharing a run are not independent simulation replications.

## Simulation animations

[seed4711_day100_am_comparison.gif](figures/seed4711_day100_am_comparison.gif) is a programmatic morning-peak (`06:00–09:30`) replay on simulation Day 100 (Seed 4711, 10% Sioux Falls sample) comparing **LLM Traveler (No Toll)** and **LLM + Manager (5 tolled links @ 1.0)** directly from full MATSim QSim link traversal and entry-queue events, paired with synchronized instantaneous congestion load and cumulative AM link delay (`−10.9%`).

Quantitative results across full runs use the complete population or target/work cohort logs appropriate to each measure; animations complement rather than replace completed-run execution audits.

## Reproduction checklist

- Use the [source-derived daily CSV](../experiments/archives/seed268-paper/data/daily-metrics.csv) for the unsmoothed outcome series. Apply the trailing seven-day mean for the heavy lines and label the day origin.
- Check [policy activation](../experiments/archives/seed268-paper/data/policy-schedule.json) and the [measurement definitions](../experiments/archives/seed268-paper/README.md#measurement-and-precision) before annotating pricing periods and simulation days.
- Recreating the information-group route figure requires the group-level route and payment records from the original run. The [paper](https://arxiv.org/abs/2611.01918) provides the manuscript figures. Full QSim animation inputs remain in the original run archive.
