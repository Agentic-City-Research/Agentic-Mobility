# Operating guide

[Quickstart](quickstart.md) · [Scenarios and data](scenarios-and-data.md) · [Experiment design and evaluation](../experiments/design-and-evaluation.md)

## Start a run

Run from the repository root after building the JAR. JVM options precede `-jar`. Experiment flags follow the JAR name.

```text
java -Xmx8g -jar matsim-example-project-0.0.1-SNAPSHOT.jar --help
```

| Task | Flags to set together |
| --- | --- |
| Select people and trips | `--demand`, one of `--sample-persons` or `--sample-rate`, `--population-seed`, and `--cohort-selection` with its original schedule window. |
| Set traveler policy | `--policy llm` or `mnl` with `--llm-agents N` or `all`. Zero controlled people keeps native MATSim choices. |
| Freeze comparison inputs | `--candidate-file` and optional `--profile-file`. Keep seeds and hashes in the manifest. |
| Set pricing | `--fixed-toll-policy` and its effective dates, or `--manager` with its profile and update interval. |
| Control traveler history | `--history-window`, `--traveler-reflection-interval`, and the independent navigation settings `--eta-window-days`, `--eta-bin-seconds`, `--eta-min-samples`. |
| Set model request limits | `--concurrency`, `--repair-attempts`, `--timeout-seconds`, `--llm-stall-seconds`, and `--max-requests`. |
| Set output and run identity | `--output`, `--run-date`, `--seed`, `--days`, `--trip-output-interval`, and `--context-samples`. |

