package org.matsim.agentic;

import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.*;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.controler.OutputDirectoryLogging;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.gbl.MatsimRandom;
import picocli.CommandLine;
import picocli.CommandLine.*;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.BiFunction;

/** Public-scenario runner; native full-day replanning with an optional morning policy overlay. */
@Command(name = "morning-experiment", mixinStandardHelpOptions = true,
        description = "Full-day MATSim experiment with optional controlled travelers and congestion pricing.")
public final class AgenticMobilityRunner implements Callable<Integer> {
    static final double STORAGE_CAPACITY_EXPONENT = 0.75;
    @Option(names = "--config", defaultValue = "scenarios/SiouxFalls-public/config.xml") Path configFile;
    @Option(names = "--policy", defaultValue = "mnl", description = "Morning joint route/departure policy: llm | mnl") String policyName;
    @Option(names = "--python-agent-url", description = "Opt-in Python agent service base URL; requires --policy llm") String pythonAgentUrl;
    @Option(names = "--python-backend", description = "Required with --python-agent-url: baseline | v9 | concordia") String pythonBackend;
    @Option(names = "--python-embedding", defaultValue = "semantic", description = "Concordia embedding: semantic | lexical (legacy diagnostic)") String pythonEmbedding = "semantic";
    @Option(names = "--llm-agents", defaultValue = "0", description = "Hybrid: 0 for native baseline, all or a person count for morning policy control") String llmAgents;
    @Option(names = "--manager", description = "Enable autonomous all-day per-link congestion pricing in hybrid after 20 free days") boolean managerEnabled;
    @Option(names = "--fixed-toll-policy", description = "JSON rules file for fixed congestion pricing in hybrid, without a manager; mutually exclusive with --manager") Path fixedTollPolicyFile;
    @Option(names = "--fixed-toll-free-days", defaultValue = "20", description = "Initial unpriced simulation days before fixed tolls activate; 0 prices from the first day") int fixedTollFreeDays = 20;
    @Option(names = "--fixed-toll-withdrawal-day", description = "Zero-based iteration when the fixed toll is removed before replanning and decisions") Integer fixedTollWithdrawalDay;
    FixedTollPolicy fixedTollPolicy;
    @Option(names = "--manager-update-interval", defaultValue = "30", description = "Simulation days between manager updates; policies persist until the next accepted update") int managerUpdateInterval = PricingManager.UPDATE_INTERVAL;
    @Option(names = "--manager-variant", defaultValue = "grounded", description = "Manager decision protocol: grounded (default, C2) | exploratory (C3) | legacy (v5 C0)") String managerVariant = "grounded";
    @Option(names = "--manager-reflection-interval", defaultValue = "10", description = "Manager memory reflection interval in days, aligned before scheduled policy updates (1=daily, 10=default, 30=per cycle)") int managerReflectionInterval = PricingManager.DEFAULT_REFLECTION_INTERVAL;
    @Option(names = "--manager-max-output-tokens", defaultValue = "8192", description = "Scheduled manager policy response limit") int managerMaxOutputTokens = 8192;
    @Option(names = "--manager-memory-max-output-tokens", defaultValue = "2048", description = "Daily manager reflection response limit; target 400-600 English words") int managerMemoryMaxOutputTokens = 2048;
    @Option(names = "--informed-share", defaultValue = "0.5", description = "Fixed informed share among information-scope persons, 0..1") double informedShare = .5;
    @Option(names = "--information-scope", defaultValue = "controlled", description = "controlled | all; others retain native public-policy routing") String informationScope = "controlled";
    @Option(names = "--information-seed", description = "Independent stable information-group seed; defaults to population seed") Long informationSeed;
    @Option(names = "--toll-history-bin-seconds", defaultValue = "3600", description = "Match personal paid link observations in the same time-of-day bin") int tollHistoryBinSeconds = 3600;
    final LlmClientConfig llmConfig = TravelerModelOptions.travelerDefaults();
    @Mixin TravelerModelOptions modelOptions = new TravelerModelOptions();
    @Mixin ManagerModelOptions managerModelOptions = new ManagerModelOptions();
    private LlmClientConfig managerLlmConfig;
    @Option(names = "--concurrency", defaultValue = "8") int concurrency;
    @Option(names = "--repair-attempts", defaultValue = "3") int repairAttempts;
    @Option(names = "--timeout-seconds") int timeoutSeconds = llmConfig.timeoutSeconds;
    @Option(names = "--llm-stall-seconds") int stallSeconds = llmConfig.llmStallSeconds;
    @Option(names = "--manager-reflection-timeout-seconds",
            description = "Total timeout for daily manager reflection (including retries); defaults to --llm-stall-seconds")
    Integer managerReflectionTimeoutSeconds;
    @Option(names = "--max-requests") int maxRequests = llmConfig.maxRequests;
    TravelerDecisionPolicy policyOverride; // Package-level injection for deterministic integration tests, not a CLI option.
    static final BiFunction<LlmClientConfig, LlmUsageTracker, LlmClient> DEFAULT_CLIENT_FACTORY = OpenAiCompatibleLlmClient::new;
    BiFunction<LlmClientConfig, LlmUsageTracker, LlmClient> clientFactory = DEFAULT_CLIENT_FACTORY;
    @Option(names = "--seed") Long seed;
    @Option(names = {"--population-seed", "--sample-seed"}, defaultValue = "4711", description = "Fixed population sampling and default roster/profile/information seed; independent of --seed")
    long populationSeed = 4711;
    @Option(names = "--run-date", description = "Run label date YYYY-MM-DD; default today in Asia/Shanghai") String runDate;
    private String runName;
    private String parameterRunName;
    private ExperimentOutputLayout.Reservation outputReservation;
    @Option(names = "--days", description = "Number of simulated days; iteration 0 is included") Integer days;
    @Option(names = "--output", description = "Explicit directory override; default project output/<date and parameters>; existing names get -2, -3, ...") Path outputDirectory;
    @Option(names = "--demand", defaultValue = "200", description = "200: published doubled demand; 100: restored original persons") int demand;
    @Option(names = "--population", description = "Explicit population file override") Path populationFile;
    @Option(names = "--cohort-selection", defaultValue = "planned-arrival", description = "planned-arrival (default) | planned-departure; fixed membership from original input plans") String cohortSelection = "planned-arrival";
    @Option(names = "--planned-arrival-before", defaultValue = "32400", description = "Exclusive original destination activity start cutoff, seconds (09:00); no departure-window restriction") double plannedArrivalBefore = 32400;
    @Option(names = "--departure-before-seconds", defaultValue = "3600", description = "Earlier departure allowance relative to original input departure (60 minutes)") int departureBeforeSeconds = 3600;
    @Option(names = "--eta-window-days", defaultValue = "5", description = "Number of completed calendar days in the historical navigation window") int etaWindowDays = 5;
    @Option(names = "--eta-bin-seconds", defaultValue = "900", description = "Time-of-day bucket for historical road times and origin waiting") int etaBinSeconds = 900;
    @Option(names = "--eta-weighting", defaultValue = "equal-day", description = "equal-day or flow-weighted")
    String etaWeighting = "equal-day";
    @Option(names = "--eta-decay", defaultValue = "0.30", description = "Daily recency decay in [0, 0.9]; 0 gives no decay")
    double etaDecay = 0.30;
    @Option(names = "--eta-fifo-clamp", negatable = true, fallbackValue = "true",
            description = "Enforce ordered arrivals for the same route; log raw and corrected estimates")
    boolean etaFifoClamp;
    @Option(names = "--traveler-schedule-guidance", defaultValue = "none", description = "none or friction")
    String travelerScheduleGuidance = "none";
    @Option(names = "--eta-min-samples", defaultValue = "5", description = "Minimum observations needed per bucket before using its mean") int etaMinSamples = 5;
    @Option(names = "--departure-after-seconds", defaultValue = "1800", description = "Later departure allowance relative to original input departure (30 minutes)") int departureAfterSeconds = 1800;
    @Option(names = "--departure-step-seconds", defaultValue = "900", description = "Departure option spacing (15 minutes), anchored to original departure") int departureStepSeconds = 900;
    @Option(names = "--peak-start", defaultValue = "25200", description = "Original planned cohort departure start, seconds (07:00)") double peakStart;
    @Option(names = "--peak-end", defaultValue = "32400", description = "Exclusive cohort departure end, seconds (09:00)") double peakEnd;
    @Option(names = "--analysis-start", defaultValue = "23400", description = "Network observation start, seconds (06:30)") double analysisStart;
    @Option(names = "--analysis-end", defaultValue = "39600", description = "Network observation end, seconds (11:00)") double analysisEnd;
    int historyDays = 5;
    private boolean historyDaysExplicit;
    @Option(names = {"--history-days", "--history-window"}, description = "1..5 pre-choice factual days; default follows traveler reflection interval")
    void setHistoryDays(int days) { historyDays = days; historyDaysExplicit = true; }
    @Option(names = "--traveler-memory-variant", defaultValue = "original", description = "original, dedup-prompt, or ledger") String travelerMemoryVariant = "original";
    @Option(names = "--traveler-reflection-interval", defaultValue = "5", description = "Traveler reflection interval: 0 (disabled, recent facts only), 1, or 5 simulation days") int travelerReflectionInterval = 5;
    @Option(names = "--traveler-reflection-schedule", defaultValue = "staggered", description = "staggered or synchronous")
    String travelerReflectionSchedule = "staggered";
    @Mixin TravelerMemoryModelOptions memoryModelOptions = new TravelerMemoryModelOptions();
    @Option(names = "--parallel-role-reflection", defaultValue = "true", negatable = true, description = "Run manager and traveler reflections concurrently after public observations are fixed") boolean parallelRoleReflection = true;
    @Option(names = "--memory-max-chars", defaultValue = "500", description = "Hard summary limit, 1..500 Unicode characters; prompt target up to 350") int memoryMaxChars = TravelerMemoryReflector.MAX_CHARACTERS;
    @Option(names = "--memory-max-output-tokens", defaultValue = "1024", description = "Reflection response limit; choice uses --max-output-tokens") int memoryMaxOutputTokens = 1024;
    @Option(names = "--personal-profiles", defaultValue = "legacy", description = "legacy: fixed synthetic legacy traits; input: input attributes only") String personalProfiles = "legacy";
    @Option(names = "--profile-seed", description = "Independent profile seed; defaults to population seed") Long profileSeed;
    @Option(names = "--profile-file", description = "Reuse legacy roster.json or profiles/cohort JSONL[.gz]; all controlled people must be present") Path profileFile;
    @Option(names = "--candidate-order", defaultValue = "original", description = "original | reverse | shuffle; display only") String candidateOrder = "original";
    @Option(names = "--candidate-order-seed", defaultValue = "0") long candidateOrderSeed;
    @Option(names = "--departure-order", defaultValue = "ascending", description = "ascending | descending | shuffle; traveler prompt only") String departureOrder = "ascending";
    @Option(names = "--departure-order-seed", defaultValue = "0") long departureOrderSeed;
    @Option(names = "--compact-prompt-tables", negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "Use compact traveler prompt tables; --no-compact-prompt-tables selects v15 tables")
    boolean compactPromptTables = true;
    @Option(names = "--candidate-search-limit", defaultValue = "10000", description = "Maximum BFS-LE subnetwork states per OD") int candidateSearchLimit;
    @Option(names = "--candidate-pool-size", defaultValue = "16", description = "Distinct BFS-LE paths to collect before selecting up to four; >=4") int candidatePoolSize;
    @Option(names = "--candidate-max-time-ratio", defaultValue = "2.5", description = "Initial free-flow time/c0 limit; a route also passes if its extra time is within the slack; Infinity disables") double candidateMaxTimeRatio;
    @Option(names = "--candidate-time-slack-seconds", defaultValue = "300", description = "Allow this extra free-flow time even when the ratio is exceeded; 0 makes the ratio strict") double candidateTimeSlackSeconds;
    @Option(names = "--candidate-max-distance-ratio", defaultValue = "2.5", description = "Initial distance/c0 limit; a route also passes if its extra distance is within the slack; Infinity disables") double candidateMaxDistanceRatio;
    @Option(names = "--candidate-distance-slack-meters", defaultValue = "2000", description = "Allow this extra distance even when the ratio is exceeded; 0 makes the ratio strict") double candidateDistanceSlackMeters;
    @Option(names = "--candidate-max-overlap", defaultValue = "0.85", description = "Initial maximum shared directed-link length / shorter route length; 1 disables") double candidateMaxOverlap;
    @Option(names = "--strict-candidates", description = "Use only the initial candidate quality limits instead of allowing fallback stages") boolean strictCandidates;
    @Option(names = "--candidate-file", description = "Reuse candidates.jsonl.gz or legacy candidates.jsonl; missing ODs fail rather than regenerate") Path candidateFile;
    @Option(names = "--mnl-parameters", description = "Unit/source-checked joint MNL parameters; defaults to config/baselines/mnl-joint.example.json") Path mnlParametersFile = Path.of("config/baselines/mnl-joint.example.json");
    @Option(names = "--mnl-choice-seed", description = "Independent MNL choice seed; defaults to simulation seed") Long mnlChoiceSeed;
    MnlParameters mnlParameters;
    @Option(names = "--context-samples", defaultValue = "20", description = "Number of LLM-ready contexts logged per day; 0 disables") int contextSamples;
    @Option(names = "--innovation-stop-day", description = "Native replanning modes: override innovative strategy disable day") Integer innovationStopDay;
    @Option(names = "--native-time-mutation", negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "Hybrid: retain TimeAllocationMutator (default); --no-native-time-mutation restores original activity ends")
    boolean nativeTimeMutation = true;
    @Option(names = "--sample-persons", defaultValue = "0", description = "Diagnostic ONLY: seeded subsample without capacity scaling; 0 means all") int samplePersons;
    @Option(names = "--sample-rate", description = "Fixed population sample k in (0,1]; absolute QSim factors: flow=k, storage=k^0.75, relative to original network capacities") Double sampleRate;
    @Option(names = "--validate-only", description = "Validate inputs and export cohort/candidates, no QSim") boolean validateOnly;

