package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.*;
import org.matsim.api.core.v01.events.*;
import org.matsim.api.core.v01.network.*;
import org.matsim.api.core.v01.population.*;
import org.matsim.core.config.*;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.events.handler.BasicEventHandler;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.io.PopulationWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.vehicles.Vehicle;
import picocli.CommandLine;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.matsim.agentic.JsonlTestSupport.readLines;

class DynamicPricingIntegrationTest {
    @TempDir Path directory;

    @Test void warmupAndThirtyDayScheduleUseSimulationDaysEvenWithNonzeroFirstIteration() {
        assertEquals(List.of(20, 50, 80), java.util.stream.IntStream.range(0, 100)
                .filter(d -> PricingManager.updateDay(d, 0)).boxed().toList());
        assertEquals(List.of(120, 150), java.util.stream.IntStream.range(100, 152)
                .filter(d -> PricingManager.updateDay(d, 100)).boxed().toList());
        assertEquals(0, PricingManager.minimumCalls(0, 19));
        assertEquals(1, PricingManager.minimumCalls(0, 20));
        assertEquals(1, PricingManager.minimumCalls(0, 49));
        assertEquals(2, PricingManager.minimumCalls(0, 50));
    }

    @Test void unroundedAllDayPricesAreAcceptedWithoutPrivateInputs() throws Exception {
        Network network = network();
        var rules = new ArrayList<Map<String, Object>>();
        rules.add(Map.of("link_id", "road", "start", 0, "end", 108000, "amount", .123456789));
        var users = new ArrayList<String>();
        try (var output = new OutputWriter(directory.resolve("manager"))) {
            var manager = new PricingManager(network, 108000, environment(network), (role, system, user) -> {
                users.add(user); assertEquals("manager", role);
                assertTrue(system.contains("single objective"));
                return response(Json.write(Map.of("rules", rules, "memory", "Public congestion observations only")));
            }, output, new LlmRequestBudget(3), 3, Map.of());
            var dirty = new LinkedHashMap<>(linkHour());
            dirty.put("personId", "PRIVATE_PERSON"); dirty.put("memory", "PRIVATE_MEMORY"); dirty.put("profile", "PRIVATE_PROFILE");
            manager.observe(19, List.of(dirty), initial());
            var result = manager.update(20, 0, initial());
            assertTrue(result.accepted()); assertEquals(1, result.policy().rules().size());
            assertEquals(.123456789, result.policy().amountAt(Id.createLinkId("road"), 100));
            var context = Json.readTree(users.getFirst());
            assertEquals(19, context.get("observationsThroughDay").asInt());
            assertEquals(network.getLinks().size(), context.get("network").size());
            for (String privateValue : List.of("PRIVATE_PERSON", "PRIVATE_MEMORY", "PRIVATE_PROFILE")) assertFalse(users.getFirst().contains(privateValue));
            assertFalse(users.getFirst().contains("personAttributes")); assertFalse(users.getFirst().contains("routeUsage"));
        }
    }

    @Test void illegalRulesRetainPolicyAndMemoryWhileFutureTrafficAndBudgetAreRejected() throws Exception {
        var replies = new ArrayDeque<>(List.of(
                "{\"rules\":[{\"link_id\":\"road\",\"start\":0,\"end\":108000,\"amount\":0.123}],\"memory\":\"accepted notes\"}",
                "{\"rules\":[{\"link_id\":\"missing\",\"start\":0,\"end\":108000,\"amount\":1}],\"memory\":\"rejected notes\"}",
                "{\"rules\":[{\"link_id\":\"road\",\"start\":0,\"end\":108001,\"amount\":-1}],\"memory\":\"rejected notes\"}"));
        try (var output = new OutputWriter(directory.resolve("repairs"))) {
            var budget = new LlmRequestBudget(3);
            var network = network();
            var manager = new PricingManager(network, 108000, environment(network), (r,s,u) -> response(replies.remove()), output, budget, 2, Map.of());
            manager.observe(19, List.of(linkHour()), initial());
            var accepted = manager.update(20, 0, initial());
            var current = new TollSystem.State(accepted.policy(), "pricing-v1-it20", 1);
            manager.observe(49, List.of(linkHour()), current);
            var rejected = manager.update(50, 0, current);
            assertFalse(rejected.accepted()); assertSame(current.policy(), rejected.policy());
            assertEquals(.123, rejected.policy().amountAt(Id.createLinkId("road"), 5));
            assertEquals("", manager.context(51, 0, current).get("managerMemory"));
            assertEquals(3, budget.attemptedCalls());
            assertThrows(LlmException.class, () -> manager.update(80, 0, current));
            manager.observe(51, List.of(linkHour()), current);
            assertThrows(IllegalArgumentException.class, () -> manager.context(51, 0, current));
            output.flush(); assertTrue(Files.exists(directory.resolve("repairs/manager-fallbacks.jsonl")));
        }
        var overlap = new TollPolicy(List.of(new TollPolicy.TollRule(Id.createLinkId("road"), 0, 10, 1),
                new TollPolicy.TollRule(Id.createLinkId("road"), 5, 20, 1)), 20);
        assertFalse(overlap.validate(network(), 108000).isEmpty());
    }

