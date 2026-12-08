package org.matsim.agentic;

import java.util.Comparator;

final class RouteOnlyTestPolicy {
    private RouteOnlyTestPolicy() {}

    static TravelerDecisionPolicy shortest() {
        return context -> new TravelerDecisionPolicy.Decision(context.candidates().stream()
                .min(Comparator.comparingDouble(TravelerDecisionPolicy.Option::expectedCarSeconds))
                .orElseThrow().routeId(), "Minimum expected car time");
    }

    static TravelerDecisionPolicy mock() {
        return context -> new TravelerDecisionPolicy.Decision(context.candidates().stream()
                .max(Comparator.comparingInt(TravelerDecisionPolicy.Option::chosenCount))
                .orElseThrow().routeId(), "Offline mock: retain most frequently chosen route");
    }

    static AgenticMobilityRunner runner(TravelerDecisionPolicy policy) {
        var runner = new AgenticMobilityRunner();
        runner.policyName = "mnl";
        runner.policyOverride = policy;
        return runner;
    }
}
