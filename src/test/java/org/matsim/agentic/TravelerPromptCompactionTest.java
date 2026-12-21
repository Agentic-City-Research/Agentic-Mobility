package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.matsim.agentic.JointChoiceTestSupport.tableRows;

class TravelerPromptCompactionTest {
    @Test void jointTableRetainsEveryOrderedCombinationExactNumbersAndVisibleRulesOnce() {
        var c=context(10,true); var renderer=new TravelerPromptRenderer(); String user=renderer.render(c);
        assertEquals(1,user.split("AVAILABLE ACTIONS FOR THIS TRIP:",-1).length-1);
        assertEquals(1,user.split("Allowed departureSeconds:",-1).length-1);
        var rows=tableRows(user,"JOINT TIME AND ROUTE OPTIONS");
        assertEquals(c.departureOptions().size()*c.candidates().size(),rows.size());
        int index=0;
        for(var departure:c.departureOptions()) for(var option:departure.routes()) {
            var row=rows.get(index++);
            assertEquals(departure.departureSeconds(),row.get(0).asDouble());
            assertEquals(option.routeId(),row.get(1).asText());
            assertEquals(option.expectedCarSeconds(),row.get(2).asDouble());
            assertEquals(option.expectedArrivalSeconds(),row.get(3).asDouble());
            assertEquals(option.estimatedToll(),row.get(4).asDouble());
            assertEquals(option.estimatedMonetaryCost(),row.get(5).asDouble());
            assertEquals(6,row.size());
        }
        assertTrue(user.contains("Public policy (id,version) for this estimate table: [\"pricing-v10\",10]"));
        var details=tableRows(user,"VISIBLE ROUTE COST DETAILS"); assertEquals(2,details.size());
        for(int i=0;i<details.size();i++) {
            assertEquals("all_listed",details.get(i).get(1).asText());
            var rule=c.candidates().get(i).pricingKnowledge().announcement().getFirst();
            assertEquals(rule.linkId(),details.get(i).get(6).get(0).get(0).asText());
            assertEquals(rule.amount(),details.get(i).get(6).get(0).get(3).asDouble());
        }
        assertFalse(user.contains("ORIGINAL PLAN REFERENCE"));
        assertFalse(user.contains("PRIVATE_LINK")); assertFalse(user.contains("PRIVATE_PERSON"));
        var reversed=TravelerPromptRenderer.order(c,"reverse",4711);
        assertEquals("c1",tableRows(renderer.render(reversed),"JOINT TIME AND ROUTE OPTIONS").getFirst().get(1).asText());
        assertEquals(c.history(),reversed.history());
        assertTrue(renderer.system(240,true).contains("other planned activity end times remain fixed"));
    }

    @Test void fixedFactsPrecedeChangingDayPricesAndSubjectiveMemory() {
        var renderer=new TravelerPromptRenderer();
        String a=renderer.render(context(10,true)),b=renderer.render(context(11,true));
        assertEquals(a.substring(0,a.indexOf("SIMULATION DAY ")),b.substring(0,b.indexOf("SIMULATION DAY ")));
        assertNotEquals(a,b); assertTrue(a.indexOf("ROUTE ATTRIBUTES")<a.indexOf("SIMULATION DAY"));
        assertTrue(a.indexOf("SELF-WRITTEN LONG-TERM MEMORY")>a.indexOf("SIMULATION DAY"));
        String reordered=renderer.render(TravelerPromptRenderer.order(context(10,true),"reverse",4711));
        assertEquals(a.substring(0,a.indexOf("AVAILABLE ACTIONS")),reordered.substring(0,reordered.indexOf("AVAILABLE ACTIONS")),
                "Changing candidate display order must not cut off the fixed personal prefix");
        assertTrue(TravelerMemoryReflector.SYSTEM.startsWith(TravelerPromptRenderer.FACT_RULES));
    }

