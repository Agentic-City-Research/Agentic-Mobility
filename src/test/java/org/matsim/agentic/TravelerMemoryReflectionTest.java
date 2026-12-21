package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.matsim.agentic.JsonlTestSupport.readLines;

class TravelerMemoryReflectionTest {
    @TempDir Path directory;

    @Test void summaryCommitsAfterObservationAndSurvivesWindowWithoutChangingFactsOrOtherTrips() {
        var memory = new TravelerMemory(5); var other = new TravelerMemory(5);
        assertEquals("", memory.summary()); assertNull(memory.summaryDay());
        assertThrows(IllegalArgumentException.class, () -> memory.updateSummary(0, "Invented result"));
        for (int day = 0; day < 500; day++) {
            memory.chose("c0"); memory.observe(new TravelerMemory.Experience(day, "c0", 100, 25300.0, 0.0));
            memory.updateSummary(day, "I retain an important event from day zero. Current day " + day);
        }
        assertEquals(500, memory.size()); assertEquals(500, memory.summaryVersion()); assertEquals(499, memory.summaryDay());
        assertTrue(memory.summary().contains("day zero")); assertEquals(495, memory.recent().getFirst().day());
        assertEquals(500, memory.route("c0").chosenCount()); assertEquals(500, memory.route("c0").completedCount());
        assertThrows(IllegalArgumentException.class, () -> memory.updateSummary(499, "duplicate"));
        assertThrows(IllegalArgumentException.class, () -> memory.updateSummary(500, "future"));
        assertEquals("", other.summary()); assertEquals(0, other.size());
    }

    @Test void routePromptCarriesSubjectiveNotesAndProfileButNeverSameDayMemory() {
        var c = enrichedContext(3, 2);
        var renderer = new TravelerPromptRenderer(); String text = renderer.render(c);
        assertTrue(text.contains("important day-zero event")); assertTrue(text.contains("Last updated after simulation day 2"));
        assertTrue(text.contains("FIXED SYNTHETIC PROFILE")); assertTrue(text.contains("CONSERVATIVE"));
        assertTrue(text.contains("Required arrival by: 09:00:00"));
        assertTrue(text.contains("may weigh minor lateness against long travel times or very early departures"));
        var early = new StringBuilder();
        TravelerPromptRenderer.appendPersonalInformation(early, Map.of(),
                new TravelerProfile(TravelerProfile.Income.MEDIUM, TravelerProfile.DecisionStyle.AGGRESSIVE, TravelerProfile.WorkTimeliness.EARLY_ARRIVAL), "work");
        assertTrue(early.toString().contains("arriving earlier than needed before opening does not offer additional benefit"));
        assertFalse(text.contains("secret-person")); assertFalse(text.contains("secret-link"));
        assertEquals(c.memorySummary(), TravelerPromptRenderer.order(c, "reverse", 4711).memorySummary());
        assertEquals(c.profile(), TravelerPromptRenderer.order(c, "shuffle", 4711).profile());
        assertThrows(IllegalArgumentException.class, () -> renderer.render(enrichedContext(3, 3)));
        assertThrows(IllegalArgumentException.class, () -> renderer.render(enrichedContext(3, null)));
        var nonwork = new StringBuilder();
        TravelerPromptRenderer.appendPersonalInformation(nonwork, Map.of(), c.profile(), "secondary");
        assertTrue(nonwork.toString().contains("do not create a work deadline"));
    }

    @Test void updaterUsesOldNotesAndActualIncompleteResultWithStrictRepairsAndNoLiveMutation() throws Exception {
        var memory = new TravelerMemory(1); memory.chose("c0");
        memory.observe(new TravelerMemory.Experience(0, "c0", null, null, null, true));
        var c = summaryContext(0, memory);
        AtomicInteger calls = new AtomicInteger();
        try (var writer = new OutputWriter(directory.resolve("repairs"))) {
            var updater = new TravelerMemoryReflector((r,s,u) -> {
                assertEquals("traveler_memory", r);
                assertTrue(JointChoiceTestSupport.tableRows(u,"RECENT ACTUAL EXPERIENCES").getLast().get(4).isNull());
                assertFalse(u.contains("predicted driving time")); assertFalse(u.contains("secret-link"));
                return new LlmResponse(calls.incrementAndGet() == 1 ? "{\"memory\":\"bad\",\"routeId\":\"c0\"}"
                        : "{\"memory\":\"I did not complete this trip; its duration is unknown.\"}", 10, 5, 0, 0);
            }, writer, 3, 200, Map.of("model", "fixture"), new LlmRequestBudget(10));
            var update = updater.update(c); assertEquals(1, update.repairCount());
            assertEquals("", memory.summary(), "Worker must not modify live state");
            memory.updateSummary(0, update.memory()); writer.flush();
            assertEquals(2, readLines(directory.resolve("repairs/memory-attempts.jsonl")).size());
            assertEquals(1, readLines(directory.resolve("repairs/memory-contexts.jsonl")).size());
            var log = Json.readTree(readLines(directory.resolve("repairs/memory-attempts.jsonl")).getLast());
            assertTrue(log.get("valid").asBoolean()); assertEquals(10, log.get("usage").get("promptTokens").asInt());
        }
    }

