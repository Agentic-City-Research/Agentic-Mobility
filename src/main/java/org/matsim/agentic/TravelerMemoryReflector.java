package org.matsim.agentic;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Post-QSim reflection; returns a proposal, never mutates trip state inside a worker. */
final class TravelerMemoryReflector {
    static final String VERSION = "morning-reflection-v15-experience-transparency";
    static final int RECENT_EXPERIENCE_LIMIT = 5;
    static final int TARGET_CHARACTERS = 350;
    private static final int PROMPT_TOKEN_WARNING_THRESHOLD = 4_000;
    static final int MAX_CHARACTERS = 500;
    private static final String REFLECTION_TEMPLATE = PromptTemplates.load("traveler-reflection.txt");
    static final String SYSTEM = renderReflectionTemplate(RECENT_EXPERIENCE_LIMIT, MAX_CHARACTERS, false);
    public record RouteAttribute(String routeId, double distanceMeters, double freeFlowRoadSeconds, double baseDistanceCost) {}
    record Context(int day, String tripId, String personId, String destinationPurpose,
                   Double latestArrivalSeconds, Map<String, Object> personAttributes, TravelerProfile profile,
                   String previousMemory, Integer previousMemoryDay,
                   List<TravelerMemory.Experience> recentExperiences, List<String> availableRouteIds,
                   String informationGroup, List<TravelerDecisionPolicy.TollObservation> personalPayments, TravelerFactLedger.View ledger,
                   Double plannedDepartureSeconds, List<RouteAttribute> routeAttributes) {
        public Context {
            routeAttributes = routeAttributes == null ? List.of() : List.copyOf(routeAttributes);
        }
        public Context(int day, String tripId, String personId, String destinationPurpose,
                       Double latestArrivalSeconds, Map<String, Object> personAttributes, TravelerProfile profile,
                       String previousMemory, Integer previousMemoryDay,
                       List<TravelerMemory.Experience> recentExperiences, List<String> availableRouteIds,
                       String informationGroup, List<TravelerDecisionPolicy.TollObservation> personalPayments, TravelerFactLedger.View ledger,
                       Double plannedDepartureSeconds) {
            this(day, tripId, personId, destinationPurpose, latestArrivalSeconds, personAttributes, profile, previousMemory, previousMemoryDay,
                    recentExperiences, availableRouteIds, informationGroup, personalPayments, ledger, plannedDepartureSeconds, List.of());
        }
        public Context(int day, String tripId, String personId, String destinationPurpose, Double latestArrivalSeconds, Map<String, Object> personAttributes, TravelerProfile profile, String previousMemory, Integer previousMemoryDay, List<TravelerMemory.Experience> recentExperiences, List<String> availableRouteIds, String informationGroup, List<TravelerDecisionPolicy.TollObservation> personalPayments) {
            this(day, tripId, personId, destinationPurpose, latestArrivalSeconds, personAttributes, profile, previousMemory, previousMemoryDay, recentExperiences, availableRouteIds, informationGroup, personalPayments, null, null, List.of());
        }
        public Context(int day, String tripId, String personId, String destinationPurpose,
                       Double latestArrivalSeconds, Map<String, Object> personAttributes, TravelerProfile profile,
                       String previousMemory, Integer previousMemoryDay,
                       List<TravelerMemory.Experience> recentExperiences, List<String> availableRouteIds) {
            this(day, tripId, personId, destinationPurpose, latestArrivalSeconds, personAttributes, profile,
                    previousMemory, previousMemoryDay, recentExperiences, availableRouteIds, null, List.of());
        }
    }
    record Update(String memory, int repairCount, double elapsedMillis) {}

    private final LlmClient client;
    private final OutputWriter output;
    private final int attempts, maxChars;
    private final Map<String, Object> modelSettings;
    private final LlmRequestBudget budget;
    private String memoryVariant = "original";
    private int reflectionInterval = 5;
    private boolean deduplicatePromptMetadata;
    void setMemoryVariant(String variant) { memoryVariant = variant; }
    void setReflectionInterval(int interval) { reflectionInterval = interval; }
    void setDeduplicatePromptMetadata(boolean deduplicate) { deduplicatePromptMetadata = deduplicate; }
    private final AtomicLong calls = new AtomicLong();

