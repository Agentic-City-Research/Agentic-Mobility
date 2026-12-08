package org.matsim.agentic;

/**
 * Legacy CLI entry point retained for backward compatibility with existing Slurm and shell scripts.
 *
 * @deprecated Use {@link AgenticMobilityRunner} instead.
 */
@Deprecated
public final class MorningExperiment {
    private MorningExperiment() {}

    public static void main(String[] args) {
        AgenticMobilityRunner.main(args);
    }
}