    @Test void reflectionUsesOnlyOldSummaryLastThreeFactsAndPersonalInformationNotLifetimeCounts() {
        var memory = new TravelerMemory(1);
        for (int day = 0; day < 8; day++) {
            String route = day % 2 == 0 ? "c0" : "c1";
            memory.chose(route);
            memory.observe(new TravelerMemory.Experience(day, route, 100 + day, 25300.0 + day, 0.0));
            if (day == 6) memory.updateSummary(day, "I retain an important event from day zero.");
        }
        var profile = new TravelerProfile(TravelerProfile.Income.LOW, TravelerProfile.DecisionStyle.CONSERVATIVE, TravelerProfile.WorkTimeliness.MUST_ON_TIME);
        var c = new TravelerMemoryReflector.Context(7, "secret-person/0", "secret-person", "work", 32400.0,
                Map.of("age", 35, "matsimScore", 999, "internalLink", "secret-link"), profile,
                memory.summary(), memory.summaryDay(), memory.recent(3), List.of("c0", "c1"));
        String prompt = TravelerMemoryReflector.render(c);
        assertEquals(1, memory.recent().size(), "Choice window remains independently configurable");
        assertEquals(3, c.recentExperiences().size());
        assertEquals(5, c.recentExperiences().getFirst().day());
        assertEquals(7, c.recentExperiences().getLast().day());
        assertTrue(prompt.contains("important event from day zero"));
        assertTrue(prompt.contains("Age: 35")); assertTrue(prompt.contains("FIXED SYNTHETIC PROFILE"));
        assertTrue(prompt.contains("Required arrival by: 09:00:00"));
        assertTrue(prompt.contains("Recent 3-day summary (3/3 completed): on-time 3/3; mean car 1.8m; mean arrival margin +118.2m."));
        assertTrue(prompt.contains("AVAILABLE ROUTE IDENTIFIERS FOR THIS TRIP: [\"c0\",\"c1\"]"));
        var records = JointChoiceTestSupport.tableRows(prompt,"RECENT ACTUAL EXPERIENCES");
        assertEquals(3,records.size()); assertEquals(5,records.getFirst().get(0).asInt());
        assertEquals(7,records.getLast().get(0).asInt()); assertEquals("c1",records.getLast().get(1).asText());
        assertFalse(prompt.contains("CUMULATIVE")); assertFalse(prompt.contains("completed driving"));
        assertFalse(prompt.contains("secret-person")); assertFalse(prompt.contains("secret-link"));
        assertFalse(prompt.contains("predicted driving time")); assertFalse(prompt.contains("matsimScore"));
        var saved = Json.readTree(Json.write(c));
        assertFalse(saved.has("routeUsage"));
        assertFalse(Json.write(c).contains("chosenCount")); assertFalse(Json.write(c).contains("completedCount"));
        for (int i = 0; i < 100; i++) memory.chose("c0");
        assertEquals(prompt, TravelerMemoryReflector.render(c), "Analysis-only counts cannot affect the reflection prompt");
        assertEquals(8, memory.all().size()); assertEquals(0, memory.all().getFirst().day());
        assertThrows(IllegalArgumentException.class, () -> memory.recent(0));
        var tooMany = new TravelerMemoryReflector.Context(7, "p/0", "p", "work", 32400.0, Map.of(), null,
                memory.summary(), memory.summaryDay(), memory.recent(6), List.of("c0", "c1"));
        assertThrows(IllegalArgumentException.class, () -> TravelerMemoryReflector.render(tooMany));
        var wrongPool = new TravelerMemoryReflector.Context(7, "p/0", "p", "work", 32400.0, Map.of(), null,
                memory.summary(), memory.summaryDay(), memory.recent(3), List.of("c0"));
        assertThrows(IllegalArgumentException.class, () -> TravelerMemoryReflector.render(wrongPool));
    }