    @Test void eachTraversalBillsOnceWithLeftClosedRightOpenWindowsAndActualMoneyEvents() throws Exception {
        var events = EventsUtils.createEventsManager(); var money = new ArrayList<PersonMoneyEvent>();
        events.addHandler((BasicEventHandler) e -> { if (e instanceof PersonMoneyEvent m) money.add(m); });
        var receipts = new ArrayList<TollSystem.Receipt>();
        var system = new TollSystem(network(), events, (p,r) -> receipts.add(r));
        try (var output = new OutputWriter(directory.resolve("billing"))) {
            system.setOutput(output); system.reset(20);
            system.setPolicy(new TollPolicy(List.of(new TollPolicy.TollRule(Id.createLinkId("road"), 10, 20, 2.125)), 20), 1);
            Id<Person> p = Id.createPersonId("driver"); Id<Vehicle> v = Id.createVehicleId("car"); Id<Link> road = Id.createLinkId("road");
            system.handleEvent(new VehicleEntersTrafficEvent(10, p, road, v, "car", .5));
            system.handleEvent(new VehicleEntersTrafficEvent(10, p, road, v, "car", .5));
            system.handleEvent(new LinkEnterEvent(10, v, road));
            assertEquals(1, money.size(), "Origin entry and duplicate notifications must be billed once");
            system.handleEvent(new LinkLeaveEvent(11, v, road));
            system.handleEvent(new LinkEnterEvent(12, v, road));
            system.handleEvent(new LinkEnterEvent(12, v, road));
            system.handleEvent(new LinkLeaveEvent(13, v, road));
            system.handleEvent(new LinkEnterEvent(20, v, road));
            assertEquals(2, money.size()); assertEquals(2, receipts.size());
            assertEquals(-2.125, money.getFirst().getAmount()); assertEquals(TollSystem.PURPOSE, money.getFirst().getPurpose());
            assertEquals("pricing-v1-it20", receipts.getFirst().policyId());
            assertEquals(4.25, ((Number) system.summary().get("totalPaid")).doubleValue());
            system.handleEvent(new VehicleLeavesTrafficEvent(21, p, road, v, "car", 1));
            system.handleEvent(new LinkEnterEvent(22, v, road)); assertEquals(2, money.size());
            system.reset(21); assertEquals(0, ((Number) system.summary().get("totalPaid")).doubleValue());
            assertEquals(1, system.state().version(), "Daily reset must retain the active policy");
        }
    }

