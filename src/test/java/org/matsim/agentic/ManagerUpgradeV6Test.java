package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.*;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.network.NetworkUtils;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies v6 Manager variants (grounded/exploratory/legacy), episode summaries, ordered schemas, and reflection schedules. */
class ManagerUpgradeV6Test {
    @TempDir Path directory;

    @Test void reflectionScheduleAlignsBeforePolicyUpdatesAcrossIntervals() {
        // Default 500d (0..499), updateInterval=30 -> policy updates on 20, 50, ..., 470 (pre-update days 19, 49, ..., 469)
        var every10 = IntStream.range(0, 500).filter(d -> PricingManager.reflectionDay(d, 0, 30, 10)).boxed().toList();
        assertEquals(50, every10.size());
        assertEquals(50, PricingManager.minimumMemoryCalls(0, 499, 30, 10));
        assertEquals(List.of(9, 19, 29, 39, 49), every10.subList(0, 5));
        assertTrue(every10.containsAll(List.of(19, 49, 79, 469, 499)));

        var every30 = IntStream.range(0, 500).filter(d -> PricingManager.reflectionDay(d, 0, 30, 30)).boxed().toList();
        assertEquals(17, every30.size());
        assertEquals(17, PricingManager.minimumMemoryCalls(0, 499, 30, 30));
        assertEquals(List.of(19, 49, 79, 109), every30.subList(0, 4));
        assertEquals(499, every30.getLast());

        assertEquals(500, PricingManager.minimumMemoryCalls(0, 499, 30, 1));
        // Nonzero firstIteration=100, updateInterval=7, reflectionInterval=7 -> pre-update days 119, 126, 133 (+ earlier aligned 105, 112)
        var shifted = IntStream.rangeClosed(100, 134).filter(d -> PricingManager.reflectionDay(d, 100, 7, 7)).boxed().toList();
        assertEquals(List.of(105, 112, 119, 126, 133), shifted);
        assertEquals(5, PricingManager.minimumMemoryCalls(100, 134, 7, 7));
    }