    @Test void scheduleConsequencesKeepExactActionsAndDistinguishUnknownTimeLimits() {
        var grid = new ArrayList<TravelerDecisionPolicy.DepartureOption>();
        for (double departure : List.of(27150.25, 30600.25, 31000.25)) {
            var eta = new TravelerDecisionPolicy.NavigationEta(0, 1770.2, 1700.1, "fallback", 0, 1);
            var pricing = new TravelerDecisionPolicy.PricingKnowledge("informed", "charging_disabled", 0, 0,
                    List.of(), List.of(), List.of());
            var option = new TravelerDecisionPolicy.Option("c0", List.of("start", "end"), 1700.1, departure + eta.doorSeconds(),
                    500, 0d, HistoricalNavigationEta.FALLBACK, 0, 0, null, null, 0d, null, 0, pricing, eta);
            grid.add(new TravelerDecisionPolicy.DepartureOption(departure, List.of(option)));
        }
        var info = new TravelerDecisionPolicy.Information("informed", true, true, 3600, List.of());
        var legacy = new TravelerDecisionPolicy.Context(0, "p/0", "p", "home", "work", 30600.25, 32400d,
                Map.of(), Map.of(), grid.get(1).routes(), List.of(), null, "", null, info, grid);
        assertEquals(TravelerPromptRenderer.NAVIGATION_VERSION, TravelerPromptRenderer.version(legacy));
        assertFalse(new TravelerPromptRenderer().render(legacy).contains("estArrivalClock"));

        var c = new TravelerDecisionPolicy.Context(0, "p/0", "p", "home", "work", 30600.25, 32400d, Map.of(),
                Map.of(TravelerPromptRenderer.DESTINATION_OPENING, 30000d), grid.get(1).routes(), List.of(),
                null, "", null, info, grid);
        var renderer = new TravelerPromptRenderer("descending", 0);
        String prompt = renderer.render(c);
        assertTrue(prompt.contains("Allowed departureSeconds: [31000.25,30600.25,27150.25]."));
        var rows = tableRows(prompt, "JOINT TIME AND ROUTE OPTIONS");
        assertEquals(27150.25, c.departureOptions().getFirst().departureSeconds());
        assertEquals(31000.25, rows.getFirst().get(0).doubleValue());
        int end = rows.getFirst().size();
        assertEquals(370, rows.getFirst().get(end-2).intValue());
        assertEquals("08:59:30", rows.get(1).get(end-1).asText());
        assertEquals(-3450, rows.getLast().get(end-4).intValue());
        assertEquals(1080, rows.getLast().get(end-3).intValue());
        assertEquals(0, rows.getLast().get(end-2).intValue());
        assertEquals(TravelerPromptRenderer.SCHEDULE_VERSION, TravelerPromptRenderer.version(c));
        assertFalse(renderer.system(120, c).contains("other planned activity end times remain fixed"));

        Map<String, Object> unknownSchedule = new HashMap<>();
        unknownSchedule.put(TravelerPromptRenderer.DESTINATION_OPENING, null);
        var unknown = new TravelerDecisionPolicy.Context(0, "p/0", "p", "home", "other", 30600.25, null, Map.of(),
                unknownSchedule, grid.get(1).routes(), List.of(), null, "", null, info, grid);
        var unknownRow = tableRows(renderer.render(unknown), "JOINT TIME AND ROUTE OPTIONS").getFirst();
        assertTrue(unknownRow.get(end-3).isNull());
        assertTrue(unknownRow.get(end-2).isNull());
    }

    @Test void historyRetainsSelectedAndActualTimesUnfinishedNullsAndEveryPayment() {
        var c=context(10,false); String user=new TravelerPromptRenderer().render(c);
        var row=tableRows(user,"YOUR MOST RECENT PERSONAL EXPERIENCES").getFirst(); var e=c.history().getFirst();
        assertEquals(e.selectedDepartureSeconds(),row.get(2).asDouble());
        assertEquals(e.departureSeconds(),row.get(3).asDouble());
        assertTrue(row.get(4).isNull()); assertTrue(row.get(5).isNull()); assertTrue(row.get(6).isNull()); assertTrue(row.get(7).isNull());
        assertTrue(row.get(8).asBoolean()); assertTrue(row.get(9).asBoolean());
        assertEquals(e.tollPaid(),row.get(10).asDouble()); assertEquals(2,row.get(11).size());
        for(int i=0;i<2;i++) {
            var payment=e.tollObservations().get(i); var value=row.get(11).get(i);
            assertEquals(payment.day(),value.get(0).asInt()); assertEquals(payment.linkId(),value.get(1).asText());
            assertEquals(payment.time(),value.get(2).asDouble()); assertEquals(payment.amount(),value.get(3).asDouble());
        }
    }

