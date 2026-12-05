#!/usr/bin/env bash
#SBATCH --job-name=agentic-all-day
#SBATCH --partition=Q10
#SBATCH --nodes=1
#SBATCH --ntasks=1
#SBATCH --gres=gpu:l20:4
#SBATCH --cpus-per-task=16
#SBATCH --mem=64G
#SBATCH --time=72:00:00
#SBATCH --array=0-5%1
#SBATCH --output=/share/home/z2024121/run_log/agentic-all-day-%A_%a.log

set -euo pipefail
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

task_id="${SLURM_ARRAY_TASK_ID:-}"
array_job="${SLURM_ARRAY_JOB_ID:-}"
job_id="${SLURM_JOB_ID:-}"
[[ "$task_id" =~ ^(0|[1-9][0-9]*)$ && "$array_job" =~ ^[0-9]+$ && "$job_id" =~ ^[0-9]+$ ]] ||
    fail 'Submit this script as a Slurm array with sbatch.'

project="${PROJECT_DIR:-${SLURM_SUBMIT_DIR:-}}"
[[ -d "$project" ]] || fail 'Set PROJECT_DIR to the AgenticMobility repository on HPC.'
export PROJECT_DIR="$(cd "$project" && pwd -P)"
launcher="$PROJECT_DIR/scripts/hpc/run_single_job_llm_matsim.slurm"
[[ -r "$launcher" ]] || fail "Cannot read $launcher"
[[ -z "${FIXED_TOLL_POLICY:-}" && -z "${FIXED_TOLL_WITHDRAWAL_DAY:-}" ]] ||
    fail 'Clear fixed toll settings before running the traveler and joint comparison.'

read -r -a seed_list <<< "${SEEDS:-268 4711 9261}"
(( ${#seed_list[@]} > 0 )) || fail 'SEEDS must contain a space-separated list of seeds.'
declare -A seen=()
for seed in "${seed_list[@]}"; do
    [[ "$seed" =~ ^(0|-?[1-9][0-9]*)$ ]] || fail "Invalid MATSim seed: $seed"
    [[ -z "${seen[$seed]:-}" ]] || fail "Duplicate MATSim seed: $seed"
    seen[$seed]=1
done
seed_index=$((task_id / 2))
(( seed_index < ${#seed_list[@]} )) || fail 'Array index exceeds the supplied seeds. Set --array=0-(2*seed_count-1).'
export SEED="${seed_list[$seed_index]}"

if (( task_id % 2 == 0 )); then
    condition=traveler
    export ENABLE_MANAGER=0
else
    condition=joint
    export ENABLE_MANAGER=1
fi
export TRAVELER_SCOPE="${TRAVELER_SCOPE:-all-day}"
case "$TRAVELER_SCOPE" in
    morning|all-day) ;;
    *) fail 'TRAVELER_SCOPE must be morning or all-day.' ;;
esac
export POPULATION_SEED="${POPULATION_SEED:-6021}"
export INFORMATION_SEED="${INFORMATION_SEED:-$POPULATION_SEED}"
export RESPONSE_FORMAT="${RESPONSE_FORMAT:-json_schema}"
export PORT="${PORT:-$((20000 + 10#$job_id % 20000))}"

array_root="${OUTPUT_ROOT:-$PROJECT_DIR/output/hpc}/$TRAVELER_SCOPE-array-$array_job"
run_name="$condition-seed-$SEED"
export OUTPUT_DIR="$array_root/$run_name"
export SERVICE_LOG="$array_root/vllm-$run_name.log"

printf 'Array task %s/%s | scope=%s | condition=%s | seed=%s | population_seed=%s | information_seed=%s\n' \
    "$array_job" "$task_id" "$TRAVELER_SCOPE" "$condition" "$SEED" "$POPULATION_SEED" "$INFORMATION_SEED"
printf 'Output: %s\n' "$OUTPUT_DIR"
exec bash "$launcher"
