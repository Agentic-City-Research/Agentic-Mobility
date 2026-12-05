# Traveler navigation and memory

[Documentation](../README.md) · [Methods and protocols](methods-and-protocols.md) · [Agent prompts](agent-prompts.md)

The Java LLM traveler combines a shared historical ETA, its own executed trips, and a private summary. A decision selects a legal route and departure time for the fixed trip. Java applies the validated action and records the actual outcome in QSim.

## Historical navigation ETA

An LLM traveler selected by `--policy llm` and a positive controlled-person count or `all` receives historical ETA for each route and departure option. Both information groups share this ETA. The MNL baseline uses its own free-flow and personal-experience estimates.

| Setting | Default | Effect |
| --- | ---: | --- |
| `--eta-window-days` | 5 | Completed days available before the current decision day. |
| `--eta-bin-seconds` | 900 | Time-of-day bin width for complete road traversals and pre-entry waiting. |
| `--eta-min-samples` | 5 | Minimum observations for a usable pooled estimate. |

At the start of the day, navigation freezes its view of the preceding completed days. It groups road traversals by directed link and entry time, and groups pre-entry waiting by origin link and car-leg departure time. For each candidate, it first predicts entry waiting, then advances the clock link by link using predicted traversal times. Different departure options can therefore have different ETAs on the same route.

When a bin is too sparse, the estimator pools the observations from that bin and its immediate neighbors. It falls back to free-flow traversal or zero pre-entry waiting when the pool is still too small. All estimates fall back on the first day. Waiting samples require observed traffic entry. This can underrepresent severe queues if vehicles never enter.

| Displayed field | Meaning |
| --- | --- |
| `drive_s` | Predicted road traversal time. |
| `entryWait_s` | Estimated wait before entering traffic. |
| `door_s` | Drive time, entry waiting, and access and egress time. |
| `arrival_s` | Estimated destination arrival. |
| `forecastDay` | Latest completed log day contributing to that estimate, or `null` for a complete fallback. |
| `waitSource`, `adjacentRoadSegments`, `fallbackRoadSegments` | Provenance for the waiting estimate and the number of road segments using neighbor bins or free-flow fallback. |
| `departureShift_s`, `estWaitBeforeOpen_s`, `estLate_s`, `estArrivalClock` | Schedule consequences shown alongside the ETA, including departure shift from the original plan. |

Toll estimates use a separate free-flow entry clock. Informed travelers can read current pricing rules. Uninformed travelers use prior personal entry observations for the matching link and time bin, with an uncertain zero estimate for unobserved entries. Actual tolls use executed entry times.