    @Test void reflectionCountsOnlyAssessedArrivalsAndDisplaysLatenessRange() {
        var facts = List.of(
                new TravelerMemory.Experience(0, "c0", 100, 32430.0, 30.0),
                new TravelerMemory.Experience(1, "c0", 100, 36240.0, 3840.0),
                new TravelerMemory.Experience(2, "c0", null, null, null, true),
                new TravelerMemory.Experience(3, "c0", 100, 31320.0, 0.0),
                new TravelerMemory.Experience(4, "c0", 100, 35761.0, 3361.0));
        var context = new TravelerMemoryReflector.Context(4, "p/0", "p", "work", 32400.0, Map.of(), null,
                "", null, facts, List.of("c0"));
        String prompt = TravelerMemoryReflector.render(context);
        assertTrue(prompt.contains("Recent 5-day summary (4/5 completed): on-time 1/4 (3 late, range +<1m to +64m; latest arrived 09:56:01 (LATE +56m)) (1 without a punctuality result); mean car 1.7m; mean arrival margin -25.6m."));
        var title = "RECENT ACTUAL EXPERIENCES";
        var rows = JointChoiceTestSupport.tableRows(prompt, title);
        int waitCol = JointChoiceTestSupport.tableColumnIndex(prompt, title, "entryWait_m");
        int inNetCol = JointChoiceTestSupport.tableColumnIndex(prompt, title, "inNetwork_m");
        int arrival = JointChoiceTestSupport.tableColumnIndex(prompt, title, "arrClock");
        int margin = JointChoiceTestSupport.tableColumnIndex(prompt, title, "margin_m");
        assertTrue(rows.getFirst().get(waitCol).isNull());
        assertTrue(rows.getFirst().get(inNetCol).isNull());
        assertEquals("09:00:30", rows.getFirst().get(arrival).asText());
        assertEquals(-0.5, rows.getFirst().get(margin).asDouble(), 1e-9);
        assertTrue(rows.get(2).get(arrival).isNull());
        assertTrue(rows.get(2).get(margin).isNull());
        assertEquals("08:42:00", rows.get(3).get(arrival).asText());
        assertEquals(18.0, rows.get(3).get(margin).asDouble(), 1e-9);

        var noDeadline = new TravelerMemoryReflector.Context(0, "p/0", "p", "secondary", null, Map.of(), null,
                "", null, List.of(new TravelerMemory.Experience(0, "c0", 100, 31320.0, null)), List.of("c0"));
        String noDeadlinePrompt = TravelerMemoryReflector.render(noDeadline);
        assertTrue(noDeadlinePrompt.contains("Recent 1-day summary (1/1 completed): punctuality unavailable (no arrival deadline); mean car 1.7m."));
        assertTrue(JointChoiceTestSupport.tableRows(noDeadlinePrompt, title).getFirst().get(
                JointChoiceTestSupport.tableColumnIndex(noDeadlinePrompt, title, "margin_m")).isNull());

        var routeAttrs = List.of(new TravelerMemoryReflector.RouteAttribute("c0", 1825.0, 132.0, 0.73));
        var fullMetrics = new TravelerMemoryReflector.Context(1, "p/0", "p", "work", 32400.0, Map.of(), null,
                "", null,
                List.of(new TravelerMemory.Experience(0, "c0", 5400.0, 31500.0, 0.0, false, 24000.0, 6300.0, 0.0, 24000.0, List.of(), 3600.0),
                        new TravelerMemory.Experience(1, "c0", 4800.0, 31200.0, 0.0, false, 24000.0, 5700.0, 2.0, 24000.0, List.of(), 3000.0)),
                List.of("c0"), "informed", List.of(), null, 27600.0, routeAttrs);
        String fullPrompt = TravelerMemoryReflector.render(fullMetrics);
        assertTrue(fullPrompt.contains("ROUTE ATTRIBUTES\ncolumns=[routeId,distance_m,freeFlowRoad_m,baseDistanceCost]\n[\"c0\",1825,2.2,0.73]"));
        assertTrue(fullPrompt.contains("Recent 2-day summary (2/2 completed): on-time 2/2; mean departure shift -60m; mean door 100m (range 95m to 105m); mean entry wait 55m; mean in-network 30m; mean arrival margin +17.5m; mean congestion toll 1."));
        var fullRows = JointChoiceTestSupport.tableRows(fullPrompt, title);
        assertEquals(60.0, fullRows.getFirst().get(JointChoiceTestSupport.tableColumnIndex(fullPrompt, title, "entryWait_m")).asDouble(), 1e-9);
        assertEquals(30.0, fullRows.getFirst().get(JointChoiceTestSupport.tableColumnIndex(fullPrompt, title, "inNetwork_m")).asDouble(), 1e-9);
        assertEquals(15.0, fullRows.getFirst().get(JointChoiceTestSupport.tableColumnIndex(fullPrompt, title, "margin_m")).asDouble(), 1e-9);
    }

