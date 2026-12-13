package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class V5TravelerIntegrationTest {
    @TempDir Path directory;

    @Test void staggeredAndSynchronousSchedulesArchiveEveryRequiredReflection() throws Exception {
        var fixture = new TravelerInformationTest();
        fixture.directory = directory;
        Path config = fixture.writeScenario();
        for (String schedule : List.of("staggered", "synchronous")) {
            Path out = directory.resolve(schedule);
            var runner = new AgenticMobilityRunner();
            runner.llmConfig.apiKey = "offline";
            runner.clientFactory = (model, usage) -> (role, system, user) -> {
                if (role.equals("traveler_memory")) {
                    assertEquals(.7, model.temperature);
                    assertEquals(3072, model.maxOutputTokens);
                    assertEquals(Map.of("enable_thinking", true), model.generationSettings().get("chat_template_kwargs"));
                    assertTrue(user.contains("Original planned departure: 07:00:00"));
                    assertTrue(user.contains("shift_m"));
                    return new LlmResponse("{\"memory\":\"Consider my actual departure.\"}", 0, 0, 0, 0);
                }
                assertEquals(.2, model.temperature);
                assertEquals(Map.of("enable_thinking", false), model.generationSettings().get("chat_template_kwargs"));
                assertEquals(schedule.equals("staggered"), system.contains("disrupt your daily routine"));
                var decision = JointChoiceTestSupport.withDeparture("{\"routeId\":\"c0\",\"reason\":\"Available route\"}", user);
                return new LlmResponse(decision, 0, 0, 0, 0);
            };
            assertEquals(0, new CommandLine(runner).execute("--config", config.toString(), "--output", out.toString(),
                    "--policy", "llm", "--llm-agents", "all", "--days", "7", "--max-requests", schedule.equals("staggered") ? "18" : "16",
                    "--traveler-reflection-schedule", schedule,
                    "--traveler-schedule-guidance", schedule.equals("staggered") ? "friction" : "none",
                    "--temperature", "0.2", "--memory-temperature", "0.7", "--memory-max-output-tokens", "3072",
                    "--generation-params", "{\"chat_template_kwargs\":{\"enable_thinking\":false}}",
                    "--memory-generation-params", "{\"chat_template_kwargs\":{\"enable_thinking\":true}}"));
            var lines = JsonlTestSupport.readLines(out.resolve("agentic/traveler/memory-updates.jsonl.gz"));
            var actual = new ArrayList<String>();
            for (String line : lines) {
                var row = Json.readTree(line);
                actual.add(row.path("day").asInt() + "/" + row.path("personId").asText());
            }
            var expected = schedule.equals("staggered") ? List.of("0/p0", "1/p1", "5/p0", "6/p1") : List.of("4/p0", "4/p1");
            assertEquals(expected, actual.stream().sorted().toList());
            var manifest = Json.readTree(Files.readString(out.resolve("agentic/manifest.json")));
            assertEquals(schedule, manifest.path("travelerReflectionSchedule").asText());
            assertEquals(.3, manifest.path("travelerEta").path("decay").asDouble());
            assertEquals(.7, manifest.path("memoryModelSettings").path("generation").path("temperature").asDouble());
        }
    }
}
