# Repository scripts

[Operating guide](../docs/guides/operating-guide.md) · [Scenario inputs](../scenarios/README.md)

| Script | Platform | Purpose |
| --- | --- | --- |
| [`run/run_public_experiment.ps1`](run/run_public_experiment.ps1) | Windows PowerShell | Run a public experiment with an isolated JAR and a captured console log. |
| [`run/replay_morning_choices.ps1`](run/replay_morning_choices.ps1) | Windows PowerShell | Replay saved decision contexts with another model or presentation order. |
| [`analysis/analyze_morning_choices.py`](analysis/analyze_morning_choices.py) | Python | Summarize choices and model usage from completed runs. |
| [`analysis/verify_run_integrity.py`](analysis/verify_run_integrity.py) | Python | Verify the recorded output manifest and data streams. |
| [`analysis/restore_original_population.py`](analysis/restore_original_population.py) | Python | Restore the original Sioux Falls population from the doubled input. |
| [`ci/check_local_links.py`](ci/check_local_links.py) | Python | Check repository-relative documentation links and anchors. |


Build the runnable JAR before using the launchers. Example paths are relative to the repository root. Update saved job commands to use the current script locations and [fixed-toll input paths](../scenarios/SiouxFalls-public/fixed-tolls/README.md). The [top-level tests directory](../tests/) contains Python, PowerShell, and shell tests.
