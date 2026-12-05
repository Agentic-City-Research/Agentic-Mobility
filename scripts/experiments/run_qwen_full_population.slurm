#!/bin/bash
#SBATCH --job-name=morning-qwen
#SBATCH --nodes=1
#SBATCH --ntasks=1
#SBATCH --cpus-per-task=8
#SBATCH --mem=16G
#SBATCH --time=24:00:00
#SBATCH --output=morning-qwen-%j.out

# Reuse the Qwen service launcher with the full-population comparison defaults.
set -euo pipefail
export PROJECT_DIR="${PROJECT_DIR:-$HOME/matsim-example-morning}"
export DAYS="${DAYS:-7}" LLM_AGENTS="${LLM_AGENTS:-3}" SEED="${SEED:-4711}"
export CONCURRENCY="${CONCURRENCY:-3}" MAX_REQUESTS="${MAX_REQUESTS:-1000}"
export SAMPLE_RATE='' PROFILE_SEED="${PROFILE_SEED:-$SEED}"
export QWEN_JOB_NAME="${QWEN_JOB_NAME:-qwen38-fp8}" QWEN_PORT="${QWEN_PORT:-8001}"
export MODEL_NAME="${MODEL_NAME:-qwen3.8-27b-fp8}"
export OUTPUT_ROOT="${OUTPUT_ROOT:-$PROJECT_DIR/output/hpc/qwen38-fp8}"

launcher="$PROJECT_DIR/scripts/hpc/run_qwen_service.slurm"
[[ -f "$launcher" ]] || { printf 'Qwen launcher not found: %s\n' "$launcher" >&2; exit 1; }
exec bash "$launcher" "$@"