    @Test void experienceInNetworkSecondsValidatesStrictlyAndPersistsThroughMemory() {
        var valid = new TravelerMemory.Experience(0, "c0", 5929.0, 32357.0, 0.0, false, 26073.0, 6284.0, 0.0, 26073.0, List.of(), 4519.0);
        assertEquals(1410.0, valid.inNetworkSeconds(), 1e-9);
        var tinyFloatTol = new TravelerMemory.Experience(1, "c0", 100.0, 26100.0, 0.0, false, 26000.0, 120.0, 0.0, 26000.0, List.of(), 100.0 + 5e-7);
        assertEquals(0.0, tinyFloatTol.inNetworkSeconds(), 1e-9);
        var missingWait = new TravelerMemory.Experience(2, "c0", 100.0, 26100.0, 0.0);
        assertNull(missingWait.inNetworkSeconds());
        var inconsistent = new TravelerMemory.Experience(3, "c0", 1200.0, 27200.0, 0.0, false, 26000.0, 1260.0, 0.0, 26000.0, List.of(), 1500.0);
        assertThrows(IllegalStateException.class, inconsistent::inNetworkSeconds);
        var negativeWait = new TravelerMemory.Experience(4, "c0", 1200.0, 27200.0, 0.0, false, 26000.0, 1260.0, 0.0, 26000.0, List.of(), -1.0);
        assertThrows(IllegalStateException.class, negativeWait::inNetworkSeconds);

        var mem = new TravelerMemory(5);
        mem.chose("c0");
        mem.observe(valid);
        assertEquals(4519.0, mem.all().getFirst().preTrafficWaitSeconds(), 1e-9);
        assertEquals(1410.0, mem.all().getFirst().inNetworkSeconds(), 1e-9);
        assertThrows(IllegalStateException.class, () -> mem.observe(inconsistent));
        assertThrows(IllegalArgumentException.class, () -> mem.observe(negativeWait));

        // Tiny lateness (2s past deadline) must remain strictly negative margin, never 0.
        var tinyLate = new TravelerMemory.Experience(5, "c0", 100.0, 32402.0, 2.0, false, 32300.0, 102.0, 0.0, 32300.0, List.of(), 10.0);
        assertEquals(-0.1, TravelerPromptRenderer.arrivalMarginMinutes(tinyLate, 32400.0).doubleValue(), 1e-9);
        assertEquals("-0.1m", TravelerPromptRenderer.signedMinutes(-2.0));
        assertEquals("+0.7m", TravelerPromptRenderer.signedMinutes(43.0));
        assertNull(TravelerPromptRenderer.arrivalMarginMinutes(tinyLate, null));
    }

    @Test void summaryValidationRejectsFutureResultsAndBadJsonWithoutChangingState() throws Exception {
        var memory = new TravelerMemory(1); memory.chose("c0");
        memory.observe(new TravelerMemory.Experience(0, "c0", 100, 25300.0, 0.0));
        assertThrows(IllegalArgumentException.class, () -> TravelerMemoryReflector.render(summaryContext(1, memory)));
        try (var writer = new OutputWriter(directory.resolve("invalid"))) {
            for (String bad : List.of("{\"memory\":\"\"}", "{\"memory\":\"123456789\"}",
                    "{\"memory\":\"a\",\"memory\":\"b\"}", "{\"memory\":\"a\"}{\"memory\":\"b\"}", "```json\n{\"memory\":\"a\"}\n```")) {
                var updater = new TravelerMemoryReflector((r,s,u) -> new LlmResponse(bad, 0,0,0,0), writer, 1, 8, Map.of(), new LlmRequestBudget(5));
                assertThrows(LlmException.class, () -> updater.update(summaryContext(0, memory)));
                assertEquals("", memory.summary());
            }
            var updater = new TravelerMemoryReflector((r,s,u) -> { throw new LlmTransportException("fixture", null); },
                    writer, 3, 100, Map.of(), new LlmRequestBudget(5));
            assertThrows(LlmTransportException.class, () -> updater.update(summaryContext(0, memory)));
            writer.flush();
            var failed = Json.readTree(readLines(directory.resolve("invalid/memory-attempts.jsonl")).getLast());
            assertEquals("call", failed.get("failureKind").asText()); assertTrue(failed.get("usage").isNull());
        }
    }