    @Test void sharedTollTablePreservesDistinctObservationsAndRouteReferences() {
        var zero = new TravelerDecisionPolicy.TollObservation(0, "start", 25000.125, 0);
        var positive = new TravelerDecisionPolicy.TollObservation(1, "start", 25900.25, 2.5);
        var info = new TravelerDecisionPolicy.Information("uninformed", false, true, 3600, List.of(zero, positive));
        var grid = new ArrayList<TravelerDecisionPolicy.DepartureOption>();
        for (var observation : info.personalPayments()) {
            var options = new ArrayList<TravelerDecisionPolicy.Option>();
            for (int i = 0; i < 2; i++) {
                var end = "end" + i;
                var pricing = new TravelerDecisionPolicy.PricingKnowledge("uninformed", "personal_history_zero_prior",
                        1, observation.amount(), List.of(end), List.of(observation), List.of());
                var eta = new TravelerDecisionPolicy.NavigationEta(0, 120, 100, "fallback", 0, 1);
                options.add(new TravelerDecisionPolicy.Option("c" + i, List.of("start", end), 100, observation.time() + 120,
                        500, 1 + observation.amount(), HistoricalNavigationEta.FALLBACK, 0, 0, null, null,
                        observation.amount(), null, 0, pricing, eta));
            }
            grid.add(new TravelerDecisionPolicy.DepartureOption(observation.time(), options));
        }
        var schedule = new HashMap<String, Object>();
        schedule.put(TravelerPromptRenderer.DESTINATION_OPENING, null);
        schedule.put(TravelerPromptRenderer.SHARED_TOLL_OBSERVATIONS, true);
        var shared = new TravelerDecisionPolicy.Context(2, "p/0", "p", "home", "work", zero.time(), null, Map.of(),
                schedule, grid.getFirst().routes(), List.of(), null, "", null, info, grid);
        var renderer = new TravelerPromptRenderer();
        String prompt = renderer.render(shared);
        var observations = tableRows(prompt, "YOUR OWN TOLL OBSERVATIONS BEFORE TODAY");
        assertEquals(Json.readTree("[[0,0,\"start\",25000.125,0.0],[1,1,\"start\",25900.25,2.5]]"),
                Json.MAPPER.valueToTree(observations));
        assertEquals(TravelerPromptRenderer.SHARED_TOLL_VERSION, TravelerPromptRenderer.version(shared));
        assertFalse(prompt.contains("ownPaymentRows"));
        var details = tableRows(prompt, "VISIBLE ROUTE COST DETAILS");
        assertEquals(4, details.size());
        for (int i = 0; i < details.size(); i++) {
            assertEquals(i % 2, details.get(i).get(5).get(0).intValue());
            assertEquals("end" + (i / 2), details.get(i).get(4).get(0).asText());
        }
        var descending = new TravelerPromptRenderer("descending", 0).render(shared);
        assertEquals(observations, tableRows(descending, "YOUR OWN TOLL OBSERVATIONS BEFORE TODAY"));
        assertEquals(details, tableRows(descending, "VISIBLE ROUTE COST DETAILS"));
    }

