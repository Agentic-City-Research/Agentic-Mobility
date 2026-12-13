package org.matsim.agentic;

import picocli.CommandLine.Option;

/** Traveler reflection overrides, applied to a copy of the decision configuration. */
final class TravelerMemoryModelOptions {
    @Option(names = "--memory-generation-params", description = "Replace decision provider-specific JSON for traveler reflection")
    String generationParams;
    @Option(names = "--memory-thinking") String thinking;
    @Option(names = "--memory-temperature") Double temperature;
    @Option(names = "--memory-top-p") Double topP;
    @Option(names = "--memory-generation-seed") Integer generationSeed;

    LlmClientConfig resolve(LlmClientConfig decision, int tokens) {
        var config = decision.withOutputLimit(tokens);
        if (generationParams != null) config.generationParams = generationParams;
        if (thinking != null) config.thinking = thinking;
        if (temperature != null) config.temperature = temperature;
        if (topP != null) config.topP = topP;
        if (generationSeed != null) config.generationSeed = generationSeed;
        config.generationSettings();
        return config;
    }
}