    @Test void groundedVariantOrdersDecisionBeforeRulesRetainsPreInterventionBaselineAcrossHoldsAndAllows1200Chars() throws Exception {
        var network = network();
        var capturedSystem = new AtomicReference<String>();
        var capturedUser = new AtomicReference<String>();
        Path out = directory.resolve("grounded");
        var jsonSettings = Map.<String, Object>of("generation", Map.of("response_format", Map.of("type", "json_object")));
        try (var output = new OutputWriter(out)) {
            var manager = new PricingManager(network, 108000, environment(network, true), (role, system, user) -> {
                capturedSystem.set(system);
                capturedUser.set(user);
                int day = Json.readTree(user).get("day").asInt();
                if (day == 20) return orderedResponse("hold", List.of(), "Hold after warmup.", false);
                if (day == 50) return orderedResponse("test", List.of(rule("road", 2.0)), "Start toll trial on road.", false);
                if (day == 170) {
                    // ~950-char hypothesis (> old 800, <= v6 1200) must succeed in grounded variant!
                    String longHyp = "Post-warmup baseline deteriorated from 5475 to 5658 across 30-day blocks. " + "Detailed evidence. ".repeat(46);
                    assertTrue(longHyp.length() > 800 && longHyp.length() <= 1200);
                    return orderedResponse("adjust", List.of(rule("road", 3.0)), longHyp, false);
                }
                return orderedResponse("hold", List.of(rule("road", 2.0)), "Hold priced policy.", false);
            }, output, new LlmRequestBudget(10), 1, jsonSettings, 30, 499, PricingManager.Variant.GROUNDED, 10);

            var freeV0 = new TollSystem.State(TollPolicy.empty(-1), "no-toll", 0);
            for (int d = 0; d < 20; d++) observe(manager, d, freeV0, 7300.0, 3900.0, 1800.0, 0.0);
            assertTrue(manager.update(20, 0, freeV0).accepted());

            var freeV1 = new TollSystem.State(TollPolicy.empty(20), "pricing-v1-it20", 1);
            for (int d = 20; d < 50; d++) observe(manager, d, freeV1, 5475.0, 2550.0, 1365.0, 0.0);
            var activated = manager.update(50, 0, freeV1);
            assertTrue(activated.accepted());

            // 4 consecutive priced blocks (120 days, 3 holds) so pre-intervention days 20..49 get evicted from last-2 policyPeriods
            double[] blockCph = {5447.0, 5413.0, 5538.0, 5658.0};
            var state = new TollSystem.State(activated.policy(), "pricing-v2-it50", 2);
            for (int b = 0; b < 4; b++) {
                int start = 50 + b * 30;
                for (int d = start; d < start + 30; d++) observe(manager, d, state, blockCph[b], 2000.0 - b * 100, 1700.0 + b * 220, 500.0);
                if (b < 3) {
                    var held = manager.update(start + 30, 0, state);
                    assertTrue(held.accepted());
                    state = new TollSystem.State(held.policy(), "pricing-v" + (3 + b) + "-it" + (start + 30), 3 + b);
                }
            }

            // Day 170 decision: verify schema order, policyExperience, episodeSummary, and priceResponse!
            var adjusted = manager.update(170, 0, state);
            assertTrue(adjusted.accepted());
            assertEquals(3.0, adjusted.policy().amountAt(Id.createLinkId("road"), 100));

            String sys = capturedSystem.get();
            assertTrue(sys.contains("JSON output contract (morning-json-object-ordered-v2)"));
            assertTrue(sys.contains("Emit top-level keys in exact order [\"decision\",\"rules\"]"));
            assertTrue(sys.indexOf("\"decision\":{") < sys.indexOf("\"rules\":{"));
            assertTrue(sys.indexOf("\"hypothesis\":{") < sys.indexOf("\"action\":{"));
            assertTrue(sys.contains("\"maxLength\":1200"));

            var ctx = Json.readTree(capturedUser.get());
            var exp = ctx.get("policyExperience");
            assertEquals(170, exp.get("completedObservationDays").asInt());
            assertEquals(5, exp.get("previousScheduledDecisions").asInt());
            assertEquals(1, exp.get("policyChanges").asInt());
            assertEquals(1, exp.get("distinctPricedPoliciesExecuted").asInt());
            assertEquals(3, exp.get("consecutiveHolds").asInt());
            assertEquals(120, exp.get("daysUnderCurrentPolicy").asInt());
            assertTrue(exp.get("currentPolicyIsPriced").asBoolean());

            var pf = ctx.get("policyFeedback");
            assertEquals("initial_warmup_days_0_to_19_transient", pf.at("/freePeriodReference/periodRole").asText());
            var ep = pf.get("episodeSummary");
            assertEquals(3, ep.get("distinctPolicyEpisodes").size());
            assertEquals("initial_warmup_no_toll_days_0_19", ep.at("/distinctPolicyEpisodes/0/episodeLabel").asText());
            assertEquals("post_warmup_no_toll_episode", ep.at("/distinctPolicyEpisodes/1/episodeLabel").asText());
            assertEquals("priced_episode_1", ep.at("/distinctPolicyEpisodes/2/episodeLabel").asText());
            // Pre-intervention stable baseline (days 20..49 = 5475) survived 3 holds!
            assertEquals(5475.0, ep.at("/preInterventionStableBaseline/dailyMeans/carPersonHours").asDouble(), 1e-6);
            assertEquals(4, ep.get("currentEpisode30DayProgression").size());
            assertEquals(5447.0, ep.at("/currentEpisode30DayProgression/0/dailyMeans/carPersonHours").asDouble(), 1e-6);
            assertEquals(5658.0, ep.at("/currentEpisode30DayProgression/3/dailyMeans/carPersonHours").asDouble(), 1e-6);

            // Fixed priceResponse wording when native TimeAllocationMutator is enabled
            String priceResponse = ctx.at("/publicEnvironment/travelerResponse/priceResponse").asText();
            assertTrue(priceResponse.contains("native departure-time mutation selection"));
            assertFalse(priceResponse.contains("Where time/mode choice and cancellation are disabled"));

            output.flush();
            var attempts = JsonlTestSupport.readLines(out.resolve("manager-attempts.jsonl")).stream().map(Json::readTree).toList();
            var lastAttempt = attempts.getLast();
            assertEquals("grounded", lastAttempt.get("managerVariant").asText());
            assertTrue(lastAttempt.get("decisionBeforeRules").asBoolean());
            assertTrue(lastAttempt.get("hypothesisBeforeAction").asBoolean());
        }
    }

