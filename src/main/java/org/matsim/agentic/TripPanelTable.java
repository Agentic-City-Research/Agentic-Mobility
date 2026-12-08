package org.matsim.agentic;

import java.util.ArrayList;
import java.util.List;

/**
 * Schema and row builder for {@code agentic/panel/trip-panel.csv.gz}: one flat row per
 * {@code (day, tripId)} across the entire fixed target-trip cohort (both controlled
 * LLM/MNL trips and native MATSim trips), linking pre-day memory version, action choice,
 * execution verification, realized mobility/schedule/toll outcomes, and post-day memory state.
 */
final class TripPanelTable {

    static final List<String> HEADERS = List.of(
            "day",
            "tripId",
            "personId",
            "tripIndex",
            "odId",
            "originPurpose",
            "destinationPurpose",
            "controlled",
            "decisionMaker",
            "informationGroup",
            "candidateRouteCount",
            "multiRouteEligible",
            "selectedRouteId",
            "routeFingerprint",
            "routeSwitched",
            "plannedDepartureSeconds",
            "selectedDepartureSeconds",
            "departureShiftSeconds",
            "departureSwitched",
            "llmAttempts",
            "llmRepairCount",
            "reason",
            "planTimeMatchesChoice",
            "completedRouteMatches",
            "actualDepartureSeconds",
            "carDepartureSeconds",
            "carTrafficEntrySeconds",
            "preTrafficWaitSeconds",
            "carArrivalSeconds",
            "arrivalSeconds",
            "carSeconds",
            "freeFlowCarSeconds",
            "excessCarSeconds",
            "rawCarDelaySeconds",
            "travelTimeIndex",
            "doorSeconds",
            "latestArrivalSeconds",
            "lateSeconds",
            "workTarget",
            "workLate",
            "completedCar",
            "completedOd",
            "stuck",
            "tollPaid",
            "tollEntryCount",
            "activePolicyId",
            "activePolicyVersion",
            "memoryVersionUsed",
            "memoryUpdatedAfterDay",
            "memoryVersionAfter"
    );

    private TripPanelTable() {
    }

    static List<Object> buildRow(
            int day,
            boolean hasPriorDay,
            String policyName,
            TravelerCohort.Member member,
            TrafficObservations.TripResult result,
            TollSystem tolls) {
        Double carSeconds = result.carSeconds();
        Double doorSeconds = result.doorSeconds();
        Double excessCarSeconds = carSeconds == null ? null : Math.max(0.0, carSeconds - member.actualRouteFreeFlow);
        Double rawCarDelaySeconds = carSeconds == null ? null : carSeconds - member.actualRouteFreeFlow;
        Double travelTimeIndex = carSeconds == null || member.actualRouteFreeFlow <= 0
                ? null : carSeconds / member.actualRouteFreeFlow;
        Double lateSeconds = result.arrival == null || member.deadline == null
                ? null : Math.max(0.0, result.arrival - member.deadline);
        boolean workTarget = "work".equals(member.destinationPurpose) && member.deadline != null;
        Boolean workLate = workTarget ? (result.arrival != null && lateSeconds != null && lateSeconds > 0.0) : null;
        int memoryAfter = member.memory.summaryVersion();
        boolean memoryUpdated = memoryAfter > member.memoryVersionUsed;

        var cells = new ArrayList<Object>(HEADERS.size());
        cells.add(day);
        cells.add(member.key);
        cells.add(member.person.getId().toString());
        cells.add(member.tripIndex);
        cells.add(member.odId);
        cells.add(member.originPurpose);
        cells.add(member.destinationPurpose);
        cells.add(member.controlled);
        cells.add(member.controlled ? policyName : "native");
        cells.add(member.informationGroup);
        cells.add(member.candidates.size());
        cells.add(member.candidates.size() > 1);
        cells.add(member.routeId);
        cells.add(member.previousFingerprint);
        cells.add(hasPriorDay ? member.switched : null);
        cells.add(member.plannedDeparture);
        cells.add(member.selectedDeparture);
        cells.add(member.selectedDeparture - member.plannedDeparture);
        cells.add(hasPriorDay ? member.timeSwitched : null);
        cells.add(member.lastLlmAttempts);
        cells.add(member.lastLlmRepairCount);
        cells.add(member.lastDecisionReason);
        cells.add(member.dayPlanTimeMatchesChoice);
        cells.add(member.dayCompletedRouteMatches);
        cells.add(result.departure);
        cells.add(result.carDeparture);
        cells.add(result.carTrafficEntry);
        cells.add(result.preTrafficWaitSeconds());
        cells.add(result.carArrival);
        cells.add(result.arrival);
        cells.add(carSeconds);
        cells.add(member.actualRouteFreeFlow);
        cells.add(excessCarSeconds);
        cells.add(rawCarDelaySeconds);
        cells.add(travelTimeIndex);
        cells.add(doorSeconds);
        cells.add(member.deadline);
        cells.add(lateSeconds);
        cells.add(workTarget);
        cells.add(workLate);
        cells.add(carSeconds != null);
        cells.add(doorSeconds != null);
        cells.add(result.stuck);
        cells.add(tolls == null ? 0.0 : result.tollPaid);
        cells.add(tolls == null ? 0 : result.tollReceipts.size());
        cells.add(tolls == null ? null : tolls.state().policyId());
        cells.add(tolls == null ? null : tolls.state().version());
        cells.add(member.memoryVersionUsed);
        cells.add(memoryUpdated);
        cells.add(memoryAfter);
        return cells;
    }
}
