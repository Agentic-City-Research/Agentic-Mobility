# Repository scripts

[Operating guide](../docs/guides/operating-guide.md) · [Experiment design](../docs/experiments/design-and-evaluation.md) · [Scenario inputs](../scenarios/README.md)

| Script | Platform | Purpose |
| --- | --- | --- |
| [`run/run_public_experiment.ps1`](run/run_public_experiment.ps1) | Windows PowerShell | Run a public experiment with an isolated JAR and a captured console log. |
| [`run/replay_morning_choices.ps1`](run/replay_morning_choices.ps1) | Windows PowerShell | Replay saved decision contexts with another model or presentation order. |
| [`hpc/run_qwen_service.slurm`](hpc/run_qwen_service.slurm) | Slurm | Run MATSim against an existing Qwen service. |
| [`hpc/run_qwen_with_deepseek_manager.slurm`](hpc/run_qwen_with_deepseek_manager.slurm) | Slurm | Use separate services for Qwen travelers and the DeepSeek manager. |
| [`hpc/run_single_job_llm_matsim.slurm`](hpc/run_single_job_llm_matsim.slurm) | Slurm | Start vLLM and run MATSim on the same allocation. |
| [`analysis/analyze_morning_choices.py`](analysis/analyze_morning_choices.py) | Python | Summarize choices and model usage from completed runs. |
| [`analysis/verify_run_integrity.py`](analysis/verify_run_integrity.py) | Python | Verify the recorded output manifest and data streams. |
| [`analysis/restore_original_population.py`](analysis/restore_original_population.py) | Python | Restore the original Sioux Falls population from the doubled input. |
| [`ci/check_local_links.py`](ci/check_local_links.py) | Python | Check repository-relative documentation links and anchors. |

## Experiment presets

| Script | Platform | Purpose |
| --- | --- | --- |
| [`experiments/run_qwen_full_population.slurm`](experiments/run_qwen_full_population.slurm) | Slurm | Full-population Qwen preset using the shared service launcher. |
| [`experiments/run_all_day_seed_array.slurm`](experiments/run_all_day_seed_array.slurm) | Slurm | Run all-day conditions over several seeds using the single-job launcher. |
| [`experiments/submit_social_tolls.sh`](experiments/submit_social_tolls.sh) | Bash and Slurm | Submit matched fixed-toll experiment arms. |
| [`experiments/run_cloud_qwen35_sample20.sh`](experiments/run_cloud_qwen35_sample20.sh) | Bash | Launch the cloud Qwen 3.5 small-sample preset. |
| [`experiments/run_mnl_three_seeds.ps1`](experiments/run_mnl_three_seeds.ps1) | Windows PowerShell | Run matched MNL or Manager configurations over selected seeds. |
| [`experiments/run_traveler_reasonableness.ps1`](experiments/run_traveler_reasonableness.ps1) | Windows PowerShell | Run traveler choice and memory diagnostics, including an offline mode. |

Build the runnable JAR before using the launchers. Example paths are relative to the repository root. Update saved job commands to use the current script locations and [fixed-toll input paths](../scenarios/SiouxFalls-public/fixed-tolls/README.md). The [top-level tests directory](../tests/) contains Python, PowerShell, and shell tests.
