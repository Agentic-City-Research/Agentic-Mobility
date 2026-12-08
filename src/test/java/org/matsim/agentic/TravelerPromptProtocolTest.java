package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;

class TravelerPromptProtocolTest {
    @TempDir Path directory;

    @Test void decisionWindowIncludesFiveDaysButOldMemorySurvives() {
        var c=TravelerFactsAndReplayTest.context(); var facts=new ArrayList<TravelerMemory.Experience>();
        for(int day=0;day<8;day++) facts.add(new TravelerMemory.Experience(day,"c0",100,25300.0,0.0));
        var context=new TravelerDecisionPolicy.Context(8,c.tripId(),c.personId(),c.originPurpose(),c.destinationPurpose(),
                c.plannedDepartureSeconds(),c.latestArrivalSeconds(),c.personAttributes(),c.schedule(),c.candidates(),facts,
                null,"I remember an important event from day zero.",7,null);
        String decision=new TravelerPromptRenderer().render(context);
        var rows=JointChoiceTestSupport.tableRows(decision,"YOUR MOST RECENT PERSONAL EXPERIENCES");
        assertEquals(List.of(3,4,5,6,7),rows.stream().map(r -> r.get(0).asInt()).toList());
        assertTrue(decision.contains(context.memorySummary()));
        var recent=new ArrayList<>(facts.subList(6,8));recent.add(new TravelerMemory.Experience(8,"c0",200,25400.0,0.0));
        var memory=new TravelerMemoryReflector.Context(8,c.tripId(),c.personId(),"work",32400.0,Map.of(),null,
                context.memorySummary(),7,recent,List.of("c0","c1"));
        String reflection=TravelerMemoryReflector.render(memory);
        assertEquals(List.of(6,7,8),JointChoiceTestSupport.tableRows(reflection,"RECENT ACTUAL EXPERIENCES").stream().map(r -> r.get(0).asInt()).toList());
        assertTrue(reflection.contains(context.memorySummary()));
        assertTrue(TravelerMemoryReflector.SYSTEM.contains("Do not restart memory from zero"));
        assertTrue(new TravelerPromptRenderer().system(120,true).contains("unnecessary formatting whitespace"));
    }

    @Test void blankAndTruncatedChoicesHaveThreeTotalAttemptsWithWhitespaceAudit() throws Exception {
        var calls=new AtomicInteger();
        try(var writer=new OutputWriter(directory)) {
            var policy=new LlmTravelerPolicy((r,s,u) -> {
                calls.incrementAndGet(); return new LlmResponse(" ".repeat(1024),0,1024,0,0,true,"length",0);
            },writer,3);
            assertThrows(LlmException.class,() -> policy.choose(TravelerFactsAndReplayTest.context())); assertEquals(3,calls.get());
            writer.flush(); var logs=JsonlTestSupport.readLines(directory.resolve("attempts.jsonl")).stream().map(Json::readTree).toList();
            assertEquals(3,logs.size()); assertEquals(1,logs.getFirst().get("outputWhitespaceRatio").asDouble());
            assertTrue(logs.getFirst().get("blankOutput").asBoolean()); assertFalse(logs.getFirst().get("valid").asBoolean());
        }
        assertThrows(IllegalArgumentException.class,() -> TravelerOutputContract.requireNotTruncated(new LlmResponse("\n\t ",0,0,0,0)));
    }

    @Test void dailyChoicesAndReflectionsUseOnlyTheirOwnRequestBudget() throws Exception {
        var fixture=new DynamicPricingIntegrationTest();fixture.directory=directory;
        var settings=new AgenticMobilityRunner();settings.llmConfig.apiKey="offline-test";
        var calls=new AtomicInteger();
        settings.clientFactory=(config,usage) -> (role,system,user) -> {
            calls.incrementAndGet();
            assertEquals(1024,config.maxOutputTokens);
            if(role.equals("traveler_memory")) return response("{\"memory\":\"I retain useful prior experience and revise it from today's outcome.\"}");
            return response(JointChoiceTestSupport.withDeparture("{\"routeId\":\"c0\",\"reason\":\"Offline choice\"}",user));
        };
        Path out=directory.resolve("loop");
        assertEquals(0,new CommandLine(settings).execute("--config",fixture.writeScenario().toString(),"--output",out.toString(),
                "--policy","llm","--llm-agents","all","--days","4","--traveler-reflection-interval","1","--max-requests","8"));
        assertEquals(8,calls.get());
        var manifest=Json.readTree(Files.readString(out.resolve("agentic/manifest.json")));
        assertEquals(1,manifest.get("historyDays").asInt());
        assertEquals(120,manifest.at("/llmSettings/reasonMaxChars").asInt());assertEquals(23,manifest.get("schemaVersion").asInt());
        var usage=Json.readTree(Files.readString(out.resolve("agentic/api-usage.json")));
        assertEquals(4,usage.get("attemptedDecisionCalls").asInt());
        assertEquals(4,usage.get("attemptedMemoryCalls").asInt());
        assertEquals(8,usage.get("attemptedTotalCalls").asInt());
    }

    private static LlmResponse response(String value){return new LlmResponse(value,0,0,0,0);}
}