    @Test void nativeRoutingUsesPublicTollsAndManagerCallsAreIncludedInPreflightBudget() throws Exception {
        var config = ConfigUtils.createConfig(); var network = network();
        var tolls = new TollSystem(network, EventsUtils.createEventsManager(), null);
        var disutility = new TollDisutilityFactory(config, tolls).createTravelDisutility((l,t,p,v) -> l.getLength() / l.getFreespeed());
        var person = org.matsim.core.population.PopulationUtils.getFactory().createPerson(Id.createPersonId("native"));
        var link = network.getLinks().get(Id.createLinkId("road"));
        double free = disutility.getLinkTravelDisutility(link, 100, person, null);
        tolls.setPolicy(new TollPolicy(List.of(new TollPolicy.TollRule(link.getId(), 0, 108000, 12.3456)), 20), 1);
        assertEquals(12.3456 * config.scoring().getMarginalUtilityOfMoney(),
                disutility.getLinkTravelDisutility(link, 100, person, null) - free, 1e-9);
        Path file = writeScenario(); var settings = new AgenticMobilityRunner(); settings.llmConfig.apiKey = "offline-test-placeholder";
        var calls = new AtomicInteger(); settings.clientFactory = (c,u) -> (r,s,p) -> { calls.incrementAndGet(); return response("{}"); };
        var error = new java.io.StringWriter();
        int code = new CommandLine(settings).setErr(new java.io.PrintWriter(error)).execute("--config", file.toString(), "--manager", "--days", "51",
                "--max-requests", "1", "--llm-agents", "0", "--output", directory.resolve("budget-rejected").toString());
        assertEquals(1, code); assertTrue(error.toString().contains("Minimum LLM calls 7")); assertEquals(0, calls.get());
        var validation = new AgenticMobilityRunner(); validation.llmConfig.apiKey = null; validation.clientFactory = settings.clientFactory;
        Path validationOut = directory.resolve("validation");
        assertEquals(0, new CommandLine(validation).execute("--config", file.toString(), "--manager", "--days", "51", "--validate-only",
                "--llm-agents", "0", "--output", validationOut.toString()));
        assertEquals(0, calls.get());
        assertTrue(Json.readTree(Files.readString(validationOut.resolve("agentic/manifest.json"))).get("managerEnabled").asBoolean());
        assertTrue(Files.exists(validationOut.resolve("agentic/manager/manager-public-environment.json")));
    }