    @Test void compactTablesRoundMoneyHoistUniformColumnsAndPreserveAllActions() {
        var info = new TravelerDecisionPolicy.Information("informed", true, true, 3600, List.of());
        var grid = new ArrayList<TravelerDecisionPolicy.DepartureOption>();
        for (double departure : List.of(22995.0, 23895.0, 24795.0, 25695.0, 26595.0, 27495.0)) {
            var options = new ArrayList<TravelerDecisionPolicy.Option>();
            for (int i = 0; i < 4; i++) {
                double dist = 4683.159623223553 + i * 500.123456;
                double base = dist * 0.0004;
                var pricing = new TravelerDecisionPolicy.PricingKnowledge("informed", "current_announcement", base, 0,
                        List.of(), List.of(), List.of());
                var eta = new TravelerDecisionPolicy.NavigationEta(2.56, 1273.09 + i * 30, 336.91 + i * 25, "exact", 0, 0);
                options.add(new TravelerDecisionPolicy.Option("c" + i, List.of("start", "mid" + i, "end"),
                        378.27 + i * 25, departure + eta.doorSeconds(), dist, base, HistoricalNavigationEta.HISTORICAL,
                        0, 0, 19, null, 0.0, "no-toll", 0, pricing, eta));
            }
            grid.add(new TravelerDecisionPolicy.DepartureOption(departure, options));
        }
        var exp = new TravelerMemory.Experience(19, "c0", 8200.0, 35761.0, 3361.0, false, 25955.0, 9806.0, 0.0, 25955.0, List.of(), 4500.0);
        var v15Schedule = new LinkedHashMap<String, Object>();
        v15Schedule.put(TravelerPromptRenderer.DESTINATION_OPENING, 28800.0);
        v15Schedule.put(TravelerPromptRenderer.SHARED_TOLL_OBSERVATIONS, true);
        var v17Schedule = new LinkedHashMap<>(v15Schedule);
        v17Schedule.put(TravelerPromptRenderer.COMPACT_TABLES, true);

        var v15Ctx = new TravelerDecisionPolicy.Context(20, "p/0", "p", "home", "work", 26595.0, 32400.0,
                Map.of("age", 35), v15Schedule, grid.get(4).routes(), List.of(exp), null, "My notes.", 19, info, grid);
        var v17Ctx = new TravelerDecisionPolicy.Context(20, "p/0", "p", "home", "work", 26595.0, 32400.0,
                Map.of("age", 35), v17Schedule, grid.get(4).routes(), List.of(exp), null, "My notes.", 19, info, grid);

        var renderer = new TravelerPromptRenderer();
        assertEquals(TravelerPromptRenderer.SHARED_TOLL_VERSION, TravelerPromptRenderer.version(v15Ctx));
        assertEquals(TravelerPromptRenderer.READABLE_DEPARTURES_VERSION, TravelerPromptRenderer.version(v17Ctx));
        String v15Prompt = renderer.render(v15Ctx);
        String v17Prompt = renderer.render(v17Ctx);
        assertTrue(v17Prompt.length() < v15Prompt.length() * 0.88,
                "Expected >=12% character compaction, got v20=" + v17Prompt.length() + " vs v15=" + v15Prompt.length());
        assertTrue(v17Prompt.contains("Allowed departureSeconds: [22995.0,23895.0,24795.0,25695.0,26595.0,27495.0]."));
        assertTrue(v17Prompt.contains("Departure shifts from planned (min): [-60,-45,-30,-15,0,15]."));
        assertTrue(v17Prompt.contains("[\"c0\",4683,5.6,1.87]"));
        assertTrue(v17Prompt.contains("[22995,\"06:23\",-60,\"c0\","));
        assertTrue(v17Prompt.contains("Yesterday (day 19): route c0"));
        assertTrue(v17Prompt.contains("door 163.4m (entryWait 75m, inNetwork 61.7m), arrived 09:56:01 (margin -56m), congestion toll 0."));
        assertTrue(v17Prompt.contains("Estimated congestion toll: 0 for all rows; totalMonetaryCost equals baseDistanceCost in ROUTE ATTRIBUTES."));
        assertTrue(v17Prompt.contains("Latest forecast day (all rows): 19."));
        assertTrue(v17Prompt.contains("Navigation coverage (all rows): exact observed wait and all road segments."));
        assertTrue(v17Prompt.contains("All recent experiences completed normally (unfinished=false, stuck=false)."));
        assertTrue(v17Prompt.contains("inNetwork_m"));
        assertTrue(v17Prompt.contains("entryWait_m"));
        assertTrue(v17Prompt.contains("door_m"));
        assertTrue(v17Prompt.contains("estWaitOpen_m"));
        assertFalse(v17Prompt.contains("\"estimatedToll\""));
        assertFalse(v17Prompt.contains("\"totalMonetaryCost\""));
        var rows = tableRows(v17Prompt, "JOINT TIME AND ROUTE OPTIONS");
        assertEquals(24, rows.size());
        assertEquals(10, rows.getFirst().size());
        assertEquals(6.3, rows.getFirst().get(4).asDouble(), 1e-9);   // inNetwork_m (378.27s)
        assertEquals(0.0, rows.getFirst().get(5).asDouble(), 1e-9);   // entryWait_m (2.56s)
        assertEquals(21.2, rows.getFirst().get(6).asDouble(), 1e-9);  // door_m (1273.09s)
        int lateCol = JointChoiceTestSupport.tableColumnIndex(v17Prompt, "JOINT TIME AND ROUTE OPTIONS", "estLate_m");
        assertEquals(0.0, rows.getFirst().get(lateCol).asDouble());
        var lastAction = grid.getLast().routes().getLast();
        var earlierDeadline = new TravelerDecisionPolicy.Context(20, "p/0", "p", "home", "work", 26595.0,
                lastAction.expectedArrivalSeconds() - 900.0, Map.of(), v17Schedule, grid.get(4).routes(),
                List.of(), null, "", null, info, grid);
        var earlierDeadlineRows = tableRows(renderer.render(earlierDeadline), "JOINT TIME AND ROUTE OPTIONS");
        assertEquals(15.0, earlierDeadlineRows.getLast().get(lateCol).asDouble());
        var lastExperience = tableRows(v17Prompt, "YOUR MOST RECENT PERSONAL EXPERIENCES").getFirst();
        assertEquals(11, lastExperience.size());
        assertEquals(75.0, lastExperience.get(6).asDouble(), 1e-9);   // entryWait_m (4500s)
        assertEquals(61.7, lastExperience.get(7).asDouble(), 1e-9);   // inNetwork_m (3700s)
        assertEquals(163.4, lastExperience.get(8).asDouble(), 1e-9);  // door_m (9806s)
        assertEquals("09:56:01", lastExperience.get(9).asText());
        assertEquals(-56.0, lastExperience.get(10).asDouble(), 1e-9); // margin_m (-3361s)

        // Non-zero tiny toll & fallback navigation must stay visible and never round positive fee to 0.
        var pricedOpt = new TravelerDecisionPolicy.Option("c0", List.of("start", "end"), 100, 26700, 500, 1.004,
                HistoricalNavigationEta.FALLBACK, 0, 0, null, null, 0.004, "pricing-v1", 1,
                new TravelerDecisionPolicy.PricingKnowledge("informed", "current_announcement", 1.0, 0.004,
                        List.of(), List.of(), List.of(new TravelerDecisionPolicy.AnnouncedToll("end", 0, 108000, 0.004))),
                new TravelerDecisionPolicy.NavigationEta(0, 105, 100, "fallback", 0, 1));
        var pricedGrid = List.of(new TravelerDecisionPolicy.DepartureOption(26595.0, List.of(pricedOpt)));
        var pricedCtx = new TravelerDecisionPolicy.Context(20, "p/0", "p", "home", "work", 26595.0, null,
                Map.of(), v17Schedule, List.of(pricedOpt), List.of(), null, "", null, info, pricedGrid);
        String pricedPrompt = renderer.render(pricedCtx);
        assertTrue(pricedPrompt.contains("[\"c0\",500,1.7,1]"));
        var pricedRow = tableRows(pricedPrompt, "JOINT TIME AND ROUTE OPTIONS").getFirst();
        int tollCol = JointChoiceTestSupport.tableColumnIndex(pricedPrompt, "JOINT TIME AND ROUTE OPTIONS", "estimatedToll");
        int totalCol = JointChoiceTestSupport.tableColumnIndex(pricedPrompt, "JOINT TIME AND ROUTE OPTIONS", "totalMonetaryCost");
        int navCol = JointChoiceTestSupport.tableColumnIndex(pricedPrompt, "JOINT TIME AND ROUTE OPTIONS", "navCov");
        assertEquals(0.004, pricedRow.get(tollCol).asDouble(), 1e-9);
        assertEquals(1.0, pricedRow.get(totalCol).asDouble(), 1e-9);
        assertEquals("f,f1", pricedRow.get(navCol).asText());
        assertFalse(pricedPrompt.contains("\"estLate_m\""));   // null deadline column omitted from columns header

        // Verify CLI opt-out flag switches version cleanly.
        var optOut = new AgenticMobilityRunner();
        new picocli.CommandLine(optOut).parseArgs("--policy", "llm", "--llm-agents", "1", "--no-compact-prompt-tables");
        assertEquals(TravelerPromptRenderer.SHARED_TOLL_VERSION, optOut.travelerPromptVersion());
        var defaultExp = new AgenticMobilityRunner();
        new picocli.CommandLine(defaultExp).parseArgs("--policy", "llm", "--llm-agents", "1");
        assertEquals(TravelerPromptRenderer.READABLE_DEPARTURES_VERSION, defaultExp.travelerPromptVersion());
    }