    @Test void exploratoryVariantRequiresReviewFieldsAndLegacyVariantPreservesV5Contract() throws Exception {
        var network = network();
        var jsonSettings = Map.<String, Object>of("generation", Map.of("response_format", Map.of("type", "json_object")));

        // Exploratory rejects 7-field response missing review fields, accepts 9-field response
        var seenSys = new AtomicReference<String>();
        try (var output = new OutputWriter(directory.resolve("exploratory"))) {
            var calls = new AtomicInteger();
            var manager = new PricingManager(network, 108000, environment(network, false), (r, s, u) -> {
                seenSys.set(s);
                return calls.incrementAndGet() == 1
                        ? orderedResponse("hold", List.of(), "Missing review fields.", false)
                        : orderedResponse("hold", List.of(), "Full exploratory review.", true);
            }, output, new LlmRequestBudget(3), 2, jsonSettings, 30, 100, PricingManager.Variant.EXPLORATORY, 10);
            var initial = new TollSystem.State(TollPolicy.empty(-1), "no-toll", 0);
            observe(manager, 19, initial, 6000.0, 2000.0, 1500.0, 0.0);
            var res = manager.update(20, 0, initial);
            assertTrue(res.accepted());
            assertEquals(1, res.repairCount());
            assertTrue(seenSys.get().contains("Uncertainty and information value"));
            assertTrue(seenSys.get().contains("previousExpectationReview"));
            assertTrue(seenSys.get().contains("informationValueOfHolding"));
            assertTrue(seenSys.get().indexOf("\"previousExpectationReview\"") < seenSys.get().indexOf("\"action\""));
        }

        // Legacy preserves rules-first 400-char v5 contract and omits policyExperience/episodeSummary
        try (var output = new OutputWriter(directory.resolve("legacy"))) {
            var legacySys = new AtomicReference<String>();
            var legacyUsr = new AtomicReference<String>();
            var manager = new PricingManager(network, 108000, environment(network, false), (r, s, u) -> {
                legacySys.set(s);
                legacyUsr.set(u);
                return new LlmResponse(Json.write(Map.of("rules", List.of(), "decision", ManagerTestResponses.decision("hold"))), 0, 0, 0, 0);
            }, output, new LlmRequestBudget(2), 1, jsonSettings, 30, 100, PricingManager.Variant.LEGACY, 1);
            var initial = new TollSystem.State(TollPolicy.empty(-1), "no-toll", 0);
            observe(manager, 19, initial, 6000.0, 2000.0, 1500.0, 0.0);
            assertTrue(manager.update(20, 0, initial).accepted());
            assertTrue(legacySys.get().contains("JSON output contract (morning-json-object-v1)"));
            assertTrue(legacySys.get().contains("\"maxLength\":400"));
            assertTrue(legacySys.get().indexOf("\"rules\":{") < legacySys.get().indexOf("\"decision\":{"));
            var ctx = Json.readTree(legacyUsr.get());
            assertFalse(ctx.has("policyExperience"));
            assertFalse(ctx.get("policyFeedback").has("episodeSummary"));
        }
    }

