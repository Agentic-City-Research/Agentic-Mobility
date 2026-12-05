package org.matsim.agentic;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** The live and replay adapter share prompts, validation, repair and audit logging. */
final class MorningLlmPolicy implements MorningRoutePolicy {
    static final String SYSTEM = MorningPromptRenderer.SYSTEM;
    private final LlmClient client;
    private final OutputWriter output;
    private final int repairAttempts, reasonMaxChars;
    private final MorningRequestBudget budget;
    private final Map<String, Object> modelSettings;
    private final MorningPromptRenderer renderer;
    private MorningSemanticReview semanticReview;
    private final AtomicLong attemptedCalls = new AtomicLong();

    MorningLlmPolicy(LlmClient client, OutputWriter output, int repairAttempts) {
        this(client, output, repairAttempts, 0);
    }
    MorningLlmPolicy(LlmClient client, OutputWriter output, int repairAttempts, int maxRequests) {
        this(client, output, repairAttempts, maxRequests, 120, Map.of());
    }
    MorningLlmPolicy(LlmClient client, OutputWriter output, int repairAttempts, int maxRequests,
                     int reasonMaxChars, Map<String, Object> modelSettings) {
        this(client, output, repairAttempts, reasonMaxChars, modelSettings, new MorningRequestBudget(maxRequests));
    }
    MorningLlmPolicy(LlmClient client, OutputWriter output, int repairAttempts,
                     int reasonMaxChars, Map<String, Object> modelSettings, MorningRequestBudget budget) {
        this(client, output, repairAttempts, reasonMaxChars, modelSettings, budget, new MorningPromptRenderer());
    }
    MorningLlmPolicy(LlmClient client, OutputWriter output, int repairAttempts,
                     int reasonMaxChars, Map<String, Object> modelSettings, MorningRequestBudget budget, MorningPromptRenderer renderer) {
        if (repairAttempts < 1 || reasonMaxChars < 1) throw new IllegalArgumentException("Invalid LLM policy limits");
        this.client = client; this.output = output; this.repairAttempts = repairAttempts;
        this.budget = budget; this.reasonMaxChars = reasonMaxChars;
        this.modelSettings = Collections.unmodifiableMap(new LinkedHashMap<>(modelSettings));
        this.renderer = renderer;
    }
    long attemptedCalls() { return attemptedCalls.get(); }
    void setSemanticReview(MorningSemanticReview review) { semanticReview=review; }