`navigation-observations.jsonl.gz` contains daily sample counts and summed durations. `navigation-predictions.jsonl.gz` pairs the selected ETA with execution. `decision-contexts.jsonl.gz` retains the full action table. When evaluating errors, report fallbacks and missed or incomplete trips alongside accuracy on trips that depart at the selected time and execute the intended route. The [operating guide](../guides/operating-guide.md#hpc-and-batch-runs) shows the equivalent Slurm settings.

## Daily memory cycle

| Phase | Visible private state |
| --- | --- |
| Day D choice | Fixed personal information, legal route/time options, previous summary, executed facts from D-5 to D-1 by default, plus any unsummarized facts |
| Day D execution | Record the selected and actual route/timing, travel time, arrival, lateness, unfinished/stuck status, and actual payments |
| Day D reflection | Every fifth day by default: previous summary plus facts from D-4 to D, including today's result |
| Day D+1 | Feed the accepted replacement summary into the next choice and reflection |

Initial reflection uses empty memory. Later reflections require the prior scheduled summary. Recent factual windows are calendar-day windows; initial days supply available records. `--history-window` accepts 1..5; when omitted it follows the reflection interval, default 5. Daily reflection uses one day and defaults to a one-day choice window.

The previous summary carries useful longer-term experience, habits, interpretations and uncertainty. The prompt asks the model to retain, revise and integrate it instead of recreating memory from zero or retelling only recent facts. Older experience is not automatically rejected because it cannot be checked within the window. The program archives complete execution records and does not retrieve them to restore forgotten private knowledge.

Fixed facts are written once, candidate estimates are labelled predictions with units, experiences are actual executions, and memory is a personal summary. Information groups still refer to manager announcements. The traveler's personal facts and summary remain distinct from the shared historical predictions. Information access limits live traffic, other travelers' private experiences, and tariffs that the traveler is not permitted to see.

Three Java memory variants are available. `original` uses the standard reflection prompt. `dedup-prompt` adds a deduplication instruction. `ledger` adds deterministic statistics from the traveler's own completed history to the reflection and decision context. The personal toll-observation state and the shared ETA each have their own update schedule.

## Output constraints

| Output | Text requirement | Default output tokens |
| --- | --- | --- |
| Choice reason | One short sentence, at most 120 Unicode characters | 1024 |
| Private memory | Target 240, at most 500 Unicode characters | 1024 |
| Optional review | One compact status/evidence/output object | 2048 |

Spaces and punctuation count toward character limits. Unicode code points are counted; token limits also accommodate JSON keys, quotes and numbers. The target memory length is soft; 241–500 characters are legal. Empty memory is illegal after a successful reflection proposal.

Recommended experiment arguments, replacing any existing duplicate arguments:

```bash
--history-window 5 --max-output-tokens 1024 --reason-max-chars 120 \
--memory-max-output-tokens 1024 --memory-max-chars 500 \
--response-format json_schema --repair-attempts 3
```

Use `json_schema` only if the inference service supports it; `omit` is available otherwise. MorningExperiment defaults to 1024 decision tokens / 120 reason characters when the corresponding environment variables are absent. Explicit environment or CLI settings can override them. The supplied PowerShell and Slurm templates expose the relevant limits.

Three output attempts mean one initial call and at most two retries. Local validation rejects truncation (`length`/`max_tokens`), empty/whitespace-only replies, malformed or trailing JSON, duplicate/extra fields, wrong field types, excessive text, unknown routes and illegal departure options. Invalid output is retried with the specific error. Exhaustion fails the experiment; JSON is not salvaged, memory is not clipped and actions are not supplied by the program. Actual lateness is never an output error.

## Optional one-shot semantic review

`--traveler-semantic-review` is off by default. It requires `--traveler-reflection-interval 1`. With it enabled, each structurally legal choice or summary may dispatch one review call, outside the structural repair loop. `--semantic-review-max-output-tokens` defaults to 2048. PowerShell uses `-TravelerSemanticReview -TravelerReflectionInterval 1`; supported Slurm templates use `TRAVELER_SEMANTIC_REVIEW=1 TRAVELER_REFLECTION_INTERVAL=1`.

A single model call checks for clear contradictions and, if found, proposes its own revised reason or memory. The review receives only the same traveler's visible fixed facts, recent executed facts, previous subjective memory and proposed output. Fixed-fact/actual-record evidence is separate from the old subjective summary; the latter is not accepted as verified evidence. Predictions, preferences, uncertainty, future plans and unverified old experience are not factual errors. Late arrival does not trigger a mandatory route or departure change.

Conflicts must quote a claim present in the original text and evidence present in the visible factual input. At most three conflicts are returned. The selected route and numeric departure time are locked; the program validates the final text and complete output structure again. The review does not introduce new action choices or request private archive data.

| Review result | Execution |
| --- | --- |
| `no_conflict` | Keep the original text and actions |
| `corrected` | Accept the model's revised text if evidence and output checks pass; keep actions locked |
| `unresolved` | Accept the structurally legal output and mark the unresolved judgment |
| `review_failed` | Retain the original legal output, mark review failure, and do not retry the review |

Quotes establish provenance, not semantic truth. A review is an LLM judgment and can itself be wrong. The program never rewrites memory text on its own. Malformed/truncated review, ungrounded quotes, illegal action changes, API error or insufficient review budget retain the original valid result and are audited. Review remains limited to one call; no automatic second semantic round is made.

Enabling reviews approximately doubles the base traveler client calls (choice + reflection + their reviews), before structural repairs. Manager calls are unchanged. Preflight budgets include review calls; `api-usage.json` reports `attemptedTravelerSemanticReviewCalls` separately.

## Audit and whitespace diagnostics

- `attempts.jsonl.gz` and `memory-attempts.jsonl.gz` retain exact base responses, schema validation, finish reason, tokens/cache counters and latency.
- New response fields: `outputCharacters`, `outputWhitespaceCharacters`, `outputWhitespaceRatio`, `blankOutput`. These diagnose whitespace generation without altering any valid text or stripping spaces from memory.
- `semantic-reviews.jsonl.gz` retains original response/output, visible context, conflict quotes, review response/output, final output, applied revision, unresolved status, hashes, settings and usage.
- `llm-results.jsonl.gz` and `memory-updates.jsonl.gz` retain the final review status. Manifest records the templates, window sizes, limits, review switch, locked-action behavior and exact maximum output attempts.

Client prompts and token limits cannot guarantee that a model server stops producing unnecessary whitespace. Increasing output tokens alone can extend that behavior. vLLM documents `disable_any_whitespace` for its xgrammar and guidance structured-output backends; verify the installed service version and test failed examples before changing server startup settings. See [vLLM StructuredOutputsConfig](https://docs.vllm.ai/en/stable/api/vllm/config/structured_outputs/#vllm.config.structured_outputs.StructuredOutputsConfig.disable_any_whitespace). This repository change does not reconfigure or restart the server.

Manager daily memory, pricing cadence and all-day toll rules use their existing implementation. Traveler structural failures still fail the experiment; Manager reflection retains its independent failure policy.
