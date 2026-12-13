package org.matsim.agentic;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Network;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** The manager sees an explicit public-traffic projection, never the cohort, profiles or traveler memory. */
final class PricingManager {
    static final String VERSION = "morning-pricing-v13-entry-queues";
    static final String FEEDBACK_MODE = "combined";
    static final int FREE_DAYS = 20, UPDATE_INTERVAL = 30;
    static final int MEMORY_MAX_WORDS = 1000;
    static final int MEMORY_TARGET_MIN_WORDS = 400, MEMORY_TARGET_MAX_WORDS = 600;
    static final String SYSTEM = PromptTemplates.load("manager-pricing-basic.txt");
    record Result(TollPolicy policy, boolean accepted, int repairCount) {}
    private final Network network;
    private final double horizon;
    private final LlmClient client;
    private final OutputWriter output;
    private final LlmRequestBudget budget;
    private final int attempts;
    private final Map<String, Object> modelSettings;
    private final ManagerEnvironment environment;
    private final ManagerFeedback feedback;
    private final ManagerEntryQueues entryQueues = new ManagerEntryQueues();
    private final int updateInterval, lastIteration;
    private final List<Map<String, Object>> window = new ArrayList<>();
    private String memory = "";
    private String memoryStatus = "initial";
    private Integer memoryWrittenAtDay;
    private Integer memoryAttemptedAtDay;
    private Integer memoryCommittedAtDay;
    private ManagerMemory memoryUpdater;
    private Map<String, String> lastDecision = Map.of();
    private final AtomicLong attemptedCalls = new AtomicLong();

    PricingManager(Network network, double horizon, ManagerEnvironment environment,
                   LlmClient client, OutputWriter output, LlmRequestBudget budget,
                   int attempts, Map<String, Object> modelSettings) {
        this(network, horizon, environment, client, output, budget, attempts, modelSettings, UPDATE_INTERVAL, Integer.MAX_VALUE);
    }

    PricingManager(Network network, double horizon, ManagerEnvironment environment,
                   LlmClient client, OutputWriter output, LlmRequestBudget budget,
                   int attempts, Map<String, Object> modelSettings, int updateInterval, int lastIteration) {
        if (!(horizon > 0 && Double.isFinite(horizon)) || attempts < 1)
            throw new IllegalArgumentException("Invalid manager execution horizon or output attempts");
        if (updateInterval < 1 || lastIteration < 0) throw new IllegalArgumentException("Invalid manager update schedule");
        this.network = network; this.horizon = horizon; this.client = client; this.output = output;
        this.budget = budget; this.attempts = attempts; this.modelSettings = modelSettings;
        this.environment = environment;
        this.updateInterval = updateInterval; this.lastIteration = lastIteration;
        feedback = new ManagerFeedback(environment.populationSize());
        setMemoryClient(client, modelSettings);
    }
    static boolean updateDay(int day, int firstIteration) {
        return updateDay(day, firstIteration, UPDATE_INTERVAL);
    }
    static boolean updateDay(int day, int firstIteration, int interval) {
        if (interval < 1) throw new IllegalArgumentException("Manager update interval must be positive");
        long offset = (long) day - firstIteration;
        return offset >= FREE_DAYS && (offset - FREE_DAYS) % interval == 0;
    }
    static long minimumCalls(int first, int last) {
        return minimumCalls(first, last, UPDATE_INTERVAL);
    }
    static long minimumCalls(int first, int last, int interval) {
        if (interval < 1) throw new IllegalArgumentException("Manager update interval must be positive");
        long duration = (long) last - first + 1;
        return duration <= FREE_DAYS ? 0 : 1L + (duration - FREE_DAYS - 1L) / interval;
    }
    static long minimumMemoryCalls(int first, int last) { return Math.max(0L, (long)last-first+1); }
    long attemptedCalls() { return attemptedCalls.get()+memoryUpdater.attemptedCalls(); }
    long attemptedPolicyCalls() { return attemptedCalls.get(); }
    long attemptedMemoryCalls() { return memoryUpdater.attemptedCalls(); }
    void setMemoryClient(LlmClient memoryClient, Map<String,Object> memorySettings) {
        memoryUpdater=new ManagerMemory(memoryClient,output,budget,attempts,memorySettings);
    }
    /** Allowlist numeric link measurements; passing research logs here cannot expose private fields. */
    void observe(int day, List<Map<String, Object>> linkHours, TollSystem.State state) {
        observe(day,linkHours,state,Map.of());
    }
    void observe(int day,List<Map<String,Object>> linkHours,TollSystem.State state,Map<String,Object> publicCarTrips) {
        observe(day,linkHours,state,publicCarTrips,null);
    }
    void observe(int day,List<Map<String,Object>> linkHours,TollSystem.State state,Map<String,Object> publicCarTrips,Double revenue) {
        observe(day, linkHours, state, publicCarTrips, revenue, null);
    }
    void observe(int day,List<Map<String,Object>> linkHours,TollSystem.State state,Map<String,Object> publicCarTrips,Double revenue,Map<String,Object> fullDayCarTravel) {
        observe(day, linkHours, state, publicCarTrips, revenue, fullDayCarTravel, null);
    }