    @Test void hybridRunsFiftyTwoDaysWithPricingAndPersonalPaymentFeedbackWithoutExternalApi() throws Exception {
        Path config = writeScenario(); Path out = directory.resolve("integration");
        var settings = new AgenticMobilityRunner(); settings.llmConfig.apiKey = "offline-test-placeholder";
        var managerCalls = new AtomicInteger(); var travelerCalls = new AtomicInteger(); var memoryCalls = new AtomicInteger();
        settings.clientFactory = (c, usage) -> (role, system, user) -> {
            if (role.equals("manager")) {
                int call = managerCalls.incrementAndGet();
                assertFalse(user.contains("private-profile-marker")); assertFalse(user.contains("private-memory-marker"));
                var input = Json.readTree(user);
                assertTrue(input.has("simulationEndSeconds"));
                assertTrue(input.has("publicEnvironment")); assertTrue(input.has("roadCorridors"));
                assertTrue(input.has("policyFeedback"));
                assertEquals("combined", input.get("managerFeedbackMode").asText());
                assertEquals(call == 1 ? 20 : 50, input.get("policyFeedback").get("observedDays").asInt());
                return response("{\"rules\":[{\"link_id\":\"road\",\"start\":0,\"end\":108000,\"amount\":" + (call == 1 ? "2.125" : "3.375")
                        + "}],\"memory\":\"Only public traffic feedback\"}");
            }
            if(role.equals("manager-memory")) return response("{\"memory\":\"Observe public traffic and retain uncertainty.\"}");
            if (role.equals("traveler_memory")) {
                memoryCalls.incrementAndGet();
                if (user.contains("SIMULATION DAY 20")) {
                    int tollCol = JointChoiceTestSupport.tableColumnIndex(user, "RECENT ACTUAL EXPERIENCES", "congestionTollPaid");
                    assertEquals(2.13, JointChoiceTestSupport.tableRows(user, "RECENT ACTUAL EXPERIENCES").getLast().get(tollCol).asDouble(), 1e-9);
                }
                return response("{\"memory\":\"private-memory-marker\"}");
            }
            travelerCalls.incrementAndGet();
            if (user.contains("SIMULATION DAY 21")) {
                int tollCol = JointChoiceTestSupport.tableColumnIndex(user, "YOUR MOST RECENT PERSONAL EXPERIENCES", "congestionTollPaid");
                assertEquals(2.13,
                        JointChoiceTestSupport.tableRows(user, "YOUR MOST RECENT PERSONAL EXPERIENCES").getLast().get(tollCol).asDouble(), 1e-9);
            }
            return response(JointChoiceTestSupport.withDeparture("{\"routeId\":\"c0\",\"reason\":\"Choose my available route\"}", user));
        };
        assertEquals(0, new CommandLine(settings).execute("--config", config.toString(), "--output", out.toString(), 
                "--policy", "llm", "--llm-agents", "all", "--manager", "--manager-reflection-interval", "1", "--days", "52", "--traveler-reflection-interval", "1", "--seed", "4711", "--max-requests", "160"));
        assertEquals(2, managerCalls.get()); assertEquals(52, travelerCalls.get()); assertEquals(52, memoryCalls.get());
        var applications = readLines(out.resolve("agentic/manager/policy-applications.jsonl.gz")).stream().map(Json::readTree).toList();
        for (int day = 0; day < 52; day++) assertEquals(day < 20 ? 0 : day < 50 ? 1 : 2, applications.get(day).get("policyVersion").asInt());
        var experienceRows = readLines(out.resolve("agentic/traveler/experiences.jsonl.gz")).stream().map(Json::readTree).toList();
        assertEquals(52, experienceRows.size());
        for (int day = 0; day < 52; day++) {
            var row = experienceRows.get(day); assertTrue(row.get("completedCar").asBoolean());
            assertEquals(day < 20 ? 0 : day < 50 ? 2.125 : 3.375, row.get("experience").get("tollPaid").asDouble());
        }
        var contexts = readLines(out.resolve("agentic/traveler/decision-contexts.jsonl.gz")).stream().map(Json::readTree).toList();
        assertEquals(2.125, contexts.get(20).get("candidates").get(0).get("estimatedToll").asDouble());
        assertEquals(2.125, contexts.get(21).get("history").get(contexts.get(21).get("history").size() - 1).get("tollPaid").asDouble());
        var usage = Json.readTree(Files.readString(out.resolve("agentic/api-usage.json")));
        assertEquals(158, usage.get("attemptedTotalCalls").asInt()); assertEquals(54, usage.get("attemptedManagerCalls").asInt());
        var manifest = Json.readTree(Files.readString(out.resolve("agentic/manifest.json")));
        assertTrue(manifest.get("managerEnabled").asBoolean()); assertEquals(2, manifest.get("minimumManagerCalls").asInt());
        assertEquals("combined", manifest.get("managerContext").get("feedbackMode").asText());
        assertEquals(PricingManager.VERSION, manifest.get("managerContext").get("templateVersion").asText());
        var managerContexts = readLines(out.resolve("agentic/manager/manager-contexts.jsonl.gz")).stream().map(Json::readTree).toList();
        assertEquals(20, managerContexts.get(0).get("policyFeedback").get("freePeriodReference").get("observedDays").asInt());
        assertEquals(2, managerContexts.get(1).get("policyFeedback").get("policyPeriods").size());
        assertEquals(30, managerContexts.get(1).get("policyFeedback").get("policyPeriods").get(1).get("observations").get("observedDays").asInt());
        var evaluations = readLines(out.resolve("agentic/manager/manager-policy-evaluations.jsonl.gz")).stream().map(Json::readTree).toList();
        assertEquals(3, evaluations.size());
        assertEquals(2, evaluations.getLast().get("feedback").get("policyPeriods").get(2).get("observations").get("observedDays").asInt());
        assertEquals(32, readLines(out.resolve("agentic/manager/toll-payments.jsonl.gz")).size());
        assertEquals(3, readLines(out.resolve("agentic/manager/policies.jsonl.gz")).size());
    }