    @Test void summaryTargetIsSoftAndFiveHundredUnicodeCharactersIsTheHardLimit() throws Exception {
        var memory = new TravelerMemory(5); memory.chose("c0");
        memory.observe(new TravelerMemory.Experience(0, "c0", 100, 25300.0, 0.0));
        try (var writer = new OutputWriter(directory.resolve("length-limits"))) {
            String withinLimit = "😀".repeat(500);
            var updater = new TravelerMemoryReflector((r,s,u) -> {
                assertTrue(s.contains("350 Unicode characters")); assertTrue(s.contains("Keep memory within 500 Unicode characters"));
                return new LlmResponse(Json.write(Map.of("memory", withinLimit)), 0,0,0,0);
            }, writer, 1, 500, Map.of(), new LlmRequestBudget(5));
            assertEquals(withinLimit, updater.update(summaryContext(0, memory)).memory(), "350 is a target, not an acceptance cutoff");
            var tooLong = new TravelerMemoryReflector((r,s,u) -> new LlmResponse(Json.write(Map.of("memory", "😀".repeat(501))), 0,0,0,0),
                    writer, 1, 500, Map.of(), new LlmRequestBudget(5));
            assertThrows(LlmException.class, () -> tooLong.update(summaryContext(0, memory)));
            assertThrows(IllegalArgumentException.class, () -> new TravelerMemoryReflector((r,s,u) -> null,
                    writer, 1, 501, Map.of(), new LlmRequestBudget(5)));
            writer.flush();
            var rows = readLines(directory.resolve("length-limits/memory-attempts.jsonl")).stream().map(Json::readTree).toList();
            assertEquals(500, rows.getFirst().get("memoryCharacters").asInt());
            assertTrue(rows.getFirst().get("valid").asBoolean());
            assertEquals(501, rows.getLast().get("memoryCharacters").asInt());
            assertFalse(rows.getLast().get("valid").asBoolean());
        }
    }

    @Test void choiceAndReflectionShareOneBudgetIncludingRepairs() throws Exception {
        var budget = new LlmRequestBudget(2); var calls = new AtomicInteger();
        var memory = new TravelerMemory(1); memory.chose("c0"); memory.observe(new TravelerMemory.Experience(0, "c0", 100, 25300.0, 0.0));
        try (var writer = new OutputWriter(directory.resolve("budget"))) {
            var choice = new LlmTravelerPolicy((r,s,u) -> { calls.incrementAndGet();
                return new LlmResponse("{\"routeId\":\"c0\",\"reason\":\"fixture\"}", 0,0,0,0);
            }, writer, 3, 240, Map.of(), budget);
            choice.choose(TravelerFactsAndReplayTest.context());
            var updater = new TravelerMemoryReflector((r,s,u) -> { calls.incrementAndGet(); return new LlmResponse("{\"memory\":\"\"}", 0,0,0,0); },
                    writer, 3, 100, Map.of(), budget);
            assertThrows(LlmException.class, () -> updater.update(summaryContext(0, memory)));
            assertEquals(2, calls.get()); assertEquals(2, budget.attemptedCalls());
            assertEquals(1, choice.attemptedCalls()); assertEquals(1, updater.attemptedCalls());
        }
    }

    @Test void legacyProfileImportsAndGeneratedAssignmentsAreReproducible() throws Exception {
        var profile = new TravelerProfile(TravelerProfile.Income.LOW, TravelerProfile.DecisionStyle.CONSERVATIVE, TravelerProfile.WorkTimeliness.MUST_ON_TIME);
        assertEquals(TravelerProfiles.sample("p", 4711), TravelerProfiles.sample("p", 4711));
        var file = directory.resolve("legacy-roster.json");
        Files.writeString(file, Json.write(List.of(Map.of("person_id", "p", "profile", profile, "informed", true))));
        assertEquals(profile, TravelerProfiles.read(file).get("p"));
        try (var writer = new OutputWriter(directory.resolve("profiles"), true)) {
            writer.appendLine("profiles.jsonl", Map.of("personId", "p", "profile", profile));
        }
        assertEquals(profile, TravelerProfiles.read(directory.resolve("profiles/profiles.jsonl.gz")).get("p"));
        Files.writeString(file, "[{\"person_id\":\"p\",\"profile\":{\"income\":\"LOW\"}}]");
        assertThrows(IllegalArgumentException.class, () -> TravelerProfiles.read(file));
    }

    @Test void enrichedReplayPreservesSummaryAndProfileWithoutCallingReflection() throws Exception {
        var c = enrichedContext(3, 2); var file = directory.resolve("contexts.jsonl");
        Files.writeString(file, Json.write(c) + "\n"); Path out = directory.resolve("replay");
        assertEquals(0, new CommandLine(new DecisionReplayRunner()).execute("--input", file.toString(), "--output", out.toString(), "--mock", "--limit", "1"));
        var saved = Json.readTree(readLines(out.resolve("source-contexts.jsonl.gz")).getFirst());
        assertEquals(c.memorySummary(), saved.get("memorySummary").asText());
        assertEquals("LOW", saved.get("profile").get("income").asText());
        assertFalse(Json.readTree(Files.readString(out.resolve("manifest.json"))).get("memoryUpdated").asBoolean());
    }