    static final String MODE = "hybrid";

    boolean fixesTimes() { return !nativeTimeMutation; }
    boolean reflects() { return policyName.equals("llm") && travelerReflectionInterval > 0; }
    boolean jointTravelerContext() { return policyOverride == null; }
    boolean historicalEta() { return "llm".equals(policyName) && llmAgents != null && !llmAgents.matches("0+"); }
    String travelerPromptVersion() {
        if (!historicalEta()) return TravelerPromptRenderer.VERSION;
        return compactPromptTables ? TravelerPromptRenderer.READABLE_DEPARTURES_VERSION : TravelerPromptRenderer.SHARED_TOLL_VERSION;
    }
    LlmClientConfig memoryModelConfig() {
        return memoryModelOptions.resolve(llmConfig, memoryMaxOutputTokens);
    }

    int firstReflectionOffset(String personId) {
        if (travelerReflectionInterval <= 0) return -1;
        return travelerReflectionSchedule.equals("staggered")
                ? Math.floorMod(personId.hashCode(), travelerReflectionInterval) : travelerReflectionInterval - 1;
    }

    boolean reflectsOnDay(String personId, int day, int firstDay) {
        if (travelerReflectionInterval <= 0) return false;
        int elapsed = day - firstDay;
        return elapsed >= 0 && elapsed % travelerReflectionInterval == firstReflectionOffset(personId);
    }

    long scheduledTravelerReflections(TravelerCohort cohort, long days) {
        if (!reflects()) return 0L;
        return cohort.members.values().stream().filter(m -> m.controlled)
                .mapToLong(m -> {
                    int offset = firstReflectionOffset(m.person.getId().toString());
                    return days <= offset ? 0 : 1 + (days - offset - 1) / travelerReflectionInterval;
                }).sum();
    }

    boolean fixedTollsEnabled() { return fixedTollPolicyFile != null; }
    boolean pricingEnabled() { return managerEnabled || fixedTollsEnabled(); }
    LlmClientConfig managerModelConfig(int tokens) {
        if (managerLlmConfig == null) managerLlmConfig = managerModelOptions.resolve(llmConfig);
        return managerLlmConfig.withOutputLimit(tokens);
    }
    int managerReflectionTimeoutSeconds() {
        return managerReflectionTimeoutSeconds != null ? managerReflectionTimeoutSeconds : stallSeconds;
    }
    String pricingMode() { return managerEnabled ? "manager" : fixedTollsEnabled() ? "fixed" : "none"; }
    public static void main(String[] args) { System.exit(new CommandLine(new AgenticMobilityRunner()).execute(args)); }