    @Test void compactUninformedFoldsAllLinksAndZeroObservationsWithoutLeakingCurrentTolls() {
        var zeroObs1 = new TravelerDecisionPolicy.TollObservation(18, "l1", 25200, 0.0);
        var zeroObs2 = new TravelerDecisionPolicy.TollObservation(19, "l2", 25300, 0.0);
        var paidObs = new TravelerDecisionPolicy.TollObservation(19, "l3", 25400, 2.5);
        var info = new TravelerDecisionPolicy.Information("uninformed", false, true, 3600, List.of(zeroObs1, zeroObs2, paidObs));

        // c0: all links unobserved -> unknownRoads="all_links"
        var c0Pricing = new TravelerDecisionPolicy.PricingKnowledge("uninformed", "personal_history_zero_prior",
                1.0, 0.0, List.of("a1", "a2", "a3"), List.of(), List.of());
        var c0 = new TravelerDecisionPolicy.Option("c0", List.of("a1", "a2", "a3"), 180, 25380, 1000, 1.0,
                HistoricalNavigationEta.HISTORICAL, 0, 0, 19, null, 0.0, null, 0, c0Pricing,
                new TravelerDecisionPolicy.NavigationEta(0, 180, 150, "exact", 0, 0));

        // c1: all links observed at zero toll -> zeroObservedRoads="2/2 (latest d19)", no paid observation table rows
        var c1Pricing = new TravelerDecisionPolicy.PricingKnowledge("uninformed", "personal_history_zero_prior",
                1.5, 0.0, List.of(), List.of(zeroObs1, zeroObs2), List.of());
        var c1 = new TravelerDecisionPolicy.Option("c1", List.of("l1", "l2"), 200, 25400, 1500, 1.5,
                HistoricalNavigationEta.HISTORICAL, 1, 1, 19, 19, 0.0, null, 0, c1Pricing,
                new TravelerDecisionPolicy.NavigationEta(0, 200, 160, "exact", 0, 0));

        var schedule = new LinkedHashMap<String, Object>();
        schedule.put(TravelerPromptRenderer.DESTINATION_OPENING, 28800.0);
        schedule.put(TravelerPromptRenderer.SHARED_TOLL_OBSERVATIONS, true);
        schedule.put(TravelerPromptRenderer.COMPACT_TABLES, true);
        var grid = List.of(new TravelerDecisionPolicy.DepartureOption(25200.0, List.of(c0, c1)));
        var zeroCtx = new TravelerDecisionPolicy.Context(20, "p/0", "p", "home", "work", 25200.0, 32400.0,
                Map.of(), schedule, List.of(c0, c1), List.of(), null, "", null, info, grid);

        String zeroPrompt = new TravelerPromptRenderer().render(zeroCtx);
        assertTrue(zeroPrompt.contains("Current toll: unknown."));
        assertTrue(zeroPrompt.contains("unobserved entries use an uncertain zero default."));
        assertFalse(zeroPrompt.contains("YOUR OWN PAID TOLL OBSERVATIONS BEFORE TODAY"));
        assertFalse(zeroPrompt.contains("\"a1\""));
        assertFalse(zeroPrompt.contains("\"l1\""));
        var details = tableRows(zeroPrompt, "VISIBLE ROUTE COST DETAILS");
        assertEquals(2, details.size());
        int unkCol = JointChoiceTestSupport.tableColumnIndex(zeroPrompt, "VISIBLE ROUTE COST DETAILS", "unknownRoads");
        int zeroCol = JointChoiceTestSupport.tableColumnIndex(zeroPrompt, "VISIBLE ROUTE COST DETAILS", "zeroObservedRoads");
        assertEquals("all_links", details.get(0).get(unkCol).asText());
        assertTrue(details.get(0).get(zeroCol).isNull());
        assertEquals(0, details.get(1).get(unkCol).asInt());
        assertEquals("2/2 (latest d19)", details.get(1).get(zeroCol).asText());

        // c2: partial observations with one positive paid toll and one unobserved link -> paid table + exact remaining unknown link preserved
        var c2Pricing = new TravelerDecisionPolicy.PricingKnowledge("uninformed", "personal_history_zero_prior",
                1.5, 2.5, List.of("l4"), List.of(zeroObs1, paidObs), List.of());
        var c2 = new TravelerDecisionPolicy.Option("c2", List.of("l1", "l3", "l4"), 200, 25400, 1500, 4.0,
                HistoricalNavigationEta.HISTORICAL, 1, 1, 19, 19, 2.5, null, 0, c2Pricing,
                new TravelerDecisionPolicy.NavigationEta(0, 200, 160, "exact", 0, 0));
        var paidGrid = List.of(new TravelerDecisionPolicy.DepartureOption(25200.0, List.of(c0, c2)));
        var paidCtx = new TravelerDecisionPolicy.Context(20, "p/0", "p", "home", "work", 25200.0, 32400.0,
                Map.of(), schedule, List.of(c0, c2), List.of(), null, "", null, info, paidGrid);
        String paidPrompt = new TravelerPromptRenderer().render(paidCtx);
        assertTrue(paidPrompt.contains("YOUR OWN PAID TOLL OBSERVATIONS BEFORE TODAY"));
        var paidObsRows = tableRows(paidPrompt, "YOUR OWN PAID TOLL OBSERVATIONS BEFORE TODAY");
        assertEquals(1, paidObsRows.size());
        assertEquals("l3", paidObsRows.getFirst().get(2).asText());
        assertEquals(2.5, paidObsRows.getFirst().get(4).asDouble(), 1e-9);
        var paidDetails = tableRows(paidPrompt, "VISIBLE ROUTE COST DETAILS");
        int paidUnkCol = JointChoiceTestSupport.tableColumnIndex(paidPrompt, "VISIBLE ROUTE COST DETAILS", "unknownRoads");
        int paidIdCol = JointChoiceTestSupport.tableColumnIndex(paidPrompt, "VISIBLE ROUTE COST DETAILS", "paidObservationIds");
        assertEquals("1/3", paidDetails.get(1).get(paidUnkCol).asText());
        assertEquals(0, paidDetails.get(1).get(paidIdCol).get(0).asInt());
        assertTrue(paidPrompt.contains("\"estimatedToll\""));
        assertTrue(paidPrompt.contains("\"totalMonetaryCost\""));
    }