    TravelerMemoryReflector(LlmClient client, OutputWriter output, int attempts, int maxChars,
                         Map<String, Object> modelSettings, LlmRequestBudget budget) {
        if (attempts < 1 || maxChars < 1 || maxChars > MAX_CHARACTERS)
            throw new IllegalArgumentException("Memory limit must be between 1 and " + MAX_CHARACTERS + " Unicode characters; attempts must be positive");
        this.client = client; this.output = output; this.attempts = attempts; this.maxChars = maxChars;
        this.modelSettings = Map.copyOf(modelSettings); this.budget = budget;
    }
    long attemptedCalls() { return calls.get(); }
    Map<String, Object> modelSettings() {
        return TravelerOutputContract.requestSettings(modelSettings, TravelerOutputContract.memory(maxChars));
    }

    static String render(Context c) {
        return render(c, RECENT_EXPERIENCE_LIMIT);
    }
    static String render(Context c, int window) {
        validate(c, window);
        var s = new StringBuilder();
        s.append("AVAILABLE ROUTE IDENTIFIERS FOR THIS TRIP: ").append(Json.write(c.availableRouteIds())).append(".\n");
        if (c.availableRouteIds().size() == 1) s.append("Only one route is available; do not plan to switch to an invented alternative.\n");
        if (!c.routeAttributes().isEmpty()) {
            s.append("ROUTE ATTRIBUTES\ncolumns=[routeId,distance_m,freeFlowRoad_m,baseDistanceCost]\n");
            for (var r : c.routeAttributes()) {
                s.append(Json.write(List.of(r.routeId(), Math.round(r.distanceMeters()),
                        TravelerPromptRenderer.durationMinutes(r.freeFlowRoadSeconds()),
                        TravelerPromptRenderer.compactMoney(r.baseDistanceCost())))).append('\n');
            }
        }
        TravelerPromptRenderer.appendPersonalInformation(s, c.personAttributes(), c.profile(), c.destinationPurpose());
        if (c.plannedDepartureSeconds() != null)
            s.append("Original planned departure: ").append(TravelerPromptRenderer.clock(c.plannedDepartureSeconds())).append(".\n");
        if (c.latestArrivalSeconds() != null)
            s.append("Required arrival by: ").append(TravelerPromptRenderer.clock(c.latestArrivalSeconds())).append(".\n");
        else s.append("No arrival deadline is supplied for this destination.\n");
        s.append("REFLECT AFTER SIMULATION DAY ").append(c.day()).append('\n');
        s.append("Recent factual window includes today: simulation days ").append(c.recentExperiences().getFirst().day())
                .append(" through ").append(c.day()).append(". The previous summary is continuous personal memory, not part of this window.\n");
        s.append("YOUR PREVIOUS SELF-WRITTEN MEMORY\n");
        if (c.previousMemory().isBlank()) s.append("Empty; no pre-experiment experiences are assumed.\n");
        else s.append("Last updated after simulation day ").append(c.previousMemoryDay()).append(".\n").append(c.previousMemory()).append('\n');
        appendRecentSummary(s, c);
        TravelerPromptRenderer.appendExperiences(s, c.recentExperiences(), "RECENT ACTUAL EXPERIENCES INCLUDING TODAY, OLDEST FIRST",
                true, c.plannedDepartureSeconds(), true, c.latestArrivalSeconds());
        if (c.personalPayments() != null && !c.personalPayments().isEmpty()) {
            s.append("YOUR OWN ACTUAL PAID ROAD ENTRIES, INCLUDING OTHER TRIPS\ncolumns=[day,linkId,entry_s,amount]\n");
            c.personalPayments().forEach(e -> TravelerPromptRenderer.appendPayment(s, e));
        }
        TravelerFactLedger.append(s, c.ledger(), c.day());
        s.append("Update your notes for future days.\n");
        return s.toString();
    }

