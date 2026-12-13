package org.matsim.agentic;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Post-QSim reflection; returns a proposal, never mutates trip state inside a worker. */
final class TravelerMemoryReflector {
    static final String VERSION = "morning-reflection-v13-punctuality-correction";
    static final int RECENT_EXPERIENCE_LIMIT = 5;
    static final int TARGET_CHARACTERS = 240;
    static final int MAX_CHARACTERS = 500;
    static final String SYSTEM = TravelerPromptRenderer.FACT_RULES + PromptTemplates.load("traveler-reflection.txt");
    record Context(int day, String tripId, String personId, String destinationPurpose,
                   Double latestArrivalSeconds, Map<String, Object> personAttributes, TravelerProfile profile,
                   String previousMemory, Integer previousMemoryDay,
                   List<TravelerMemory.Experience> recentExperiences, List<String> availableRouteIds,
                   String informationGroup, List<TravelerDecisionPolicy.TollObservation> personalPayments, TravelerFactLedger.View ledger,
                   Double plannedDepartureSeconds) {
        public Context(int day, String tripId, String personId, String destinationPurpose, Double latestArrivalSeconds, Map<String, Object> personAttributes, TravelerProfile profile, String previousMemory, Integer previousMemoryDay, List<TravelerMemory.Experience> recentExperiences, List<String> availableRouteIds, String informationGroup, List<TravelerDecisionPolicy.TollObservation> personalPayments) {
            this(day, tripId, personId, destinationPurpose, latestArrivalSeconds, personAttributes, profile, previousMemory, previousMemoryDay, recentExperiences, availableRouteIds, informationGroup, personalPayments, null, null);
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
        appendPunctualitySummary(s, c);
        TravelerPromptRenderer.appendExperiences(s,c.recentExperiences(), "RECENT ACTUAL EXPERIENCES INCLUDING TODAY, OLDEST FIRST",
                false, c.plannedDepartureSeconds(), true);
        if (c.personalPayments() != null && !c.personalPayments().isEmpty()) {
            s.append("YOUR OWN ACTUAL PAID ROAD ENTRIES, INCLUDING OTHER TRIPS\ncolumns=[day,linkId,entry_s,amount]\n");
            c.personalPayments().forEach(e -> TravelerPromptRenderer.appendPayment(s, e));
        }
        TravelerFactLedger.append(s, c.ledger(), c.day());
        s.append("Update your notes for future days.\n");
        return s.toString();
    }

    private static void appendPunctualitySummary(StringBuilder s, Context c) {
        var facts = c.recentExperiences();
        int days = c.day() - facts.getFirst().day() + 1;
        s.append("Recent ").append(days).append("-day punctuality: ");
        if (c.latestArrivalSeconds() == null) {
            s.append("unavailable (no arrival deadline).\n");
            return;
        }
        var assessed = facts.stream().map(TravelerPromptRenderer::assessedLateness).filter(Objects::nonNull).toList();
        if (assessed.isEmpty()) {
            s.append("unavailable (no completed arrival with a measured lateness).\n");
            return;
        }
        var late = assessed.stream().filter(t -> t > 0).mapToDouble(Double::doubleValue).summaryStatistics();
        int unassessed = facts.size() - assessed.size();
        s.append(late.getCount()).append('/').append(assessed.size()).append(" late (");
        if (late.getCount() == 0) {
            s.append(unassessed == 0 ? "all on time" : "all assessed trips on time");
        } else {
            String min = TravelerPromptRenderer.latenessMinutes(late.getMin());
            String max = TravelerPromptRenderer.latenessMinutes(late.getMax());
            if (min.equals(max)) s.append("lateness ").append(min);
            else s.append("range ").append(min).append(" to ").append(max);
            s.append("; latest ").append(TravelerPromptRenderer.arrivalOutcome(facts.getLast()));
        }
        if (unassessed > 0) s.append("; ").append(unassessed).append(" without a punctuality result");
        s.append(").\n");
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
        TravelerFactLedger.validate(c.ledger(), c.day());
        int last = -1;
        for (var e : c.recentExperiences()) {
            if (e.day() <= last || e.day() > c.day() || e.day()<Math.max(0,c.day()-window+1) || !c.availableRouteIds().contains(e.routeId()))
                throw new IllegalArgumentException("Unordered/future memory experience or unknown route");
            last = e.day();
            for (Double t : Arrays.asList(e.carSeconds(), e.arrivalSeconds(), e.lateSeconds(), e.departureSeconds(), e.doorSeconds()))
                if (t != null && (!Double.isFinite(t) || t < 0)) throw new IllegalArgumentException("Invalid actual memory time");
            if (e.tollPaid() != null && (!Double.isFinite(e.tollPaid()) || e.tollPaid() < 0))
                throw new IllegalArgumentException("Invalid actual toll payment in memory");
        }
        if (last != c.day()) throw new IllegalArgumentException("Today's actual result is required before reflection");
        if (c.personalPayments() != null) for (var payment : c.personalPayments())
            TravelerPromptRenderer.validatePayment(payment, c.day() + 1);
    }

    static String systemForInterval(int interval, int maxChars) {
        return (SYSTEM + "Keep memory within " + maxChars + " Unicode characters, including spaces and punctuation.\n")
                .replace("last three days", interval == 1 ? "last day" : "last " + interval + " days")
                .replace("three-day log", interval + "-day log");
    }

    Update update(Context context) {
        int window = reflectionInterval;
        String base = render(context, window), system = systemForInterval(reflectionInterval, maxChars);
        if (!memoryVariant.equals("original")) system += " Count each simulation day only once; the old summary and recent records can overlap. Ledger facts, when present, take precedence over notes.\n";
        if (context.ledger() != null) system = system.replace("All lasting information, including remembered charging roads and payments, shares this one summary budget.", "Personal notes share one summary budget; the supplied ledger separately records past trip outcomes.");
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
            log.put("targetCharacters", TARGET_CHARACTERS); log.put("maxCharacters", maxChars);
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