    @Override public Integer call() throws Exception {
        validateOptions();
        llmConfig.timeoutSeconds = timeoutSeconds; llmConfig.llmStallSeconds = stallSeconds; llmConfig.maxRequests = maxRequests;
        if (managerEnabled) managerLlmConfig = managerModelOptions.resolve(llmConfig);
        if (policyName.equals("llm") && pythonAgentUrl == null) {
            TravelerModelOptions.applySamplingDefaults(llmConfig);
            if (reflects()) memoryModelConfig();
        }
        Config config = ConfigUtils.loadConfig(configFile.toAbsolutePath().toString());
        if (seed != null) config.global().setRandomSeed(seed);
        long actualSeed = config.global().getRandomSeed();
        if (days != null) { config.controller().setFirstIteration(0); config.controller().setLastIteration(days - 1); }
        runDate = ExperimentRunName.date(runDate).toString();
        if (innovationStopDay != null) {
            config.replanning().setFractionOfIterationsToDisableInnovation(1.0);
            for (var strategy : config.replanning().getStrategySettings())
                if (strategy.getStrategyName().equals("ReRoute") || strategy.getStrategyName().equals("TimeAllocationMutator"))
                    strategy.setDisableAfter(innovationStopDay);
        }
        if (populationFile != null) config.plans().setInputFile(populationFile.toAbsolutePath().toString());
        else if (demand == 100) config.plans().setInputFile(config.plans().getInputFile().replace("200pct", "100pct"));
        // Use native absolute paths so the existing source folder's spaces do not
        // become unescaped file: URLs inside MATSim's scenario readers.
        config.network().setInputFile(resolveInput(config.network().getInputFile()).toString());
        config.plans().setInputFile(resolveInput(config.plans().getInputFile()).toString());
        config.facilities().setInputFile(resolveInput(config.facilities().getInputFile()).toString());
        configureReplanning(config);
        // Event-time accumulation must be ordered; this does not reduce QSim routing threads.
        config.eventsManager().setNumberOfThreads(1);
        if (!config.qsim().getEndTime().isDefined() || config.qsim().getEndTime().seconds() < analysisEnd)
            throw new IllegalArgumentException("QSim endTime must cover the analysis window");
        Scenario scenario = ScenarioUtils.loadScenario(config);
        if (fixedTollsEnabled()) {
            final int activation;
            try { activation = Math.addExact(config.controller().getFirstIteration(), fixedTollFreeDays); }
            catch (ArithmeticException e) { throw new IllegalArgumentException("Fixed toll activation iteration overflows", e); }
            if (fixedTollWithdrawalDay != null && (fixedTollWithdrawalDay <= activation || fixedTollWithdrawalDay > config.controller().getLastIteration()))
                throw new IllegalArgumentException("Fixed toll withdrawal must follow activation and occur within this run");
            fixedTollPolicy = FixedTollPolicy.load(fixedTollPolicyFile, scenario.getNetwork(), config.qsim().getEndTime().seconds(), activation);
        }
        int fullPopulation = applySampling(scenario, actualSeed);
        // Fail before route-pool preparation, including validate-only runs.
        config.checkConsistency();
        MatsimRandom.reset(actualSeed);
        System.out.println(candidateFile == null ? "Preparing at most four fixed routes per morning OD using BFS-LE + MATSim Dijkstra ..."
                : "Validating and reusing fixed per-OD candidate pools from " + candidateFile);
        var generator = new MatsimOdCandidates(scenario.getNetwork(), config, candidateSettings(), candidateFile);
        TravelerCohort cohort = new TravelerCohort(scenario, peakStart, peakEnd, historyDays, generator,
                cohortSelection, plannedArrivalBefore);
        if (cohort.members.isEmpty()) throw new IllegalArgumentException("No car trips match " + cohortSelection
                + " in [" + cohort.windowStart + "," + cohort.windowEnd + "); planned-arrival requires an original destination activity start time");
        int controlled = llmAgents.equalsIgnoreCase("all") ? cohort.persons.size() : Integer.parseInt(llmAgents);
        cohort.selectControlledPeople(controlled, populationSeed);
        cohort.configureDepartureOptions(this, config.qsim().getEndTime().seconds());
        var informationPeople = informationScope.equals("all")
                ? scenario.getPopulation().getPersons().keySet().stream().map(Object::toString).toList()
                : cohort.controlledPersons;
        cohort.configureInformation(informationPeople, informedShare,
                informationSeed == null ? populationSeed : informationSeed, tollHistoryBinSeconds);
        cohort.information.beginDay(config.controller().getFirstIteration());
        cohort.assignProfiles(personalProfiles, profileSeed == null ? populationSeed : profileSeed,
                profileFile == null ? null : TravelerProfiles.read(profileFile));
        long totalDays = config.controller().getLastIteration() - config.controller().getFirstIteration() + 1L;
        long minimumCalls = policyName.equals("llm") ? cohort.members.values().stream().filter(m -> m.controlled).count()
                * totalDays + scheduledTravelerReflections(cohort, totalDays) : 0;
        long minimumTravelerCalls = minimumCalls;
        minimumCalls += managerEnabled ? PricingManager.minimumCalls(config.controller().getFirstIteration(), config.controller().getLastIteration(), managerUpdateInterval) : 0;
        minimumCalls += managerEnabled ? PricingManager.minimumMemoryCalls(config.controller().getFirstIteration(), config.controller().getLastIteration(), managerUpdateInterval, managerReflectionInterval) : 0;
        if (!validateOnly) {
            if (minimumTravelerCalls > 0 && pythonAgentUrl == null && (llmConfig.apiKey == null || llmConfig.apiKey.isBlank()))
                throw new IllegalArgumentException("Set AGENTIC_API_KEY for live LLM traveler calls");
            if (managerEnabled && (managerLlmConfig.apiKey == null || managerLlmConfig.apiKey.isBlank()))
                throw new IllegalArgumentException("Set AGENTIC_MANAGER_API_KEY for live manager policy/memory calls; AGENTIC_API_KEY is inherited only when sharing the traveler endpoint");
            if (minimumCalls > 0 && pythonAgentUrl == null && maxRequests > 0 && minimumCalls > maxRequests) throw new IllegalArgumentException("Minimum LLM calls " + minimumCalls
                    + " exceed --max-requests " + maxRequests + "; explicitly choose a sufficient request budget");
        }
        parameterRunName = ExperimentOutputLayout.parameterName(this, config, controlled);
        outputReservation = ExperimentOutputLayout.reserve(outputDirectory != null ? outputDirectory
                : ExperimentOutputLayout.projectOutputRoot(configFile).resolve(parameterRunName));
        Path outputPath = outputReservation.path();
        runName = outputPath.getFileName().toString();
        config.controller().setOutputDirectory(outputPath.toString());
        config.controller().setOverwriteFileSetting(OutputDirectoryHierarchy.OverwriteFileSetting.failIfDirectoryExists);
        Map<String, Object> manifest = manifest(config, scenario, cohort, fullPopulation);
        System.out.println(Json.write(Map.of("candidatePreparation", generator.summary())));
        System.out.println(Json.write(Map.of("mode", MODE, "persons", scenario.getPopulation().getPersons().size(),
                "morningPersons", cohort.persons.size(), "morningTrips", cohort.members.size(), "controlledPersons", controlled,
                "minimumLlmCalls", minimumCalls, "apiCalls", 0, "output", outputPath.toString())));
        if (validateOnly) {
            try (var writer = OutputWriter.groupedArchive(outputPath.resolve(OutputWriter.ARCHIVE_DIR))) {
                DailySimulationLoop.writePreparation(writer, cohort, manifest);
                if (mnlParameters != null) writer.writeDoc("baseline-parameters.json", mnlParameters.report(mnlChoiceSeed == null ? actualSeed : mnlChoiceSeed, historyDays));
                if (fixedTollsEnabled()) writer.writeDoc("fixed-toll-policy.json", fixedTollPolicy.inputJson());
                if (managerEnabled) {
                    var environment=ManagerEnvironment.from(scenario,this,manifest);
                    var publicEnvironment=new LinkedHashMap<>(environment.context(config.controller().getFirstIteration(), TollPolicy.empty(-1)));
                    publicEnvironment.put("pricingControls",ManagerPolicyRules.context(config.qsim().getEndTime().seconds()));writer.writeDoc("manager-public-environment.json",publicEnvironment);
                }
                new ConfigWriter(config).write(outputPath.resolve("effective-config.xml").toString());
                writer.sealAndVerify(Map.of("validated", true, "simulationRun", false, "apiCalls", 0), Map.of());
            }
            return 0;
        }
        TrafficObservations observations = new TrafficObservations(scenario.getNetwork(), cohort, analysisStart, analysisEnd,
                managerEnabled ? ManagerPolicyRules.OBSERVATION_BIN_SECONDS : LinkTrafficMetrics.BIN_SECONDS);
        Controler controller = new Controler(scenario);
        controller.getEvents().addHandler(observations);
        // Traveler-only and managed runs share the same no-toll information interface before intervention.
        TollSystem tolls = pricingEnabled() || jointTravelerContext() && !cohort.controlledPersons.isEmpty()
                ? new TollSystem(scenario.getNetwork(), controller.getEvents(), observations::recordToll) : null;
        // PrepareForSim routes the first iteration before IterationStartsListener.
        // With no warmup, the fixed price must already be visible to that router.
        if (fixedTollsEnabled() && fixedTollFreeDays == 0) tolls.setPolicy(fixedTollPolicy.policy(), 1);
        if (tolls != null) tolls.setInformation(cohort.information);
        if (tolls != null) {
            controller.getEvents().addHandler(tolls);
            var factory = new TollDisutilityFactory(config, tolls, cohort.information);
            controller.addOverridingModule(new AbstractModule() {
                @Override public void install() { bindCarTravelDisutilityFactory().toInstance(factory); }
            });
        }
        var loop = new DailySimulationLoop(scenario, this, cohort, policyOverride, observations, manifest, tolls);
        controller.addControlerListener(loop);
        try { controller.run(); }
        finally { loop.close(); OutputDirectoryLogging.closeOutputDirLogging(); }
        return 0;
    }

