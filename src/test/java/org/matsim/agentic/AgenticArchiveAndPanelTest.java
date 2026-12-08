package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AgenticArchiveAndPanelTest {
    @TempDir Path directory;

    @Test void groupedArchiveDeduplicatesPromptsCreatesWideTripPanelAndOmitsManagerDirWhenUnpriced() throws Exception {
        var fixture = new DynamicPricingIntegrationTest();
        fixture.directory = directory;
        Path config = fixture.writeScenario();

        Path runOut = directory.resolve("unpriced-run");
        var decisionCalls = new AtomicInteger();
        var runner = new AgenticMobilityRunner();
        runner.llmConfig.apiKey = "offline-fixture";
        runner.clientFactory = (c, u) -> (role, sys, usr) -> {
            if (role.equals("traveler_memory")) {
                return new LlmResponse("{\"memory\":\"Remember my morning commute.\"}", 10, 5, 0, 0);
            }
            if (decisionCalls.incrementAndGet() == 1) {
                return new LlmResponse("{malformed", 10, 2, 0, 0);
            }
            return new LlmResponse(JointChoiceTestSupport.withDeparture(
                    "{\"routeId\":\"c0\",\"reason\":\"Valid choice, with \\\"quotes\\\"\\nand newline\"}", usr), 10, 5, 0, 0);
        };
        assertEquals(0, new CommandLine(runner).execute(
                "--config", config.toString(), "--output", runOut.toString(),
                "--policy", "llm", "--llm-agents", "all",
                "--days", "2", "--traveler-reflection-interval", "1", "--seed", "4711", "--concurrency", "1"));

        assertFalse(Files.exists(runOut.resolve("morning")), "Legacy morning/ directory must not be created");
        var agentic = runOut.resolve("agentic");
        var status = Json.readTree(Files.readString(agentic.resolve("status.json")));
        assertTrue(status.get("complete").asBoolean());
        assertTrue(status.get("integrityVerified").asBoolean());

        var manifest = Json.readTree(Files.readString(agentic.resolve("manifest.json")));
        assertFalse(manifest.has("outputLevel"), "Multi-tier outputLevel flag was retired");
        assertEquals("agentic", manifest.at("/archiveLayout/rootDirectory").asText());
        assertEquals("agentic/panel/trip-panel.csv.gz", manifest.at("/archiveLayout/panelOutput").asText());
        assertEquals("disabled", manifest.at("/archiveLayout/managerDirectory").asText());

        // Directory grouping: summary/, panel/, traveler/ exist; manager/ is NOT created when pricing is disabled.
        assertTrue(Files.isDirectory(agentic.resolve("summary")));
        assertTrue(Files.isDirectory(agentic.resolve("panel")));
        assertTrue(Files.isDirectory(agentic.resolve("traveler")));
        assertFalse(Files.exists(agentic.resolve("manager")), "manager/ directory must not be created when pricing is off");

        // Deduplicated system prompts live in prompt-templates.json; failed/retry prompts remain inline.
        var templates = Json.readTree(Files.readString(agentic.resolve("prompt-templates.json")));
        assertTrue(templates.size() >= 2);
        var attempts = JsonlTestSupport.readLines(agentic.resolve("traveler/attempts.jsonl.gz")).stream().map(Json::readTree).toList();
        assertEquals(3, attempts.size()); // day 0 failed + day 0 repaired + day 1 clean
        assertFalse(attempts.get(0).has("system"));
        assertFalse(attempts.get(0).has("modelSettings"));
        assertFalse(attempts.get(0).has("outputSchema"));
        assertTrue(templates.has(attempts.get(0).get("systemPromptHash").asText()));
        assertTrue(attempts.get(0).has("user"), "Failed attempt must retain full user prompt for forensics");
        assertTrue(attempts.get(1).has("user"), "Repair attempt (>1) must retain full user prompt");
        assertFalse(attempts.get(2).has("user"), "Clean first-attempt success omits redundant user prompt");

        // Full decision contexts and slim choice-transitions are preserved under traveler/.
        assertEquals(2, JsonlTestSupport.readLines(agentic.resolve("traveler/decision-contexts.jsonl.gz")).size());
        var transitions = JsonlTestSupport.readLines(agentic.resolve("traveler/choice-transitions.jsonl.gz")).stream().map(Json::readTree).toList();
        assertEquals(2, transitions.size());
        assertFalse(transitions.get(1).has("departureOptions"));

        // Wide trip-panel.csv.gz links pre-day memory, LLM telemetry, execution verification, outcomes, and post-day memory.
        Path panelPath = agentic.resolve("panel/trip-panel.csv.gz");
        assertTrue(Files.isRegularFile(panelPath));
        var rawPanelLines = JsonlTestSupport.readLines(panelPath);
        assertEquals(1 + 2 * manifest.get("cohortTrips").asInt(), rawPanelLines.size());
        assertEquals(TripPanelTable.HEADERS, JsonlTestSupport.parseCsvLine(rawPanelLines.getFirst()));

        var panelRows = JsonlTestSupport.readCsvMaps(panelPath);
        assertEquals(2, panelRows.size());
        var day0 = panelRows.get(0);
        var day1 = panelRows.get(1);

        assertEquals("0", day0.get("day"));
        assertEquals("", day0.get("routeSwitched"), "First day has no adjacent-day transition");
        assertEquals("", day0.get("departureSwitched"), "First day has no adjacent-day transition");
        assertEquals("2", day0.get("llmAttempts"));
        assertEquals("1", day0.get("llmRepairCount"));
        assertEquals("Valid choice, with \"quotes\" and newline", day0.get("reason"));
        assertEquals("true", day0.get("planTimeMatchesChoice"));
        assertEquals("true", day0.get("completedRouteMatches"));
        assertEquals("0", day0.get("memoryVersionUsed"));
        assertEquals("true", day0.get("memoryUpdatedAfterDay"));
        assertEquals("1", day0.get("memoryVersionAfter"));

        assertEquals("1", day1.get("day"));
        assertEquals("false", day1.get("routeSwitched"));
        assertEquals("1", day1.get("llmAttempts"));
        assertEquals("0", day1.get("llmRepairCount"));
        assertEquals("1", day1.get("memoryVersionUsed"));
        assertEquals("true", day1.get("memoryUpdatedAfterDay"));
        assertEquals("2", day1.get("memoryVersionAfter"));

        // Integrity manifest records grouped relative paths including panel/trip-panel.csv.gz.
        var integrity = Json.readTree(Files.readString(agentic.resolve("integrity.json")));
        assertEquals(3L, integrity.at("/expectedRows").get("panel/trip-panel.csv").asLong());
        assertEquals(2L, integrity.at("/expectedRows").get("summary/metrics.jsonl").asLong());
        assertEquals(2L, integrity.at("/expectedRows").get("traveler/decision-contexts.jsonl").asLong());
    }

    @Test void csvFormatterHandlesQuotesCommasWhitespaceAndMultilineBreaksAsSingleLine() {
        String line = OutputWriter.formatCsvRow(java.util.Arrays.asList("10010_2/0", 60, true, "a, \"b\"\r\nc\nd", " trailing ", null));
        assertFalse(line.contains("\n") || line.contains("\r"));
        assertEquals(List.of("10010_2/0", "60", "true", "a, \"b\" c d", " trailing ", ""),
                JsonlTestSupport.parseCsvLine(line));
    }
}