    void observe(int day, List<Map<String, Object>> linkHours, TollSystem.State state, Map<String, Object> publicCarTrips,
                 Double revenue, Map<String, Object> fullDayCarTravel,
                 Map<EntryQueueMetrics.Bin, EntryQueueMetrics.Counts> entryBins) {
        if (day < 0 || day <= feedback.observationsThroughDay())
            throw new IllegalArgumentException("Manager observations must be chronological completed days");
        var publicRows = new ArrayList<Map<String, Object>>();
        for (var row : linkHours) {
            var clean = new LinkedHashMap<String, Object>();
            if (!(row.get("link_id") instanceof String linkId) || !network.getLinks().containsKey(Id.createLinkId(linkId)))
                throw new IllegalArgumentException("Public measurement refers to a missing network link");
            clean.put("link_id", row.get("link_id"));
            for (String field : List.of("start", "end", "entered", "completed", "aborted", "unfinished", "partial", "total_travel_time", "total_delay")) {
                if (!(row.get(field) instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < 0)
                    throw new IllegalArgumentException("Invalid public link measurement: " + field);
                clean.put(field, n);
            }
            double start = ((Number) clean.get("start")).doubleValue();
            double end = ((Number) clean.get("end")).doubleValue();
            if (start >= end || start >= horizon) throw new IllegalArgumentException("Public entry bin is outside the simulated day");
            // Entry bins may extend beyond QSim's end; their observed entries still belong to the all-day policy.
            if (end > horizon) clean.put("end", horizon);
            publicRows.add(Collections.unmodifiableMap(clean));
        }
        var trips=new LinkedHashMap<String,Object>();
        for(String field:List.of("carTripsStarted","carTripsCompleted","carTripsAborted","carTripsUnfinished")) {
            if(publicCarTrips.get(field) instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue()>=0) trips.put(field,n);
        }
        if(!trips.isEmpty() && trips.size()!=4) throw new IllegalArgumentException("Incomplete public car-trip measurements");
        if(!trips.isEmpty() && ((Number)trips.get("carTripsStarted")).doubleValue()!=
                ((Number)trips.get("carTripsCompleted")).doubleValue()+((Number)trips.get("carTripsAborted")).doubleValue()+((Number)trips.get("carTripsUnfinished")).doubleValue())
            throw new IllegalArgumentException("Public car-trip starts must equal completed + aborted + unfinished");
        var daily=dailyTraffic(day,publicRows);
        daily.put("pricingSpatial",ManagerMeasurements.spatial(publicRows,state.policy()));daily.put("publicCarTrips",trips);
        if (fullDayCarTravel != null) daily.put("fullDayCarTravel", ManagerFeedback.sanitizeCarTravel(fullDayCarTravel));
        if(revenue!=null) daily.put("tollRevenue",revenue);
        feedback.observe(day,state,daily,publicRows);
        if (entryBins != null) entryQueues.observe(day, entryBins);
        window.add(Map.of("day",day,"link_metrics_version",3,"link_hourly",List.copyOf(publicRows),"publicTraffic",daily));
    }

    Map<String, Object> context(int day, int firstIteration, TollSystem.State state) {
        if (window.stream().anyMatch(row -> ((Number) row.get("day")).intValue() >= day))
            throw new IllegalArgumentException("Manager cannot see same-day or future traffic outcomes");
        var history = feedback.context(day, firstIteration);
        history.remove("successCriteria");
        Map<String, double[]> byLink = new TreeMap<>();
        var daily = new ArrayList<Map<String, Object>>();
        for (var observed : window) {
            var publicRows = new ArrayList<Map<String, Object>>();
            for (var value : (List<?>) observed.get("link_hourly")) {
                var row = (Map<?, ?>) value;
                publicRows.add((Map<String, Object>) row);
                double[] sums = byLink.computeIfAbsent((String) row.get("link_id"), id -> new double[7]);
                String[] fields = {"entered", "completed", "aborted", "unfinished", "partial", "total_travel_time", "total_delay"};
                for (int i = 0; i < fields.length; i++) sums[i] += ((Number) row.get(fields[i])).doubleValue();
            }
            daily.add((Map<String,Object>)observed.get("publicTraffic"));
        }
        var totals = new ArrayList<Map<String, Object>>();
        byLink.forEach((id, sums) -> {
            var row = new LinkedHashMap<String, Object>(); row.put("linkId", id);
            String[] fields = {"entered", "completed", "aborted", "unfinished", "partial", "totalTravelSeconds", "totalDelaySeconds"};
            for (int i = 0; i < fields.length; i++) row.put(fields[i], sums[i]);
            row.put("meanTravelSeconds", sums[1] == 0 ? null : sums[5] / sums[1]); totals.add(row);
            row.put("meanDelaySeconds",sums[1]==0?null:sums[6]/sums[1]);
        });
        var context = new LinkedHashMap<String, Object>();
        context.put("day", day); context.put("simulationDay", day - firstIteration + 1);
        context.put("observationsThroughDay", window.isEmpty() ? null : window.getLast().get("day"));
        context.put("simulationEndSeconds", horizon); context.put("monetaryUnits", "scenario monetary units");
        context.put("capacityUnits", "vehicles per network capacityPeriod of " + network.getCapacityPeriod() + " seconds");
        context.put("templateVersion", VERSION); context.put("managerFeedbackMode", FEEDBACK_MODE);
        context.putAll(environment.context(day, state.policy()));
        var topology = environment.topology();
        var networkColumns = List.of("linkId", "fromNode", "toNode", "lengthMeters", "freeSpeedMetersPerSecond",
                "numberOfLanes", "rawCapacity", "nominalScaledFlowCapacityPerHour");
        context.put("networkColumns", networkColumns); context.put("network", table(topology, networkColumns));
        var schedule = new LinkedHashMap<String, Object>();
        schedule.put("memoryUpdatePhase", "after_each_completed_simulation_day_including_free_days");
        schedule.put("memoryChangesPolicy",false);
        schedule.put("freeSimulationDays", FREE_DAYS); schedule.put("updateIntervalDays", updateInterval);
        schedule.put("lastSimulationIteration", lastIteration);
        long firstUpdate = (long) firstIteration + FREE_DAYS;
        long nextUpdate = day < firstUpdate ? firstUpdate : firstUpdate + (((long) day - firstUpdate) / updateInterval + 1) * updateInterval;
        schedule.put("scheduledUpdateToday", updateDay(day, firstIteration, updateInterval));
        schedule.put("nextScheduledUpdateDay", nextUpdate <= lastIteration ? (int) nextUpdate : null);
        schedule.put("nextScheduledUpdateSimulationDay", nextUpdate <= lastIteration ? nextUpdate - firstIteration + 1 : null);
        schedule.put("plannedPolicyObservationThroughDay", Math.min((long) lastIteration, nextUpdate - 1));
        schedule.put("remainingSimulationDaysIncludingToday", (long) lastIteration - day + 1);
        schedule.put("automaticReviewEveryCompletedDay",false);schedule.put("automaticWithdrawalEffectiveNextIteration",false);
        schedule.put("modelUpdateSuppressedDuringSafetyCooldown",false);
        schedule.put("policyPersistence", "All-day policy repeats until another accepted manager update; no automatic strategy intervention. Every rule covers [0, simulationEndSeconds).");
        context.put("executionSchedule", schedule);
        context.put("dailyTraffic", daily);
        var totalColumns = List.of("linkId", "entered", "completed", "aborted", "unfinished", "partial", "totalTravelSeconds", "totalDelaySeconds", "meanTravelSeconds","meanDelaySeconds");
        context.put("linkTrafficTotalsColumns", totalColumns); context.put("linkTrafficTotals", table(totals, totalColumns));
        context.put("hourlyTrafficSummary", new CongestionSummary(window).text(network, state.policy()));
        context.put("measurementScope", "Full-day car traffic; completed full-link delay, with partial/aborted/unfinished separately recorded; no individual records");
        context.put("currentPolicyId", state.policyId()); context.put("currentPolicyVersion", state.version());
        context.put("currentPolicy", state.policy().toJson()); context.put("managerMemory", memory);
        var memoryMetadata = new LinkedHashMap<String, Object>();
        memoryMetadata.put("status", memoryStatus); memoryMetadata.put("writtenAtDay", memoryWrittenAtDay);
        memoryMetadata.put("observationsThroughDay",memoryWrittenAtDay);
        context.put("managerMemoryMetadata", memoryMetadata);
        context.put("currentPolicyFingerprint", state.policy().fingerprint());
        context.put("previousDecision", lastDecision);
        context.put("policyFeedback", history);
        context.put("pricingControls",ManagerPolicyRules.context(horizon));
        context.put("managerProfile", ManagerPolicyRules.PROFILE);
        entryQueues.addPolicyContext(context, day);
        return context;
    }

    private static List<List<Object>> table(List<Map<String, Object>> rows, List<String> columns) {
        return rows.stream().map(row -> columns.stream().map(row::get).toList()).toList();
    }

    static Map<String, Object> dailyTraffic(int day, List<Map<String, Object>> rows) {
        var daily = new LinkedHashMap<String, Object>(); daily.put("day", day);
        String[] source = {"total_delay", "total_travel_time", "entered", "completed", "aborted", "unfinished", "partial"};
        String[] target = {"totalLinkDelaySeconds", "totalLinkTravelSeconds", "enteredFullLinkTraversals", "completedFullLinkTraversals",
                "abortedFullLinkTraversals", "unfinishedFullLinkTraversals", "partialLinkTraversals"};
        for (int i = 0; i < source.length; i++) {
            String field = source[i];
            daily.put(target[i], rows.stream().mapToDouble(r -> ((Number) r.get(field)).doubleValue()).sum());
        }
        daily.put("abortedOrUnfinishedTraversals", ((Number) daily.get("abortedFullLinkTraversals")).doubleValue()
                + ((Number) daily.get("unfinishedFullLinkTraversals")).doubleValue());
        return daily;
    }

    private void writeEvaluation(int day, int firstIteration, String reason) {
        output.appendLine("manager-policy-evaluations.jsonl", Map.of("day", day, "simulationDay", day - firstIteration + 1,
                "reason", reason, "includedInManagerContext", false, "scheduledManagerUpdate", reason.equals("scheduled_update"),
                "historyPresentation", "Full version/window history archive. Actual input retains two recent versions and an older-day summary; see manager-contexts.",
                "feedback", feedback.context(day, firstIteration)));
    }

    void writeFinalEvaluation(int firstIteration) {
        if (feedback.observationsThroughDay() >= firstIteration)
            writeEvaluation(feedback.observationsThroughDay() + 1, firstIteration, "shutdown_after_last_observed_day");
    }

    Result update(int day, int firstIteration, TollSystem.State state) {
        var full = context(day, firstIteration, state);
        var context = ManagerCompactContext.render(full,
                feedback.windowSummary(window.isEmpty() ? day : ((Number) window.getFirst().get("day")).intValue()),
                feedback.compactContext((Map<String, Object>) full.get("policyFeedback"), state.policy()),
                window, feedback.recentPricingWindows(state.policy()), state.policy());
        String base = Json.write(context), hash = TravelerPromptRenderer.hash(base);
        var outputSchema = schema();
        String system = TravelerOutputContract.jsonObjectSystem(SYSTEM, modelSettings, outputSchema);
        output.appendRawJsonLine("manager-contexts.jsonl", base);
        String fullJson = Json.write(full);
        output.appendRawJsonLine("manager-contexts-full.jsonl", fullJson);
        output.appendLine("manager-input-sizes.jsonl", Map.of("day", day, "contextHash", hash,
                "fullContextHash", TravelerPromptRenderer.hash(fullJson), "fullContextCharacters", fullJson.length(),
                "sentContextCharacters", base.length(), "systemCharacters", system.length(),
                "inputProjectionVersion", ManagerCompactContext.VERSION,
                "characterCountsAreTokens", false));
        writeEvaluation(day, firstIteration, "scheduled_update");
        String error = null;
        int calls = 0;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            budget.reserve(); attemptedCalls.incrementAndGet(); calls++;
            var schema = outputSchema;
            String user = base + (error == null ? "" : "\nPrevious output was invalid: " + error
                    + ". Correct the execution or JSON error; return complete JSON only.");
            var log = new LinkedHashMap<String, Object>();
            log.put("day", day); log.put("role", "manager"); log.put("attempt", attempt); log.put("templateVersion", VERSION);
            log.put("contextHash", hash); log.put("system", system); log.put("user", user);
            log.put("requestHash", TravelerPromptRenderer.hash(system + "\n" + user));
            log.put("systemCharacters", system.length()); log.put("userCharacters", user.length());
            log.put("modelSettings", TravelerOutputContract.requestSettings(modelSettings, schema)); log.put("outputSchema", schema);
            long start = System.nanoTime();
            try {
                var response = client.complete("manager", system, user, schema);
                log.put("response", response.content()); TravelerOutputContract.responseMetadata(log, response);
                log.put("usageReported", response.usageReported()); log.put("usage", TravelerOutputContract.usage(response));
                try {
                    TravelerOutputContract.requireNotTruncated(response);
                    var node = strictJson(response.content());
                    if (node == null || !node.isObject() || node.size() != 2 || !node.path("rules").isArray()
                            || !node.path("decision").isObject())
                        throw new IllegalArgumentException("Expected only rules array and decision object; memory is updated at day end");
                    var rules = new ArrayList<TollPolicy.TollRule>();
                    if (node.get("rules").size() > ManagerPolicyRules.MAX_RULES)
                        throw new IllegalArgumentException("Manager policy exceeds 40 rules");
                    for (var r : node.get("rules")) {
                        if (!r.isObject() || r.size() != 4 || !r.path("link_id").isTextual() || r.get("link_id").asText().isBlank()
                                || !r.path("start").isNumber() || !r.path("end").isNumber() || !r.path("amount").isNumber())
                            throw new IllegalArgumentException("Each rule needs only link_id, numeric start, end and amount");
                        rules.add(new TollPolicy.TollRule(Id.createLinkId(r.get("link_id").asText()), r.get("start").asDouble(),
                                r.get("end").asDouble(), r.get("amount").asDouble()));
                    }
                    var policy = new TollPolicy(List.copyOf(rules), day);
                    var violations = policy.validate(network, horizon);
                    if (!violations.isEmpty()) throw new IllegalArgumentException(String.join("; ", violations));
                    var decision = decision(node.get("decision"));
                    var executionDiff=ManagerPolicyRules.check(state.policy(), policy, decision, horizon);
                    log.put("valid", true); log.put("policy", policy.toJson()); log.put("decision", decision);
                    log.put("elapsedMillis", elapsed(start)); output.appendLine("manager-attempts.jsonl", log);
                    lastDecision=decision; window.clear();
                    output.appendLine("manager-decisions.jsonl",Map.of("day",day,"policy",policy.toJson(),
                            "policyFingerprint",policy.fingerprint(),"pricingChanged",!state.policy().fingerprint().equals(policy.fingerprint()),
                            "decision",decision,"memoryStatus","unchanged_until_day_end","rulesSourceAttempt",attempt,
                            "attemptedCalls",calls,"executionDiff",executionDiff));
                    return new Result(policy,true,Math.max(0,calls-1));
                } catch (java.io.IOException | IllegalArgumentException invalid) { error = invalid.getMessage(); }
                log.put("valid", false); log.put("error", error); log.put("failureKind", "output");
            } catch (RuntimeException failure) {
                log.put("valid", false); log.put("error", failure.toString()); log.put("failureKind", "call");
                log.put("elapsedMillis", elapsed(start)); output.appendLine("manager-attempts.jsonl", log); output.flush();
                throw failure;
            }
            log.put("elapsedMillis", elapsed(start)); output.appendLine("manager-attempts.jsonl", log);
        }
        output.appendLine("manager-fallbacks.jsonl", Map.of("day", day, "event", "policy_update_skipped", "error", error,
                "fallback", "retain_previous_policy_and_manager_memory", "policyId", state.policyId(), "policyVersion", state.version()));
        return new Result(state.policy(), false, attempts - 1);
    }

