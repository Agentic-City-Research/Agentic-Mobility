# Quickstart

[Documentation](../README.md) · [Operating guide](operating-guide.md)

Build AgenticMobility, verify a two-day MATSim run, and optionally connect a model. Run commands from the repository root. The first build downloads Maven dependencies.

## 1. Build with JDK 25

```bash
git clone https://github.com/Agentic-City-Research/Agentic-Mobility.git
cd Agentic-Mobility
java -version
javac -version
```

Both Java commands should report version 25. Build on Linux or macOS with `sh ./mvnw -B -DskipTests package`, or in Windows PowerShell with `.\mvnw.cmd -B -DskipTests package`. The runnable JAR appears in the repository root.

## 2. Validate the scenario

```text
java -Xmx4g -jar matsim-example-project-0.0.1-SNAPSHOT.jar --demand 100 --sample-persons 100 --days 2 --llm-agents 0 --validate-only --output output/input-check
```

Read `effective-config.xml` and `morning/manifest.json` in the printed output directory. The validation run loads inputs and prepares route candidates without running traffic or calling a model.

## 3. Run two days without a model

```text
java -Xmx4g -jar matsim-example-project-0.0.1-SNAPSHOT.jar --demand 100 --sample-persons 100 --days 2 --llm-agents 0 --output output/quickstart
```

Expect `complete=true`, `daysCompleted=2`, and `integrityVerified=true` in `morning/status.json`. This is a 100-person diagnostic with the original network capacity. Use the [sampling and capacity guide](scenarios-and-data.md#sampling-and-capacity) for research runs.

<a id="5-connect-an-existing-model-service"></a>
## 4. Connect an existing model service

AgenticMobility uses a Chat Completions-compatible API. Set the base URL, exact served model ID, and credential provided by your service operator.

**Bash**

```bash
export AGENTIC_BASE_URL="http://127.0.0.1:8000/v1"
export AGENTIC_MODEL="your-served-model"
export AGENTIC_API_KEY="your-service-key"
```

**PowerShell**

```powershell
$env:AGENTIC_BASE_URL = 'http://127.0.0.1:8000/v1'
$env:AGENTIC_MODEL = 'your-served-model'
$env:AGENTIC_API_KEY = 'your-service-key'
```

The example URL assumes the service runs on the Java host. Use the provider's API base, including any required version prefix. The application reads environment variables from the running shell. See [model service settings](operating-guide.md#model-service) for compatibility options.

```text
java -Xmx4g -jar matsim-example-project-0.0.1-SNAPSHOT.jar --policy llm --llm-agents 3 --demand 100 --sample-persons 100 --days 2 --max-requests 100 --output output/quickstart-llm
```

This optional check submits live traveler requests. Check `morning/api-usage.json` and `morning/decisions.jsonl.gz` in the output directory. Three people can control more than three trips.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Java or the JAR was not found | Use JDK 25, build the package, and run from the repository root. |
| A scenario file could not be read | Check the printed config path and the input locations in [Scenarios and data](scenarios-and-data.md). |
| The service is unreachable or returns 404 | Check the server address, port, and API base. The client appends `/chat/completions`. |
| HTTP 401 or 403 or an unknown model | Check the credential, service permissions, and served model ID. |
| The run stops after invalid output | Check the attempt log and whether the service supports the requested format and token options. |
| The requested output directory looks empty | Inspect the actual directory printed in the console. The runner can reserve a numbered alternative. |

For research-scale runs, budgets, or cluster deployment, continue with the [Operating guide](operating-guide.md) and [Experiment design and evaluation](../experiments/design-and-evaluation.md).