    @Test void sevenDayPoliciesAndDailyMemoryFollowSeparateSchedules() throws Exception {
        Path config = writeScenario(), out = directory.resolve("seven-day-integration");
        var settings = new AgenticMobilityRunner(); settings.llmConfig.apiKey = "offline-test-placeholder";
        var policyCalls = new AtomicInteger(); var memoryCalls = new AtomicInteger();
        settings.clientFactory = (c,usage) -> (role,system,user) -> {
            if (role.equals("manager-memory")) {
                memoryCalls.incrementAndGet(); return response("{\"memory\":\"Observe rerouting until iteration 27\"}");
            }
            assertEquals("manager",role);
            int call = policyCalls.incrementAndGet(); var input = Json.readTree(user);
            assertEquals(call==1?19:26,input.at("/managerMemoryMetadata/writtenAtDay").asInt());
            assertEquals(call == 1 ? 20 : 27,input.get("day").asInt());
            assertEquals(7,input.get("executionSchedule").get("updateIntervalDays").asInt());
            if (call == 1) assertEquals(27,input.get("executionSchedule").get("nextScheduledUpdateDay").asInt());
            else assertTrue(input.get("executionSchedule").get("nextScheduledUpdateDay").isNull());
            var rules = call == 1 ? List.of(Map.of("link_id","road","start",0,"end",108000,"amount",1.25)) : List.of();
            return response(Json.write(Map.of("rules",rules,"decision",ManagerTestResponses.decision(call == 1 ? "test" : "remove"),
                    "memory",call == 1 ? "word ".repeat(1001) : "Prices removed after review")));
        };
        assertEquals(0,new CommandLine(settings).execute("--config",config.toString(),"--output",out.toString(),"--manager",
                "--manager-update-interval","7","--manager-reflection-interval","1","--days","29","--llm-agents","0","--max-requests","31"));
        assertEquals(2,policyCalls.get()); assertEquals(29,memoryCalls.get());
        var manifest=Json.readTree(Files.readString(out.resolve("agentic/manifest.json")));
        assertEquals(2,manifest.get("minimumManagerCalls").asInt()); assertEquals(29,manifest.get("minimumManagerMemoryCalls").asInt()); assertEquals(7,manifest.get("pricing").get("updateIntervalDays").asInt());
        var applications=readLines(out.resolve("agentic/manager/policy-applications.jsonl.gz")).stream().map(Json::readTree).toList();
        for (int day=0;day<29;day++) {
            assertEquals(day<20 ? 0 : day<27 ? 1 : 2,applications.get(day).get("policyVersion").asInt());
            assertEquals(day==20 || day==27,applications.get(day).get("scheduledUpdate").asBoolean());
        }
        var experiences=readLines(out.resolve("agentic/traveler/experiences.jsonl.gz")).stream().map(Json::readTree).toList();
        for (int day=0;day<29;day++) assertEquals(day>=20 && day<27 ? 1.25 : 0,experiences.get(day).get("experience").get("tollPaid").asDouble());
        var accepted=readLines(out.resolve("agentic/manager/manager-decisions.jsonl.gz")).stream().map(Json::readTree).toList();
        assertEquals(2,accepted.size()); assertEquals("unchanged_until_day_end",accepted.getFirst().get("memoryStatus").asText());
        assertTrue(accepted.getFirst().get("pricingChanged").asBoolean()); assertTrue(accepted.getLast().get("pricingChanged").asBoolean());
        assertEquals(7,readLines(out.resolve("agentic/manager/toll-payments.jsonl.gz")).size());
        assertEquals(31,Json.readTree(Files.readString(out.resolve("agentic/api-usage.json"))).get("attemptedManagerCalls").asInt());
    }