    private static void appendRecentSummary(StringBuilder s, Context c) {
        var facts = c.recentExperiences();
        int days = c.day() - facts.getFirst().day() + 1;
        long completed = facts.stream().filter(e -> e.arrivalSeconds() != null && !e.stuck()).count();
        s.append("Recent ").append(days).append("-day summary (").append(completed).append('/').append(facts.size()).append(" completed): ");
        var parts = new ArrayList<String>();
        if (c.latestArrivalSeconds() == null) {
            parts.add("punctuality unavailable (no arrival deadline)");
        } else {
            var assessed = facts.stream().map(TravelerPromptRenderer::assessedLateness).filter(Objects::nonNull).toList();
            if (assessed.isEmpty()) {
                parts.add("punctuality unavailable (no completed arrival with a measured lateness)");
            } else {
                var late = assessed.stream().filter(t -> t > 0).mapToDouble(Double::doubleValue).summaryStatistics();
                long onTime = assessed.size() - late.getCount();
                int unassessed = facts.size() - assessed.size();
                var p = new StringBuilder();
                p.append("on-time ").append(onTime).append('/').append(assessed.size());
                if (late.getCount() > 0) {
                    String min = TravelerPromptRenderer.latenessMinutes(late.getMin());
                    String max = TravelerPromptRenderer.latenessMinutes(late.getMax());
                    p.append(" (").append(late.getCount()).append(" late, ")
                            .append(min.equals(max) ? "lateness " + min : "range " + min + " to " + max)
                            .append("; latest ").append(TravelerPromptRenderer.arrivalOutcome(facts.getLast())).append(')');
                }
                if (unassessed > 0) p.append(" (").append(unassessed).append(" without a punctuality result)");
                parts.add(p.toString());
            }
        }
        if (c.plannedDepartureSeconds() != null) {
            var shifts = facts.stream().map(TravelerMemory.Experience::selectedDepartureSeconds)
                    .filter(Objects::nonNull).mapToDouble(t -> t - c.plannedDepartureSeconds()).summaryStatistics();
            if (shifts.getCount() > 0) {
                parts.add("mean departure shift " + TravelerPromptRenderer.signedMinutes(shifts.getAverage()));
            }
        }
        var doors = facts.stream().map(TravelerMemory.Experience::doorSeconds)
                .filter(Objects::nonNull).mapToDouble(Double::doubleValue).summaryStatistics();
        if (doors.getCount() > 0) {
            String doorSummary = "mean door " + TravelerPromptRenderer.durationMinutes(doors.getAverage()) + "m";
            if (doors.getCount() >= 2) {
                doorSummary += " (range " + TravelerPromptRenderer.durationMinutes(doors.getMin())
                        + "m to " + TravelerPromptRenderer.durationMinutes(doors.getMax()) + "m)";
            }
            parts.add(doorSummary);
        }
        var waits = facts.stream().map(TravelerMemory.Experience::preTrafficWaitSeconds)
                .filter(Objects::nonNull).mapToDouble(Double::doubleValue).summaryStatistics();
        if (waits.getCount() > 0) {
            String waitSummary = "mean entry wait " + TravelerPromptRenderer.durationMinutes(waits.getAverage()) + "m";
            if (waits.getCount() != completed) waitSummary += " (" + waits.getCount() + "/" + facts.size() + ")";
            parts.add(waitSummary);
        }
        var inNetwork = facts.stream().map(TravelerMemory.Experience::inNetworkSeconds)
                .filter(Objects::nonNull).mapToDouble(Double::doubleValue).summaryStatistics();
        if (inNetwork.getCount() > 0) {
            parts.add("mean in-network " + TravelerPromptRenderer.durationMinutes(inNetwork.getAverage()) + "m");
        } else {
            var cars = facts.stream().map(TravelerMemory.Experience::carSeconds)
                    .filter(Objects::nonNull).mapToDouble(Double::doubleValue).summaryStatistics();
            if (cars.getCount() > 0) {
                parts.add("mean car " + TravelerPromptRenderer.durationMinutes(cars.getAverage()) + "m");
            }
        }
        if (c.latestArrivalSeconds() != null) {
            var margins = facts.stream().filter(e -> e.arrivalSeconds() != null && !e.stuck())
                    .mapToDouble(e -> c.latestArrivalSeconds() - e.arrivalSeconds()).summaryStatistics();
            if (margins.getCount() > 0) {
                parts.add("mean arrival margin " + TravelerPromptRenderer.signedMinutes(margins.getAverage()));
            }
        }
        var tolls = facts.stream().map(TravelerMemory.Experience::tollPaid)
                .filter(Objects::nonNull).mapToDouble(Double::doubleValue).summaryStatistics();
        if (tolls.getCount() > 0) {
            parts.add("mean congestion toll " + TravelerPromptRenderer.compactMoney(tolls.getAverage()));
        }
        s.append(String.join("; ", parts)).append(".\n");
    }

