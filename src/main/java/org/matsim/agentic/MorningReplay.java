package org.matsim.agentic;

/**
 * Legacy replay CLI entry point retained for backward compatibility with existing scripts.
 *
 * @deprecated Use {@link DecisionReplayRunner} instead.
 */
@Deprecated
public final class MorningReplay {
    private MorningReplay() {}

    public static void main(String[] args) {
        DecisionReplayRunner.main(args);
    }
}