    /** Build an immutable worker input on the simulation thread; pending missed days survive policy changes. */
    Map<String,Object> memoryContext(int day,int firstIteration,TollSystem.State state) {
        if(memoryAttemptedAtDay!=null && day<=memoryAttemptedAtDay) throw new IllegalArgumentException("Reflect once per completed day");
        var result=new LinkedHashMap<String,Object>();
        result.put("templateVersion",ManagerMemory.VERSION); result.put("day",day); result.put("simulationDay",day-firstIteration+1);
        result.put("observationsThroughDay",feedback.observationsThroughDay()); result.put("managerMemory",memory);
        result.put("previousMemoryDay",memoryWrittenAtDay); result.put("previousMemoryStatus",memoryStatus);
        result.put("executedPolicy",state.toJson()); result.put("previousDecision",lastDecision);
        result.put("simulationEndSeconds",horizon); result.put("managerProfile",ManagerPolicyRules.PROFILE);
        long firstUpdate=(long)firstIteration+FREE_DAYS;
        long nextUpdate=day<firstUpdate?firstUpdate:firstUpdate+(((long)day-firstUpdate)/updateInterval+1)*updateInterval;
        result.put("nextScheduledPolicyIteration",nextUpdate<=lastIteration?nextUpdate:null);
        result.put("remainingSimulationDays",Math.max(0L,(long)lastIteration-day));
        var publicParameters=new LinkedHashMap<>(environment.parameters(day));
        publicParameters.remove("routingCostScale");
        result.put("publicEnvironment",publicParameters);
        result.put("trafficMetricColumns",ManagerMeasurements.FIELDS);
        result.put("feedback",feedback.reflectionContext(day,firstIteration,memoryWrittenAtDay));
        result.put("roadStatistics",reflectionRoads(feedback.rowsSince(memoryWrittenAtDay),state.policy()));
        entryQueues.addReflectionContext(result, day);
        result.put("memoryChangesPolicy",false);
        memoryAttemptedAtDay=day;
        return Collections.unmodifiableMap(result);
    }