    @Test void sevenDayClosedLoopCarriesEachTripsPreviousSummaryAndFixedProfile() throws Exception {
        var settings = new AgenticMobilityRunner(); settings.llmConfig.apiKey = "offline-fixture";
        var decisions = new AtomicInteger(); var reflections = new AtomicInteger();
        settings.clientFactory = (config, usage) -> (r,s,u) -> {
            String content;
            if (r.equals("traveler_memory")) {
                int n = reflections.incrementAndGet();
                var day = Pattern.compile("REFLECT AFTER SIMULATION DAY (\\d+)").matcher(u); assertTrue(day.find());
                content = Json.write(Map.of("memory", "Retained important earlier event; day " + day.group(1) + ", note " + n));
                assertEquals(1024, config.maxOutputTokens); assertFalse(u.contains("predicted driving time"));
            } else {
                decisions.incrementAndGet();
                content = Json.write(Map.of("routeId", JointChoiceTestSupport.firstRoute(u), "reason", "Offline plumbing fixture, not model evidence"));
            }
            var response = new LlmResponse(JointChoiceTestSupport.withDeparture(content, u), 10, 5, 0, 0); usage.record(response); return response;
        };
        Path out = directory.resolve("closed-loop");
        assertEquals(0, new CommandLine(settings).execute("--policy", "llm", "--llm-agents", "3", "--demand", "100",
                "--sample-persons", "40", "--days", "7", "--traveler-reflection-interval", "1", "--seed", "4711", "--concurrency", "2", "--max-requests", "100",
                "--response-format", "json_schema", "--history-window", "2", 
                "--departure-order", "descending", "--output", out.toString()));
        var updates = new HashMap<String, String>();
        for (String line : readLines(out.resolve("agentic/traveler/memory-updates.jsonl.gz"))) {
            var row = Json.readTree(line); int day = row.get("day").asInt(); String trip = row.get("tripId").asText();
            assertTrue(row.get("committed").asBoolean()); assertEquals(day + 1, row.get("version").asInt());
            assertEquals(day == 0 ? "" : updates.get((day-1) + "/" + trip), row.get("previousMemory").asText());
            updates.put(day + "/" + trip, row.get("memory").asText());
        }
        var profiles = new HashMap<String, String>();
        var fixedPools = new HashMap<String, String>();
        for (String line : readLines(out.resolve("agentic/traveler/decision-contexts.jsonl.gz"))) {
            var row = Json.readTree(line); int day = row.get("day").asInt(); String trip = row.get("tripId").asText();
            assertEquals(day == 0 ? "" : updates.get((day-1) + "/" + trip), row.get("memorySummary").asText());
            if (day > 0) assertEquals(day-1, row.get("memorySummaryDay").asInt());
            assertEquals(Math.min(day, 2), row.get("history").size());
            String person = row.get("personId").asText(), profile = row.get("profile").toString();
            assertEquals(profiles.computeIfAbsent(person, k -> profile), profile);
            var paths = new LinkedHashMap<String, String>();
            for (var candidate : row.get("candidates")) paths.put(candidate.get("routeId").asText(), candidate.get("links").toString());
            String pool = Json.write(paths);
            assertEquals(fixedPools.computeIfAbsent(trip, k -> pool), pool, "Candidate identifiers must keep the same paths across days");
            for (var experience : row.get("history")) assertTrue(experience.get("day").asInt() < day);
        }
        assertEquals(decisions.get(), reflections.get()); assertEquals(21, reflections.get());
        for (String line : readLines(out.resolve("agentic/traveler/memory-contexts.jsonl.gz"))) {
            var row = Json.readTree(line); int day = row.get("day").asInt(); String trip = row.get("tripId").asText();
            assertFalse(row.has("routeUsage"));
            var recent = row.get("recentExperiences");
            assertEquals(1, recent.size());
            assertEquals(day, recent.get(0).get("day").asInt());
            assertEquals(day, recent.get(recent.size() - 1).get("day").asInt());
            assertEquals(day == 0 ? "" : updates.get((day - 1) + "/" + trip), row.get("previousMemory").asText());
            assertTrue(row.get("availableRouteIds").size() > 0);
        }
        var templates = Json.readTree(Files.readString(out.resolve("agentic/prompt-templates.json")));
        var renderer = new TravelerPromptRenderer("descending", 0);
        var decisionContextsByKey = new HashMap<String, TravelerDecisionPolicy.Context>();
        for (String line : readLines(out.resolve("agentic/traveler/decision-contexts.jsonl.gz"))) {
            var ctx = Json.MAPPER.treeToValue(Json.readTree(line), TravelerDecisionPolicy.Context.class);
            decisionContextsByKey.put(ctx.day() + "/" + ctx.tripId(), ctx);
        }
        var memoryContextsByKey = new HashMap<String, TravelerMemoryReflector.Context>();
        for (String line : readLines(out.resolve("agentic/traveler/memory-contexts.jsonl.gz"))) {
            var ctx = Json.MAPPER.treeToValue(Json.readTree(line), TravelerMemoryReflector.Context.class);
            memoryContextsByKey.put(ctx.day() + "/" + ctx.tripId(), ctx);
        }
        for (String line : readLines(out.resolve("agentic/traveler/memory-attempts.jsonl.gz"))) {
            var row = Json.readTree(line);
            assertTrue(templates.has(row.get("systemPromptHash").asText()));
            var memCtx = memoryContextsByKey.get(row.get("day").asInt() + "/" + row.get("tripId").asText());
            String rendered = TravelerMemoryReflector.render(memCtx, 1);
            assertFalse(rendered.contains("CUMULATIVE FACTUAL ROUTE USE"));
            assertEquals(TravelerMemoryReflector.VERSION, row.get("templateVersion").asText());
        }
        for (String line : readLines(out.resolve("agentic/traveler/attempts.jsonl.gz"))) {
            var row = Json.readTree(line);
            String sysHash = row.get("systemPromptHash").asText();
            assertTrue(templates.has(sysHash));
            String sys = templates.get(sysHash).get("system").asText();
            var ctx = decisionContextsByKey.get(row.get("day").asInt() + "/" + row.get("tripId").asText());
            String rendered = renderer.render(ctx);
            assertEquals(row.get("basePromptHash").asText(), TravelerPromptRenderer.hash(sys + "\n" + rendered),
                    "Deduplicated template + decision context must reconstruct the exact hashed prompt");
            assertFalse(rendered.contains("YOUR LONG-TERM ROUTE USE"));
            assertEquals(TravelerPromptRenderer.READABLE_DEPARTURES_VERSION, row.get("templateVersion").asText());
            var canonical = ctx.departureOptions().stream().map(TravelerDecisionPolicy.DepartureOption::departureSeconds).toList();
            var displayed = row.get("displayedDepartureSeconds");
            assertTrue(displayed.isArray() && displayed.size() == canonical.size() && !canonical.isEmpty());
            for (int i = 0; i < canonical.size(); i++) assertEquals(canonical.get(i), displayed.get(canonical.size() - 1 - i).asDouble());
            assertTrue(rendered.contains("Allowed departureSeconds: " + displayed));
        }
        for (String line : readLines(out.resolve("agentic/summary/metrics.jsonl.gz"))) {
            var row = Json.readTree(line); var controlled = row.at("/groups/controlled");
            assertEquals(controlled.get("cohortTrips").asInt(), controlled.get("singleCandidateTrips").asInt() + controlled.get("multiCandidateTrips").asInt());
            if (row.get("day").asInt() == 0) assertTrue(controlled.get("dsrMultiCandidate").isNull());
        }
        var usage = Json.readTree(Files.readString(out.resolve("agentic/api-usage.json")));
        assertEquals(42, usage.get("attemptedTotalCalls").asInt()); assertEquals(42, usage.get("requests").asInt());
        assertEquals(3, readLines(out.resolve("agentic/traveler/profiles.jsonl.gz")).size());
        for (String line : readLines(out.resolve("agentic/traveler/memory-final.jsonl.gz"))) {
            var row = Json.readTree(line); assertEquals(7, row.get("version").asInt()); assertEquals(7, row.get("experiences").asInt());
        }
        for (String line : readLines(out.resolve("agentic/traveler/route-use.jsonl.gz"))) {
            var row = Json.readTree(line); assertEquals(7, row.get("experiences").asInt());
            int choices = 0; for (var use : row.get("routes")) choices += use.get("chosenCount").asInt();
            assertEquals(7, choices, "Cumulative counts remain available for analysis, not model input");
        }
        var manifest = Json.readTree(Files.readString(out.resolve("agentic/manifest.json")));
        assertEquals(1, manifest.get("memoryReflectionExperienceLimit").asInt());
        assertFalse(manifest.get("cumulativeRouteCountsSuppliedToLlm").asBoolean());
        assertEquals(7, manifest.get("memoryReflectionInputs").size());
        assertEquals(350, manifest.get("memoryTargetChars").asInt());
        assertEquals(500, manifest.get("memoryMaxChars").asInt());
        assertFalse(manifest.get("memoryRecoveryEnabled").asBoolean());
        assertTrue(Json.readTree(Files.readString(out.resolve("agentic/status.json"))).get("complete").asBoolean());
    }