    static void validate(Context c) {
        validate(c, RECENT_EXPERIENCE_LIMIT);
    }
    static void validate(Context c, int window) {
        if (c.day() < 0 || c.previousMemory() == null || c.recentExperiences() == null || c.recentExperiences().isEmpty()
                || c.recentExperiences().size() > window
                || c.latestArrivalSeconds() != null && (!Double.isFinite(c.latestArrivalSeconds()) || c.latestArrivalSeconds() < 0)
                || c.availableRouteIds() == null || c.availableRouteIds().isEmpty()
                || c.availableRouteIds().size() > 4 || new HashSet<>(c.availableRouteIds()).size() != c.availableRouteIds().size()
                || c.availableRouteIds().stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,64}"))
                || c.previousMemory().isBlank() != (c.previousMemoryDay() == null)
                || c.previousMemoryDay() != null && (c.previousMemoryDay() < 0 || c.previousMemoryDay() >= c.day()))
            throw new IllegalArgumentException("Invalid post-simulation memory context");
        if (c.plannedDepartureSeconds() != null && (!Double.isFinite(c.plannedDepartureSeconds()) || c.plannedDepartureSeconds() < 0))
            throw new IllegalArgumentException("Invalid original planned departure");
        if (!c.routeAttributes().isEmpty()) {
            if (!c.routeAttributes().stream().map(RouteAttribute::routeId).toList().equals(c.availableRouteIds()))
                throw new IllegalArgumentException("Route attributes must match availableRouteIds in order");
            for (var r : c.routeAttributes()) {
                if (!Double.isFinite(r.distanceMeters()) || r.distanceMeters() < 0
                        || !Double.isFinite(r.freeFlowRoadSeconds()) || r.freeFlowRoadSeconds() < 0
                        || !Double.isFinite(r.baseDistanceCost()))
                    throw new IllegalArgumentException("Invalid static route attribute");
            }
        }
        TravelerFactLedger.validate(c.ledger(), c.day());
        int last = -1;
        for (var e : c.recentExperiences()) {
            if (e.day() <= last || e.day() > c.day() || e.day()<Math.max(0,c.day()-window+1) || !c.availableRouteIds().contains(e.routeId()))
                throw new IllegalArgumentException("Unordered/future memory experience or unknown route");
            last = e.day();
            for (Double t : Arrays.asList(e.carSeconds(), e.arrivalSeconds(), e.lateSeconds(), e.departureSeconds(), e.doorSeconds(), e.preTrafficWaitSeconds()))
                if (t != null && (!Double.isFinite(t) || t < 0)) throw new IllegalArgumentException("Invalid actual memory time");
            e.inNetworkSeconds();
            if (e.tollPaid() != null && (!Double.isFinite(e.tollPaid()) || e.tollPaid() < 0))
                throw new IllegalArgumentException("Invalid actual toll payment in memory");
        }
        if (last != c.day()) throw new IllegalArgumentException("Today's actual result is required before reflection");
        if (c.personalPayments() != null) for (var payment : c.personalPayments())
            TravelerPromptRenderer.validatePayment(payment, c.day() + 1);
    }

    static int targetCharacters(int maxChars) {
        return Math.min(TARGET_CHARACTERS, maxChars);
    }

    private static String renderReflectionTemplate(int interval, int maxChars, boolean hasLedger) {
        String rendered = REFLECTION_TEMPLATE;
        rendered = PromptTemplates.replaceRequired(rendered, "{{recentWindowPhrase}}",
                interval == 1 ? "last day" : "last " + interval + " days");
        rendered = PromptTemplates.replaceRequired(rendered, "{{intervalLogPhrase}}", interval + "-day log");
        rendered = PromptTemplates.replaceRequired(rendered, "{{memoryBudgetScope}}", hasLedger
                ? "Personal notes share one summary budget; the supplied ledger separately records past trip outcomes."
                : "All lasting information, including remembered charging roads and payments, shares this one summary budget.");
        rendered = PromptTemplates.replaceRequired(rendered, "{{targetCharacters}}",
                Integer.toString(targetCharacters(maxChars)));
        return TravelerPromptRenderer.FACT_RULES + PromptTemplates.requireNoPlaceholders(rendered);
    }

    static String systemForInterval(int interval, int maxChars) {
        return systemForInterval(interval, maxChars, false);
    }

    static String systemForInterval(int interval, int maxChars, boolean hasLedger) {
        return renderReflectionTemplate(interval, maxChars, hasLedger)
                + "Keep memory within " + maxChars + " Unicode characters, including spaces and punctuation.\n";
    }

    Update update(Context context) {
        int window = reflectionInterval;
        String base = render(context, window), system = systemForInterval(reflectionInterval, maxChars, context.ledger() != null);
        if (!memoryVariant.equals("original")) system += " Count each simulation day only once; the old summary and recent records can overlap. Ledger facts, when present, take precedence over notes.\n";
        var schema = TravelerOutputContract.memory(maxChars);
        var requestSettings = TravelerOutputContract.requestSettings(modelSettings, schema);
        var knownRouteIds = new LinkedHashSet<>(context.availableRouteIds());
        String error = null; long started = System.nanoTime();
        String contextJson = Json.write(context);
        String contextHash = TravelerPromptRenderer.hash(contextJson);
        output.appendRawJsonLine("memory-contexts.jsonl", contextJson);
        boolean dedup = deduplicatePromptMetadata;
        String systemPromptHash = dedup ? output.registerPromptTemplate("traveler_memory", system) : null;
        if (context.ledger() != null) output.appendLine("ledger-views.jsonl", Map.of("day",context.day(),"personId",context.personId(),"tripId",context.tripId(),"phase","reflection","view",context.ledger(),"viewHash",TravelerPromptRenderer.hash(Json.write(context.ledger()))));
        for (int attempt = 1; attempt <= attempts; attempt++) {
            budget.reserve(); calls.incrementAndGet();
            String user = base + (error == null ? "" : "\nYour previous output was invalid: " + error
                    + ". Consolidate shorter notes, at most " + maxChars + " characters."
                    + " Return only a complete memory JSON object; all factual inputs remain unchanged.");
            var log = new LinkedHashMap<String, Object>();
            log.put("day", context.day()); log.put("tripId", context.tripId()); log.put("personId", context.personId());
            log.put("attempt", attempt); log.put("repairCount", attempt - 1); log.put("templateVersion", VERSION);
            log.put("contextHash", contextHash);
            if (dedup) {
                log.put("systemPromptHash", systemPromptHash);
            } else {
                log.put("system", system); log.put("user", user);
                log.put("modelSettings", requestSettings); log.put("outputSchema", schema);
            }
            log.put("targetCharacters", targetCharacters(maxChars)); log.put("maxCharacters", maxChars);
            log.put("outputContractVersion", TravelerOutputContract.VERSION);
            log.put("availableRouteIds", context.availableRouteIds());
            long callStart = System.nanoTime(); LlmResponse response;
            try { response = client.complete("traveler_memory", system, user, schema); }
            catch (RuntimeException failure) {
                if (dedup) log.put("user", user);
                log.put("elapsedMillis", elapsed(callStart)); log.put("error", failure.toString());
                log.put("response", null); log.put("usage", null); log.put("valid", false); log.put("failureKind", "call");
                output.appendLine("memory-attempts.jsonl", log); output.flush(); throw failure;
            }
            log.put("elapsedMillis", elapsed(callStart)); log.put("response", response.content());
            TravelerOutputContract.responseMetadata(log, response);
            log.put("usageReported", response.usageReported());
            log.put("usage", TravelerOutputContract.usage(response));
            if (response.usageReported() && response.promptTokens() > PROMPT_TOKEN_WARNING_THRESHOLD)
                log.put("promptTokenWarningThreshold", PROMPT_TOKEN_WARNING_THRESHOLD);
            String text = null;
            try {
                TravelerOutputContract.requireNotTruncated(response);
                var raw=Json.readStrictTree(response.content());
                if(raw!=null && raw.path("memory").isTextual()) log.put("memoryCharacters",raw.get("memory").asText().codePointCount(0,raw.get("memory").asText().length()));
                text=parseMemory(response.content(),maxChars);
                log.put("memoryCharacters",text.codePointCount(0,text.length()));
                var unknown = TravelerOutputContract.unknownRouteReferences(text, knownRouteIds);
                log.put("unknownRouteReferences", unknown);
                // Route-reference diagnostics are recorded without triggering retries.
                error = null;
            } catch (java.io.IOException | IllegalArgumentException invalid) { error = invalid.getMessage(); }
            if (dedup && (error != null || attempt > 1)) log.put("user", user);
            log.put("error", error); log.put("valid", error == null); log.put("failureKind", error == null ? null : "output");
            output.appendLine("memory-attempts.jsonl", log);
            if (error == null) return new Update(text, attempt - 1, elapsed(started));
        }
        output.flush();
        throw new LlmException("Morning memory for " + context.tripId() + " exhausted " + attempts
                + " output attempts on day " + context.day() + ": " + error);
    }

    static String parseMemory(String content,int maxChars) {
        com.fasterxml.jackson.databind.JsonNode node;
        try { node=Json.readStrictTree(content); }
        catch(java.io.IOException invalid) { throw new IllegalArgumentException("Memory must be one complete JSON object without duplicate keys, prose or code fences"); }
        if(node==null || !node.isObject() || node.size()!=1 || !node.path("memory").isTextual() || node.get("memory").asText().isBlank())
            throw new IllegalArgumentException("Only one nonempty memory string is allowed");
        String text=node.get("memory").asText();
        if(text.codePointCount(0,text.length())>maxChars) throw new IllegalArgumentException("Memory exceeds "+maxChars+" characters");
        return text;
    }
    private static double elapsed(long start) { return (System.nanoTime() - start) / 1_000_000.0; }
}
