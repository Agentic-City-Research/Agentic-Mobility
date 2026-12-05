# Traveler baselines

[Documentation](../README.md) · [Experiment design](../experiments/design-and-evaluation.md)

## Current joint route-and-departure MNL

`--policy mnl` controls route and departure-time choices for selected target trips. Use `--mode hybrid --llm-agents all` for the selected cohort; `--llm-agents 0` uses MATSim replanning. MNL makes no model API calls; an enabled manager still requires a model service.

## Decisions and information

MNL and LLM travelers use fixed route candidates, departure-time options anchored to the original plan, and information groups. Each route–departure combination has utility `V = -a·T - b·C - c·L - d·|departure - originalDeparture|`. Travel time, lateness, and departure offset are in minutes; cost uses scenario currency units. Lateness is zero when no deadline exists. Softmax temperature is 1.

Estimated travel time combines static free-flow time and the mean of completed personal experiences on the same route and departure-time bin within `--history-window`. The default weight is 0.5 and the bin is 900 seconds. If no experience matches, the model uses free-flow time; incomplete trips are not completed observations.

Informed travelers use the current toll announcement. Uninformed travelers use their most recent personal observation for each link and time bin, including zero charges; unobserved tolls initially have a zero estimate. Actual charges follow the policy in force at link entry.

## Parameters and execution

The default file `config/baselines/mnl-joint.example.json` contains **uncalibrated engineering examples**, not estimated population parameters. Override it with `--mnl-parameters` or PowerShell `-MnlParameters`. The manifest and `baseline-parameters.json` record effective parameters and input hashes.

Run a small diagnostic from the repository root:

```powershell
.\scripts\run\run_public_experiment.ps1 -Mode hybrid -Policy mnl -LlmAgents all `
  -Demand 100 -SamplePersons 40 -Days 4 -Seed 268 `
  -MnlChoiceSeed 268 -Output 'output/mnl-joint-smoke'
```

This sample does not scale road capacity and is intended for debugging. For comparisons, document population, capacity scaling, input and candidate files, action space, information access, policy, seeds, and repeated runs. MNL choice seeds can be set independently with `--mnl-choice-seed` or `-MnlChoiceSeed`. Manager-enabled runs need a configured model service and sufficient request budget.

Fixed-toll comparisons can use the same policy in both traveler conditions. A closed-loop manager may select different policies in response to each condition, so such comparisons describe complete systems.

## Outputs

- `baseline-parameters.json` and the manifest record parameters, provenance, hashes, and seeds.
- `baseline-contexts.jsonl.gz` records available facts and actions.
- `baseline-choices.jsonl.gz` records utility components, probabilities, random draws, and choices.
- `decisions.jsonl.gz`, `experiences.jsonl.gz`, `trips.jsonl.gz`, and `executed-route-checks.jsonl.gz` record choices, experiences, and execution checks.

See [methods and protocols](methods-and-protocols.md) and [experiment design](../experiments/design-and-evaluation.md).


## Historical MNL implementation

The [seed-268 paper run](../experiments/archives/seed268-paper/README.md) used a recovered build in which `--policy mnl-joint` selected routes and departure times jointly and `--policy mnl` selected routes only. Its joint policy used fixed action sets, bounded personal experience, and uncalibrated coefficients. See the archive for that run's action grid and information access.

The implementation and example parameters were recovered from the local `AgenticCity-mnl-baseline` checkout. Its JAR SHA-256 is `a5f0a7b3b9d91783769aa61802734233b736d414938ce8c1d81113059f54f8d9`, matching the MNL runtime hash in the [archived run metadata](../experiments/archives/seed268-paper/data/run-metadata.json); the parameter file hash also matches the archived record. This connects the recovered files to the historical build but does not by itself prove a commit-to-run mapping or make a new build byte-identical to that JAR.

As an implementation check, the recovered policy was applied to 200 archived baseline contexts: the first 100 choices on each of log Days0 and 1. Every selected route and departure matched the recorded decision. This is a sampled saved-context check, not a new 100-day simulation or a guarantee of an exact end-to-end rerun.

For a matched study, reuse the archived candidates, population, controlled roster, profiles, information assignment, action grid, and native behavior settings; record the executable and all seeds. One run per configuration, uncalibrated coefficients, and different historical builds limit inference. Exact historical reproduction additionally needs the original runtime, run inputs/configuration, and a verified release-to-run mapping.