`--validate-only` prepares the run without QSim or model calls. Use the [budget calculation](../experiments/design-and-evaluation.md#request-budgets) before increasing the controlled roster or duration.

<details>
<summary>Full CLI parameter reference</summary>

This snapshot comes from the release's `--help` output. Run the help command above on the executable used for the experiment to confirm its available flags.

```text
Usage: morning-experiment [-hV] [--manager] [--[no-]native-time-mutation] [--
                          [no-]parallel-role-reflection]
                          [--traveler-semantic-review] [--validate-only]
                          [--analysis-end=<analysisEnd>]
                          [--analysis-start=<analysisStart>]
                          [--base-url=<baseUrl>]
                          [--candidate-distance-slack-meters=<candidateDistanceS
                          lackMeters>] [--candidate-file=<candidateFile>]
                          [--candidate-max-distance-ratio=<candidateMaxDistanceR
                          atio>]
                          [--candidate-max-overlap=<candidateMaxOverlap>]
                          [--candidate-max-time-ratio=<candidateMaxTimeRatio>]
                          [--candidate-order=<candidateOrder>]
                          [--candidate-order-seed=<candidateOrderSeed>]
                          [--candidate-pool-size=<candidatePoolSize>]
                          [--candidate-search-limit=<candidateSearchLimit>]
                          [--candidate-time-slack-seconds=<candidateTimeSlackSec
                          onds>] [--cohort-selection=<cohortSelection>]
                          [--concurrency=<concurrency>] [--config=<configFile>]
                          [--context-samples=<contextSamples>] [--days=<days>]
                          [--demand=<demand>]
                          [--departure-after-seconds=<departureAfterSeconds>]
                          [--departure-before-seconds=<departureBeforeSeconds>]
                          [--departure-order=<departureOrder>]
                          [--departure-order-seed=<departureOrderSeed>]
                          [--departure-step-seconds=<departureStepSeconds>]
                          [--eta-bin-seconds=<etaBinSeconds>]
                          [--eta-min-samples=<etaMinSamples>]
                          [--eta-window-days=<etaWindowDays>]
                          [--fixed-toll-free-days=<fixedTollFreeDays>]
                          [--fixed-toll-policy=<fixedTollPolicyFile>]
                          [--fixed-toll-withdrawal-day=<fixedTollWithdrawalDay>]
                           [--generation-params=<generationParams>]
                          [--generation-seed=<generationSeed>]
                          [--history-days=<historyDays>]
                          [--information-scope=<informationScope>]
                          [--information-seed=<informationSeed>]
                          [--informed-share=<informedShare>]
                          [--innovation-stop-day=<innovationStopDay>]
                          [--llm-agents=<llmAgents>]
                          [--llm-stall-seconds=<stallSeconds>]
                          [--manager-adaptation-days=<adaptationDays>]
                          [--manager-base-url=<baseUrl>]
                          [--manager-breach-days=<breachDays>]
                          [--manager-completion-drop=<completionDrop>]
                          [--manager-cooldown-days=<cooldownDays>]
                          [--manager-delay-tolerance=<delayTolerance>]
                          [--manager-generation-params=<generationParams>]
                          [--manager-generation-seed=<generationSeed>]
                          [--manager-local-tolerance=<localTolerance>]
                          [--manager-max-corridor-minutes=<maxCorridorMinutes>]
                          [--manager-max-output-tokens=<managerMaxOutputTokens>]

                          [--manager-max-priced-corridors=<maxPricedCorridors>]
                          [--manager-max-step-minutes=<maxStepMinutes>]
                          [--manager-max-unavoidable-share=<maxUnavoidableShare>
                          ]
                          [--manager-memory-max-output-tokens=<managerMemoryMaxO
                          utputTokens>] [--manager-model=<model>]
                          [--manager-noise-multiplier=<noiseMultiplier>]
                          [--manager-profile=<profile>]
                          [--manager-response-format=<responseFormat>]
                          [--manager-review-days=<reviewDays>]
                          [--manager-temperature=<temperature>]
                          [--manager-thinking=<thinking>]
                          [--manager-timeout-seconds=<timeoutSeconds>]
                          [--manager-token-limit-field=<tokenLimitField>]
                          [--manager-top-p=<topP>]
                          [--manager-update-interval=<managerUpdateInterval>]
                          [--max-output-tokens=<maxOutputTokens>]
                          [--max-requests=<maxRequests>]
                          [--memory-max-chars=<memoryMaxChars>]
                          [--memory-max-output-tokens=<memoryMaxOutputTokens>]
                          [--memory-mode=<memoryMode>]
                          [--mnl-choice-seed=<mnlChoiceSeed>]
                          [--mnl-parameters=<mnlParametersFile>]
                          [--mode=<mode>] [--model=<model>]
                          [--output=<outputDirectory>] [--peak-end=<peakEnd>]
                          [--peak-start=<peakStart>]
                          [--personal-profiles=<personalProfiles>]
                          [--planned-arrival-before=<plannedArrivalBefore>]
                          [--policy=<policyName>]
                          [--population=<populationFile>]
                          [--profile-file=<profileFile>]
                          [--profile-seed=<profileSeed>]
                          [--python-agent-url=<pythonAgentUrl>]
                          [--python-backend=<pythonBackend>]
                          [--python-embedding=<pythonEmbedding>]
                          [--reason-max-chars=<reasonMaxChars>]
                          [--repair-attempts=<repairAttempts>]
                          [--response-format=<responseFormat>]
                          [--run-date=<runDate>]
                          [--sample-persons=<samplePersons>]
                          [--sample-rate=<sampleRate>]
                          [--sample-seed=<populationSeed>] [--seed=<seed>]
                          [--semantic-review-max-output-tokens=<semanticReviewMa
                          xOutputTokens>] [--temperature=<temperature>]
                          [--thinking=<thinking>]
                          [--timeout-seconds=<timeoutSeconds>]
                          [--token-limit-field=<tokenLimitField>]
                          [--toll-history-bin-seconds=<tollHistoryBinSeconds>]
                          [--top-p=<topP>]
                          [--traveler-memory-variant=<travelerMemoryVariant>]
                          [--traveler-reflection-interval=<travelerReflectionInt
                          erval>] [--trip-output-interval=<tripOutputInterval>]
Full-day MATSim experiment with optional controlled travelers and congestion
pricing.
      --analysis-end=<analysisEnd>
                             Network observation end, seconds (11:00)
      --analysis-start=<analysisStart>
                             Network observation start, seconds (06:30)
      --base-url=<baseUrl>
      --candidate-distance-slack-meters=<candidateDistanceSlackMeters>
                             Allow this extra distance even when the ratio is
                               exceeded; 0 makes the ratio strict
      --candidate-file=<candidateFile>
                             Reuse candidates.jsonl.gz or legacy candidates.
                               jsonl; missing ODs fail rather than regenerate
      --candidate-max-distance-ratio=<candidateMaxDistanceRatio>
                             Distance/c0 limit; a route also passes if its
                               extra distance is within the slack; Infinity
                               disables
      --candidate-max-overlap=<candidateMaxOverlap>
                             Max shared directed-link length / shorter route
                               length between any two selected routes; 1
                               disables
      --candidate-max-time-ratio=<candidateMaxTimeRatio>
                             Free-flow time/c0 limit; a route also passes if
                               its extra time is within the slack; Infinity
                               disables
      --candidate-order=<candidateOrder>
                             original | reverse | shuffle; display only
      --candidate-order-seed=<candidateOrderSeed>

      --candidate-pool-size=<candidatePoolSize>
                             Distinct BFS-LE paths to collect before selecting
                               up to four; >=4
      --candidate-search-limit=<candidateSearchLimit>
                             Maximum BFS-LE subnetwork states per OD
      --candidate-time-slack-seconds=<candidateTimeSlackSeconds>
                             Allow this extra free-flow time even when the
                               ratio is exceeded; 0 makes the ratio strict
      --cohort-selection=<cohortSelection>
                             planned-arrival (default) | planned-departure;
                               fixed membership from original input plans
      --concurrency=<concurrency>

      --config=<configFile>
      --context-samples=<contextSamples>
                             Number of LLM-ready contexts logged per day; 0
                               disables
      --days=<days>          Number of simulated days; iteration 0 is included
      --demand=<demand>      200: published doubled demand; 100: restored
                               original persons
      --departure-after-seconds=<departureAfterSeconds>
                             Later departure allowance relative to original
                               input departure (30 minutes)
      --departure-before-seconds=<departureBeforeSeconds>
                             Earlier departure allowance relative to original
                               input departure (60 minutes)
      --departure-order=<departureOrder>
                             ascending | descending | shuffle; traveler prompt
                               only
      --departure-order-seed=<departureOrderSeed>

      --departure-step-seconds=<departureStepSeconds>
                             Departure option spacing (15 minutes), anchored to
                               original departure
      --eta-bin-seconds=<etaBinSeconds>
                             Time-of-day bucket for historical road times and
                               origin waiting
      --eta-min-samples=<etaMinSamples>
                             Minimum observations needed per bucket before
                               using its mean
      --eta-window-days=<etaWindowDays>
                             Number of completed calendar days in the
                               historical navigation window
      --fixed-toll-free-days=<fixedTollFreeDays>
                             Initial unpriced simulation days before fixed
                               tolls activate; 0 prices from the first day
      --fixed-toll-policy=<fixedTollPolicyFile>
                             JSON rules file for fixed congestion pricing in
                               hybrid, without a manager; mutually exclusive
                               with --manager
      --fixed-toll-withdrawal-day=<fixedTollWithdrawalDay>
                             Zero-based iteration when the fixed toll is
                               removed before replanning and decisions
      --generation-params=<generationParams>
                             Provider-supported extra parameters as a JSON
                               object
      --generation-seed=<generationSeed>
                             Provider generation seed, independent of MATSim
                               seed
  -h, --help                 Show this help message and exit.
      --history-days, --history-window=<historyDays>
                             1..5 pre-choice factual days; default follows
                               traveler reflection interval
      --information-scope=<informationScope>
                             controlled | all; others retain native
                               public-policy routing
      --information-seed=<informationSeed>
                             Independent stable information-group seed;
                               defaults to population seed
      --informed-share=<informedShare>
                             Fixed informed share among information-scope
                               persons, 0..1
      --innovation-stop-day=<innovationStopDay>
                             Native replanning modes: override innovative
                               strategy disable day
      --llm-agents=<llmAgents>
                             Hybrid: 0 for native baseline, all or a person
                               count for morning policy control
      --llm-stall-seconds=<stallSeconds>

      --manager              Enable autonomous all-day per-link congestion
                               pricing in hybrid after 20 free days
      --manager-adaptation-days=<adaptationDays>

      --manager-base-url=<baseUrl>

      --manager-breach-days=<breachDays>

      --manager-completion-drop=<completionDrop>

      --manager-cooldown-days=<cooldownDays>

      --manager-delay-tolerance=<delayTolerance>

      --manager-generation-params=<generationParams>
                             Manager-only provider parameters as a JSON object
      --manager-generation-seed=<generationSeed>

      --manager-local-tolerance=<localTolerance>

      --manager-max-corridor-minutes=<maxCorridorMinutes>

      --manager-max-output-tokens=<managerMaxOutputTokens>
                             Scheduled manager policy response limit
      --manager-max-priced-corridors=<maxPricedCorridors>

      --manager-max-step-minutes=<maxStepMinutes>

      --manager-max-unavoidable-share=<maxUnavoidableShare>

      --manager-memory-max-output-tokens=<managerMemoryMaxOutputTokens>
                             Daily manager reflection response limit; target
                               400-600 English words
      --manager-model=<model>

      --manager-noise-multiplier=<noiseMultiplier>

      --manager-profile=<profile>
                             basic (environment facts and execution limits) |
                               controlled (legacy guided trials)
      --manager-response-format=<responseFormat>
                             omit | json_object | json_schema
      --manager-review-days=<reviewDays>

      --manager-temperature=<temperature>

      --manager-thinking=<thinking>
                             auto | omit | enabled | disabled
      --manager-timeout-seconds=<timeoutSeconds>

      --manager-token-limit-field=<tokenLimitField>
                             max_tokens | max_completion_tokens
      --manager-top-p=<topP>
      --manager-update-interval=<managerUpdateInterval>
                             Simulation days between manager updates; policies
                               persist until the next accepted update
      --max-output-tokens=<maxOutputTokens>

      --max-requests=<maxRequests>

      --memory-max-chars=<memoryMaxChars>
                             Hard summary limit, 1..500 Unicode characters;
                               prompt target 240
      --memory-max-output-tokens=<memoryMaxOutputTokens>
                             Reflection response limit; choice uses
                               --max-output-tokens
      --memory-mode=<memoryMode>
                             Only llm is supported: post-QSim self-written
                               summary
      --mnl-choice-seed=<mnlChoiceSeed>
                             Independent MNL choice seed; defaults to
                               simulation seed
      --mnl-parameters=<mnlParametersFile>
                             Unit/source-checked joint MNL parameters; defaults
                               to config/baselines/mnl-joint.example.json
      --mode=<mode>          Experiment mode: hybrid
      --model=<model>
      --[no-]native-time-mutation
                             Hybrid: retain TimeAllocationMutator (default);
                               --no-native-time-mutation restores original
                               activity ends
      --output=<outputDirectory>
                             Explicit directory override; default project
                               output/<date and parameters>; existing names get
                               -2, -3, ...
      --[no-]parallel-role-reflection
                             Run manager and traveler reflections concurrently
                               after public observations are fixed
      --peak-end=<peakEnd>   Exclusive cohort departure end, seconds (09:00)
      --peak-start=<peakStart>
                             Original planned cohort departure start, seconds
                               (07:00)
      --personal-profiles=<personalProfiles>
                             legacy: fixed synthetic legacy traits; input:
                               input attributes only
      --planned-arrival-before=<plannedArrivalBefore>
                             Exclusive original destination activity start
                               cutoff, seconds (09:00); no departure-window
                               restriction
      --policy=<policyName>  Morning overlay: llm | mnl (joint route/departure)
                               | shortest | mock
      --population=<populationFile>
                             Explicit population file override
      --profile-file=<profileFile>
                             Reuse legacy roster.json or profiles/cohort JSONL[.
                               gz]; all controlled people must be present
      --profile-seed=<profileSeed>
                             Independent profile seed; defaults to population
                               seed
      --python-agent-url=<pythonAgentUrl>
                             Opt-in Python agent service base URL; requires
                               --policy llm and --mode hybrid
      --python-backend=<pythonBackend>
                             Required with --python-agent-url: baseline | v9 |
                               concordia
      --python-embedding=<pythonEmbedding>
                             Concordia embedding: semantic | lexical (legacy
                               diagnostic)
      --reason-max-chars=<reasonMaxChars>

      --repair-attempts=<repairAttempts>

      --response-format=<responseFormat>
                             omit | json_object | json_schema (per-trip enum
                               and length constraints); enable only if supported
      --run-date=<runDate>   Run label date YYYY-MM-DD; default today in
                               Asia/Shanghai
      --sample-persons=<samplePersons>
                             Diagnostic ONLY: seeded subsample without capacity
                               scaling; 0 means all
      --sample-rate=<sampleRate>
                             Fixed population sample k in (0,1]; absolute QSim
                               factors: flow=k, storage=k^0.75, relative to
                               original network capacities
      --sample-seed, --population-seed=<populationSeed>
                             Fixed population sampling and default
                               roster/profile/information seed; independent of
                               --seed
      --seed=<seed>
      --semantic-review-max-output-tokens=<semanticReviewMaxOutputTokens>
                             Output limit of the optional one-shot traveler
                               semantic review
      --temperature=<temperature>

      --thinking=<thinking>  auto | omit | enabled | disabled
      --timeout-seconds=<timeoutSeconds>

      --token-limit-field=<tokenLimitField>
                             max_tokens | max_completion_tokens
      --toll-history-bin-seconds=<tollHistoryBinSeconds>
                             Match personal paid link observations in the same
                               time-of-day bin
      --top-p=<topP>
      --traveler-memory-variant=<travelerMemoryVariant>
                             original, dedup-prompt, or ledger
      --traveler-reflection-interval=<travelerReflectionInterval>
                             Traveler reflection interval: 1 or 5 simulation
                               days
      --traveler-semantic-review
                             Optional one-shot model review of traveler
                               reason/memory against visible facts; disabled by
                               default
      --trip-output-interval=<tripOutputInterval>

  -V, --version              Print version information and exit.
      --validate-only        Validate inputs and export cohort/candidates, no
                               QSim
```

</details>

## Model service

The client sends requests to `/chat/completions`. Set credentials in the shell using the [quickstart](quickstart.md#5-connect-an-existing-model-service). The [environment template](../../.env.example) lists optional variables.

| Setting | How to use it |
| --- | --- |
| `--model` and `--base-url` | Select the exact served model ID and API base. Environment values supply defaults when CLI settings are absent. |
| `--thinking` | Use `auto`, `omit`, `enabled`, or `disabled` as supported by the provider. |
| `--response-format` | Select `omit`, `json_object`, or `json_schema`. Java validates each action and text output in all modes. |
| `--token-limit-field` and output ceilings | Match the provider's token field and set separate limits for choice, reflection, and policy calls. |
| `--temperature`, `--top-p`, `--generation-seed` | Record generation sampling separately from traffic and population seeds. |
| Separate manager service | Use `--manager-model`, `--manager-base-url`, and `AGENTIC_MANAGER_API_KEY` as applicable. Manager decisions and daily reflection share that service. |

An enabled manager reflects from the first completed day. Its first regular pricing opportunity is simulation Day 21 with default settings. Fixed tolls and an LLM manager are mutually exclusive.

## Outputs and evaluation

Each run writes its results under the output directory reported in the terminal. Look inside its `morning/` folder:

| File | What it contains |
| --- | --- |
| `status.json`, `progress.json` | Completion, completed days, and progress or failure information. |
| `manifest.json` | Effective configuration, inputs, seeds, and runtime information. |
| `decisions.jsonl.gz` | Selected traveler actions and recorded reasons. |
| `trips.jsonl.gz`, `experiences.jsonl.gz` | Executed trips and personal experience records. |
| `metrics.jsonl.gz` | Daily aggregate outcomes. |
| `navigation-observations.jsonl.gz`, `navigation-predictions.jsonl.gz` | Historical time-bin observations and selected-action forecasts versus execution. |
| `integrity.json` | Finalized file counts, hashes, and verification details. |
| `memory-updates.jsonl.gz` | Traveler reflection records when enabled. |
| `manager-decisions.jsonl.gz`, `manager-memory-updates.jsonl.gz` | Pricing decisions and manager reflections when the manager is enabled. |
| `api-usage.json` and task-specific attempt files | Model-call counts, reported usage, requests, and responses when applicable. |

The JSONL files are gzip-compressed; individual files depend on enabled roles and output settings. Compare intended decisions with executed trips before interpreting behavior. See [run records](../experiments/design-and-evaluation.md#run-records) for the complete output map.

For final output checks, use [`verify_run_integrity.py`](../../scripts/analysis/verify_run_integrity.py). For QSim studies, keep actual plans and events alongside the lighter research logs.

## HPC and batch runs

See the [script index](../../scripts/README.md) for other launchers, experiment presets, and analysis tools.

| Deployment | Entry point |
| --- | --- |
| Local Windows run with captured output | [`run_public_experiment.ps1`](../../scripts/run/run_public_experiment.ps1) |
| Slurm CPU job calling an existing Qwen service | [`run_qwen_service.slurm`](../../scripts/hpc/run_qwen_service.slurm) |
| Qwen traveler and separate DeepSeek manager | [`run_qwen_with_deepseek_manager.slurm`](../../scripts/hpc/run_qwen_with_deepseek_manager.slurm) |
| Start vLLM and MATSim in the same job | [`run_single_job_llm_matsim.slurm`](../../scripts/hpc/run_single_job_llm_matsim.slurm) |
| Compare all-day conditions and seeds | [`run_all_day_seed_array.slurm`](../../scripts/experiments/run_all_day_seed_array.slurm) |

Set the cluster partition, output location, Java executable, and model-service settings. Run a small sample first:

```bash
env -u SAMPLE_RATE -u CANDIDATE_FILE sbatch \
  --export=ALL,DAYS=5,SAMPLE_PERSONS=45,LLM_AGENTS=10,CONCURRENCY=8,ENABLE_MANAGER=0 \
  scripts/hpc/run_single_job_llm_matsim.slurm
```

The single-job launcher also accepts `ETA_WINDOW_DAYS`, `ETA_BIN_SECONDS`, and `ETA_MIN_SAMPLES`. When `SAMPLE_RATE` is set, it uses proportion sampling instead of a diagnostic person count. Archive the Slurm arguments, runtime JAR hash, effective configuration, job logs, and simulation manifest.

### Use separate traveler and manager services

Submit [`run_qwen_with_deepseek_manager.slurm`](../../scripts/hpc/run_qwen_with_deepseek_manager.slurm) on the CPU partition. Set `QWEN_BASE_URL` for a reachable Qwen API or `QWEN_JOB_ID` to identify a running Qwen Slurm job. Qwen reads its key from `API_KEY_FILE`, which defaults to `$HOME/.vllm_api_key`. The manager key is resolved in this order:

1. `AGENTIC_MANAGER_API_KEY`
2. `DEEPSEEK_API_KEY`
3. `MANAGER_API_KEY_FILE`, which defaults to `$HOME/.deepseek_api_key`

Set `CANDIDATE_FILE` to a cache compatible with the run. The default lookup tries `cache/candidates_100.jsonl.gz`, then `cache/candidates_20.jsonl.gz`. The launcher validates a cache before running. With `VALIDATE_ONLY=1` it still needs the runtime JAR, scenario and cache, and skips both model-service checks and QSim. For a live run, `MANAGER_PREFLIGHT=0` skips the manager's authenticated `/models` check. Requests from both roles count toward the shared run budget.

Check `managerServiceRouting` in `morning/manifest.json` and the manager attempt logs to verify which service each role used. The decision record's `executionDiff` describes effective price changes. Under the `controlled` manager profile, `manager-safety-reviews.jsonl.gz` records guardrail evaluations, `manager-safety-actions.jsonl.gz` records executed rollbacks, and `manager-safety-skipped-updates.jsonl.gz` records scheduled calls skipped during cooldown.

### Replay saved traveler choices

Use [`replay_morning_choices.ps1`](../../scripts/run/replay_morning_choices.ps1) and the [example model configuration](../../config/replay-models.example.json) for prompt-only comparisons. See [saved-context replay](../experiments/design-and-evaluation.md#saved-context-replay) for the interpretation.
