#!/usr/bin/env bash
# Exercise both Qwen launch profiles offline with stub Slurm and service commands.
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
fixture="$(mktemp -d /tmp/agentic-qwen-test.XXXXXXXX)"
cleanup() {
    case "$fixture" in /tmp/agentic-qwen-test.*) rm -rf -- "$fixture";; esac
}
trap cleanup EXIT

export PROJECT_DIR="$fixture/project"
export API_KEY_FILE="$fixture/key" JAVA_BIN="$fixture/bin/java"
export SLURM_JOB_ID=offline-test QWEN_JOB_ID=42
export CAPTURED_ARGS="$fixture/args"
export PATH="$fixture/bin:$PATH"
unset DAYS LLM_AGENTS DEMAND SEED SAMPLE_RATE POPULATION_SEED SAMPLE_SEED PROFILE_SEED
unset QWEN_PORT MODEL_NAME MAX_REQUESTS CONCURRENCY CANDIDATE_FILE PROFILE_FILE
unset OUTPUT_ROOT OUTPUT_DIR RUN_DATE JAR CONFIG ENABLE_MANAGER VALIDATE_ONLY
mkdir -p "$fixture/bin" "$PROJECT_DIR/scenarios/SiouxFalls-public" "$PROJECT_DIR/scripts/hpc"
cp "$repo/scripts/hpc/run_qwen_service.slurm" "$PROJECT_DIR/scripts/hpc/"
touch "$PROJECT_DIR/matsim-example-project-0.0.1-SNAPSHOT.jar" "$PROJECT_DIR/scenarios/SiouxFalls-public/config.xml"
printf 'test-key\n' > "$API_KEY_FILE"

cat > "$fixture/bin/java" <<'SH'
#!/usr/bin/env bash
printf '%s\n' --sample-rate --population-seed --informed-share --information-scope --manager-max-output-tokens \
    --manager-update-interval --response-format --candidate-pool-size --candidate-time-slack-seconds \
    --candidate-distance-slack-meters --departure-before-seconds --departure-after-seconds \
    --departure-step-seconds --manager-profile --manager-memory-max-output-tokens --traveler-semantic-review \
    --no-native-time-mutation json_schema
SH
cat > "$fixture/bin/squeue" <<'SH'
#!/usr/bin/env bash
echo node01
SH
cp "$fixture/bin/squeue" "$fixture/bin/scontrol"
cat > "$fixture/bin/curl" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
IFS= read -r auth
[[ "$auth" == 'header = "Authorization: Bearer test-key"' ]]
case "${@: -1}" in
    http://node01:8002/v1/models) echo '{"data":[{"id":"qwen3.5-9b"}]}' ;;
    http://node01:8001/v1/models) echo '{"data":[{"id":"qwen3.8-27b-fp8"}]}' ;;
    *) exit 1 ;;
esac
SH
cat > "$fixture/bin/srun" <<'SH'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$CAPTURED_ARGS"
SH
chmod +x "$fixture/bin/"*

run_profile() {
    if ! bash "$repo/$1" > "$fixture/launcher.log" 2>&1; then
        cat "$fixture/launcher.log" >&2
        return 1
    fi
}
expect_option() {
    local actual
    actual="$(awk -v key="$1" '$0 == key { getline; print }' "$CAPTURED_ARGS")"
    if [[ "$actual" != "$2" ]]; then
        printf '%s expected %s, got %s\n' "$1" "$2" "$actual" >&2
        return 1
    fi
}

run_profile scripts/hpc/run_qwen_service.slurm
expect_option --sample-rate 0.1
expect_option --days 100
expect_option --llm-agents 200
expect_option --model qwen3.5-9b
expect_option --profile-seed 4711

export SEED=1234 SAMPLE_RATE=0.2
run_profile scripts/experiments/run_qwen_full_population.slurm
expect_option --sample-rate ''
expect_option --sample-persons 0
expect_option --days 7
expect_option --llm-agents 3
expect_option --max-requests 1000
expect_option --model qwen3.8-27b-fp8
expect_option --profile-seed 1234
echo 'PASS: sampled Qwen launcher and full-population preset preserve their defaults'
