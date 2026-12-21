package org.matsim.agentic;

import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.population.*;
import org.matsim.core.controler.events.*;
import org.matsim.core.controler.listener.*;
import org.matsim.core.population.routes.NetworkRoute;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

final class DailySimulationLoop implements StartupListener, IterationStartsListener, ReplanningListener, BeforeMobsimListener, AfterMobsimListener,
        IterationEndsListener, ShutdownListener, AutoCloseable {
    static final long PROGRESS_WRITE_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(5);
    private final Scenario scenario;
    private final AgenticMobilityRunner settings;
    private final TravelerCohort cohort;
    private TravelerDecisionPolicy policy;
    private final LlmUsageTracker usage;
    private final LlmRequestBudget budget;
    private TravelerMemoryReflector memoryUpdater;
    private PythonTravelerBridge pythonBridge;
    private PricingManager manager;
    private final TollSystem tolls;
    private ExecutorService pool;
    private ScheduledExecutorService managerReflectionPool;
    private HttpClient sharedHttpClient;
    private final TrafficObservations observations;
    private final Map<String, Object> manifest;
    private OutputWriter output;
    private int daysCompleted;
    private boolean tripPanelHeaderWritten;
    private long totalPersonalTollObservations;
    private long lastProgressWriteNanos = Long.MIN_VALUE;
    private boolean prepared;
    private int preparedDay = -1;

    DailySimulationLoop(Scenario scenario, AgenticMobilityRunner settings, TravelerCohort cohort,
                TravelerDecisionPolicy policy, TrafficObservations observations,
                Map<String, Object> manifest) {
        this(scenario, settings, cohort, policy, observations, manifest, null);
    }

    DailySimulationLoop(Scenario scenario, AgenticMobilityRunner settings, TravelerCohort cohort,
                TravelerDecisionPolicy policy, TrafficObservations observations,
                Map<String, Object> manifest, TollSystem tolls) {
        this.scenario = scenario; this.settings = settings; this.cohort = cohort; this.policy = policy;
        this.tolls = tolls;
        if (cohort.information == null) cohort.configureInformation(cohort.controlledPersons, settings.informedShare,
                settings.informationSeed == null ? scenario.getConfig().global().getRandomSeed() : settings.informationSeed,
                settings.tollHistoryBinSeconds);
        if (tolls != null) tolls.setInformation(cohort.information);
        this.observations = observations;
        this.manifest = new LinkedHashMap<>(manifest);
        if (settings.historicalEta()) observations.navigation = new HistoricalNavigationEta(scenario.getNetwork(),
                scenario.getConfig().qsim().getEndTime().seconds(), settings.etaWindowDays, settings.etaBinSeconds, settings.etaMinSamples,
                settings.etaDecay, settings.etaWeighting.equals("equal-day"));
        usage = new LlmUsageTracker(settings.maxRequests);
        budget = new LlmRequestBudget(settings.maxRequests);
    }

    @Override public void notifyStartup(StartupEvent event) {
        try { output = OutputWriter.groupedArchive(Path.of(scenario.getConfig().controller().getOutputDirectory(), OutputWriter.ARCHIVE_DIR)); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
        if (settings.pythonAgentUrl != null) {
            pythonBridge = new PythonTravelerBridge(settings.pythonAgentUrl, settings.timeoutSeconds, settings.llmConfig.reasonMaxChars,
                    new TravelerPromptRenderer(settings.departureOrder, settings.departureOrderSeed));
            var service = pythonBridge.describe();
            String expected = switch (settings.pythonBackend) {
                case "baseline" -> "first_legal_action_baseline";
                case "v9" -> "v9_java_renderer";
                case "concordia" -> settings.pythonEmbedding.equals("semantic")
                        ? "concordia-2.2.0-basic-semantic-minilm-v1" : "concordia-2.2.0-basic-token-hash-256-v1";
                default -> throw new IllegalStateException("Unknown Python backend");
            };
            if (!expected.equals(service.path("backend").asText())) throw new IllegalStateException("Python backend does not match --python-backend");
            if (!service.path("model_request_limit").isIntegralNumber()) throw new IllegalStateException("Python service did not report its model budget");
            int remoteLimit = service.path("model_request_limit").asInt();
            if (!settings.pythonBackend.equals("baseline") && settings.maxRequests > 0 && (remoteLimit == 0 || remoteLimit > settings.maxRequests))
                throw new IllegalStateException("Python --max-model-requests must be positive and no larger than Java --max-requests");
            for (String key : List.of("personalMemory", "selfWrittenMemoryEnabled", "memoryTemplate", "memoryTargetChars",
                    "memoryDistortionPolicy", "memoryReflectionInputs", "memoryReflectionExperienceLimit", "memoryFailurePolicy",
                    "memoryRouteReferenceGuard", "travelerOutputAttempts", "llmCallsPerControlledTripDay", "promptTemplate",
                    "outputContractVersion", "outputValidation", "llmSettings", "memoryModelSettings", "memoryMaxChars",
                    "dayToDayDesignReference", "memoryRetention", "memoryUpdateTiming", "initialMemory", "designChanges",
                    "singleCandidateTreatment", "promptEncoding")) manifest.remove(key);
            manifest.put("pythonAgentConfiguration", service);
            manifest.put("memoryMode", "Python backend: " + expected);
            manifest.put("personalMemory", "Python backend state from traveler-visible observations; Java factual records are analysis data");
            manifest.put("memoryRetention", "Python backend retains its own state; Java factual archive is separate");
            manifest.put("designChanges", "Native MATSim replanning followed by Python proposals, Java validation, QSim, and post-QSim feedback");
            manifest.put("singleCandidateTreatment", "Keep traffic and backend decisions; only the sole route is legal");
            if (settings.pythonBackend.equals("v9")) manifest.put("pythonV9MemoryMaxChars", settings.memoryMaxChars);
            manifest.put("baselineObjective", "Python traveler backend proposes actions; Java validates and executes them");
            manifest.put("pythonAgentRunId", pythonBridge.runId());
            manifest.put("travelerBackend", "python-http");
            manifest.put("apiCallsScope", "Java-side calls only; Python model calls are recorded in Python request responses");
        }
        writePreparation(output, cohort, manifest);
        if (settings.policyName.equals("mnl") && policy == null && !cohort.controlledPersons.isEmpty()) {
            long choiceSeed = settings.mnlChoiceSeed == null ? scenario.getConfig().global().getRandomSeed() : settings.mnlChoiceSeed;
            output.writeDoc("baseline-parameters.json", settings.mnlParameters.report(choiceSeed, settings.historyDays));
            policy = new MnlTravelerPolicy(settings.mnlParameters, choiceSeed, settings.historyDays, output);
        }
        if (tolls != null) {
            tolls.setOutput(settings.pricingEnabled() ? output : null);
            tolls.setRecordTollObservations(settings.pricingEnabled());
            if (settings.pricingEnabled()) output.appendLine("policies.jsonl", tolls.state().toJson());
        }
        if (settings.fixedTollsEnabled()) output.writeDoc("fixed-toll-policy.json", settings.fixedTollPolicy.inputJson());
        if (settings.managerEnabled) {
            if (tolls == null) throw new IllegalStateException("Manager pricing needs a registered toll event handler");
            var managerConfig = settings.managerModelConfig(settings.managerMaxOutputTokens);
            var environment = ManagerEnvironment.from(scenario, settings, manifest);
            var publicEnvironment=new LinkedHashMap<>(environment.context(scenario.getConfig().controller().getFirstIteration(), tolls.state().policy()));
            publicEnvironment.put("pricingControls",ManagerPolicyRules.context(scenario.getConfig().qsim().getEndTime().seconds()));
            output.writeDoc("manager-public-environment.json",publicEnvironment);
            manager = new PricingManager(scenario.getNetwork(), scenario.getConfig().qsim().getEndTime().seconds(),
                    environment,
                    createClient(managerConfig), output, budget, settings.repairAttempts, managerConfig.publicModelSettings(),
                    settings.managerUpdateInterval, scenario.getConfig().controller().getLastIteration(),
                    PricingManager.Variant.fromName(settings.managerVariant), settings.managerReflectionInterval);
            var managerMemoryConfig=settings.managerModelConfig(settings.managerMemoryMaxOutputTokens);
            manager.setMemoryClient(createClient(managerMemoryConfig),managerMemoryConfig.publicModelSettings());
        }
        if (settings.policyName.equals("llm") && pythonBridge == null && !cohort.controlledPersons.isEmpty()) {
            if (policy == null) policy = new LlmTravelerPolicy(createClient(settings.llmConfig), output,
                    settings.repairAttempts, settings.llmConfig.reasonMaxChars, settings.llmConfig.publicModelSettings(), budget,
                    new TravelerPromptRenderer(settings.departureOrder, settings.departureOrderSeed));
            if (policy instanceof LlmTravelerPolicy llm) llm.setDeduplicatePromptMetadata(true);
            if (settings.reflects()) {
                var memoryConfig = settings.memoryModelConfig();
                memoryUpdater = new TravelerMemoryReflector(createClient(memoryConfig), output,
                        settings.repairAttempts, settings.memoryMaxChars, memoryConfig.publicModelSettings(), budget);
                memoryUpdater.setMemoryVariant(settings.travelerMemoryVariant);
                memoryUpdater.setReflectionInterval(settings.travelerReflectionInterval);
                memoryUpdater.setDeduplicatePromptMetadata(true);
            }
        }
        if (manager != null || settings.policyName.equals("llm") && !cohort.controlledPersons.isEmpty()) {
            pool = Executors.newFixedThreadPool(settings.concurrency, task -> {
                Thread thread = new Thread(task, "morning-llm"); thread.setDaemon(true); return thread;
            });
        }
        if (manager != null && settings.parallelRoleReflection) managerReflectionPool = Executors.newScheduledThreadPool(2, task -> {
            Thread thread = new Thread(task, "morning-manager-reflection"); thread.setDaemon(true); return thread;
        });
    }

    static void writePreparation(OutputWriter output, TravelerCohort cohort, Map<String, Object> manifest) {
        output.manifest(manifest);
        if (cohort.information != null) cohort.information.assignments().forEach((person, informed) ->
                output.appendLine("information-groups.jsonl", Map.of("personId", person,
                        "informationGroup", informed ? "informed" : "uninformed", "controlled", cohort.controlledPersons.contains(person))));
        Set<String> odWritten = new HashSet<>();
        Set<String> profilesWritten = new HashSet<>();
        for (var member : cohort.members.values()) {
            output.appendLine("cohort.jsonl", member.roster());
            String personId = member.person.getId().toString();
            if (member.profile != null && profilesWritten.add(personId))
                output.appendLine("profiles.jsonl", Map.of("personId", personId, "profile", member.profile));
            var first = member.candidates.getFirst().linkIds();
            String od = first.getFirst() + ">" + first.getLast();
            if (odWritten.add(od)) {
                var diagnostics = cohort.generator.diagnostics(od);
                output.appendLine("candidates.jsonl", Map.of("od", od, "routes", diagnostics.get("routes")));
                output.appendLine("candidate-quality.jsonl", diagnostics);
            }
        }
        output.flush();
    }

    @Override public void notifyIterationStarts(IterationStartsEvent event) {
        int day = event.getIteration(), first = scenario.getConfig().controller().getFirstIteration();
        cohort.information.beginDay(day);
        if (tolls != null) {
            tolls.reset(day);
            boolean scheduled=manager!=null && PricingManager.updateDay(day,first,settings.managerUpdateInterval);
            if (scheduled) {
                var result = LlmDecisionBatch.run(pool,
                        List.<Callable<PricingManager.Result>>of(() -> manager.update(day, first, tolls.state())), List.of("manager"),
                        Duration.ofSeconds(settings.stallSeconds), day, "manager", count -> reportProgress(
                                Map.of("day", day, "phase", "manager", "llm_completed", count, "llm_total", 1,
                                        "daysCompleted", daysCompleted, "apiCalls", usage.requests()), true)).getFirst();
                if (result.accepted()) {
                    tolls.setPolicy(result.policy(), tolls.state().version() + 1);
                    output.appendLine("policies.jsonl", tolls.state().toJson());
                }
            }
            boolean fixedActivation = settings.fixedTollsEnabled() && tolls.state().version() == 0
                    && day >= settings.fixedTollPolicy.policy().day();
            if (fixedActivation) {
                tolls.setPolicy(settings.fixedTollPolicy.policy(), 1);
                output.appendLine("policies.jsonl", tolls.state().toJson());
            }
            boolean fixedWithdrawal = settings.fixedTollWithdrawalDay != null && day == settings.fixedTollWithdrawalDay;
            if (fixedWithdrawal) {
                tolls.setPolicy(TollPolicy.empty(day), tolls.state().version() + 1);
                output.appendLine("policies.jsonl", tolls.state().toJson());
            }
            var policyAudit = new LinkedHashMap<String, Object>(Map.of("day", day, "simulationDay", day - first + 1,
                    "policyId", tolls.state().policyId(), "policyVersion", tolls.state().version(),
                    "policyFingerprint", tolls.state().policy().fingerprint(),
                    "effectiveFromDay", tolls.state().policy().day(), "pricingMode", settings.pricingMode(),
                    "fixedPolicyActivatedToday", settings.fixedTollsEnabled() && day == settings.fixedTollPolicy.policy().day(),
                    "automaticSafetyWithdrawalToday", false,
                    "scheduledUpdate", scheduled));
            policyAudit.put("fixedPolicyWithdrawnToday", fixedWithdrawal);
            if (settings.pricingEnabled()) {
                output.appendLine("policy-applications.jsonl", policyAudit);
                output.flush();
            }
        }
        // The first iteration has no ReplanningEvent. PrepareForSim has already routed it.
        if (event.getIteration() == scenario.getConfig().controller().getFirstIteration())
            prepareForDay(event.getIteration());
    }

    @Override public void notifyReplanning(ReplanningEvent event) {
        // Native core PlansReplanningImpl runs before ordinary ReplanningListeners.
        // This overlay therefore follows both selection and ReRoute, but precedes
        // the core BeforeMobsim plans dump. Listener priority cannot cross core/ordinary lists.
        prepareForDay(event.getIteration());
    }

    @Override public void notifyBeforeMobsim(BeforeMobsimEvent event) {
        if (!prepared || preparedDay != event.getIteration()) throw new IllegalStateException("Day routes were not prepared");
        // EventsHandling resets observers after replanning; capture the complete planned denominator here.
        observations.carTravel.expectCarLegs(scenario.getPopulation().getPersons().values().stream()
                .map(Person::getSelectedPlan).flatMap(p -> p.getPlanElements().stream())
                .filter(e -> e instanceof Leg leg && leg.getMode().equals("car")).count());
        output.progress(Map.of("day", event.getIteration(), "phase", "mobsim", "daysCompleted", daysCompleted,
                "cohortTrips", cohort.members.size(), "apiCalls", usage.requests()));
        output.flush();
    }

    private void prepareForDay(int day) {
        prepared = false;
        if (observations.navigation != null) observations.navigation.freezeForDay(day);
        if (settings.fixesTimes()) cohort.restorePlannedTimes();
        Map<TravelerCohort.Member, TravelerDecisionPolicy.Context> contexts = new LinkedHashMap<>();
        for (var member : cohort.members.values()) {
            member.memoryVersionUsed = member.memory.summaryVersion();
            member.lastDecisionReason = null;
            member.lastLlmAttempts = null;
            member.lastLlmRepairCount = null;
            member.dayPlanTimeMatchesChoice = null;
            member.dayCompletedRouteMatches = null;
            var trip = member.currentTrip();
            if (!trip.getOriginActivity().getType().equals(member.originPurpose)
                    || !trip.getDestinationActivity().getType().equals(member.destinationPurpose))
                throw new IllegalStateException("Trip purpose changed: " + member.key);
            Leg car = TravelerCohort.carLeg(trip);
            if (!(car.getRoute() instanceof NetworkRoute routed)) throw new IllegalStateException("Car trip not routed: " + member.key);
            member.nonCarSeconds = trip.getLegsOnly().stream().filter(l -> !"car".equals(l.getMode()))
                    .mapToDouble(l -> l.getTravelTime().orElse(0)).sum();
            if (member.controlled) {
                var endpoints = member.candidates.getFirst().linkIds();
                if (!routed.getStartLinkId().equals(endpoints.getFirst()) || !routed.getEndLinkId().equals(endpoints.getLast()))
                    throw new IllegalStateException("Candidate OD differs from routed OD for " + member.key);
                var context = TravelerPromptRenderer.order(context(day, member), settings.candidateOrder, settings.candidateOrderSeed);
                TravelerPromptRenderer.validate(context);
                contexts.put(member, context);
            } else {
                member.routeId = "native";
                member.selectedDeparture = trip.getOriginActivity().getEndTime().seconds();
                member.memory.chose("native");
            }
        }
        var controlled = new ArrayList<>(contexts.keySet());
        List<TravelerDecisionPolicy.Decision> decisions;
        if (pythonBridge != null) {
            decisions = pythonBridge.decide(controlled.stream().map(contexts::get).toList());
        } else if (pool != null) {
            var tasks = controlled.stream().<Callable<TravelerDecisionPolicy.Decision>>map(m -> () -> policy.choose(contexts.get(m))).toList();
            try {
                decisions = LlmDecisionBatch.run(pool, tasks, controlled.stream().map(m -> m.key).toList(),
                        Duration.ofSeconds(settings.stallSeconds), day, "morning_routes", count -> reportProgress(
                                Map.of("day", day, "phase", "llm_decisions", "daysCompleted", daysCompleted,
                                        "llm_completed", count, "llm_total", controlled.size(), "last_progress_at", Instant.now().toString(),
                                        "llm_stall_seconds", settings.stallSeconds, "apiCalls", usage.requests()),
                                count == 0 || count == controlled.size()));
            } catch (RuntimeException failure) {
                output.apiUsage(usageSummary());
                throw failure;
            }
        } else decisions = controlled.stream().map(m -> policy.choose(contexts.get(m))).toList();
        int sampled = 0;
        for (int index = 0; index < controlled.size(); index++) {
            var member = controlled.get(index);
            var trip = member.currentTrip();
            Leg car = TravelerCohort.carLeg(trip);
            NetworkRoute routed = (NetworkRoute) car.getRoute();
            var context = contexts.get(member);
            var decision = TravelerDecisionPolicy.validate(context, decisions.get(index));
            member.lastDecisionReason = decision.reason();
            member.lastLlmAttempts = decision.attempts();
            member.lastLlmRepairCount = decision.repairCount();
            member.selectedDeparture = decision.departureSeconds() == null ? member.plannedDeparture : decision.departureSeconds();
            trip.getOriginActivity().setEndTime(member.selectedDeparture);
            RouteCandidate selected = member.candidates.stream().filter(c -> c.id().equals(decision.routeId())).findFirst().orElseThrow();
            // The controlled choice can replace native time mutation; refresh leg timestamps.
            double legDeparture = member.selectedDeparture;
            for (var leg : trip.getLegsOnly()) {
                leg.setDepartureTime(legDeparture);
                legDeparture += "car".equals(leg.getMode()) ? selected.freeFlowTravelTime() : leg.getTravelTime().orElse(0);
            }
            String nativeFingerprint = fingerprint(routed);
            var ids = selected.linkIds();
            NetworkRoute replacement = scenario.getPopulation().getFactory().getRouteFactories()
                    .createRoute(NetworkRoute.class, ids.getFirst(), ids.getLast());
            replacement.setLinkIds(ids.getFirst(), ids.size() > 2 ? ids.subList(1, ids.size() - 1) : List.of(), ids.getLast());
            replacement.setVehicleId(routed.getVehicleId());
            replacement.setDistance(distance(selected));
            replacement.setTravelTime(selected.freeFlowTravelTime());
            car.setRoute(replacement);
            car.setTravelTime(selected.freeFlowTravelTime());
            member.person.getSelectedPlan().setScore(null); // The modified composite plan has not been scored yet.
            member.routeId = selected.id();
            Map<String, Object> transition = new LinkedHashMap<>();
            var previous = member.memory.recent();
            var last = previous.isEmpty() ? null : previous.getLast();
            boolean compactTransition = true;
            transition.put("day", day); transition.put("tripId", member.key); transition.put("personId", member.person.getId().toString());
            transition.put("previousExperience", compactTransition ? compactExperience(last) : last);
            transition.put("selectedRouteId", selected.id());
            transition.put("selectedDepartureSeconds", member.selectedDeparture);
            if (!compactTransition) transition.put("departureOptions", context.departureOptions());
            transition.put("switchedFromLastChoice", last == null ? null : !last.routeId().equals(selected.id()));
            transition.put("currentForecasts", compactTransition ? compactForecasts(context.candidates()) : context.candidates());
            transition.put("previousForecasts", member.previousContext == null ? null
                    : (compactTransition ? compactForecasts(member.previousContext.candidates()) : member.previousContext.candidates()));
            output.appendLine("choice-transitions.jsonl", transition);
            member.previousContext = context;
            member.memory.chose(selected.id());
            output.appendLine("decisions.jsonl", Map.of("day", day, "tripId", member.key,
                    "routeId", selected.id(), "plannedDepartureSeconds", member.plannedDeparture, "reason", decision.reason(),
                    "selectedDepartureSeconds", member.selectedDeparture,
                    "policy", settings.policyName, "nativeRouteFingerprint", nativeFingerprint,
                    "appliedRouteFingerprint", fingerprint(replacement), "informationGroup", member.informationGroup));
            if (sampled++ < settings.contextSamples) output.appendLine("context-samples.jsonl", context);
        }
        for (var member : cohort.members.values()) {
            Leg car = TravelerCohort.carLeg(member.currentTrip());
            member.timeSwitched = member.previousSelectedDeparture != null && member.previousSelectedDeparture != member.selectedDeparture;
            member.previousSelectedDeparture = member.selectedDeparture;
            NetworkRoute actual = (NetworkRoute) car.getRoute();
            List<org.matsim.api.core.v01.Id<org.matsim.api.core.v01.network.Link>> ids = new ArrayList<>();
            ids.add(actual.getStartLinkId()); ids.addAll(actual.getLinkIds());
            if (!actual.getStartLinkId().equals(actual.getEndLinkId()) || !actual.getLinkIds().isEmpty()) ids.add(actual.getEndLinkId());
            member.actualRouteFreeFlow = ids.stream().skip(1).map(scenario.getNetwork().getLinks()::get)
                    .mapToDouble(MatsimOdCandidates::freeFlow).sum();
            member.actualRouteDistance = ids.stream().skip(1).map(scenario.getNetwork().getLinks()::get)
                    .mapToDouble(org.matsim.api.core.v01.network.Link::getLength).sum();
            String fingerprint = ids.toString();
            member.switched = member.previousFingerprint != null && !member.previousFingerprint.equals(fingerprint);
            member.previousFingerprint = fingerprint;
        }
        // Reset the event buffers, not the already frozen public navigation view.
        observations.reset(day);
        reportProgress(Map.of("day", day, "phase", "routes_prepared", "daysCompleted", daysCompleted,
                "cohortTrips", cohort.members.size(), "apiCalls", usage.requests()), true);
        output.flush();
        prepared = true;
        preparedDay = day;
    }

    static String fingerprint(NetworkRoute route) {
        var ids = new ArrayList<>(); ids.add(route.getStartLinkId()); ids.addAll(route.getLinkIds());
        if (!route.getStartLinkId().equals(route.getEndLinkId()) || !route.getLinkIds().isEmpty()) ids.add(route.getEndLinkId());
        return ids.toString();
    }

    private TravelerDecisionPolicy.Context context(int day, TravelerCohort.Member member) {
        var options = optionsForDeparture(day, member, member.plannedDeparture);
        var departures = settings.jointTravelerContext() ? member.departureOptions.stream()
                .map(t -> new TravelerDecisionPolicy.DepartureOption(t, optionsForDeparture(day, member, t))).toList()
                : List.<TravelerDecisionPolicy.DepartureOption>of();
        if (observations.navigation != null && settings.etaFifoClamp && !departures.isEmpty()) {
            departures = clampDepartureOptionsFifo(departures);
            options = departures.stream().filter(d -> d.departureSeconds() == member.plannedDeparture)
                    .findFirst().orElseThrow().routes();
            for (var departure : departures) for (var option : departure.routes()) {
                var eta = option.navigationEta();
                if (eta.fifoAdjustmentSeconds() > 0) output.appendLine("navigation-fifo-adjustments.jsonl", Map.of(
                        "day", day, "tripId", member.key, "routeId", option.routeId(),
                        "departureSeconds", departure.departureSeconds(), "rawDoorSeconds", eta.rawDoorSeconds(),
                        "rawArrivalSeconds", departure.departureSeconds() + eta.rawDoorSeconds(),
                        "adjustedArrivalSeconds", option.expectedArrivalSeconds(), "adjustmentSeconds", eta.fifoAdjustmentSeconds()));
            }
        }
        Map<String, Object> schedule = new LinkedHashMap<>(Map.of("activities", member.originalSchedule,
                "deadlineIsHardConstraint", false,
                "personalPreferencesSource", member.profile == null ? "input attributes only" : "input attributes plus fixed synthetic legacy profile; no numeric tolerance/value-of-time inferred",
                "costUnits", "scenario monetary units, not an asserted real-world currency"));
        if (settings.historicalEta()) {
            if (settings.travelerScheduleGuidance.equals("friction"))
                schedule.put(TravelerPromptRenderer.SCHEDULE_GUIDANCE, settings.travelerScheduleGuidance);
            var activity = scenario.getConfig().scoring().getActivityParams(member.destinationPurpose);
            var opening = activity == null ? null : activity.getOpeningTime();
            schedule.put(TravelerPromptRenderer.DESTINATION_OPENING, opening == null || opening.isUndefined() ? null : opening.seconds());
            schedule.put(TravelerPromptRenderer.SHARED_TOLL_OBSERVATIONS, true);
            if (settings.compactPromptTables) schedule.put(TravelerPromptRenderer.COMPACT_TABLES, true);
        }
        if (settings.policyName.equals("llm") && !settings.reflects()) {
            schedule.put(TravelerPromptRenderer.SELF_WRITTEN_MEMORY_DISABLED, true);
        }
        return new TravelerDecisionPolicy.Context(day, member.key, member.person.getId().toString(), member.originPurpose,
                member.destinationPurpose, member.plannedDeparture, member.deadline, member.originalAttributes,
                Collections.unmodifiableMap(schedule),
                options, settings.reflects()
                        ? TravelerPromptRenderer.decisionFacts(member.memory, day, settings.historyDays, settings.travelerReflectionInterval)
                        : TravelerPromptRenderer.recentFacts(member.memory.recent(),day,false,settings.historyDays), member.profile, member.memory.summary(), member.memory.summaryDay(),
                settings.jointTravelerContext() ? cohort.information.visibleForLlm(member.person.getId().toString(), day, tolls, settings.historicalEta())
                        : cohort.information.visible(member.person.getId().toString(), day), departures,
                settings.travelerMemoryVariant.equals("ledger") ? TravelerFactLedger.build(member.memory.all(), day-1) : null);
    }

    static List<TravelerDecisionPolicy.DepartureOption> clampDepartureOptionsFifo(
            List<TravelerDecisionPolicy.DepartureOption> departures) {
        var latestArrival = new HashMap<List<String>, Double>();
        var adjusted = new ArrayList<TravelerDecisionPolicy.DepartureOption>(departures.size());
        for (var departure : departures.stream().sorted(Comparator.comparingDouble(
                TravelerDecisionPolicy.DepartureOption::departureSeconds)).toList()) {
            var routes = new ArrayList<TravelerDecisionPolicy.Option>();
            for (var option : departure.routes()) {
                double arrival = latestArrival.merge(option.links(), option.expectedArrivalSeconds(), Math::max);
                double delta = arrival - option.expectedArrivalSeconds();
                var eta = option.navigationEta();
                routes.add(delta <= 1e-8 || eta == null ? option : new TravelerDecisionPolicy.Option(
                        option.routeId(), option.links(), option.expectedCarSeconds(), arrival, option.distanceMeters(),
                        option.estimatedMonetaryCost(), option.estimateSource(), option.experiencedCount(), option.chosenCount(),
                        option.forecastObservedDay(), option.lastPersonalExperienceDay(), option.estimatedToll(),
                        option.tollPolicyId(), option.tollPolicyVersion(), option.pricingKnowledge(), eta.withFifoAdjustment(delta)));
            }
            adjusted.add(new TravelerDecisionPolicy.DepartureOption(departure.departureSeconds(), List.copyOf(routes)));
        }
        return List.copyOf(adjusted);
    }

    private List<TravelerDecisionPolicy.Option> optionsForDeparture(int day, TravelerCohort.Member member, double departure) {
        var trip = member.currentTrip();
        double accessSeconds = 0;
        for (Leg leg : trip.getLegsOnly()) {
            if ("car".equals(leg.getMode())) break;
            accessSeconds += leg.getTravelTime().orElse(0);
        }
        double carDeparture = departure + accessSeconds;
        List<TravelerDecisionPolicy.Option> options = new ArrayList<>();
        double monetaryRate = scenario.getConfig().scoring().getModes().get("car").getMonetaryDistanceRate();
        for (var candidate : member.candidates) {
            var remembered = member.memory.route(candidate.id());
            double time = carDeparture;
            var entryTimes = new ArrayList<Double>(); entryTimes.add(time);
            for (var id : candidate.linkIds().subList(1, candidate.linkIds().size())) {
                var link = scenario.getNetwork().getLinks().get(id);
                entryTimes.add(time);
                time += MatsimOdCandidates.freeFlow(link);
            }
            double estimate = time - carDeparture;
            var navigation = observations.navigation == null ? null
                    : observations.navigation.estimate(day, candidate.linkIds(), carDeparture, member.nonCarSeconds);
            var links = candidate.linkIds().stream().map(Object::toString).toList();
            var knowledge = settings.jointTravelerContext() ? cohort.information.pricingForLlm(member.person.getId().toString(), links, entryTimes,
                    -monetaryRate * distance(candidate), tolls, day) : cohort.information.pricing(member.person.getId().toString(), links, entryTimes,
                    -monetaryRate * distance(candidate), tolls, day);
            Double estimatedToll = knowledge.unknownLinks().isEmpty() || knowledge.source().equals("personal_history_zero_prior") ? knowledge.knownTollSubtotal() : null;
            Double estimatedCost = estimatedToll == null ? null : knowledge.baseMonetaryCost() + estimatedToll;
            boolean announcement = tolls != null && cohort.information.informed(member.person.getId().toString());
            // Match the current free-price display to the unpriced arm. Audits still retain the withdrawal version.
            boolean withdrawn = settings.fixedTollWithdrawalDay != null && day >= settings.fixedTollWithdrawalDay;
            options.add(new TravelerDecisionPolicy.Option(candidate.id(), links,
                    navigation == null ? estimate : navigation.driveSeconds(),
                    departure + (navigation == null ? member.nonCarSeconds + estimate : navigation.detail().doorSeconds()), distance(candidate),
                    estimatedCost, navigation == null ? "static_free_flow" : navigation.source(), remembered.completedCount(), remembered.chosenCount(),
                    navigation == null ? null : navigation.latestObservedDay(), remembered.lastExperiencedDay(), estimatedToll,
                    announcement ? (withdrawn ? "no-toll" : tolls.state().policyId()) : null,
                    announcement && !withdrawn ? tolls.state().version() : 0, knowledge, navigation == null ? null : navigation.detail()));
        }
        return List.copyOf(options);
    }

    private double distance(RouteCandidate route) {
        return route.linkIds().stream().skip(1).map(scenario.getNetwork().getLinks()::get).mapToDouble(l -> l.getLength()).sum();
    }

    private double freeFlowRoadSeconds(RouteCandidate route) {
        return route.linkIds().stream().skip(1).map(scenario.getNetwork().getLinks()::get)
                .mapToDouble(MatsimOdCandidates::freeFlow).sum();
    }

    private List<TravelerMemoryReflector.RouteAttribute> routeAttributes(List<RouteCandidate> candidates) {
        double monetaryRate = scenario.getConfig().scoring().getModes().get("car").getMonetaryDistanceRate();
        return candidates.stream().map(c -> {
            double dist = distance(c);
            return new TravelerMemoryReflector.RouteAttribute(c.id(), dist, freeFlowRoadSeconds(c), -monetaryRate * dist);
        }).toList();
    }

    @Override public void notifyAfterMobsim(AfterMobsimEvent event) {
        if (!prepared) return;
        int day = event.getIteration(), completedCar = 0, completedOd = 0, departed = 0, stuck = 0, changed = 0;
        int workCompleted = 0, workLate = 0, actuallyInPeak = 0, arrivedBeforeCutoff = 0, arrivedByPlan = 0;
        List<Double> carTimes = new ArrayList<>(), doorTimes = new ArrayList<>(), delays = new ArrayList<>();
        List<Double> rawDelays = new ArrayList<>(), trafficWaits = new ArrayList<>(), freeFlowTimes = new ArrayList<>(),
                routeDistances = new ArrayList<>(), timeIndices = new ArrayList<>();
        for (var member : cohort.members.values()) {
            var result = observations.trips.get(member.key);
            if (result.departure != null) { departed++; if (result.departure >= settings.peakStart && result.departure < settings.peakEnd) actuallyInPeak++; }
            if (result.stuck) stuck++;
            if (member.switched) changed++;
            Double carSeconds = result.carSeconds(), doorSeconds = result.doorSeconds();
            if (member.controlled) {
                var selected = member.candidates.stream().filter(c -> c.id().equals(member.routeId)).findFirst().orElseThrow();
                var expected = selected.linkIds().stream().map(Object::toString).toList();
                var executed = result.executedLinks;
                boolean prefix = executed.size() <= expected.size() && expected.subList(0, Math.min(expected.size(), executed.size())).equals(executed);
                boolean completeMatch = expected.equals(executed);
                Map<String, Object> check = new LinkedHashMap<>();
                check.put("day", day); check.put("tripId", member.key); check.put("routeId", member.routeId);
                check.put("expectedLinks", expected); check.put("executedLinks", executed);
                check.put("observedInTraffic", !executed.isEmpty()); check.put("followsSelectedRoutePrefix", prefix);
                check.put("completedCar", carSeconds != null); check.put("completedRouteMatches", carSeconds == null ? null : completeMatch);
                check.put("originalPlannedDepartureSeconds", member.plannedDeparture);
                check.put("selectedDepartureSeconds", member.selectedDeparture);
                check.put("planActivityEndSeconds", member.currentTrip().getOriginActivity().getEndTime().seconds());
                check.put("actualDepartureSeconds", result.departure);
                check.put("departureDelaySeconds", result.departure == null ? null : result.departure - member.selectedDeparture);
                boolean planTimeMatchesChoice = member.currentTrip().getOriginActivity().getEndTime().seconds() == member.selectedDeparture;
                member.dayPlanTimeMatchesChoice = planTimeMatchesChoice;
                member.dayCompletedRouteMatches = carSeconds == null ? null : completeMatch;
                check.put("planTimeMatchesChoice", planTimeMatchesChoice);
                output.appendLine("executed-route-checks.jsonl", check);
                if (!prefix || carSeconds != null && !completeMatch)
                    throw new IllegalStateException("Executed route differs from selected candidate: " + member.key + " on day " + day);
                if (member.currentTrip().getOriginActivity().getEndTime().seconds() != member.selectedDeparture
                        || result.departure != null && result.departure + 1 < member.selectedDeparture)
                    throw new IllegalStateException("Selected departure not applied: " + member.key + " on day " + day);
            }
            Double delay = carSeconds == null ? null : Math.max(0, carSeconds - member.actualRouteFreeFlow);
            Double lateness = result.arrival == null || member.deadline == null ? null : Math.max(0, result.arrival - member.deadline);
            if (carSeconds != null) {
                completedCar++; carTimes.add(carSeconds); delays.add(delay);
                rawDelays.add(carSeconds - member.actualRouteFreeFlow);
                freeFlowTimes.add(member.actualRouteFreeFlow); routeDistances.add(member.actualRouteDistance);
                if (member.actualRouteFreeFlow > 0) timeIndices.add(carSeconds / member.actualRouteFreeFlow);
                if (result.preTrafficWaitSeconds() != null) trafficWaits.add(result.preTrafficWaitSeconds());
            }
            if (result.arrival != null && result.arrival < settings.plannedArrivalBefore) arrivedBeforeCutoff++;
            if (result.arrival != null && member.plannedArrival != null && result.arrival <= member.plannedArrival) arrivedByPlan++;
            // Failed/unfinished trips remain visible to future policies, but must
            // never enter completed-travel-time statistics as zero or an invented duration.
            var experience = new TravelerMemory.Experience(day, member.routeId, carSeconds, result.arrival, lateness,
                    result.stuck, result.departure, doorSeconds, tolls == null ? null : result.tollPaid,
                    member.selectedDeparture, result.tollReceipts.stream()
                    .map(r -> new TravelerDecisionPolicy.TollObservation(day, r.linkId(), r.time(), r.amount())).toList(),
                    result.preTrafficWaitSeconds());
            member.memory.observe(experience);
            Map<String, Object> archive = new LinkedHashMap<>();
            archive.put("day", day); archive.put("personId", member.person.getId().toString()); archive.put("tripId", member.key);
            archive.put("controlled", member.controlled); archive.put("decisionMaker", member.controlled ? settings.policyName : "native");
            archive.put("informationGroup", member.informationGroup);
            archive.put("experience", experience); archive.put("routeFingerprint", member.previousFingerprint);
            archive.put("plannedDepartureSeconds", member.plannedDeparture); archive.put("latestArrivalSeconds", member.deadline);
            archive.put("selectedDepartureSeconds", member.selectedDeparture);
            archive.put("plannedArrivalSeconds", member.plannedArrival);
            archive.put("completedCar", carSeconds != null); archive.put("completedOd", doorSeconds != null);
            archive.put("excessCarSeconds", delay);
            archive.put("carTrafficEntrySeconds", result.carTrafficEntry);
            archive.put("preTrafficWaitSeconds", result.preTrafficWaitSeconds());
            archive.put("selectedRouteFreeFlowSeconds", member.actualRouteFreeFlow);
            archive.put("selectedRouteDistanceMeters", member.actualRouteDistance);
            archive.put("rawCarDelaySeconds", carSeconds == null ? null : carSeconds - member.actualRouteFreeFlow);
            if (tolls != null) {
                archive.put("tollPaid", result.tollPaid); archive.put("tollReceipts", result.tollReceipts);
                archive.put("executedPolicyId", tolls.state().policyId()); archive.put("executedPolicyVersion", tolls.state().version());
                archive.put("executedPolicyFingerprint", tolls.state().policy().fingerprint());
            }
            output.experience(archive); // Every cohort trip, every day, even when trips.jsonl is thinned.
            if (observations.navigation != null && member.controlled) {
                var option = member.previousContext.departureOptions().stream()
                        .filter(d -> d.departureSeconds() == member.selectedDeparture).findFirst().orElseThrow().routes().stream()
                        .filter(o -> o.routeId().equals(member.routeId)).findFirst().orElseThrow();
                var eta = option.navigationEta();
                var prediction = new LinkedHashMap<String, Object>();
                prediction.put("day", day); prediction.put("tripId", member.key); prediction.put("routeId", member.routeId);
                prediction.put("selectedDepartureSeconds", member.selectedDeparture); prediction.put("actualDepartureSeconds", result.departure);
                prediction.put("etaSource", option.estimateSource()); prediction.put("latestObservedDay", option.forecastObservedDay());
                prediction.put("eta", eta); prediction.put("forecastDriveSeconds", option.expectedCarSeconds());
                prediction.put("forecastArrivalSeconds", option.expectedArrivalSeconds());
                prediction.put("rawDoorSeconds", eta.rawDoorSeconds());
                prediction.put("rawArrivalSeconds", member.selectedDeparture + eta.rawDoorSeconds());
                prediction.put("fifoAdjustmentSeconds", eta.fifoAdjustmentSeconds());
                prediction.put("freeFlowDoorSeconds", member.nonCarSeconds + eta.freeFlowDriveSeconds());
                prediction.put("actualDoorSeconds", doorSeconds); prediction.put("actualEntryWaitSeconds", result.preTrafficWaitSeconds());
                output.appendLine("navigation-predictions.jsonl", prediction);
            }
            if (doorSeconds != null) { completedOd++; doorTimes.add(doorSeconds); }
            if (member.destinationPurpose.equals("work") && result.arrival != null && member.deadline != null) {
                workCompleted++; if (lateness > 0) workLate++;
            }
        }
        // All factual outcomes are stored before any reflection worker is dispatched.
        output.flush();
        if (!settings.parallelRoleReflection) updateMemories(day);
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("day", day); metrics.put("cohortTrips", cohort.members.size()); metrics.put("departedTrips", departed);
        metrics.put("actualDeparturesInPeak", actuallyInPeak); metrics.put("completedCarTrips", completedCar);
        metrics.put("completedOdTrips", completedOd); metrics.put("uncompletedOdTrips", cohort.members.size() - completedOd);
        metrics.put("completionRate", cohort.members.isEmpty() ? null : (double) completedOd / cohort.members.size());
        List<Double> sortedCarTimes = carTimes.stream().sorted().toList();
        metrics.put("stuckTrips", stuck); metrics.put("meanCarSeconds", mean(carTimes)); metrics.put("p95CarSeconds", p95Sorted(sortedCarTimes));
        metrics.put("meanDoorSeconds", mean(doorTimes)); metrics.put("meanExcessCarSeconds", mean(delays));
        metrics.put("meanRawCarDelaySeconds", mean(rawDelays));
        metrics.put("slowestFivePercentMeanCarSeconds", slowestFivePercentMeanSorted(sortedCarTimes));
        metrics.put("meanSelectedRouteFreeFlowSecondsCompleted", mean(freeFlowTimes));
        metrics.put("meanSelectedRouteDistanceMetersCompleted", mean(routeDistances));
        metrics.put("meanTravelTimeIndexPositiveFreeFlow", mean(timeIndices));
        metrics.put("completedCarTripsWithPositiveFreeFlow", timeIndices.size());
        metrics.put("completedCarTripsWithTrafficEntry", trafficWaits.size());
        metrics.put("meanPreTrafficWaitSecondsCompleted", mean(trafficWaits));
        metrics.put("actualArrivalsBeforeCohortCutoff", arrivedBeforeCutoff);
        metrics.put("actualArrivalCutoffSeconds", settings.plannedArrivalBefore);
        metrics.put("actualArrivalBeforeCohortCutoffFractionAll", cohort.members.isEmpty() ? null : (double) arrivedBeforeCutoff / cohort.members.size());
        long plannedArrivalTrips = cohort.members.values().stream().filter(m -> m.plannedArrival != null).count();
        metrics.put("cohortTripsWithPlannedArrival", plannedArrivalTrips);
        metrics.put("onTimePlannedArrivalFractionAll", plannedArrivalTrips == 0 ? null : (double) arrivedByPlan / plannedArrivalTrips);
        metrics.put("routeSwitches", changed); metrics.put("dsr", daysCompleted == 0 || cohort.members.isEmpty() ? null : (double) changed / cohort.members.size());
        metrics.put("departureTimeSwitches", cohort.members.values().stream().filter(m -> m.controlled && m.timeSwitched).count());
        metrics.put("nativeDepartureTimeSwitches", cohort.members.values().stream().filter(m -> !m.controlled && m.timeSwitched).count());
        metrics.put("allDepartureTimeSwitches", cohort.members.values().stream().filter(m -> m.timeSwitched).count());
        var nativeDepartureShifts = cohort.members.values().stream().filter(m -> !m.controlled)
                .mapToDouble(m -> m.selectedDeparture - m.plannedDeparture).summaryStatistics();
        metrics.put("meanNativeSelectedDepartureShiftSeconds", nativeDepartureShifts.getCount() == 0 ? null : nativeDepartureShifts.getAverage());
        metrics.put("nativeDeparturesShiftedFromOriginal", cohort.members.values().stream()
                .filter(m -> !m.controlled && m.selectedDeparture != m.plannedDeparture).count());
        var departureShifts = cohort.members.values().stream().filter(m -> m.controlled)
                .mapToDouble(m -> m.selectedDeparture - m.plannedDeparture).summaryStatistics();
        metrics.put("meanSelectedDepartureShiftSeconds", departureShifts.getCount() == 0 ? null : departureShifts.getAverage());
        metrics.put("completedWorkTripsWithDeadline", workCompleted); metrics.put("lateWorkTrips", workLate);
        metrics.put("lateWorkFraction", workCompleted == 0 ? null : (double) workLate / workCompleted);
        long workTotal = cohort.members.values().stream().filter(m -> m.destinationPurpose.equals("work") && m.deadline != null).count();
        metrics.put("workTripsWithDeadline", workTotal);
        metrics.put("onTimeWorkFractionAll", workTotal == 0 ? null : (double) (workCompleted - workLate) / workTotal);
        metrics.put("network", observations.networkSummary(scenario.getConfig().qsim().getEndTime().seconds()));
        Map<String, Object> groups = new LinkedHashMap<>();
        groups.put("native", groupMetrics(false)); groups.put("controlled", groupMetrics(true));
        metrics.put("informationGroups", Map.of("informed", groupMetrics(null, "informed"),
                "uninformed", groupMetrics(null, "uninformed")));
        metrics.put("groups", groups); metrics.put("apiCalls", usage.requests());
        if (tolls != null) {
            var pricing = tolls.summary();
            totalPersonalTollObservations = Math.addExact(totalPersonalTollObservations,
                    ((Number) pricing.get("personalObservationEntries")).longValue());
            metrics.put("pricing", pricing); metrics.put("policyId", tolls.state().policyId());
            metrics.put("policyVersion", tolls.state().version());
            if (settings.pricingEnabled()) tolls.writePersonalTotals();
        }
        metrics.put("publicCarTrips",observations.publicCarTrips());
        var fullDayCarTravel = observations.carTravel.summary(scenario.getConfig().qsim().getEndTime().seconds());
        metrics.put("fullDayCarTravel", fullDayCarTravel);
        var linkHours = observations.links.snapshot();
        metrics.put("fullDayLinkTraffic", PricingManager.dailyTraffic(day, linkHours));
        output.metric(metrics);
        output.appendLine("entry-queues.jsonl", observations.carTravel.entryQueues.researchDay(day));
        if (manager != null) manager.observe(day, linkHours, tolls.state(),observations.publicCarTrips(),
                ((Number)tolls.summary().get("totalPaid")).doubleValue(), fullDayCarTravel,
                observations.carTravel.entryQueues.snapshot());
        for (var link : linkHours) {
            Map<String, Object> row = new LinkedHashMap<>(link); row.put("day", day);
            output.appendLine("link-hours.jsonl", row);
        }
        int firstIteration = scenario.getConfig().controller().getFirstIteration();
        boolean managerReflects = manager != null && PricingManager.reflectionDay(
                day, firstIteration, settings.managerUpdateInterval, settings.managerReflectionInterval);
        if (settings.parallelRoleReflection) {
            // Independent manager executor prevents manager delays from starving traveler workers.
            var context = managerReflects ? manager.memoryContext(day, firstIteration, tolls.state()) : null;
            long callsBefore = managerReflects ? manager.attemptedCalls() : 0;
            Future<ManagerMemory.Update> pending = managerReflects ? managerReflectionPool.submit(() -> manager.reflect(context)) : null;
            int reflectionTimeoutSeconds = settings.managerReflectionTimeoutSeconds();
            Future<?> timeout = pending == null ? null : managerReflectionPool.schedule(() -> pending.cancel(true), reflectionTimeoutSeconds, TimeUnit.SECONDS);
            try {
                updateMemories(day);
                if (pending != null) finishManagerMemory(day, context, callsBefore, pending);
            } catch (RuntimeException failure) {
                if (pending != null) pending.cancel(true);
                throw failure;
            } finally {
                if (timeout != null) timeout.cancel(false);
            }
        } else if (managerReflects) updateManagerMemory(day);
        // A day is complete only after its required reflections have finished.
        writeTripPanelDay(day);
        if (observations.navigation != null) observations.navigation.commitCompletedDay(day, output);
        daysCompleted++;
    }

    private void writeTripPanelDay(int day) {
        if (!tripPanelHeaderWritten) {
            output.appendCsvRow(OutputWriter.TRIP_PANEL, TripPanelTable.HEADERS);
            tripPanelHeaderWritten = true;
        }
        boolean hasPriorDay = daysCompleted > 0;
        String decisionPolicy = pythonBridge != null ? "python-http" : settings.policyName;
        for (var member : cohort.members.values()) {
            var result = observations.trips.get(member.key);
            output.appendCsvRow(OutputWriter.TRIP_PANEL,
                    TripPanelTable.buildRow(day, hasPriorDay, decisionPolicy, member, result, tolls));
        }
        output.flush();
    }

    private void updateManagerMemory(int day) {
        var context=manager.memoryContext(day,scenario.getConfig().controller().getFirstIteration(),tolls.state());
        long callsBefore=manager.attemptedCalls();
        var future=pool.submit(() -> manager.reflect(context));
        finishManagerMemory(day, context, callsBefore, future);
    }

    private void finishManagerMemory(int day, Map<String,Object> context, long callsBefore, Future<ManagerMemory.Update> future) {
        ManagerMemory.Update update;
        try {
            update=future.get(settings.managerReflectionTimeoutSeconds(),TimeUnit.SECONDS);
        } catch(InterruptedException interrupted) {
            future.cancel(true); Thread.currentThread().interrupt(); throw new LlmException("Interrupted during manager reflection",interrupted);
        } catch(TimeoutException | ExecutionException | CancellationException failure) {
            future.cancel(true);
            update=new ManagerMemory.Update(false,null,failure.toString(),(int)(manager.attemptedCalls()-callsBefore),TravelerPromptRenderer.hash(Json.write(context)));
        }
        manager.commitMemory(day,update);
        reportProgress(Map.of("day",day,"phase","manager_memory","daysCompleted",daysCompleted,
                "memoryUpdated",update.accepted(),"apiCalls",usage.requests()), true);
    }

    private void updateMemories(int day) {
        if (pythonBridge != null) {
            for (var member : cohort.members.values()) if (member.controlled) {
                var facts = member.memory.all();
                if (facts.isEmpty() || facts.getLast().day() != day) throw new IllegalStateException("Missing executed trip feedback");
                String memory = pythonBridge.feedback(day, member, facts.getLast(), settings.memoryMaxChars);
                if (memory != null) {
                    member.memory.updateSummary(day, memory);
                    output.appendLine("memory-updates.jsonl", Map.of("day", day, "tripId", member.key,
                            "personId", member.person.getId().toString(), "memory", memory,
                            "version", member.memory.summaryVersion(), "committed", true, "backend", "python-http"));
                }
            }
            return;
        }
        if (memoryUpdater == null) return;
        int first = scenario.getConfig().controller().getFirstIteration();
        var controlled = cohort.members.values().stream().filter(m -> m.controlled
                && settings.reflectsOnDay(m.person.getId().toString(), day, first)).toList();
        if (controlled.isEmpty()) return;
        for(var member:controlled) if(member.memory.summaryVersion()>0 && !Objects.equals(member.memory.summaryDay(),day-settings.travelerReflectionInterval))
            throw new IllegalStateException("Previous reflection summary is missing: "+member.key);
        int window = settings.travelerReflectionInterval;
        var contexts = controlled.stream().map(m -> new TravelerMemoryReflector.Context(day, m.key, m.person.getId().toString(),
                m.destinationPurpose, m.deadline, m.originalAttributes, m.profile, m.memory.summary(), m.memory.summaryDay(),
                TravelerPromptRenderer.recentFacts(m.memory.recent(window),day,true,window), m.candidates.stream().map(RouteCandidate::id).toList(),
                m.informationGroup, List.of(), settings.travelerMemoryVariant.equals("ledger") ? TravelerFactLedger.build(m.memory.all(), day) : null,
                m.plannedDeparture, routeAttributes(m.candidates))).toList();
        var tasks = contexts.stream().<Callable<TravelerMemoryReflector.Update>>map(c -> () -> memoryUpdater.update(c)).toList();
        List<TravelerMemoryReflector.Update> updates;
        try {
            updates = LlmDecisionBatch.run(pool, tasks, controlled.stream().map(m -> m.key).toList(),
                    Duration.ofSeconds(settings.stallSeconds), day, "memory_updates", count -> reportProgress(
                            Map.of("day", day, "phase", "memory_updates", "daysCompleted", daysCompleted,
                                    "llm_completed", count, "llm_total", controlled.size(), "last_progress_at", Instant.now().toString(),
                                    "llm_stall_seconds", settings.stallSeconds, "apiCalls", usage.requests()),
                            count == 0 || count == controlled.size()));
        } catch (RuntimeException failure) {
            output.apiUsage(usageSummary());
            throw failure;
        }
        // Commit only when the entire batch is valid; retries do not mutate live summaries.
        for (int i = 0; i < controlled.size(); i++) {
            var member = controlled.get(i); var update = updates.get(i); var context = contexts.get(i);
            member.memory.updateSummary(day, update.memory());
            var row = new LinkedHashMap<String, Object>();
            row.put("day", day); row.put("tripId", member.key); row.put("personId", member.person.getId().toString());
            row.put("previousMemory", context.previousMemory()); row.put("previousMemoryDay", context.previousMemoryDay());
            row.put("memory", update.memory()); row.put("version", member.memory.summaryVersion()); row.put("committed", true);
            row.put("repairCount", update.repairCount()); row.put("elapsedMillis", update.elapsedMillis());
            row.put("contextHash", TravelerPromptRenderer.hash(Json.write(context)));
            row.put("modelSettings", memoryUpdater.modelSettings());
            output.appendLine("memory-updates.jsonl", row);
        }
        output.flush();
    }

    private Map<String, Object> groupMetrics(boolean controlled) {
        return groupMetrics(Boolean.valueOf(controlled), null);
    }

    private Map<String, Object> groupMetrics(Boolean controlled, String informationGroup) {
        int planned = 0, departed = 0, complete = 0, stuck = 0, work = 0, workComplete = 0, late = 0, switches = 0;
        int singleCandidate = 0, multiCandidate = 0, multiCandidateSwitches = 0;
        List<Double> cars = new ArrayList<>(), doors = new ArrayList<>(), delays = new ArrayList<>();
        for (var member : cohort.members.values()) {
            if (controlled != null && member.controlled != controlled || informationGroup != null
                    && (!cohort.information.participates(member.person.getId().toString()) || !member.informationGroup.equals(informationGroup))) continue;
            planned++; var trip = observations.trips.get(member.key);
            if (member.controlled) {
                if (member.candidates.size() == 1) singleCandidate++;
                else { multiCandidate++; if (member.switched) multiCandidateSwitches++; }
            }
            if (trip.departure != null) departed++;
            if (trip.stuck) stuck++;
            if (member.switched) switches++;
            if (trip.carSeconds() != null) { cars.add(trip.carSeconds()); delays.add(Math.max(0, trip.carSeconds() - member.actualRouteFreeFlow)); }
            if (trip.doorSeconds() != null) { complete++; doors.add(trip.doorSeconds()); }
            if (member.destinationPurpose.equals("work") && member.deadline != null) {
                work++;
                if (trip.arrival != null) { workComplete++; if (trip.arrival > member.deadline) late++; }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cohortTrips", planned); result.put("departedTrips", departed); result.put("completedOdTrips", complete);
        result.put("uncompletedOdTrips", planned - complete); result.put("stuckTrips", stuck);
        result.put("completionRate", planned == 0 ? null : (double) complete / planned);
        result.put("meanCarSeconds", mean(cars)); result.put("meanDoorSeconds", mean(doors)); result.put("meanExcessCarSeconds", mean(delays));
        result.put("dsr", daysCompleted == 0 || planned == 0 ? null : (double) switches / planned);
        if (Boolean.TRUE.equals(controlled)) {
            result.put("singleCandidateTrips", singleCandidate); result.put("multiCandidateTrips", multiCandidate);
            result.put("multiCandidateRouteSwitches", multiCandidateSwitches);
            result.put("dsrMultiCandidate", daysCompleted == 0 || multiCandidate == 0 ? null : (double) multiCandidateSwitches / multiCandidate);
        }
        result.put("workTripsWithDeadline", work); result.put("completedWorkTripsWithDeadline", workComplete); result.put("lateWorkTrips", late);
        result.put("lateWorkFractionAmongArrivals", workComplete == 0 ? null : (double) late / workComplete);
        result.put("onTimeWorkFractionAll", work == 0 ? null : (double) (workComplete - late) / work);
        return result;
    }

    private static Double mean(List<Double> values) { return values.isEmpty() ? null : values.stream().mapToDouble(Double::doubleValue).average().orElseThrow(); }
    private static Double slowestFivePercentMeanSorted(List<Double> sorted) {
        if (sorted.isEmpty()) return null;
        int count = Math.max(1, (int) Math.ceil(sorted.size() * .05));
        double sum = 0;
        for (int i = sorted.size() - count; i < sorted.size(); i++) sum += sorted.get(i);
        return sum / count;
    }
    private static Double p95Sorted(List<Double> sorted) {
        if (sorted.isEmpty()) return null;
        return sorted.get(Math.max(0, (int) Math.ceil(sorted.size() * .95) - 1));
    }
    @Override public void notifyIterationEnds(IterationEndsEvent event) {
        reportProgress(Map.of("day", event.getIteration(), "daysCompleted", daysCompleted, "phase", "iteration_complete", "apiCalls", usage.requests()), true);
        manifest.put("apiCalls", usage.requests()); output.manifest(manifest);
        output.flush();
    }
    @Override public void notifyShutdown(ShutdownEvent event) {
        if (output != null) {
            if (manager != null) manager.writeFinalEvaluation(scenario.getConfig().controller().getFirstIteration());
            if (settings.pricingEnabled()) cohort.information.assignments().forEach((person, informed) -> output.appendLine("payment-memory-final.jsonl",
                    Map.of("personId", person, "informationGroup", cohort.information.group(person),
                            "tollHistoryBinSeconds", cohort.information.binSeconds(), "observations", cohort.information.personalPayments(person))));
            for (var member : cohort.members.values()) if (member.controlled) {
                output.appendLine("route-use.jsonl", Map.of("tripId", member.key, "personId", member.person.getId().toString(),
                        "experiences", member.memory.size(), "routes", member.memory.usage()));
                var row = new LinkedHashMap<String, Object>();
                row.put("tripId", member.key); row.put("personId", member.person.getId().toString());
                row.put("memory", member.memory.summary()); row.put("day", member.memory.summaryDay());
                row.put("version", member.memory.summaryVersion()); row.put("experiences", member.memory.size());
                output.appendLine("memory-final.jsonl", row);
            }
            Map<String, Object> status = new LinkedHashMap<>(Map.of("daysCompleted", daysCompleted, "complete", !event.isUnexpected()
                    && daysCompleted == scenario.getConfig().controller().getLastIteration()
                    - scenario.getConfig().controller().getFirstIteration() + 1,
                    "unexpectedShutdown", event.isUnexpected(), "apiCalls", usage.requests()));
            event.getException().ifPresent(error -> status.put("error", error.toString()));
            output.apiUsage(usageSummary());
            manifest.put("apiCalls", usage.requests()); output.manifest(manifest);
            var expectedRows = new LinkedHashMap<String,Long>();
            if (Boolean.TRUE.equals(status.get("complete"))) {
                long completedDays = daysCompleted;
                long controlledTrips = cohort.members.values().stream().filter(m -> m.controlled).count();
                long controlledRecords = Math.multiplyExact(completedDays, controlledTrips);
                expectedRows.put("metrics.jsonl", completedDays);
                expectedRows.put("entry-queues.jsonl", completedDays);
                expectedRows.put(OutputWriter.TRIP_PANEL,
                        completedDays == 0 ? 0L : 1L + Math.multiplyExact(completedDays, (long) cohort.members.size()));
                expectedRows.put("experiences.jsonl", Math.multiplyExact(completedDays, (long)cohort.members.size()));
                expectedRows.put("decisions.jsonl", controlledRecords);
                expectedRows.put("executed-route-checks.jsonl", controlledRecords);
                if (observations.navigation != null) expectedRows.put("navigation-predictions.jsonl", controlledRecords);
                if (memoryUpdater != null) {
                    long reflections = settings.scheduledTravelerReflections(cohort, completedDays);
                    expectedRows.put("memory-contexts.jsonl", reflections);
                    expectedRows.put("memory-updates.jsonl", reflections);
                }
                if (tolls != null && settings.pricingEnabled())
                    expectedRows.put("toll-observations.jsonl", totalPersonalTollObservations);
                if (policy instanceof MnlTravelerPolicy) {
                    expectedRows.put("baseline-contexts.jsonl", controlledRecords);
                    expectedRows.put("baseline-choices.jsonl", controlledRecords);
                } else if (policy instanceof LlmTravelerPolicy) {
                    expectedRows.put("decision-contexts.jsonl", controlledRecords);
                    expectedRows.put("llm-results.jsonl", controlledRecords);
                }
            }
            output.progress(Map.of("phase", "integrity_verification", "daysCompleted", daysCompleted, "apiCalls", usage.requests()));
            output.sealAndVerify(status, expectedRows);
        }
        close();
    }

    @Override public void close() {
        if (managerReflectionPool != null) managerReflectionPool.shutdownNow();
        if (pool != null) pool.shutdownNow();
        if (sharedHttpClient != null) { sharedHttpClient.close(); sharedHttpClient = null; }
        if (output != null) output.close();
    }

    private LlmClient createClient(LlmClientConfig config) {
        if (settings.clientFactory == AgenticMobilityRunner.DEFAULT_CLIENT_FACTORY) {
            if (sharedHttpClient == null) sharedHttpClient = OpenAiCompatibleLlmClient.newSharedHttpClient();
            return new OpenAiCompatibleLlmClient(config, usage, sharedHttpClient);
        }
        return settings.clientFactory.apply(config, usage);
    }

    private synchronized void reportProgress(Map<String, Object> progress, boolean force) {
        long now = System.nanoTime();
        if (!force && lastProgressWriteNanos != Long.MIN_VALUE
                && now - lastProgressWriteNanos < PROGRESS_WRITE_INTERVAL_NANOS) {
            return;
        }
        lastProgressWriteNanos = now;
        output.progress(progress);
        output.apiUsage(usageSummary());
    }

    private Map<String, Object> usageSummary() {
        var result = new LinkedHashMap<>(usage.toJson());
        result.put("attemptedDecisionCalls", policy instanceof LlmTravelerPolicy llm ? llm.attemptedCalls() : 0L);
        result.put("attemptedMemoryCalls", memoryUpdater == null ? 0L : memoryUpdater.attemptedCalls());
        result.put("attemptedManagerCalls", manager == null ? 0L : manager.attemptedCalls());
        result.put("attemptedManagerPolicyCalls", manager == null ? 0L : manager.attemptedPolicyCalls());
        result.put("attemptedManagerMemoryCalls", manager == null ? 0L : manager.attemptedMemoryCalls());
        result.put("attemptedTotalCalls", budget.attemptedCalls());
        result.put("requestBudgetUnit", "client.complete invocations including output repair/task retry; HTTP-level retries are internal");
        if (pythonBridge != null) result.put("pythonModelCallsExcluded", true);
        return result;
    }

    private static Map<String, Object> compactExperience(TravelerMemory.Experience e) {
        if (e == null) return null;
        var row = new LinkedHashMap<String, Object>();
        row.put("day", e.day());
        row.put("routeId", e.routeId());
        row.put("carSeconds", e.carSeconds());
        row.put("arrivalSeconds", e.arrivalSeconds());
        row.put("lateSeconds", e.lateSeconds());
        row.put("stuck", e.stuck());
        row.put("departureSeconds", e.departureSeconds());
        row.put("doorSeconds", e.doorSeconds());
        row.put("tollPaid", e.tollPaid());
        row.put("selectedDepartureSeconds", e.selectedDepartureSeconds());
        row.put("preTrafficWaitSeconds", e.preTrafficWaitSeconds());
        row.put("inNetworkSeconds", e.inNetworkSeconds());
        return row;
    }

    private static List<Map<String, Object>> compactForecasts(List<TravelerDecisionPolicy.Option> options) {
        var rows = new ArrayList<Map<String, Object>>(options.size());
        for (var o : options) {
            var row = new LinkedHashMap<String, Object>();
            row.put("routeId", o.routeId());
            row.put("expectedCarSeconds", o.expectedCarSeconds());
            row.put("estimatedMonetaryCost", o.estimatedMonetaryCost());
            row.put("estimatedToll", o.estimatedToll());
            rows.add(row);
        }
        return rows;
    }
}