    private Map<String,Object> reflectionRoads(List<Map<String,Object>> rows,TollPolicy current) {
        var totals=new TreeMap<String,double[]>();
        var fields=List.of("entered","completed","aborted","unfinished","partial","total_travel_time","total_delay");
        for(var row:rows) {
            var sums=totals.computeIfAbsent((String)row.get("link_id"),ignored -> new double[7]);
            for(int i=0;i<fields.size();i++) sums[i]+=((Number)row.get(fields.get(i))).doubleValue();
        }
        var selected=new TreeSet<String>();
        totals.entrySet().stream().filter(e -> e.getValue()[6]>0)
                .sorted(Comparator.<Map.Entry<String,double[]>>comparingDouble(e -> e.getValue()[6]).reversed().thenComparing(Map.Entry::getKey))
                .limit(20).forEach(e -> selected.add(e.getKey()));
        totals.entrySet().stream().filter(e -> e.getValue()[2]+e.getValue()[3]>0)
                .sorted(Comparator.<Map.Entry<String,double[]>>comparingDouble(e -> e.getValue()[2]+e.getValue()[3]).reversed().thenComparing(Map.Entry::getKey))
                .limit(10).forEach(e -> selected.add(e.getKey()));
        feedback.recentPricingWindows(current).forEach(r -> selected.add(r.linkId().toString()));
        var table=new ArrayList<List<Object>>(); var missing=new ArrayList<String>();
        for(String id:selected) {
            var sums=totals.get(id); if(sums==null) { missing.add(id); continue; }
            var values=new ArrayList<Object>(); values.add(id); for(double n:sums) values.add(n); table.add(values);
        }
        return Map.of("columns",List.of("linkId","entered","completed","aborted","unfinished","partial","totalTravelSeconds","totalDelaySeconds"),
                "rows",table,"selectedLinksWithoutRecordedRows",missing,"scope","New observations since last successful memory; top 20 delay/top 10 failure roads plus current/recent withdrawn prices. Unlisted roads are not uncongested.");
    }