    @Test void endToEndSimulationRunsExploratoryManagerWithPerCycleReflection() throws Exception {
        var fixture = new DynamicPricingIntegrationTest();
        fixture.directory = directory;
        var settings = new AgenticMobilityRunner();
        settings.llmConfig.apiKey = "offline-only";
        var memoryDays = new ArrayList<Integer>();
        var policyDays = new ArrayList<Integer>();
        settings.clientFactory = (config, usage) -> (role, system, user) -> {
            var input = Json.readTree(user);
            if ("manager-memory".equals(role)) {
                int day = input.get("day").asInt();
                memoryDays.add(day);
                if (day == 19) assertEquals(20, input.at("/feedback/newObservations/observedDays").asInt());
                if (day == 49) assertEquals(30, input.at("/feedback/newObservations/observedDays").asInt());
                return new LlmResponse("{\"memory\":\"Cycle summary through day " + day + ".\"}", 0, 0, 0, 0);
            }
            assertEquals("manager", role);
            int day = input.get("day").asInt();
            policyDays.add(day);
            assertEquals(day - 1, input.at("/managerMemoryMetadata/writtenAtDay").asInt());
            assertTrue(input.has("policyExperience"));
            assertTrue(input.at("/policyFeedback").has("episodeSummary"));
            return orderedResponse(day == 20 ? "test" : "hold", List.of(rule("road", 1.5)), "Exploratory cycle trial.", true);
        };
        var out = directory.resolve("exploratory-e2e");
        assertEquals(0, new CommandLine(settings).execute(
                "--config", fixture.writeScenario().toString(),
                "--output", out.toString(),
                "--manager", "--manager-variant", "exploratory", "--manager-reflection-interval", "30",
                "--llm-agents", "0", "--days", "52", "--max-requests", "10"));
        assertEquals(List.of(19, 49), memoryDays);
        assertEquals(List.of(20, 50), policyDays);
        var manifest = Json.readTree(Files.readString(out.resolve("agentic/manifest.json")));
        assertEquals("exploratory", manifest.get("managerVariant").asText());
        assertEquals(30, manifest.get("managerReflectionInterval").asInt());
        assertEquals(2, manifest.get("minimumManagerCalls").asInt());
        assertEquals(2, manifest.get("minimumManagerMemoryCalls").asInt());
        assertEquals("morning-pricing-v15-exploratory", manifest.at("/managerContext/templateVersion").asText());
        assertEquals(1200, manifest.at("/managerOutputContract/decisionFieldMaxChars").asInt());
    }

    @Test void groundedVariantRejectsDecisionFieldExceeding1200CharsAndAcceptsRepair() throws Exception {
        var network = network();
        var jsonSettings = Map.<String, Object>of("generation", Map.of("response_format", Map.of("type", "json_object")));
        try (var output = new OutputWriter(directory.resolve("limit1200"))) {
            var calls = new AtomicInteger();
            var manager = new PricingManager(network, 108000, environment(network, true), (r, s, u) -> {
                String hyp = calls.incrementAndGet() == 1 ? "x".repeat(1201) : "x".repeat(1200);
                return orderedResponse("hold", List.of(), hyp, false);
            }, output, new LlmRequestBudget(3), 2, jsonSettings, 30, 100, PricingManager.Variant.GROUNDED, 10);
            var initial = new TollSystem.State(TollPolicy.empty(-1), "no-toll", 0);
            observe(manager, 19, initial, 6000.0, 2000.0, 1500.0, 0.0);
            var res = manager.update(20, 0, initial);
            assertTrue(res.accepted());
            assertEquals(1, res.repairCount());
        }
    }

