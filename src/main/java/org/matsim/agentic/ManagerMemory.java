package org.matsim.agentic;

import java.util.*;

/** A reflection worker returns notes only; the simulation thread commits them after a successful call. */
final class ManagerMemory {
    static final String VERSION = "morning-manager-memory-v5-entry-queues";
    static final String SAME_AS_TODAY = "same_as_today";
    static final String SYSTEM = PromptTemplates.load("manager-reflection.txt");
    record Update(boolean accepted, String memory, String error, int calls, String contextHash) {}
    private final LlmClient client;
    private final OutputWriter output;
    private final LlmRequestBudget budget;
    private final int attempts;
    private final Map<String, Object> settings;
    private final java.util.concurrent.atomic.AtomicLong attemptedCalls=new java.util.concurrent.atomic.AtomicLong();

    ManagerMemory(LlmClient client, OutputWriter output, LlmRequestBudget budget, int attempts,
                         Map<String, Object> settings) {
        this.client=client; this.output=output; this.budget=budget; this.attempts=attempts; this.settings=settings;
    }

    Update update(Map<String, Object> context) {
        String base=Json.write(context), hash=TravelerPromptRenderer.hash(base), error=null;
        var outputSchema=schema();
        String system=TravelerOutputContract.jsonObjectSystem(SYSTEM,settings,outputSchema);
        int day=((Number)context.get("day")).intValue(), calls=0;
        output.appendRawJsonLine("manager-memory-contexts.jsonl", base);
        for (int attempt=1; attempt<=attempts; attempt++) {
            if (Thread.currentThread().isInterrupted()) return new Update(false,null,"Reflection interrupted",calls,hash);
            try { budget.reserve(); } catch (LlmException exhausted) { error=exhausted.getMessage(); break; }
            calls++; attemptedCalls.incrementAndGet();
            String user=base+(error==null ? "" : "\nPrevious output was invalid: "+error+". Return only valid replacement memory JSON.");
            var log=new LinkedHashMap<String,Object>();
            log.put("day",day); log.put("role","manager-memory"); log.put("attempt",attempt); log.put("templateVersion",VERSION);
            log.put("contextHash",hash); log.put("system",system); log.put("user",user);
            log.put("requestHash",TravelerPromptRenderer.hash(system+"\n"+user));
            log.put("systemCharacters",system.length()); log.put("userCharacters",user.length());
            log.put("outputSchema",outputSchema); log.put("modelSettings",TravelerOutputContract.requestSettings(settings,outputSchema));
            long start=System.nanoTime();
            try {
                var response=client.complete("manager-memory",system,user,outputSchema);
                if (Thread.currentThread().isInterrupted()) return new Update(false,null,"Reflection interrupted",calls,hash);
                log.put("response",response.content()); TravelerOutputContract.responseMetadata(log,response);
                log.put("usageReported",response.usageReported()); log.put("usage",TravelerOutputContract.usage(response));
                try {
                    TravelerOutputContract.requireNotTruncated(response);
                    var node=Json.readStrictTree(response.content());
                    if(node==null || !node.isObject() || node.size()!=1 || !node.path("memory").isTextual())
                        throw new IllegalArgumentException("Reflection must contain only a memory string; it cannot change policy");
                    String notes=node.get("memory").asText();
                    if(notes.isBlank()) throw new IllegalArgumentException("Manager memory must be nonempty");
                    int words=PricingManager.wordCount(notes);
                    if(words>PricingManager.MEMORY_MAX_WORDS)
                        throw new IllegalArgumentException("Manager memory has "+words+" words, exceeding the "
                                +PricingManager.MEMORY_MAX_WORDS+"-word limit; condense to "
                                +PricingManager.MEMORY_TARGET_MIN_WORDS+"-"+PricingManager.MEMORY_TARGET_MAX_WORDS+" words");
                    log.put("valid",true); log.put("elapsedMillis",(System.nanoTime()-start)/1_000_000.0);
                    output.appendLine("manager-memory-attempts.jsonl",log);
                    return new Update(true,notes,null,calls,hash);
                } catch(java.io.IOException | IllegalArgumentException invalid) {
                    error=invalid.getMessage(); log.put("failureKind","output");
                }
            } catch(RuntimeException failure) {
                error=failure.toString(); log.put("failureKind","call");
                if(Thread.currentThread().isInterrupted()) return new Update(false,null,error,calls,hash);
                log.put("valid",false); log.put("error",error); log.put("elapsedMillis",(System.nanoTime()-start)/1_000_000.0);
                output.appendLine("manager-memory-attempts.jsonl",log);
                return new Update(false,null,error,calls,hash);
            }
            log.put("valid",false); log.put("error",error); log.put("elapsedMillis",(System.nanoTime()-start)/1_000_000.0);
            output.appendLine("manager-memory-attempts.jsonl",log);
        }
        return new Update(false,null,error,calls,hash);
    }

    static Map<String,Object> schema() {
        return Map.of("type","object","properties",Map.of("memory",Map.of("type","string","minLength",1)),
                "required",List.of("memory"),"additionalProperties",false);
    }
    long attemptedCalls() { return attemptedCalls.get(); }
}