    @Test void failedReflectionStopsExperimentAndNeverCommitsSummary() throws Exception {
        // Two members suffice to test atomic failure; do not depend on remote DTDs
        // embedded in the full Sioux Falls input files for this failure-path test.
        var fixture=new TravelerInformationTest(); fixture.directory=directory;
        Path configFile=fixture.writeScenario();
        for(String name:List.of("network.xml","population.xml","facilities.xml","config.xml"))
            JointChoiceTestSupport.useBundledDtd(directory.resolve(name));
        var settings = new AgenticMobilityRunner(); settings.llmConfig.apiKey = "offline-fixture";
        var reflectionCalls = new AtomicInteger();
        settings.clientFactory = (config, usage) -> (r,s,u) -> {
            String content;
            if (r.equals("traveler_memory")) content = reflectionCalls.incrementAndGet() == 1
                    ? "{\"memory\":\"Valid proposal from one member\"}" : "{\"memory\":\"\"}";
            else { content = Json.write(Map.of("routeId", JointChoiceTestSupport.firstRoute(u), "reason", "Fixture")); }
            var response = new LlmResponse(JointChoiceTestSupport.withDeparture(content, u), 0,0,0,0); usage.record(response); return response;
        };
        Path out = directory.resolve("failed-reflection");
        assertNotEquals(0, new CommandLine(settings).execute("--config",configFile.toString(),"--policy", "llm", "--llm-agents", "2", "--demand", "100",
                "--days", "2", "--traveler-reflection-interval", "1", "--seed", "4711", "--concurrency", "1", "--repair-attempts", "1", "--output", out.toString()));
        var status = Json.readTree(Files.readString(out.resolve("agentic/status.json")));
        assertFalse(status.get("complete").asBoolean()); assertEquals(0, status.get("daysCompleted").asInt());
        assertFalse(Files.exists(out.resolve("agentic/traveler/memory-updates.jsonl.gz")));
        for (String line : readLines(out.resolve("agentic/traveler/memory-final.jsonl.gz")))
            assertEquals("", Json.readTree(line).get("memory").asText());
        assertEquals(2, reflectionCalls.get());
    }