    @Test void compactFeedbackMatchesExactSpatialMeasurementsForFullDayAndPartialWindows() {
        var fb = new ManagerFeedback(100);
        var linkA = Id.createLinkId("a");
        var linkB = Id.createLinkId("b");
        var freeState = new TollSystem.State(TollPolicy.empty(-1), "no-toll", 0);
        var fullDayPolicy = new TollPolicy(List.of(new TollPolicy.TollRule(linkA, 0, 108000, 2.0)), 1);
        var fullDayState = new TollSystem.State(fullDayPolicy, "v1", 1);
        var partialPolicy = new TollPolicy(List.of(new TollPolicy.TollRule(linkB, 28800, 32400, 3.0)), 2);
        var partialState = new TollSystem.State(partialPolicy, "v2", 2);
        var withdrawnState = new TollSystem.State(TollPolicy.empty(3), "v3", 3);

        List<List<Map<String, Object>>> allDays = List.of(
                List.of(binRow("a", 25200, 28800, 10, 10, 0, 0, 1, 500.5, 120.25),
                        binRow("b", 28800, 32400, 20, 18, 1, 1, 2, 1200.0, 450.5),
                        binRow("b", 32400, 36000, 5, 5, 0, 0, 0, 200.0, 30.0)),
                List.of(binRow("a", 25200, 28800, 6, 6, 0, 0, 0, 300.0, 60.0),
                        binRow("b", 28800, 32400, 22, 22, 0, 0, 1, 1400.0, 520.0)),
                List.of(binRow("a", 28800, 32400, 12, 12, 0, 0, 0, 600.0, 180.0),
                        binRow("b", 28800, 32400, 14, 14, 0, 0, 0, 700.0, 140.0),
                        binRow("b", 36000, 39600, 8, 8, 0, 0, 0, 320.0, 40.0)),
                List.of(binRow("a", 25200, 28800, 9, 9, 0, 0, 0, 450.0, 90.0),
                        binRow("b", 28800, 32400, 19, 19, 0, 0, 0, 1100.0, 380.0))
        );
        List<TollSystem.State> states = List.of(freeState, fullDayState, partialState, withdrawnState);
        for (int d = 0; d < allDays.size(); d++) {
            var rows = allDays.get(d);
            var daily = PricingManager.dailyTraffic(d, rows);
            daily.put("pricingSpatial", ManagerMeasurements.spatial(rows, states.get(d).policy()));
            fb.observe(d, states.get(d), daily, rows);
        }

        // Verify linkTotalsSince matches manual row sums in exact [entered, completed, aborted, unfinished, partial, travel, delay] order
        var totalsSince1 = fb.linkTotalsSince(1);
        assertEquals(21.0, totalsSince1.get("a")[0], 1e-9);
        assertEquals(270.0, totalsSince1.get("a")[6], 1e-9);
        assertEquals(41.0, totalsSince1.get("b")[0], 1e-9);
        assertEquals(560.0, totalsSince1.get("b")[6], 1e-9);
        assertEquals(5, fb.rowsSince(1).size());

        // Verify trackedChargingWindows matches reference ManagerMeasurements.spatial + statistics identically for both full-day and partial-day
        var ctx = fb.context(4, 0);
        @SuppressWarnings("unchecked")
        var tracked = (List<Map<String, Object>>) ctx.get("trackedChargingWindows");
        assertEquals(2, tracked.size());

        // Window 0: full-day link a [0, 108000)
        var winA = tracked.get(0);
        assertEquals("a", winA.get("linkId"));
        @SuppressWarnings("unchecked")
        var phasesA = (List<Map<String, Object>>) winA.get("phases");
        assertEquals(4, phasesA.size());
        var refA0 = ManagerMeasurements.statistics(List.of(ManagerMeasurements.spatial(allDays.get(0),
                new TollPolicy(List.of(new TollPolicy.TollRule(linkA, 0, 108000, 1)), 0))));
        assertEquals(Json.write(refA0), Json.write(phasesA.get(0).get("observations")));

        // Window 1: partial-day link b [28800, 32400) -> day 2 has pricedChargingWindow=140 delay & pricedOutsideWindow=40 delay
        var winB = tracked.get(1);
        assertEquals("b", winB.get("linkId"));
        @SuppressWarnings("unchecked")
        var phasesB = (List<Map<String, Object>>) winB.get("phases");
        var refB2 = ManagerMeasurements.statistics(List.of(ManagerMeasurements.spatial(allDays.get(2),
                new TollPolicy(List.of(new TollPolicy.TollRule(linkB, 28800, 32400, 1)), 0))));
        assertEquals(Json.write(refB2), Json.write(phasesB.get(2).get("observations")));

        // Misaligned partial-day window still throws the exact expected IllegalArgumentException
        var badFb = new ManagerFeedback(10);
        var badRows = List.of(binRow("b", 28800, 32400, 5, 5, 0, 0, 0, 200.0, 50.0));
        var badPolicy = new TollPolicy(List.of(new TollPolicy.TollRule(linkB, 28800, 30600, 1.0)), 0);
        var okDaily = PricingManager.dailyTraffic(0, badRows);
        okDaily.put("pricingSpatial", ManagerMeasurements.spatial(badRows, TollPolicy.empty(-1)));
        badFb.observe(0, freeState, okDaily, badRows);
        badFb.observe(1, new TollSystem.State(badPolicy, "v1", 1), okDaily, badRows);
        assertThrows(IllegalArgumentException.class, () -> badFb.context(2, 0));
    }

    private static Map<String, Object> binRow(String linkId, double start, double end,
                                              int entered, int completed, int aborted, int unfinished, int partial,
                                              double travel, double delay) {
        var r = new LinkedHashMap<String, Object>();
        r.put("link_id", linkId); r.put("start", start); r.put("end", end);
        r.put("entered", entered); r.put("completed", completed); r.put("aborted", aborted);
        r.put("unfinished", unfinished); r.put("partial", partial);
        r.put("total_travel_time", travel); r.put("total_delay", delay);
        return r;
    }