    int applySampling(Scenario scenario, long actualSeed) {
        int fullPopulation = scenario.getPopulation().getPersons().size();
        int selected = samplePersons > 0 ? Math.min(samplePersons, fullPopulation) : fullPopulation;
        if (sampleRate != null) {
            selected = BigDecimal.valueOf(fullPopulation).multiply(BigDecimal.valueOf(sampleRate)).intValue();
            if (selected < 1) throw new IllegalArgumentException("--sample-rate selects zero persons; choose a larger rate");
            // Absolute factors of the original network, not a multiplier of an
            // already sampled configuration (0.1 must not become 0.01).
            scenario.getConfig().qsim().setFlowCapFactor(sampleRate);
            scenario.getConfig().qsim().setStorageCapFactor(Math.pow(sampleRate, STORAGE_CAPACITY_EXPONENT));
            // MATSim 2026 checks flow/storage equality unless this Java-only tolerance is set.
            scenario.getConfig().global().setRelativeToleranceForSampleSizeFactors(sampleCapacityTolerance(sampleRate));
        }
        if (selected < fullPopulation) {
            var ids = new ArrayList<>(scenario.getPopulation().getPersons().keySet());
            ids.sort(Comparator.comparing(Object::toString)); Collections.shuffle(ids, new Random(populationSeed));
            for (var id : ids.subList(selected, ids.size())) scenario.getPopulation().removePerson(id);
        }
        System.out.println(Json.write(Map.of("loadedPopulation", fullPopulation, "simulatedPopulation", selected,
                "populationSeed", populationSeed,
                "flowCapacityFactor", scenario.getConfig().qsim().getFlowCapFactor(),
                "storageCapacityFactor", scenario.getConfig().qsim().getStorageCapFactor())));
        return fullPopulation;
    }

    private static double sampleCapacityTolerance(double rate) {
        double storage = Math.pow(rate, STORAGE_CAPACITY_EXPONENT);
        // Relative difference with one ULP of allowance; full sampling retains exact equality.
        return storage == rate ? 0.0 : Math.nextUp(Math.abs(storage - rate) / Math.max(storage, rate));
    }

    private void validateOptions() {
        if (etaWindowDays < 1 || etaWindowDays > 30
                || etaBinSeconds < 60 || etaBinSeconds > 3600 || etaMinSamples < 1)
            throw new IllegalArgumentException("Invalid traveler ETA settings: window 1..30 days, bin 60..3600 seconds and positive minimum samples");
        if (!historyDaysExplicit) historyDays = travelerReflectionInterval > 0 ? travelerReflectionInterval : TravelerPromptRenderer.RECENT_FACT_DAYS;
        if (!Set.of("equal-day", "flow-weighted").contains(etaWeighting)
                || !Double.isFinite(etaDecay) || etaDecay < 0 || etaDecay > 0.9)
            throw new IllegalArgumentException("Invalid ETA weighting or decay");
        if (!Set.of("none", "friction").contains(travelerScheduleGuidance))
            throw new IllegalArgumentException("--traveler-schedule-guidance must be none or friction");
        if (!Set.of("staggered", "synchronous").contains(travelerReflectionSchedule))
            throw new IllegalArgumentException("--traveler-reflection-schedule must be staggered or synchronous");
        modelOptions.apply(llmConfig);
        if (!Set.of("original", "reverse", "shuffle").contains(candidateOrder)) throw new IllegalArgumentException("Invalid --candidate-order");
        if (!TravelerPromptRenderer.DEPARTURE_ORDERS.contains(departureOrder)) throw new IllegalArgumentException("Invalid --departure-order");
        if (!Set.of("llm", "mnl").contains(policyName)) throw new IllegalArgumentException("--policy must be llm or mnl");
        if (pythonAgentUrl != null && (!policyName.equals("llm") || managerEnabled))
            throw new IllegalArgumentException("Python traveler requires --policy llm with the Manager disabled");
        if ((pythonAgentUrl == null) != (pythonBackend == null) || pythonBackend != null && !Set.of("baseline", "v9", "concordia").contains(pythonBackend))
            throw new IllegalArgumentException("Specify --python-agent-url and --python-backend baseline|v9|concordia together");
        if (!Set.of("semantic", "lexical").contains(pythonEmbedding)) throw new IllegalArgumentException("Invalid --python-embedding");
        if (!llmAgents.equalsIgnoreCase("all") && !llmAgents.matches("[0-9]+")) throw new IllegalArgumentException("--llm-agents must be 0, all or a nonnegative person count");
        if (!llmAgents.equalsIgnoreCase("all")) Integer.parseInt(llmAgents);
        if (policyOverride == null && policyName.equals("mnl") && (llmAgents.equalsIgnoreCase("all") || Integer.parseInt(llmAgents) > 0))
            mnlParameters = MnlParameters.load(mnlParametersFile);
        else if (mnlChoiceSeed != null) throw new IllegalArgumentException("--mnl-choice-seed requires controlled MNL travelers");
        if (managerEnabled && fixedTollsEnabled()) throw new IllegalArgumentException("--manager and --fixed-toll-policy are mutually exclusive");
        if (fixedTollFreeDays < 0) throw new IllegalArgumentException("--fixed-toll-free-days must be nonnegative");
        if (fixedTollWithdrawalDay != null && !fixedTollsEnabled()) throw new IllegalArgumentException("--fixed-toll-withdrawal-day requires --fixed-toll-policy");
        if (managerMaxOutputTokens < 1) throw new IllegalArgumentException("Invalid manager output limit");
        if (managerMemoryMaxOutputTokens < 1) throw new IllegalArgumentException("Invalid manager memory output limit");
        if (managerUpdateInterval < 1) throw new IllegalArgumentException("--manager-update-interval must be positive");
        PricingManager.Variant.fromName(managerVariant);
        if (managerReflectionInterval < 1) throw new IllegalArgumentException("--manager-reflection-interval must be positive");
        if (departureBeforeSeconds < 0 || departureAfterSeconds < 0 || departureStepSeconds < 1
                || departureBeforeSeconds % departureStepSeconds != 0 || departureAfterSeconds % departureStepSeconds != 0
                || (long)departureBeforeSeconds + departureAfterSeconds > 86400)
            throw new IllegalArgumentException("Invalid departure range/spacing: bounds must be step multiples within one day");
        if (!Set.of("controlled", "all").contains(informationScope) || !Double.isFinite(informedShare)
                || informedShare < 0 || informedShare > 1 || tollHistoryBinSeconds < 1)
            throw new IllegalArgumentException("Invalid traveler information scope/share/history-bin settings");
        if (concurrency < 1 || repairAttempts < 1 || timeoutSeconds < 1 || stallSeconds < 1 || maxRequests < 0)
            throw new IllegalArgumentException("Invalid LLM concurrency, repair, timeout or request budget");
        if (managerReflectionTimeoutSeconds != null && managerReflectionTimeoutSeconds < 1)
            throw new IllegalArgumentException("--manager-reflection-timeout-seconds must be positive");
        if (travelerReflectionInterval != 0 && travelerReflectionInterval != 1 && travelerReflectionInterval != 5) throw new IllegalArgumentException("Traveler reflection interval must be 0, 1 or 5");
        if (travelerReflectionInterval != 1 && policyName.equals("llm") && pythonAgentUrl != null) throw new IllegalArgumentException("Non-daily reflection requires Java LLM traveler");
        if (!Set.of("original", "dedup-prompt", "ledger").contains(travelerMemoryVariant)) throw new IllegalArgumentException("Invalid traveler memory variant");
        if (!travelerMemoryVariant.equals("original") && (pythonAgentUrl != null || !policyName.equals("llm"))) throw new IllegalArgumentException("Memory variants require Java LLM traveler");
        if (travelerReflectionInterval == 0 && !travelerMemoryVariant.equals("original")) throw new IllegalArgumentException("Disabling traveler reflection requires --traveler-memory-variant original");
        if (memoryMaxChars < 1 || memoryMaxOutputTokens < 1)
            throw new IllegalArgumentException("Invalid self-written memory settings");
        if (memoryMaxChars > TravelerMemoryReflector.MAX_CHARACTERS)
            throw new IllegalArgumentException("--memory-max-chars must not exceed " + TravelerMemoryReflector.MAX_CHARACTERS + " Unicode characters");
        if (!Set.of("legacy", "input").contains(personalProfiles) || profileFile != null && !personalProfiles.equals("legacy"))
            throw new IllegalArgumentException("Profile file requires --personal-profiles legacy");
        if (demand != 100 && demand != 200) throw new IllegalArgumentException("--demand must be 100 or 200");
        if (sampleRate != null && (!Double.isFinite(sampleRate) || sampleRate <= 0 || sampleRate > 1))
            throw new IllegalArgumentException("--sample-rate must be finite and in (0,1]");
        if (sampleRate != null && samplePersons != 0)
            throw new IllegalArgumentException("Choose either --sample-rate or --sample-persons, not both");
        if (!(peakStart >= 0 && peakEnd > peakStart && analysisStart >= 0 && analysisEnd > analysisStart
                && Double.isFinite(peakEnd) && Double.isFinite(analysisEnd))) throw new IllegalArgumentException("Invalid time windows");
        if (!Set.of("planned-arrival", "planned-departure").contains(cohortSelection)
                || !Double.isFinite(plannedArrivalBefore) || plannedArrivalBefore <= 0)
            throw new IllegalArgumentException("Invalid cohort selection or planned arrival cutoff");
        if (days != null && days < 1 || samplePersons < 0 || contextSamples < 0
                || historyDays < 1 || historyDays > TravelerPromptRenderer.RECENT_FACT_DAYS)
            throw new IllegalArgumentException("Invalid experiment parameter");
        candidateSettings();
    }