    @Test void hiddenPricesRemainNullAndExactLongTermKnowledgeDoesNotLeak() {
        String user=new TravelerPromptRenderer().render(context(10,false));
        for(var row:tableRows(user,"JOINT TIME AND ROUTE OPTIONS")) {
            assertEquals(6,row.size()); assertTrue(row.get(4).isNull()); assertTrue(row.get(5).isNull());
        }
        assertFalse(user.contains("pricing-v10")); assertFalse(user.contains("SECRET_CURRENT_ROAD"));
        assertFalse(user.contains("YOUR OWN ACTUAL PAYMENT OBSERVATIONS BEFORE TODAY"));
        assertFalse(user.contains("VISIBLE ROUTE COST DETAILS"));
        assertTrue(user.contains("Unknown does not mean free"));
    }

    @Test void reflectionRetainsTodayButMovesDayAfterFixedFacts() {
        var a=reflection(10); var b=reflection(11);
        String x=TravelerMemoryReflector.render(a),y=TravelerMemoryReflector.render(b);
        assertEquals(x.substring(0,x.indexOf("REFLECT AFTER SIMULATION DAY")),y.substring(0,y.indexOf("REFLECT AFTER SIMULATION DAY")));
        assertEquals(10,tableRows(x,"RECENT ACTUAL EXPERIENCES").getFirst().get(0).asInt());
        int payCol = JointChoiceTestSupport.tableColumnIndex(x, "RECENT ACTUAL EXPERIENCES", "paymentRows");
        assertEquals(2,tableRows(x,"RECENT ACTUAL EXPERIENCES").getFirst().get(payCol).size());
        assertFalse(x.contains("pricing-v")); assertFalse(x.contains("SECRET_CURRENT_ROAD"));
        assertEquals(350,TravelerMemoryReflector.TARGET_CHARACTERS); assertEquals(500,TravelerMemoryReflector.MAX_CHARACTERS);
        assertEquals(5,TravelerMemoryReflector.RECENT_EXPERIENCE_LIMIT);
    }