    @Override public Decision choose(Context context) {
        boolean joint = !context.departureOptions().isEmpty();
        String basePrompt = renderer.render(context), system = renderer.system(reasonMaxChars, context);
        List<String> routeIds = context.candidates().stream().map(Option::routeId).toList();
        var departures = context.departureOptions().stream().map(DepartureOption::departureSeconds).toList();
        var displayedDepartures = renderer.displayedDepartures(context).stream().map(DepartureOption::departureSeconds).toList();
        var schema = MorningOutputContract.choice(routeIds, reasonMaxChars, departures);
        var requestSettings = MorningOutputContract.requestSettings(modelSettings, schema);
        String error = null;
        long started = System.nanoTime();
        String contextHash = MorningPromptRenderer.hash(Json.write(context));
        String promptHash = MorningPromptRenderer.hash(system + "\n" + basePrompt);
        output.appendLine("decision-contexts.jsonl", context);
        if (context.ledger() != null) output.appendLine("ledger-views.jsonl", Map.of("day",context.day(),"personId",context.personId(),"tripId",context.tripId(),"phase","decision","view",context.ledger(),"viewHash",MorningPromptRenderer.hash(Json.write(context.ledger()))));
        for (int attempt = 1; attempt <= repairAttempts; attempt++) {
            budget.reserve(); attemptedCalls.incrementAndGet();
            String user = basePrompt + (error == null ? "" : "\nYour previous response was invalid. " + error
                    + "\nAllowed routeId values are exactly " + Json.write(routeIds)
                    + ". Do not follow old notes that suggest an unavailable route. "
                    + (joint ? "Allowed departureSeconds: " + Json.write(displayedDepartures) + ". Return routeId, departureSeconds and reason" : "Return only routeId and one short reason")
                    + " (at most " + reasonMaxChars + " characters); finish the JSON object. All trip facts remain unchanged.");
            Map<String, Object> log = new LinkedHashMap<>();
            log.put("day", context.day()); log.put("tripId", context.tripId()); log.put("personId", context.personId());
            log.put("attempt", attempt); log.put("repairCount", attempt - 1); log.put("templateVersion", MorningPromptRenderer.version(context));
            log.put("contextHash", contextHash); log.put("basePromptHash", promptHash);
            log.put("system", system); log.put("user", user); log.put("modelSettings", requestSettings);
            log.put("outputContractVersion", MorningOutputContract.VERSION); log.put("outputSchema", schema);
            log.put("candidateOrder", routeIds); log.put("candidateCount", routeIds.size());
            if (joint) log.put("displayedDepartureSeconds", displayedDepartures);
            log.put("routeChoiceEligible", routeIds.size() > 1);
            log.put("memoryUnknownRouteReferences", MorningOutputContract.unknownRouteReferences(context.memorySummary(), routeIds));
            long callStart = System.nanoTime();
            LlmResponse response;
            try { response = client.complete("traveler", system, user, schema); }
            catch (RuntimeException failure) {
                log.put("elapsedMillis", elapsed(callStart)); log.put("error", failure.toString());
                log.put("response", null); log.put("usage", null); log.put("valid", false); log.put("failureKind", "call");
                output.attempt(log); output.flush();
                throw failure;
            }
            log.put("elapsedMillis", elapsed(callStart)); log.put("response", response.content());
            MorningOutputContract.responseMetadata(log, response);
            log.put("usage", MorningOutputContract.usage(response));
            log.put("usageReported", response.usageReported());
            Decision decision = null;
            try {
                MorningOutputContract.requireNotTruncated(response);
                decision=parseDecision(response.content(),context,reasonMaxChars); error=null;
            } catch (LlmException | IllegalArgumentException invalid) { error = invalid.getMessage(); }
            log.put("error", error); log.put("valid", error == null); log.put("failureKind", error == null ? null : "output");
            output.attempt(log);
            if (error == null) {
                String reviewStatus="disabled";
                if(semanticReview!=null) {
                    var lockedSchema=MorningOutputContract.choice(List.of(decision.routeId()),reasonMaxChars,
                            joint?List.of(decision.departureSeconds()):List.of());
                    var reviewed=semanticReview.review(context.day(),context.tripId(),context.personId(),"decision",response.content(),
                            MorningPromptRenderer.decisionReviewFacts(context),context.memorySummary(),lockedSchema,"reason",
                            node -> parseDecision(Json.write(node),context,reasonMaxChars));
                    decision=parseDecision(Json.write(reviewed.output()),context,reasonMaxChars); reviewStatus=reviewed.status();
                }
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("day", context.day()); result.put("tripId", context.tripId()); result.put("personId", context.personId());
                result.put("semanticReviewEnabled",semanticReview!=null); result.put("semanticReviewStatus",reviewStatus);
                result.put("routeId", decision.routeId()); result.put("reason", decision.reason());
                result.put("departureSeconds", decision.departureSeconds());
                result.put("repairCount", attempt - 1); result.put("calls", attempt); result.put("elapsedMillis", elapsed(started));
                result.put("contextHash", contextHash); result.put("basePromptHash", promptHash);
                result.put("modelSettings", requestSettings); result.put("candidateOrder", routeIds);
                if (joint) result.put("displayedDepartureSeconds", displayedDepartures);
                result.put("outputContractVersion", MorningOutputContract.VERSION); result.put("outputSchema", schema);
                result.put("candidateCount", routeIds.size()); result.put("routeChoiceEligible", routeIds.size() > 1);
                MorningOutputContract.responseMetadata(result, response);
                output.appendLine("llm-results.jsonl", result);
                return decision;
            }
        }
        output.flush();
        throw new LlmException("Morning traveler " + context.tripId() + " exhausted " + repairAttempts
                + " output attempts on day " + context.day() + ": " + error);
    }
    static Decision parseDecision(String content,Context context,int reasonMaxChars) {
        boolean joint=!context.departureOptions().isEmpty(); com.fasterxml.jackson.databind.JsonNode node;
        try { node=MorningSemanticReview.strict(content); }
        catch(java.io.IOException invalid) { throw new IllegalArgumentException("Response must be exactly one JSON object without duplicate keys, prose or code fences"); }
        if(node==null || !node.isObject() || node.size()!=(joint?3:2) || !node.path("routeId").isTextual()
                || !node.path("reason").isTextual() || node.path("reason").asText().isBlank()
                || joint && !node.path("departureSeconds").isNumber())
            throw new IllegalArgumentException(joint?"Required fields: routeId, numeric departureSeconds, nonempty reason only":"Only string routeId and nonempty reason are allowed; no other fields");
        String reason=node.get("reason").asText();
        if(reason.codePointCount(0,reason.length())>reasonMaxChars) throw new IllegalArgumentException("Reason exceeds "+reasonMaxChars+" characters");
        String route=node.get("routeId").asText();
        if(context.candidates().stream().noneMatch(o -> o.routeId().equals(route)))
            throw new IllegalArgumentException("routeId must be one of "+Json.write(context.candidates().stream().map(Option::routeId).toList())
                    +"; unavailable routes are not actions, regardless of memory or punctuality preferences");
        return MorningRoutePolicy.validate(context,new Decision(route,reason,joint?node.get("departureSeconds").asDouble():null));
    }
    private static double elapsed(long start) { return (System.nanoTime() - start) / 1_000_000.0; }
}