    void configureReplanning(Config config) {
        var nativeStrategies = config.replanning().getStrategySettings().stream()
                .filter(s -> nativeTimeMutation || !s.getStrategyName().contains("TimeAllocationMutator")).toList();
        if (nativeStrategies.stream().anyMatch(s -> !Set.of("ReRoute", "ChangeExpBeta", "TimeAllocationMutator").contains(s.getStrategyName())
                || s.getSubpopulation() != null))
            throw new IllegalArgumentException("Hybrid supports default-population ReRoute, ChangeExpBeta and TimeAllocationMutator only");
        if (nativeStrategies.stream().noneMatch(s -> s.getStrategyName().equals("ReRoute") && s.getWeight() > 0)
                || nativeStrategies.stream().noneMatch(s -> s.getStrategyName().equals("ChangeExpBeta")))
            throw new IllegalArgumentException("Hybrid requires native ReRoute and ChangeExpBeta strategies");
        if (config.replanning().getMaxAgentPlanMemorySize() == 1)
            throw new IllegalArgumentException("Hybrid needs multiple native plans, not maxAgentPlanMemorySize=1");
        config.replanning().clearStrategySettings();
        nativeStrategies.forEach(config.replanning()::addStrategySettings);
        if (nativeTimeMutation && nativeStrategies.stream().noneMatch(s -> s.getStrategyName().equals("TimeAllocationMutator"))) {
            config.replanning().addStrategySettings(new ReplanningConfigGroup.StrategySettings()
                    .setStrategyName("TimeAllocationMutator").setWeight(.1)
                    .setDisableAfter(innovationStopDay == null ? 2900 : innovationStopDay));
        }
    }

    private MatsimOdCandidates.Settings candidateSettings() {
        return new MatsimOdCandidates.Settings(candidateSearchLimit, candidatePoolSize, candidateMaxTimeRatio,
                candidateTimeSlackSeconds, candidateMaxDistanceRatio, candidateDistanceSlackMeters, candidateMaxOverlap, !strictCandidates);
    }