    @Test void differentOriginalReferenceEstimateIsRetainedWithoutAddingAnAction() {
        var c=context(10,true); var o=c.candidates().getFirst();
        var changed=new TravelerDecisionPolicy.Option(o.routeId(),o.links(),1234.56789,o.expectedArrivalSeconds(),o.distanceMeters(),
                o.estimatedMonetaryCost(),o.estimateSource(),0,0,null,null,o.estimatedToll(),o.tollPolicyId(),o.tollPolicyVersion(),o.pricingKnowledge());
        var reference=new TravelerDecisionPolicy.Context(c.day(),c.tripId(),c.personId(),c.originPurpose(),c.destinationPurpose(),c.plannedDepartureSeconds(),
                c.latestArrivalSeconds(),c.personAttributes(),c.schedule(),List.of(changed,c.candidates().get(1)),c.history(),c.profile(),c.memorySummary(),c.memorySummaryDay(),c.information(),c.departureOptions());
        String user=new TravelerPromptRenderer().render(reference);
        assertEquals(1234.56789,tableRows(user,"ORIGINAL PLAN REFERENCE ESTIMATES").getFirst().get(2).asDouble());
        assertEquals(6,tableRows(user,"JOINT TIME AND ROUTE OPTIONS").size());
        assertEquals(List.of("c0","c1"),JointChoiceTestSupport.routeIds(user));
    }

    @Test void promptTemplatesResolvePlaceholdersAndDistinguishJointRole() {
        var renderer = new TravelerPromptRenderer();
        String routeOnly = renderer.system(200, false);
        assertTrue(routeOnly.contains("You are the individual traveler described below, choosing a route for your own trip."));
        assertFalse(routeOnly.contains("{{"));
        assertFalse(routeOnly.contains("}}"));

        String jointBase = renderer.system(200, true);
        assertTrue(jointBase.contains("You are the individual traveler described below, choosing a departure time and route for your own trip."));
        assertFalse(jointBase.contains("choosing a route for your own trip."));
        assertFalse(jointBase.contains("{{"));

        var baseCtx = context(10, true);
        var info = new TravelerDecisionPolicy.Information("informed", true, true, 3600, List.of());
        var schedule = new LinkedHashMap<String, Object>();
        schedule.put(TravelerPromptRenderer.DESTINATION_OPENING, 28800.0);
        schedule.put(TravelerPromptRenderer.SHARED_TOLL_OBSERVATIONS, true);
        schedule.put(TravelerPromptRenderer.COMPACT_TABLES, true);
        schedule.put(TravelerPromptRenderer.SCHEDULE_GUIDANCE, "friction");
        var v18Ctx = new TravelerDecisionPolicy.Context(10, baseCtx.tripId(), baseCtx.personId(),
                baseCtx.originPurpose(), baseCtx.destinationPurpose(), baseCtx.plannedDepartureSeconds(),
                baseCtx.latestArrivalSeconds(), baseCtx.personAttributes(), schedule,
                baseCtx.candidates(), baseCtx.history(), baseCtx.profile(), baseCtx.memorySummary(),
                baseCtx.memorySummaryDay(), info, baseCtx.departureOptions());
        String jointCompact = renderer.system(200, v18Ctx);
        assertTrue(jointCompact.contains("You are the individual traveler described below, choosing a departure time and route for your own trip."));
        assertTrue(jointCompact.contains("Your previous choices are experiences, not commitments."));
        assertTrue(jointCompact.contains("Use the exact numeric departure_s in your answer."));
        assertTrue(jointCompact.contains("Changing your usual departure time may disrupt your daily routine."));
        assertFalse(jointCompact.contains("{{"));

        assertThrows(IllegalStateException.class,
                () -> PromptTemplates.replaceRequired("plain text", "{{missing}}", "value"));
        assertThrows(IllegalStateException.class,
                () -> PromptTemplates.requireNoPlaceholders("still has {{leftover}}"));

        String reflection1 = TravelerMemoryReflector.systemForInterval(1, 500, false);
        assertTrue(reflection1.contains("using the last day of actual executed experiences"));
        assertTrue(reflection1.contains("merely retelling the 1-day log."));
        assertTrue(reflection1.contains("retain, revise or discard earlier beliefs"));
        assertTrue(reflection1.contains("All lasting information, including remembered charging roads and payments, shares this one summary budget."));
        assertTrue(reflection1.contains("Aim for at most 350 Unicode characters."));
        assertFalse(reflection1.contains("{{"));

        String reflection5Ledger = TravelerMemoryReflector.systemForInterval(5, 300, true);
        assertTrue(reflection5Ledger.contains("using the last 5 days of actual executed experiences"));
        assertTrue(reflection5Ledger.contains("merely retelling the 5-day log."));
        assertTrue(reflection5Ledger.contains("Personal notes share one summary budget; the supplied ledger separately records past trip outcomes."));
        assertTrue(reflection5Ledger.contains("Aim for at most 300 Unicode characters."));
        assertFalse(reflection5Ledger.contains("{{"));
    }