    private Scenario configuredScenario() {
        var config = ConfigUtils.createConfig(); config.qsim().setEndTime(108000); config.global().setNumberOfThreads(1);
        config.qsim().setNumberOfThreads(1); config.routing().setAccessEgressType(org.matsim.core.config.groups.RoutingConfigGroup.AccessEgressType.none);
        config.scoring().addActivityParams(new org.matsim.core.config.groups.ScoringConfigGroup.ActivityParams("home").setTypicalDuration(12 * 3600));
        config.scoring().addActivityParams(new org.matsim.core.config.groups.ScoringConfigGroup.ActivityParams("work").setTypicalDuration(8 * 3600));
        config.replanning().setMaxAgentPlanMemorySize(6);
        config.replanning().addStrategySettings(new org.matsim.core.config.groups.ReplanningConfigGroup.StrategySettings().setStrategyName("ReRoute").setWeight(.1));
        config.replanning().addStrategySettings(new org.matsim.core.config.groups.ReplanningConfigGroup.StrategySettings().setStrategyName("ChangeExpBeta").setWeight(.9));
        config.controller().setWriteEventsInterval(0); config.controller().setWritePlansInterval(0);
        config.network().setInputFile(directory.resolve("network.xml").toString());
        config.plans().setInputFile(directory.resolve("population.xml").toString());
        config.facilities().setInputFile(directory.resolve("facilities.xml").toString());
        var scenario = ScenarioUtils.createScenario(config); var network = scenario.getNetwork();
        var source = network(); source.getNodes().values().forEach(network::addNode); source.getLinks().values().forEach(network::addLink);
        var factory = scenario.getPopulation().getFactory(); var person = factory.createPerson(Id.createPersonId("traveler"));
        person.getAttributes().putAttribute("preferences", "private-profile-marker"); var plan = factory.createPlan();
        var home = factory.createActivityFromLinkId("home", Id.createLinkId("home")); home.setEndTime(25200); plan.addActivity(home);
        plan.addLeg(factory.createLeg("car")); var work = factory.createActivityFromLinkId("work", Id.createLinkId("work"));
        work.setStartTime(25300); plan.addActivity(work);
        person.addPlan(plan); scenario.getPopulation().addPerson(person);
        return scenario;
    }
    Path writeScenario() {
        var scenario=configuredScenario();var config=scenario.getConfig();
        Path net = directory.resolve("network.xml"), pop = directory.resolve("population.xml"), cfg = directory.resolve("config.xml"), facilities = directory.resolve("facilities.xml");
        var network=scenario.getNetwork();
        new NetworkWriter(network).write(net.toString()); new PopulationWriter(scenario.getPopulation()).write(pop.toString());
        new org.matsim.facilities.FacilitiesWriter(scenario.getActivityFacilities()).write(facilities.toString());
        new ConfigWriter(config).write(cfg.toString()); return cfg;
    }
    static Network network() {
        var n = NetworkUtils.createNetwork(); var f = n.getFactory();
        for (int i = 0; i < 4; i++) n.addNode(f.createNode(Id.createNodeId(i), new Coord(i * 100, 0)));
        String[] names = {"home", "road", "work"};
        for (int i = 0; i < 3; i++) {
            var l = f.createLink(Id.createLinkId(names[i]), n.getNodes().get(Id.createNodeId(i)), n.getNodes().get(Id.createNodeId(i + 1)));
            l.setLength(100); l.setFreespeed(10); l.setCapacity(1000); l.setNumberOfLanes(1); l.setAllowedModes(Set.of("car")); n.addLink(l);
        }
        var back = f.createLink(Id.createLinkId("return"), n.getNodes().get(Id.createNodeId(3)), n.getNodes().get(Id.createNodeId(0)));
        back.setLength(300); back.setFreespeed(10); back.setCapacity(1000); back.setNumberOfLanes(1); back.setAllowedModes(Set.of("car")); n.addLink(back);
        return n;
    }
    private static Map<String, Object> linkHour() {
        var row = new LinkedHashMap<String, Object>(); row.put("link_id", "road"); row.put("start", 25200); row.put("end", 28800);
        row.put("entered", 10); row.put("completed", 8); row.put("aborted", 1); row.put("unfinished", 1); row.put("partial", 0);
        row.put("total_travel_time", 800); row.put("total_delay", 720); return row;
    }
    private static LlmResponse response(String content) { return new LlmResponse(ManagerTestResponses.withDecision(content), 0, 0, 0, 0); }
    private static ManagerEnvironment environment(Network network) {
        return new ManagerEnvironment(network, ConfigUtils.createConfig(), 1, 1, true, "hybrid", 0,
                Map.of("scope", "controlled", "persons", 0, "informedPersons", 0, "uninformedPersons", 0, "tollHistoryBinSeconds", 3600));
    }
    private static TollSystem.State initial() { return new TollSystem.State(TollPolicy.empty(-1), "no-toll", 0); }
}