    private static Map<String, Object> rule(String linkId, double amount) {
        var r = new LinkedHashMap<String, Object>();
        r.put("link_id", linkId); r.put("start", 0.0); r.put("end", 108000.0); r.put("amount", amount);
        return r;
    }

    private static LlmResponse orderedResponse(String action, List<Map<String, Object>> rules, String hypothesis, boolean exploratory) {
        var dec = new LinkedHashMap<String, String>();
        if (exploratory) {
            dec.put("previousExpectationReview", "Reviewed prior expectations against observed outcomes.");
            dec.put("informationValueOfHolding", "Holding refines noise but does not test alternate pricing.");
        }
        dec.put("hypothesis", hypothesis);
        dec.put("uncertainty", "No matched no-pricing counterfactual exists.");
        dec.put("expectedNetworkEffect", "Redistribute route and departure choices.");
        dec.put("evaluationPlan", "Compare next 30-day means against pre-intervention baseline.");
        dec.put("revisitCondition", "Revisit at next scheduled update if delay rises.");
        dec.put("evidenceBasis", "observational");
        dec.put("action", action);
        var root = new LinkedHashMap<String, Object>();
        root.put("decision", dec);
        root.put("rules", rules);
        return new LlmResponse(Json.write(root), 0, 0, 0, 0);
    }

    private static void observe(PricingManager manager, int day, TollSystem.State state,
                                double cph, double wait, double delayHours, double rev) {
        var row = Map.<String, Object>of("link_id", "road", "start", 0, "end", 3600,
                "entered", 100, "completed", 100, "aborted", 0, "unfinished", 0, "partial", 0,
                "total_travel_time", delayHours * 3600.0 + 1000.0, "total_delay", delayHours * 3600.0);
        var fullDay = new LinkedHashMap<String, Object>();
        fullDay.put("expectedCarLegs", 1000L); fullDay.put("departedCarLegs", 1000L);
        fullDay.put("completedCarLegs", 1000L); fullDay.put("abortedCarLegs", 0L);
        fullDay.put("unfinishedCarLegs", 0L); fullDay.put("notStartedCarLegs", 0L);
        fullDay.put("completedCarLegsWithTrafficEntry", 1000L); fullDay.put("allPlannedCarLegsCompleted", true);
        fullDay.put("carPersonHours", cph); fullDay.put("completedCarPersonHours", cph);
        fullDay.put("completedPreTrafficWaitPersonHours", wait); fullDay.put("observedCarPersonHoursLowerBound", cph);
        manager.observe(day, List.of(row), state,
                Map.of("carTripsStarted", 1000, "carTripsCompleted", 1000, "carTripsAborted", 0, "carTripsUnfinished", 0),
                rev, fullDay);
    }

    private static ManagerEnvironment environment(Network network, boolean nativeTimeMutation) {
        var config = ConfigUtils.createConfig();
        config.qsim().setEndTime(108000);
        config.replanning().addStrategySettings(new ReplanningConfigGroup.StrategySettings().setStrategyName("ReRoute").setWeight(.1));
        if (nativeTimeMutation) {
            config.replanning().addStrategySettings(new ReplanningConfigGroup.StrategySettings().setStrategyName("TimeAllocationMutator").setWeight(.1));
        }
        return new ManagerEnvironment(network, config, 100, 100, !nativeTimeMutation, "hybrid", 0, Map.of());
    }

    private static Network network() {
        var network = NetworkUtils.createNetwork();
        var factory = network.getFactory();
        var a = factory.createNode(Id.createNodeId("a"), new Coord(0, 0));
        var b = factory.createNode(Id.createNodeId("b"), new Coord(100, 0));
        network.addNode(a); network.addNode(b);
        var link = factory.createLink(Id.createLinkId("road"), a, b);
        link.setLength(100); link.setFreespeed(10); link.setCapacity(1000); link.setNumberOfLanes(1);
        link.setAllowedModes(Set.of("car"));
        network.addLink(link);
        return network;
    }
}