    private static TravelerMemoryReflector.Context reflection(int day) {
        var c=context(day+1,false);
        return new TravelerMemoryReflector.Context(day,c.tripId(),c.personId(),c.destinationPurpose(),c.latestArrivalSeconds(),c.personAttributes(),c.profile(),
                "I retain earlier uncertainty.",day-1,c.history(),List.of("c0","c1"));
    }

    private static TravelerDecisionPolicy.Context context(int day,boolean informed) {
        var info=new TravelerDecisionPolicy.Information(informed?"informed":"uninformed",informed,false,3600,List.of());
        var grid=new ArrayList<TravelerDecisionPolicy.DepartureOption>();
        for(double time:List.of(30600d,31500d,32400d)) {
            var options=new ArrayList<TravelerDecisionPolicy.Option>();
            for(int i=0;i<2;i++) {
                double base=1.123456789+i,toll=day*.1+i*.123456789;
                var links=List.of("SECRET_CURRENT_ROAD");
                var knowledge=new TravelerDecisionPolicy.PricingKnowledge(info.group(),informed?"current_announcement":"bounded_personal_memory",base,informed?toll:0,
                        informed?List.of():links,List.of(),informed?List.of(new TravelerDecisionPolicy.AnnouncedToll(links.getFirst(),0,108000,toll)):List.of());
                options.add(new TravelerDecisionPolicy.Option("c"+i,links,600.123456789+i,time+720.123456789+i,1000.123456789+i,
                        informed?Double.valueOf(base+toll):null,"static_free_flow",0,0,null,null,informed?Double.valueOf(toll):null,informed?"pricing-v"+day:null,informed?day:0,knowledge));
            }
            grid.add(new TravelerDecisionPolicy.DepartureOption(time,options));
        }
        var payments=List.of(new TravelerDecisionPolicy.TollObservation(day-1,"OWN_ROAD",31600.125,2.125),new TravelerDecisionPolicy.TollObservation(day-1,"OWN_ROAD",31601.25,2.125));
        var e=new TravelerMemory.Experience(day-1,"c0",null,null,null,true,31510.25,null,4.25,31500.125,payments);
        return new TravelerDecisionPolicy.Context(day,"PRIVATE_PERSON/0","PRIVATE_PERSON","home","work",31500,32400d,
                Map.of("age",35,"income",1000,"internalLink","PRIVATE_LINK"),
                Map.of("activities",List.of(Map.of("purpose","work","plannedStartSeconds",32400.125,"plannedEndSeconds",61200.5,"openingSeconds",28800,"closingSeconds",64800,"latestStartSeconds",32400))),
                grid.get(1).routes(),List.of(e),new TravelerProfile(TravelerProfile.Income.LOW,TravelerProfile.DecisionStyle.CONSERVATIVE,TravelerProfile.WorkTimeliness.SLIGHT_LATE),
                "I remember my own payments; day "+(day-1),day-1,info,grid);
    }
}