    ManagerMemory.Update reflect(Map<String,Object> context) { return memoryUpdater.update(context); }

    void commitMemory(int day,ManagerMemory.Update update) {
        if(!Objects.equals(memoryAttemptedAtDay,day) || memoryCommittedAtDay!=null && day<=memoryCommittedAtDay)
            throw new IllegalArgumentException("No uncommitted matching daily reflection input");
        memoryCommittedAtDay=day;
        String previous=memory; Integer previousDay=memoryWrittenAtDay;
        if(update.accepted()) { memory=update.memory(); memoryWrittenAtDay=day; memoryStatus="updated"; }
        else memoryStatus="retained_previous";
        var log=new LinkedHashMap<String,Object>();
        log.put("day",day); log.put("phase","after_mobsim"); log.put("templateVersion",ManagerMemory.VERSION);
        log.put("previousMemory",previous); log.put("previousMemoryDay",previousDay); log.put("memory",memory);
        log.put("memoryWrittenAtDay",memoryWrittenAtDay); log.put("observationsThroughDay",feedback.observationsThroughDay());
        log.put("memoryStatus",memoryStatus); log.put("wordCount",wordCount(memory)); log.put("completeReplacement",update.accepted());
        log.put("managerProfile",ManagerPolicyRules.PROFILE); log.put("contextHash",update.contextHash()); log.put("attemptedCalls",update.calls());
        log.put("policyChangedByReflection",false); log.put("error",update.error());
        output.appendLine("manager-memory-updates.jsonl",log);
        if(!update.accepted()) output.appendLine("manager-memory-fallbacks.jsonl",log);
        output.flush();
    }