    @Test void llmMemoryReflectsEveryDayAndCanReuseProfiles() throws Exception {
        var settings = new AgenticMobilityRunner(); settings.llmConfig.apiKey = "offline-fixture";
        var calls = new AtomicInteger();
        var reflections = new AtomicInteger();
        settings.clientFactory = (config, usage) -> (r,s,u) -> {
            String content;
            if (r.equals("traveler_memory")) {
                reflections.incrementAndGet();
                content = Json.write(Map.of("memory", "I retain my latest travel experience."));
            } else {
                assertEquals("traveler", r); calls.incrementAndGet();
                content = Json.write(Map.of("routeId", JointChoiceTestSupport.firstRoute(u), "reason", "Fixture"));
            }
            var response = new LlmResponse(JointChoiceTestSupport.withDeparture(content, u), 0,0,0,0);
            usage.record(response); return response;
        };
        Path out = directory.resolve("llm-memory");
        assertEquals(0, new CommandLine(settings).execute("--policy", "llm", "--llm-agents", "1", "--demand", "100",
                "--sample-persons", "40", "--days", "2", "--traveler-reflection-interval", "1", "--seed", "4711", "--output", out.toString()));
        assertEquals(2, calls.get()); assertEquals(2, reflections.get());
        assertEquals(2, readLines(out.resolve("agentic/traveler/memory-updates.jsonl.gz")).size());
        var manifest = Json.readTree(Files.readString(out.resolve("agentic/manifest.json")));
        assertEquals("llm", manifest.get("memoryMode").asText());
        assertTrue(manifest.get("selfWrittenMemoryEnabled").asBoolean()); assertEquals(2, manifest.get("llmCallsPerControlledTripDay").asInt());
        var imported = TravelerProfiles.read(out.resolve("agentic/traveler/profiles.jsonl.gz"));
        Path reused = directory.resolve("reuse-profiles");
        assertEquals(0, new CommandLine(RouteOnlyTestPolicy.runner(RouteOnlyTestPolicy.mock())).execute("--llm-agents", "1", "--demand", "100",
                "--sample-persons", "40", "--days", "1", "--seed", "4711", "--profile-seed", "99",
                "--profile-file", out.resolve("agentic/traveler/profiles.jsonl.gz").toString(), "--validate-only", "--output", reused.toString()));
        assertEquals(imported, TravelerProfiles.read(reused.resolve("agentic/traveler/profiles.jsonl.gz")));
    }

    private static TravelerDecisionPolicy.Context enrichedContext(int day, Integer summaryDay) {
        var c = TravelerFactsAndReplayTest.context();
        return new TravelerDecisionPolicy.Context(day, c.tripId(), c.personId(), c.originPurpose(), c.destinationPurpose(),
                c.plannedDepartureSeconds(), c.latestArrivalSeconds(), c.personAttributes(), c.schedule(), c.candidates(), c.history(),
                new TravelerProfile(TravelerProfile.Income.LOW, TravelerProfile.DecisionStyle.CONSERVATIVE, TravelerProfile.WorkTimeliness.SLIGHT_LATE),
                "I retain an important day-zero event.", summaryDay);
    }
    private static TravelerMemoryReflector.Context summaryContext(int day, TravelerMemory memory) {
        return new TravelerMemoryReflector.Context(day, "p/0", "p", "work", 32400.0, Map.of(), null,
                memory.summary(), memory.summaryDay(), memory.recent(3), List.of("c0"));
    }
}
