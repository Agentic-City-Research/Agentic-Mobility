#!/usr/bin/env bash
# Submit matched arms of the same seed. Example: bash scripts/experiments/submit_social_tolls.sh 4711 A B C
set -Eeuo pipefail
smoke=0
if [[ "${1:-}" == --smoke ]]; then smoke=1; shift; fi
[[ $# -ge 2 && $1 =~ ^[0-9]+$ ]] || { echo 'Usage: bash scripts/experiments/submit_social_tolls.sh [--smoke] SEED A [B] [C]' >&2; exit 2; }
export SEED="$1"; shift
declare -A seen=()
for arm in "$@"; do
    [[ "$arm" =~ ^[ABC]$ && -z "${seen[$arm]:-}" ]] || { echo "Invalid or duplicate arm: $arm" >&2; exit 2; }
    seen[$arm]=1
done
export PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd -P)"
cd "$PROJECT_DIR"
export JAR="${JAR:-$PROJECT_DIR/agenticmobility-social-tolls.jar}"
if [[ "${SAMPLE_RATE:-0.1}" != 0.1 && -z "${CONFIG:-}" ]]; then
    echo 'When changing SAMPLE_RATE, supply the corresponding CONFIG with the intended QSim stuck threshold.' >&2; exit 2
fi
export CONFIG="${CONFIG:-$PROJECT_DIR/scenarios/SiouxFalls-public/config-social-tolls-pct10.xml}"
export CANDIDATE_FILE="${CANDIDATE_FILE:-$PROJECT_DIR/cache/candidates_100.jsonl.gz}"
policy="$PROJECT_DIR/scenarios/SiouxFalls-public/fixed-tolls/fixed-tolls-seed4711-day50.json"
for path in "$JAR" "$CONFIG" "$CANDIDATE_FILE" "$policy"; do [[ -s "$path" ]] || { echo "Missing $path" >&2; exit 2; }; done
export SAMPLE_RATE="${SAMPLE_RATE:-0.1}" DAYS=60 LLM_AGENTS=all TRAVELER_SCOPE=morning DEMAND=100
export POPULATION_SEED=6021 INFORMATION_SEED=6021 INFORMED_SHARE=0.5
export ENABLE_MANAGER=0 VALIDATE_ONLY=0 RESPONSE_FORMAT=json_schema
export TRAVELER_REFLECTION_INTERVAL=5 HISTORY_WINDOW=5 FIXED_TOLL_FREE_DAYS=20 INNOVATION_STOP_DAY=59
export CONCURRENCY="${CONCURRENCY:-196}" MAX_REQUESTS="${MAX_REQUESTS:-550000}" MAX_MODEL_LEN="${MAX_MODEL_LEN:-16384}"
export MAX_OUTPUT_TOKENS=1024 MEMORY_MAX_OUTPUT_TOKENS=1024 AGENTIC_REASON_MAX_CHARS=300
export MODEL_NAME=qwen3.5-9b
base="${SOCIAL_OUTPUT_ROOT:-$PROJECT_DIR/output/social-tolls/pct-$SAMPLE_RATE/seed-$SEED}"
withdraw=40
if [[ "$smoke" == 1 ]]; then
    export SAMPLE_RATE='' SAMPLE_PERSONS=45 DAYS=5 FIXED_TOLL_FREE_DAYS=1 INNOVATION_STOP_DAY=4
    export CONCURRENCY=8 MAX_REQUESTS=1000
    base="${SOCIAL_OUTPUT_ROOT:-$PROJECT_DIR/output/social-tolls/smoke/seed-$SEED}"
    withdraw=3
fi
for arm in "$@"; do [[ ! -e "$base/$arm" ]] || { echo "Output exists: $base/$arm" >&2; exit 2; }; done
for arm in "$@"; do
    export FIXED_TOLL_POLICY='' FIXED_TOLL_WITHDRAWAL_DAY='' OUTPUT_DIR="$base/$arm"
    unset SERVICE_LOG    # use a job-specific model log for parallel Slurm arms
    [[ "$arm" == A ]] || export FIXED_TOLL_POLICY="$policy"
    [[ "$arm" != C ]] || export FIXED_TOLL_WITHDRAWAL_DAY="$withdraw"
    echo "arm=$arm seed=$SEED output=$OUTPUT_DIR"
    sbatch --export=ALL --job-name="social-${SEED}-${arm}" "$PROJECT_DIR/scripts/hpc/run_single_job_llm_matsim.slurm"
done