    private Map<String, Object> manifest(Config config, Scenario scenario, TravelerCohort cohort, int fullPopulation) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", 23); result.put("matsimVersion", "2026.0"); result.put("mode", MODE);
        result.put("promptEncoding",Map.of("travelerVersion",travelerPromptVersion(),"reflectionVersion",TravelerMemoryReflector.VERSION,
                "tables", compactPromptTables && historicalEta()
                        ? "Compact lossless JSON-array rows with hoisted uniform columns, integer metres and 2-decimal money"
                        : "JSON-array rows with declared columns; exact numeric seconds and explicit nulls",
                "prefixLayout","Common rules first; fixed personal facts before daily data; manager topology before daily policy/traffic",
                "cacheTelemetry","Per-attempt promptCacheUsageReported distinguishes unavailable cache counters from reported zero; server caching configuration is not inferred"));
        result.put("requestedDemandPercent", demand); result.put("requestedChoicePolicy", policyName);
        result.put("jsonlOutput", Map.of("compression", "gzip", "suffix", ".jsonl.gz", "encoding", "UTF-8",
                "streaming", true, "rowContentChanged", true));
        result.put("contextSamplesPerDay", contextSamples);
        result.put("archiveLayout", Map.of(
                "rootDirectory", OutputWriter.ARCHIVE_DIR,
                "summaryDirectory", "agentic/summary",
                "entryQueueResearchOutput", "agentic/summary/entry-queues.jsonl.gz",
                "panelOutput", "agentic/panel/trip-panel.csv.gz",
                "travelerDirectory", "agentic/traveler",
                "managerDirectory", pricingEnabled() ? "agentic/manager" : "disabled"));
        result.put("runName", runName); result.put("runDateLabel", runDate);
        result.put("outputNaming", Map.of("version", 5, "automatic", outputDirectory == null,
                "parameterBaseName", parameterRunName, "baseName", outputReservation.baseName(),
                "repetition", outputReservation.repetition(), "directory", outputReservation.path().toString()));
        result.put("llmPersons", policyName.equals("llm") ? cohort.controlledPersons.size() : 0); result.put("managerEnabled", managerEnabled);
        var pricing = new LinkedHashMap<String, Object>();
        pricing.put("enabled", pricingEnabled()); pricing.put("mode", pricingMode());
        pricing.put("freeSimulationDays", fixedTollsEnabled() ? fixedTollFreeDays : managerEnabled ? PricingManager.FREE_DAYS : 0);
        pricing.put("updateIntervalDays", managerEnabled ? managerUpdateInterval : null);
        Long firstChargedSimulationDay = null;
        if (fixedTollsEnabled()) firstChargedSimulationDay = (long) fixedTollFreeDays + 1;
        else if (managerEnabled) firstChargedSimulationDay = 21L;
        pricing.put("firstChargedSimulationDay", firstChargedSimulationDay);
        pricing.put("schedule", fixedTollsEnabled() ? "After " + fixedTollFreeDays + " free days the file-loaded policy repeats each day unchanged"
                + (fixedTollWithdrawalDay == null ? "" : " until withdrawal at iteration " + fixedTollWithdrawalDay) + "; no manager calls"
                : managerEnabled ? "first possible model update at simulation day 21, then every " + managerUpdateInterval + " days; no automatic withdrawal or strategy intervention" : "No congestion tolls");
        pricing.put("billing", "Each car-link entry including origin partial link; repeat traversals billed again, duplicate entry notifications ignored; [start,end)");
        pricing.put("units", "scenario monetary units");
        if (managerEnabled) {
            pricing.put("chargingMode", "full_day");
            pricing.put("chargingWindow", Map.of("start", 0.0, "end", config.qsim().getEndTime().seconds(), "interval", "[start,end)"));
            pricing.put("actionSpace", "Existing car links; at most 40 distinct links, one finite nonnegative amount per entry on each link throughout [0, simulationEndSeconds); no price/corridor/step/avoidability limits");
            pricing.put("managerPrivateInformation", "No traveler memory, individual payments or personal profiles; public model parameters, all-car completion counts and aggregate link traffic");
        }
        if (fixedTollsEnabled()) {
            pricing.put("policySource", fixedTollPolicy.source()); pricing.put("ruleCount", fixedTollPolicy.policy().rules().size());
            pricing.put("policyFingerprint", fixedTollPolicy.policy().fingerprint());
            pricing.put("effectiveFromIteration", fixedTollPolicy.policy().day());
            pricing.put("withdrawalIteration", fixedTollWithdrawalDay);
            pricing.put("policyOutput", "agentic/manager/fixed-toll-policy.json");
            pricing.put("policyLifecycle", "Load and validate once before simulation; changing the source file during a run has no effect");
        }
        result.put("pricing", pricing);
        if (managerEnabled) result.put("managerSettings", managerModelConfig(managerMaxOutputTokens).publicModelSettings());
        if (managerEnabled) result.put("managerMemorySettings", managerModelConfig(managerMemoryMaxOutputTokens).publicModelSettings());
        if (managerEnabled) result.put("managerServiceRouting", Map.of("version", "morning-role-models-v1",
                "settingsSource", managerModelOptions.hasOverrides() ? "manager-overrides" : "traveler-defaults",
                "separateEndpoint", managerModelOptions.separateEndpoint(llmConfig), "policyAndMemoryShareService", true));
        if (managerEnabled) {
            var variant = PricingManager.Variant.fromName(managerVariant);
            var infoComponents = new ArrayList<>(List.of("publicEnvironment", "roadCorridors", "currentTraffic", "entryQueueTraffic",
                    "executionSchedule", "policyFeedback", "trackedChargingWindows", "pricingControls", "managerMemory", "previousDecision"));
            if (variant.includesEpisodeSummary()) infoComponents.add("policyExperience");
            var managerContext = new LinkedHashMap<String, Object>();
            managerContext.put("templateVersion", variant.templateVersion());
            managerContext.put("managerVariant", variant.cliName());
            managerContext.put("environmentVersion", ManagerEnvironment.VERSION);
            managerContext.put("feedbackVersion", ManagerFeedback.VERSION);
            managerContext.put("feedbackMode", PricingManager.FEEDBACK_MODE);
            managerContext.put("matchedNoPricingCounterfactualAvailable", false);
            managerContext.put("informationComponents", List.copyOf(infoComponents));
            managerContext.put("environmentOutput", "agentic/manager/manager-public-environment.json");
            managerContext.put("evaluationOutput", "agentic/manager/manager-policy-evaluations.jsonl.gz");
            managerContext.put("decisionOutput", "agentic/manager/manager-decisions.jsonl.gz");
            managerContext.put("historySemantics", variant.includesEpisodeSummary()
                    ? "Latest two executed policy-version effects plus distinct-policy episodeSummary (warmup Days 0-19 separated from post-warmup baseline and intra-episode progression); all versions/windows archived."
                    : "Latest two executed policy-version effects plus pooled older days; all versions/windows archived. Structured decisions are interpretations, not measurements.");
            managerContext.put("inputProjectionVersion", ManagerCompactContext.VERSION);
            managerContext.put("sentContextOutput", "agentic/manager/manager-contexts.jsonl.gz");
            managerContext.put("fullContextOutput", "agentic/manager/manager-contexts-full.jsonl.gz");
            managerContext.put("inputSizeOutput", "agentic/manager/manager-input-sizes.jsonl.gz");
            managerContext.put("compression", Map.of("network", "All car links; shared length and speed/lanes/raw-capacity dictionaries; no numerical rounding",
                    "traffic", "Period and recent/previous up-to-seven-day sufficient statistics",
                    "roads", "Top 20 delay and top 10 failed links/bins plus current/recently withdrawn charged links/windows",
                    "history", "Two recent actual versions; older days pooled once; retained pre-pricing and last two tracked phases",
                    "recentPricingEpisodes", 2));
            result.put("managerContext", managerContext);
            result.put("managerVariant", variant.cliName());
            result.put("managerReflectionInterval", managerReflectionInterval);
            result.put("managerOutputContract", Map.of("requiredFields", variant.topKeyOrder(),
                    "decisionFields", variant.decisionFields(),
                    "decisionFieldMaxChars", variant.maxDecisionFieldChars(),
                    "memoryLimitUnit", "English words", "memoryMaximum", PricingManager.MEMORY_MAX_WORDS,
                    "maximumRules", ManagerPolicyRules.MAX_RULES,
                    "memoryTarget", Map.of("minimum", PricingManager.MEMORY_TARGET_MIN_WORDS,
                            "maximum", PricingManager.MEMORY_TARGET_MAX_WORDS,
                            "enforcedMinimum", false, "paddingRequired", false),
                    "memoryRepair", "Independent scheduled reflection cannot change policy. Invalid/failed/timed-out calls retain previous memory; the next successful reflection includes missing days."));
            var managerMemoryLifecycle = new LinkedHashMap<String, Object>();
            managerMemoryLifecycle.put("templateVersion", ManagerMemory.VERSION);
            managerMemoryLifecycle.put("reflectionIntervalDays", managerReflectionInterval);
            managerMemoryLifecycle.put("phase", managerReflectionInterval == 1
                    ? "after_each_completed_simulation_day_including_free_days"
                    : "scheduled_every_" + managerReflectionInterval + "_days_aligned_before_policy_updates");
            managerMemoryLifecycle.put("requiredFields", List.of("memory"));
            managerMemoryLifecycle.put("updatesPolicy", false);
            managerMemoryLifecycle.put("timeoutSeconds", managerReflectionTimeoutSeconds());
            managerMemoryLifecycle.put("priceEpisodeIdentity", "actual price fingerprint; hold/version changes do not restart observations");
            managerMemoryLifecycle.put("contextOutput", "agentic/manager/manager-memory-contexts.jsonl.gz");
            managerMemoryLifecycle.put("attemptOutput", "agentic/manager/manager-memory-attempts.jsonl.gz");
            managerMemoryLifecycle.put("updateOutput", "agentic/manager/manager-memory-updates.jsonl.gz");
            managerMemoryLifecycle.put("fallbackOutput", "agentic/manager/manager-memory-fallbacks.jsonl.gz");
            result.put("managerMemoryLifecycle", managerMemoryLifecycle);
        }
        result.put("minimumManagerCalls", managerEnabled ? PricingManager.minimumCalls(config.controller().getFirstIteration(), config.controller().getLastIteration(), managerUpdateInterval) : 0);
        result.put("minimumManagerMemoryCalls", managerEnabled ? PricingManager.minimumMemoryCalls(config.controller().getFirstIteration(), config.controller().getLastIteration(), managerUpdateInterval, managerReflectionInterval) : 0);
        if(managerEnabled) result.put("managerRequestBudgetInterpretation","Reserve daily manager reflection plus scheduled policy updates and output/transport repairs; both share the global budget with traveler choices/reflection. Manager policy changes occur at scheduled reviews.");
        result.put("controlledPersons", cohort.controlledPersons.size());
        result.put("travelerInformation", Map.of("scope", informationScope, "requestedInformedShare", informedShare,
                "seed", informationSeed == null ? populationSeed : informationSeed,
                "persons", cohort.information.assignments().size(),
                "informedPersons", cohort.information.assignments().values().stream().filter(Boolean::booleanValue).count(),
                "uninformedPersons", cohort.information.assignments().values().stream().filter(v -> !v).count(),
                "assignment", "Fixed seeded person-level split; rounded informed count, all trips of one person share visibility",
                "networkTrafficVisible", historicalEta(), "tollHistoryBinSeconds", tollHistoryBinSeconds,
                "historicalToll", "Uninformed LLM: latest own actual link/time-bin observations, including zero, with zero as an explicitly uncertain prior for unobserved entries. Informed LLM: current network policy; unspecified links/windows have zero toll."));
        result.put("nativeOnlyPersons", scenario.getPopulation().getPersons().size() - cohort.controlledPersons.size());
        result.put("nativeOtherTripsForControlledPersons", true);
        result.put("controlledTrips", cohort.members.values().stream().filter(m -> m.controlled).count());
        result.put("choicePolicy", cohort.controlledPersons.isEmpty() ? "native MATSim strategies" : policyName);
        result.put("controlSelection", "Fixed seeded subset of original schedule-selected cohort persons; only their qualifying cohort trips controlled; other trips retain native routing");
        result.put("executionOrder", "Iteration starts: scheduled manager update or one-time fixed toll activation -> native replanning -> "
                + (fixesTimes() ? "restore original activity ends" : "retain native activity-time choices")
                + " and apply controlled joint time/route choices -> native plans dump -> QSim and payments -> factual results and policy-linked observations -> personal memory reflection. Automatic strategy intervention only in explicit controlled manager profile.");
        result.put("seed", config.global().getRandomSeed());
        result.put("selectionSeeds", Map.of("population", populationSeed, "controlledRoster", populationSeed,
                "profiles", profileSeed == null ? populationSeed : profileSeed,
                "informationGroups", informationSeed == null ? populationSeed : informationSeed,
                "simulation", config.global().getRandomSeed()));
        result.put("runtime", Map.of("javaVersion", System.getProperty("java.version"), "javaVendor", System.getProperty("java.vendor"),
                "osName", System.getProperty("os.name"), "osArch", System.getProperty("os.arch")));
        result.put("codeArtifact", codeArtifact());
        result.put("firstIteration", config.controller().getFirstIteration()); result.put("lastIteration", config.controller().getLastIteration());
        result.put("loadedPopulation", fullPopulation); result.put("simulatedPopulation", scenario.getPopulation().getPersons().size());
        var personDigest = MessageDigest.getInstance("SHA-256");
        scenario.getPopulation().getPersons().keySet().stream().map(Object::toString).sorted()
                .forEach(id -> personDigest.update((id + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        result.put("simulatedPersonIdsSha256", HexFormat.of().formatHex(personDigest.digest()));
        if(managerEnabled) result.put("managerControls",ManagerPolicyRules.context(config.qsim().getEndTime().seconds()));
        result.put("sampleRate", sampleRate);
        result.put("populationSeed", populationSeed);
        result.put("actualPopulationSampleRate", (double) scenario.getPopulation().getPersons().size() / fullPopulation);
        result.put("flowCapacityFactor", config.qsim().getFlowCapFactor());
        result.put("storageCapacityFactor", config.qsim().getStorageCapFactor());
        result.put("populationSampling", Map.of("mode", sampleRate != null ? "population-and-capacity" : samplePersons > 0 ? "diagnostic-person-count" : "none",
                "seed", populationSeed,
                "selection", "Sort person IDs, shuffle with Java Random(populationSeed), retain a fixed subset and all its plans",
                "rounding", "floor(loadedPopulation * sampleRate)",
                "capacityBasis", sampleRate != null ? "Absolute QSim factors of original network capacities; override configured factors" : "Keep configured QSim factors",
                "capacityScaling", sampleRate != null ? Map.of("scheme", "power-law", "flowFormula", "k", "storageFormula", "k^0.75", "storageExponent", STORAGE_CAPACITY_EXPONENT,
                        "consistencyRelativeTolerance", sampleCapacityTolerance(sampleRate)) : Map.of("scheme", "configured")));
        result.put("diagnosticSubsample", samplePersons > 0); result.put("cohortTrips", cohort.members.size()); result.put("cohortPersons", cohort.persons.size());
        result.put("cohortWindow", List.of(cohort.windowStart, cohort.windowEnd)); result.put("networkWindow", List.of(analysisStart, analysisEnd));
        result.put("cohortSelection", cohort.selection);
        result.put("cohortDefinition", cohort.selection.equals("planned-arrival")
                ? "Original input destination activity start time in [0,cutoff), all purposes, one car leg per trip; no departure-window restriction; membership fixed before simulation; missing/invalid planned arrivals excluded, never estimated"
                : "Original planned activity-end time in [start,end), all purposes, one car leg per trip; membership held fixed");
        result.put("cohortSelectionDiagnostics", Map.of("excludedMissingPlannedArrivalTrips", cohort.excludedMissingPlannedArrivalTrips,
                "excludedInvalidPlannedArrivalTrips", cohort.excludedInvalidPlannedArrivalTrips));
        result.put("departurePeakWindow", List.of(peakStart, peakEnd));
        result.put("candidateGenerator", cohort.generator.usesImportedPools() ? "Reused candidate file; topology, free-flow time, shortest c0 and requested quality limits validated"
                : "Basic deterministic BFS-LE initial pool; native MATSim Dijkstra free-flow paths; deterministic cost-ordered detour/overlap selection retaining shortest c0 and up to four routes; frozen per OD");
        result.put("candidateMethodReference", Map.of("title", "Route choice sets for very high-resolution data",
                "authors", "Rieser-Schussler, Balmer and Axhausen", "doi", "10.1080/18128602.2012.671383",
                "variant", "Basic BFS-LE with deterministic link-ID expansion plus project-specific cost/diversity selection; not optimized PO/pass-node reduction, LP or K-shortest"));
        result.put("candidateSelectionVersion", cohort.generator.usesImportedPools()
                ? (strictCandidates ? "frozen-file-validation-v1" : "frozen-file-validation-v2")
                : (strictCandidates ? "cost-diversity-v1" : "progressive-cost-diversity-v2"));
        result.put("candidateSettings", cohort.generator.settingsReport());
        result.put("candidatePreparation", cohort.generator.summary());
        result.put("candidateRoutingAlgorithm", "MATSim Dijkstra with link traversal exclusions on a separate car graph");
        result.put("candidateRoutingCost", "Static free-flow seconds; no scoring disutility or routingRandomness; excludes origin link, includes destination link");
        result.put("candidateQualityDefinition", "Ratios to shortest-time c0 (distance is not shortest-distance baseline); pairwise overlap = shared directed-link length / min(route distances), excluding origin; zero denominators reported as null for unbounded ratios; loopless interior between origin.to and destination.from");
        result.put("maxCandidatesPerOd", MatsimOdCandidates.MAX_CANDIDATES);
        result.put("candidatePoolLifecycle", "Generated or imported once per OD before day zero; immutable routes/identifiers throughout a run; native ReRoute does not expand the LLM pool");
        result.put("dayToDayDesignReference", Map.of("doi", "10.1016/j.trc.2025.105307",
                "alignment", "Predefined per-OD route alternatives, daily choice and post-simulation experience update",
                "differences", "MATSim QSim rather than link performance functions; at most four BFS-LE alternatives rather than five Yen paths; self-written memory without EWMA"));
        result.put("routingAlgorithm", config.controller().getRoutingAlgorithmType().toString());
        result.put("routingRandomness", config.routing().getRoutingRandomness()); // Native replanning only, not BFS-LE.
        if (candidateFile != null) result.put("candidateFileHash", inputHash(candidateFile.toAbsolutePath()));
        result.put("forecastModel", historicalEta()
                ? "Shared, past-day navigation estimates by route and departure; no current-day observations used"
                : "Identical static free-flow route time/distance for both information groups on every day; no network historical/live traffic supplied; personal actual experiences remain visible");
        if (historicalEta()) {
            var eta = new LinkedHashMap<String, Object>();
            eta.put("mode", "historical");
            eta.put("windowDays", etaWindowDays);
            eta.put("weighting", etaWeighting);
            eta.put("decay", etaDecay);
            eta.put("fifoClamp", etaFifoClamp);
            eta.put("binSeconds", etaBinSeconds);
            eta.put("minimumSamples", etaMinSamples);
            eta.put("observations", "agentic/traveler/navigation-observations.jsonl.gz");
            eta.put("predictions", "agentic/traveler/navigation-predictions.jsonl.gz");
            if (etaFifoClamp) eta.put("fifoAdjustments", "agentic/traveler/navigation-fifo-adjustments.jsonl.gz");
            eta.put("fallback", "pool adjacent bins, then free-flow road time and zero unobserved wait");
            eta.put("feeEstimation", "free-flow entry clocks and existing toll visibility");
            result.put("travelerEta", eta);
        }
        result.put("travelerScheduleGuidance", travelerScheduleGuidance);
        result.put("personalMemory", !reflects() && policyName.equals("llm")
                ? "Self-written long-term memory disabled; LLM prompts use recent factual experiences and own latest link/bin toll observations only"
                : travelerMemoryVariant.equals("ledger") ? "LLM sees private factual ledger, recent facts, and self-written memory; own link/bin toll observations are separate" : "LLM prompts use self-written memory, recent experiences, and own latest link/bin toll observations, not cumulative route counts; no smoothing or habit weight");
        result.put("travelerMemoryVariant", travelerMemoryVariant);
        result.put("travelerReflectionInterval", travelerReflectionInterval);
        result.put("travelerReflectionSchedule", travelerReflectionSchedule);
        result.put("parallelRoleReflection", parallelRoleReflection);
        result.put("experimentProtocolVersion", "standard");
        result.put("memoryMode", "llm"); result.put("selfWrittenMemoryEnabled", reflects() && !cohort.controlledPersons.isEmpty());
        result.put("memoryMaxChars", memoryMaxChars); result.put("memoryTemplate", TravelerMemoryReflector.VERSION);
        result.put("memoryTargetChars", TravelerMemoryReflector.targetCharacters(memoryMaxChars));
        result.put("memoryScope", "Private per person and cohort trip; no cross-agent sharing");
        result.put("memoryDistortionPolicy", !reflects() && policyName.equals("llm")
                ? "Self-written long-term memory disabled; recent factual experiences only"
                : travelerMemoryVariant.equals("ledger") ? "Model receives deterministic personal historical ledger and recent facts; program does not rewrite notes" : "Model retains and revises personal notes using old summary and visible recent facts; program does not rewrite notes or retrieve older facts");
        result.put("travelerOutputAttempts",Map.of("maximumTotalAttempts",repairAttempts,"maximumRetries",repairAttempts-1,
                "truncationHandling","Reject without salvaging JSON, truncating memory or inventing actions","lateArrivalIsOutputError",false));
        result.put("memoryRecoveryEnabled", false);
        result.put("memoryUpdateTiming", travelerReflectionInterval == 0 ? "Disabled (no self-written long-term memory reflection)"
                : travelerReflectionInterval == 1 ? "After actual QSim outcomes are recorded, before iteration completion; next day only"
                : "After each traveler’s scheduled day; committed before next iteration, previous summary retained on other days");
        result.put("memoryReflectionInputs", travelerReflectionInterval == 0 ? List.of() : List.of("previous self-written summary", "recent actual experiences including today",
                "personal attributes", "fixed profile", "original planned departure", "arrival deadline", "available route identifiers"));
        result.put("memoryReflectionExperienceLimit", travelerReflectionInterval);
        result.put("cumulativeRouteCountsSuppliedToLlm", travelerMemoryVariant.equals("ledger"));
        result.put("memoryFailurePolicy", "Fail experiment after bounded repairs/retries; no silent reuse of stale summary");
        result.put("llmCallsPerControlledTripDay", policyName.equals("llm") ? (travelerReflectionInterval == 1 ? 2 : 1) : 0);
        result.put("travelerCallSchedule", travelerReflectionInterval == 0 ? "choice daily; self-written reflection disabled"
                : travelerReflectionInterval == 1 ? "choice and reflection daily" : "choice daily; each traveler reflects every five days");
        result.put("personalProfiles", Map.of("mode", personalProfiles, "source", personalProfiles.equals("input") ? "input attributes only"
                        : profileFile == null ? "seeded synthetic legacy categories" : "imported fixed profiles",
                "seed", profileSeed == null ? populationSeed : profileSeed,
                "assignment", "SHA-256 personId-derived independent RNG; same person across cohort sizes; imported profiles override sampling",
                "calibrated", false, "changesNativeScoring", false, "changesDeadlines", false));
        if (profileFile != null) result.put("profileFileHash", inputHash(profileFile.toAbsolutePath()));
        result.put("forecastBinSeconds", config.travelTimeCalculator().getTraveltimeBinSize());
        result.put("baselineObjective", cohort.controlledPersons.isEmpty() ? "native MATSim scoring"
                : policyName.equals("llm") ? "LLM joint departure-time and route choice from available environment facts and personal memory; no MATSim score supplied"
                : "Joint route and departure MNL with own experience and visible toll estimates");
        result.put("candidateCountDistribution", cohort.members.values().stream().collect(java.util.stream.Collectors.groupingBy(m -> m.candidates.size(), java.util.TreeMap::new, java.util.stream.Collectors.counting())));
        result.put("controlledCandidateCountDistribution", cohort.members.values().stream().filter(m -> m.controlled)
                .collect(java.util.stream.Collectors.groupingBy(m -> m.candidates.size(), java.util.TreeMap::new, java.util.stream.Collectors.counting())));
        result.put("singleCandidateTreatment", "Keep traffic and LLM calls; only the sole route is legal; exclude from multi-candidate route-switch metric, not from overall DSR or traffic metrics");
        result.put("outputContractVersion", TravelerOutputContract.VERSION);
        result.put("outputValidation", "Exact JSON and local route/departure-enum/character validation always; per-request route enum and text length schema when response-format=json_schema; no silent fallback");
        result.put("memoryRouteReferenceGuard", "Diagnostic only: log unavailable reserved cN identifiers without rejecting or rewriting the summary; executable route choices remain restricted to available candidates");
        result.put("historyDays", historyDays);
        result.put("promptTemplate", travelerPromptVersion());
        result.put("candidatePresentation", Map.of("order", candidateOrder, "seed", candidateOrderSeed));
        if (historicalEta()) result.put("departurePresentation", Map.of("order", departureOrder, "seed", departureOrderSeed));
        result.put("memoryRetention", "Complete per-trip chronological facts in MorningMemory and experiences.jsonl.gz for every cohort trip every day; recent prompt window only");
        result.put("initialMemory", "Empty factual history and empty self-written summary; synthetic profile is a preference assumption, not a past experience");
        result.put("accessEgressType", config.routing().getAccessEgressType().toString());
        result.put("lateArrivalUtilsPerHour", config.scoring().getLateArrival_utils_hr());
        result.put("carTravelUtilsPerHour", config.scoring().getModes().get("car").getMarginalUtilityOfTraveling());
        result.put("insertingWaitingVehiclesBeforeDrivingVehicles", config.qsim().isInsertingWaitingVehiclesBeforeDrivingVehicles());
        result.put("nativeStrategies", config.replanning().getStrategySettings().stream().map(s -> Map.of(
                "strategy", s.getStrategyName(), "weight", s.getWeight(), "disableAfterIteration", s.getDisableAfter())).toList());
        result.put("nativePlanMemorySize", config.replanning().getMaxAgentPlanMemorySize());
        result.put("nativeTimeMutation", Map.of("enabled", !fixesTimes() && config.replanning().getStrategySettings().stream()
                .anyMatch(s -> s.getStrategyName().equals("TimeAllocationMutator") && s.getWeight() > 0),
                "mutationRangeSeconds", config.timeAllocationMutator().getMutationRange(),
                "mutationRangeStepSeconds", config.timeAllocationMutator().getMutationRangeStep(),
                "affectingDuration", config.timeAllocationMutator().isAffectingDuration(),
                "aroundInitialEndTimeOnly", config.timeAllocationMutator().isMutateAroundInitialEndTimeOnly(),
                "scope", "Native full-day plans; controlled target departures are overwritten by the configured morning policy"));
        result.put("plannedTimesFixed", fixesTimes() && !(jointTravelerContext() && !cohort.controlledPersons.isEmpty()));
        result.put("departureProtocol", Map.of("originalPlanAnchor", true, "earlierSeconds", departureBeforeSeconds,
                "laterSeconds", departureAfterSeconds, "stepSeconds", departureStepSeconds,
                "upperBoundExclusive", true,
                "enabledForLlmTargetTrips", policyName.equals("llm") && !cohort.controlledPersons.isEmpty(),
                "enabledForMnlTargetTrips", policyName.equals("mnl") && !cohort.controlledPersons.isEmpty(),
                "boundaryTreatment", "Clip before original origin activity start or day zero and at exclusive QSim end; do not constrain by arrival deadline; retain original departure",
                "otherActivityEndTimes", fixesTimes() ? "Original plan ends restored; actual times can be delayed by earlier activities or queues"
                        : "Native selected-plan activity ends retained; actual times can be delayed by earlier activities or queues",
                "measurement", "Original, selected and actual departure separately recorded; full-day traffic objective, fixed analysis/peak windows are auxiliary"));
        result.put("linkMeasurementBinSeconds", managerEnabled ? ManagerPolicyRules.OBSERVATION_BIN_SECONDS : LinkTrafficMetrics.BIN_SECONDS);
        result.put("entryQueueBinSeconds", EntryQueueMetrics.BIN_SECONDS);
        result.put("deadlineTreatment", "Latest activity start is observed, not a hard guarantee; scoring parameters are unchanged");
        result.put("evaluationProtocol", Map.of(
                "primaryEfficiency", "Full-day PersonDeparture(car) to PersonArrival(car) person-hours, including pre-traffic waiting; complete total is null unless all planned car legs finish",
                "failureTreatment", "Completed travel-time distributions exclude failed legs; all original cohort trips remain in completion/punctuality denominators. Aborted/unfinished elapsed time is a lower bound, without an invented failure penalty",
                "cohortTail", "p95 and mean of the slowest ceil(5% * completedCarTrips) completed cohort car trips",
                "routeReference", "Selected-route free flow and distance exclude the origin partial link, as in the existing excess-car-time metric",
                "linkDelay", "Supplementary completed full-link traversal excess time; excludes pre-traffic waiting and is not total journey cost"));
        result.put("apiCalls", 0);
        if (policyName.equals("llm")) {
            var modelSettings = new LinkedHashMap<>(llmConfig.publicModelSettings());
            modelSettings.put("concurrency", concurrency); modelSettings.put("maxOutputAttempts", repairAttempts);
            modelSettings.put("stallSeconds", stallSeconds); modelSettings.put("maxRequests", maxRequests);
            result.put("llmSettings", modelSettings);
            if (reflects()) result.put("memoryModelSettings", memoryModelConfig().publicModelSettings());
        }
        result.put("source", "Local enriched Sioux Falls files, public car-only doubled-demand lineage DOI 10.17632/2332kg48c8.3; local hashes identify inputs, not a claim of byte-for-byte download verification");
        result.put("designChanges", List.of("native full-day ReRoute and ChangeExpBeta for everyone, including controlled persons' other trips",
                nativeTimeMutation ? "TimeAllocationMutator retained; native activity end times are not restored; controlled target departures follow their morning policy"
                        : "TimeAllocationMutator disabled; original planned activity end times restored on current selected plans",
                "only selected persons' cohort actions overwritten after native replanning; LLM and MNL choose departure and route jointly", "native plan memory retained; no global freeze"));
        var inputHashes = new LinkedHashMap<String, Object>();
        inputHashes.put("config", inputHash(configFile.toAbsolutePath()));
        inputHashes.put("network", inputHash(resolveInput(config.network().getInputFile())));
        inputHashes.put("population", inputHash(resolveInput(config.plans().getInputFile())));
        inputHashes.put("facilities", inputHash(resolveInput(config.facilities().getInputFile())));
        if (fixedTollsEnabled()) inputHashes.put("fixedTollPolicy", fixedTollPolicy.source());
        if (mnlParameters != null) {
            inputHashes.put("mnlParameters", mnlParameters.source());
            result.put("baselineParameters", mnlParameters.report(mnlChoiceSeed == null ? config.global().getRandomSeed() : mnlChoiceSeed, historyDays));
            result.put("memoryMode", "structured-recent-experience-and-personal-toll-observations");
            result.put("selfWrittenMemoryEnabled", false);
            result.put("personalMemory", "Recent own route/departure facts for time estimation; latest own link/bin toll observations, not LLM summaries or network traffic");
            result.put("memoryTemplate", null);
            result.put("memoryReflectionInputs", List.of());
            result.put("travelerCallSchedule", "No traveler model calls");
            result.put("outputValidation", "All joint alternatives use finite utility and normalized softmax; selected route and departure validated against the action grid");
            result.put("singleCandidateTreatment", "The sole route retains every legal departure-time option");
        }
        result.put("inputHashes", inputHashes);
        return result;
    }
    private static Map<String, Object> codeArtifact() throws Exception {
        var source = AgenticMobilityRunner.class.getProtectionDomain().getCodeSource();
        if (source == null) return Map.of("type", "unknown");
        Path path = Path.of(source.getLocation().toURI()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) return Map.of("type", "classes-directory", "path", path.toString());
        var result = new LinkedHashMap<String, Object>(inputHash(path));
        result.put("type", "jar");
        return result;
    }
    private Path resolveInput(String file) { return configFile.toAbsolutePath().getParent().resolve(file).normalize(); }
    private static Map<String, Object> inputHash(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream stream = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536]; int n;
            while ((n = stream.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        return Map.of("path", file.toString(), "bytes", Files.size(file), "sha256", HexFormat.of().formatHex(digest.digest()));
    }
}