    private static com.fasterxml.jackson.databind.JsonNode strictJson(String value) throws java.io.IOException {
        return Json.readStrictTree(value);
    }

    static int wordCount(String notes) {
        return (int) java.util.regex.Pattern.compile("[\\p{L}\\p{N}]+(?:['’_-][\\p{L}\\p{N}]+)*").matcher(notes).results().count();
    }
    private static final List<String> DECISION_FIELDS = List.of("action", "evidenceBasis", "hypothesis",
            "expectedNetworkEffect", "uncertainty", "evaluationPlan", "revisitCondition");

    private static Map<String, String> decision(com.fasterxml.jackson.databind.JsonNode node) {
        if (node.size() != DECISION_FIELDS.size()) throw new IllegalArgumentException("Invalid manager decision fields");
        var result = new LinkedHashMap<String, String>();
        for (String key : DECISION_FIELDS) {
            if (!node.path(key).isTextual()) throw new IllegalArgumentException("Decision " + key + " must be text");
            String value = node.get(key).asText();
            if (value.isBlank() || value.codePointCount(0, value.length()) > 400)
                throw new IllegalArgumentException("Decision " + key + " must contain 1..400 characters");
            result.put(key, value);
        }
        if (!List.of("hold", "test", "adjust", "remove").contains(result.get("action")))
            throw new IllegalArgumentException("Invalid manager decision action");
        if (!List.of("untested", "observational", "observedTrial").contains(result.get("evidenceBasis")))
            throw new IllegalArgumentException("Invalid manager evidence basis");
        return Collections.unmodifiableMap(result);
    }
    private static double elapsed(long start) { return (System.nanoTime() - start) / 1_000_000.0; }
    private Map<String, Object> schema() {
        var rule = Map.of("type", "object", "properties", Map.of("link_id", Map.of("type", "string"),
                        "start", Map.of("type", "number", "enum", List.of(0.0)),
                        "end", Map.of("type", "number", "enum", List.of(horizon)), "amount", Map.of("type", "number")),
                "required", List.of("link_id", "start", "end", "amount"), "additionalProperties", false);
        var explanations = new LinkedHashMap<String, Object>();
        for (String key : DECISION_FIELDS) explanations.put(key, Map.of("type", "string", "minLength", 1, "maxLength", 400));
        explanations.put("action", Map.of("type", "string", "enum", List.of("hold", "test", "adjust", "remove")));
        explanations.put("evidenceBasis", Map.of("type", "string", "enum", List.of("untested", "observational", "observedTrial")));
        return Map.of("type", "object", "properties", Map.of("rules", Map.of("type", "array", "items", rule, "maxItems", ManagerPolicyRules.MAX_RULES),
                        "decision", Map.of("type", "object", "properties", explanations, "required", DECISION_FIELDS, "additionalProperties", false)),
                "required", List.of("rules", "decision"), "additionalProperties", false);
    }
}
