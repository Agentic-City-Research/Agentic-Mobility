# Fixed-toll policies

[Scenarios](../../README.md) · [Fixed-toll configuration](../../../docs/guides/scenarios-and-data.md#fixed-toll-files)

These files are experimental inputs. The single-link examples cover `56_8`, `75_1`, `48_1`, and `51_1`. Amounts use scenario monetary units. The seed-4711 file records a historical multi-link policy.

To run a native-traveler comparison from the repository root after building the JAR:

```powershell
.\scripts\run\run_public_experiment.ps1 -Mode hybrid -Policy mnl -LlmAgents 0 `
  -Days 200 -Demand 100 -SampleRate 0.1 -InnovationStopDay 2900 -Seed 9261 `
  -FixedTollPolicy '.\scenarios\SiouxFalls-public\fixed-tolls\fixed-tolls-75_1-1unit.json' -FixedTollFreeDays 20
```

The policy loads once before QSim. The default 20 free days activate it on simulation Day 21. Use `-FixedTollFreeDays 0` for activation on Day 1 and `-ValidateOnly` for input validation. Fixed tolls and the model-based manager are mutually exclusive.

A file contains a `rules` array. Each rule supplies `link_id`, `start`, `end`, and `amount`. Rules use half-open windows within the QSim day, finite nonnegative charges, and car links. Windows on the same link cannot overlap. Charges follow actual entries into each priced road. The manifest records the input path, hash, effective date, and policy fingerprint, and `morning/fixed-toll-policy.json` stores the normalized rules.

For matched comparisons, hold the population, capacity, seeds, and action inputs fixed. Include the corresponding no-toll configuration.
