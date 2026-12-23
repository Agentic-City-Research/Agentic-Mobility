# Experiment archives

[Documentation](../../README.md) · [Current experiment design](../design-and-evaluation.md)

| Archived batch | Coverage | Available records |
| --- | --- | --- |
| [Three-seed Sioux Falls 2×2](siouxfalls-multiseed/README.md) | 2×2 design (`Native / Native + Mgr / LLM / LLM + Mgr`) across three seeds (`268`, `4711`, `9261`) on the 10% Sioux Falls sample (`8,411` agents, `5,846` targets; common 80-day window and 120-day horizon for Seeds 268 & 4711). | Eight summary CSV tables covering 2×2 DiD, manager adaptation, AM/PM decomposition, cohort behavior, persona heterogeneity, revenue split, and Seed 268 toll-transparency ablation. |
| [Seed-268 paper demonstration](seed268-paper/README.md) | Five configurations, 100 days each, at one shared simulation seed. The 20% sample includes 16,822 people and 11,793 targets. | Daily and run summaries, pricing history, execution audit, provenance, manuscript summary, and [selected individual cases](seed268-paper/individual-cases.md). |
| [18 October 2026](2026-10-18/README.md) | Earlier seed-9261 comparisons, including a 61-day traveler window and a 500-day manager window. | Four CSVs and experiment metadata with run-specific settings and recorded hashes. |

Use each archive's own population, trip definitions, runtime, and observation window. Log days start at zero. Relative changes use unrounded source means. Lateness differences use percentage points.

The [figure inventory](../../assets/README.md) links to published displays and their data sources. The [mechanism and replay notes](../mechanism-and-replay.md) identify additional historical snapshots by build, seed, sample, and day.
