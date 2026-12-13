package org.matsim.agentic;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** A versioned, deterministic information interface shared by live runs and replay. */
public final class TravelerPromptRenderer {
    public static final String VERSION = "morning-information-v12-configurable-history";
    public static final String NAVIGATION_VERSION = "morning-information-v13-historical-navigation";
    public static final String SCHEDULE_VERSION = "morning-information-v14-schedule-consequences";
    public static final String SHARED_TOLL_VERSION = "morning-information-v15-shared-toll-observations";
    public static final String READABLE_DEPARTURES_VERSION = "morning-information-v18-readable-punctuality";
    static final String SCHEDULE_GUIDANCE = "scheduleGuidance";
    private static final String FRICTION = PromptTemplates.load("traveler-schedule-friction.txt");
    static final String DESTINATION_OPENING = "destinationOpeningSeconds";
    static final String SHARED_TOLL_OBSERVATIONS = "sharedTollObservations";
    static final String COMPACT_TABLES = "compactTables";
    static final Set<String> DEPARTURE_ORDERS = Set.of("ascending", "descending", "shuffle");
    private final String departureOrder;
    private final long departureOrderSeed;

    public TravelerPromptRenderer() { this("ascending", 0); }

    TravelerPromptRenderer(String departureOrder, long departureOrderSeed) {
        if (!DEPARTURE_ORDERS.contains(departureOrder)) throw new IllegalArgumentException("Invalid departure display order");
        this.departureOrder = departureOrder;
        this.departureOrderSeed = departureOrderSeed;
    }
    static final int RECENT_FACT_DAYS = 5;
    static final String FACT_RULES = PromptTemplates.load("traveler-fact-rules.txt");
    public static final String SYSTEM = FACT_RULES + PromptTemplates.load("traveler-decision.txt");

    public String system(int reasonLimit) {
        return SYSTEM + "Write reason as one short sentence, at most " + reasonLimit
                + " Unicode characters, including spaces and punctuation. No reasoning transcript, repeated comparisons or extra fields.\n"
                + "Return one complete JSON object. No Markdown, text outside JSON, or unnecessary formatting whitespace.\n";
    }

    public String system(int reasonLimit, boolean joint) {
        if (!joint) return system(reasonLimit);
        return system(reasonLimit)
                .replace("Only the route can be changed.", "Choose a listed departure time and a listed route together.")
                .replace("Departure time, origin, destination, travel mode and other activities are fixed.",
                        "Departure options are anchored to the original plan. Origin, destination, mode and other planned activity end times remain fixed. Actual departure can be delayed by preceding activities or traffic.")
                .replace("only routeId and reason", "only routeId, departureSeconds and reason")
                .replace("{\"routeId\":\"<one listed route identifier>\",\"reason\":\"<brief explanation>\"}",
                        "{\"routeId\":\"<listed route>\",\"departureSeconds\":<listed numeric seconds>,\"reason\":\"<brief explanation>\"}");
    }

    static boolean navigationVisible(TravelerDecisionPolicy.Context c) {
        return c.information() != null && c.information().networkTrafficVisible();
    }

    private static boolean scheduleConsequencesVisible(TravelerDecisionPolicy.Context c) {
        return navigationVisible(c) && c.schedule().containsKey(DESTINATION_OPENING);
    }

    static String version(TravelerDecisionPolicy.Context c) {
        if (compactTables(c)) return READABLE_DEPARTURES_VERSION;
        if (sharedTollObservations(c)) return SHARED_TOLL_VERSION;
        if (scheduleConsequencesVisible(c)) return SCHEDULE_VERSION;
        return navigationVisible(c) ? NAVIGATION_VERSION : VERSION;
    }

    private static boolean sharedTollObservations(TravelerDecisionPolicy.Context c) {
        return scheduleConsequencesVisible(c) && Boolean.TRUE.equals(c.schedule().get(SHARED_TOLL_OBSERVATIONS));
    }

    private static boolean compactTables(TravelerDecisionPolicy.Context c) {
        return sharedTollObservations(c) && Boolean.TRUE.equals(c.schedule().get(COMPACT_TABLES));
    }

    String system(int reasonLimit, TravelerDecisionPolicy.Context c) {
        var prompt = system(reasonLimit, !c.departureOptions().isEmpty());
        if (!navigationVisible(c)) return prompt;
        prompt = prompt.replace("Predicted arrival includes access/egress; driving duration does not. Predictions can miss delays such as waiting to enter traffic.",
                "Navigation uses only completed past days. Door-to-door duration includes access/egress and estimated waiting to enter traffic. Driving duration excludes those components.")
                .replace("Estimated tolls use predicted road-entry times; actual charges use executed entries.",
                        "Estimated tolls use separate free-flow road-entry clocks; actual charges use executed entries.");
        if (!scheduleConsequencesVisible(c)) return prompt;
        prompt = prompt.replace("Departure options are anchored to the original plan. Origin, destination, mode and other planned activity end times remain fixed. Actual departure can be delayed by preceding activities or traffic.",
                "Compare each departure with the initial schedule. An earlier option schedules the preceding activity to end earlier; a later option schedules it to end later. Your choice concerns this trip, with its given origin, destination and mode. Actual departure can be delayed by preceding activities or traffic.")
                .replace("Departure time, origin, destination, travel mode and other activities are fixed.",
                        "The departure option, origin, destination and travel mode are given for this trip.")
                .replace("Reply with exactly one JSON object",
                        "If the destination opens after your estimated arrival, the activity may only start at or after opening. Describe estimates as predictions when explaining your choice.\nReply with exactly one JSON object");
        if (!c.departureOptions().isEmpty() && "friction".equals(c.schedule().get(SCHEDULE_GUIDANCE)))
            prompt = prompt.replace("Reply with exactly one JSON object", FRICTION + "\nReply with exactly one JSON object");
        if (!compactTables(c)) return prompt;
        return prompt.replace("Reply with exactly one JSON object",
                "Use the exact numeric departure_s in your answer. depClock is HH:MM and shift_m is minutes from the original plan. Displayed monetary values are rounded to 2 decimals and distances to integer metres; uniform table columns are hoisted into section headers.\nReply with exactly one JSON object");
    }

    List<TravelerDecisionPolicy.DepartureOption> displayedDepartures(TravelerDecisionPolicy.Context c) {
        if (departureOrder.equals("ascending")) return c.departureOptions();
        var options = new ArrayList<>(c.departureOptions());
        if (departureOrder.equals("descending")) Collections.reverse(options);
        else Collections.shuffle(options, new Random(departureOrderSeed ^ ((long)c.day() << 32) ^ c.tripId().hashCode()));
        return options;
    }

    public String render(TravelerDecisionPolicy.Context c) {
        validate(c);
        TravelerFactLedger.validate(c.ledger(), c.day()-1);
        StringBuilder s = new StringBuilder();
        s.append("YOUR TRIP\nPurpose: ").append(purpose(c.originPurpose())).append(" to ").append(purpose(c.destinationPurpose()))
                .append(". Travel mode: car. Planned departure: ").append(clock(c.plannedDepartureSeconds())).append(".\n");
        if (c.latestArrivalSeconds() != null) s.append("Required arrival by: ").append(clock(c.latestArrivalSeconds()))
                .append(". Arrival later than this is late. Choosing a route does not guarantee punctuality.\n");
        else s.append("No arrival deadline is supplied for this destination.\n");
        if (scheduleConsequencesVisible(c)) {
            Double opening = scheduleTime(c.schedule(), DESTINATION_OPENING);
            if (opening != null) s.append("Destination activity opens at: ").append(clock(opening))
                    .append(". Earlier arrival requires waiting before the activity can start.\n");
        }
        appendPersonalInformation(s, c.personAttributes(), c.profile(), c.destinationPurpose());
        boolean compact = compactTables(c);
        s.append("PERSONAL DAILY SCHEDULE\n");
        Object activities = c.schedule().get("activities");
        if (activities instanceof List<?> list && !list.isEmpty()) {
            s.append("columns=[purpose,plannedStart_s,plannedEnd_s,opening_s,closing_s,latestStart_s]\n");
            for (Object item : list) if (item instanceof Map<?, ?> a) {
                s.append(Json.write(Arrays.asList(purpose(String.valueOf(a.get("purpose"))),
                        formatTime(scheduleTime(a,"plannedStartSeconds"), compact), formatTime(scheduleTime(a,"plannedEndSeconds"), compact),
                        formatTime(scheduleTime(a,"openingSeconds"), compact), formatTime(scheduleTime(a,"closingSeconds"), compact),
                        formatTime(scheduleTime(a,"latestStartSeconds"), compact)))).append('\n');
            }
        } else s.append("No additional daily schedule is supplied.\n");
        // Candidate display order can be shuffled; keep it after invariant personal facts.
        var displayedDepartures = displayedDepartures(c);
        appendActionSpace(s, c, displayedDepartures, compact);
        s.append("ROUTE ATTRIBUTES\ncolumns=[routeId,distance_m,baseDistanceCost]\n");
        for (var o : c.candidates()) s.append(Json.write(Arrays.asList(o.routeId(),
                formatDistance(o.distanceMeters(), compact),
                o.pricingKnowledge()==null ? null : formatMoney(o.pricingKnowledge().baseMonetaryCost(), compact)))).append('\n');
        // All daily data follows the fixed trip/profile/schedule/pool prefix.
        s.append("SIMULATION DAY ").append(c.day()).append('\n');
        if (c.information() != null) {
            s.append("INFORMATION AVAILABLE BEFORE DEPARTURE\n")
                    .append(navigationVisible(c)
                            ? "Everyone receives the same historical navigation method; no current-day live traffic is available. Access to toll announcements is separate.\n"
                            : "No network historical or live traffic is available. Both groups receive the same static route distances and free-flow times; only your own past traffic outcomes are known.\n");
            boolean disabled = c.candidates().stream().allMatch(o -> o.pricingKnowledge().source().equals("charging_disabled"));
            if (disabled) s.append("Charging is explicitly disabled in this run. There is no manager toll announcement and no congestion toll applies.\n");
            else if (c.information().currentAnnouncementVisible() && c.information().currentNetworkTolls() != null) {
                s.append("You can read the current network toll announcement before departure. Unlisted links and time windows have zero toll.\n")
                        .append("CURRENT NETWORK TOLL RULES\ncolumns=[linkId,start_s,end_s,amount]\n");
                c.information().currentNetworkTolls().forEach(r -> s.append(Json.write(List.of(r.linkId(),
                        formatTime(r.startSeconds(), compact), formatTime(r.endSeconds(), compact),
                        formatMoney(r.amount(), compact)))).append('\n'));
            } else if (c.information().currentAnnouncementVisible()) s.append("You can read the current manager toll announcement before departure.\n");
            else if (c.candidates().stream().anyMatch(o -> o.pricingKnowledge().source().equals("personal_history_zero_prior")))
                s.append("You cannot read the current manager toll announcement. Current tolls are unknown. For each road and time bin, estimate from your latest own actual observation; use zero only as an uncertain default where you have no observation. Actual tolls may differ, and historical observations may be outdated.\n");
            else s.append("You cannot read the current manager toll announcement. Current tolls are unknown. Use only your own past actual payments as uncertain historical estimates, never as guaranteed current prices. Unknown does not mean free.\n");
            if (c.departureOptions().isEmpty()) {
                if (!sharedTollObservations(c)) {
                    s.append("YOUR OWN ACTUAL PAYMENT OBSERVATIONS BEFORE TODAY\ncolumns=[day,linkId,entry_s,amount]\n");
                    c.information().personalPayments().forEach(e -> appendPayment(s, e));
                }
            } else if (c.candidates().stream().anyMatch(o -> o.pricingKnowledge().source().equals("personal_history_zero_prior")))
                s.append("Route cost details include relevant own actual observations; other trip outcomes remain in your recent experiences and bounded self-written summary.\n");
            else s.append("Past payments are available only in your recent personal experiences and bounded self-written summary. No separate long-term exact-payment table is supplied.\n");
        }
        appendChoices(s, c, displayedDepartures);
        s.append("YOUR SELF-WRITTEN LONG-TERM MEMORY, BEFORE TODAY\n");
        if (c.memorySummary().isBlank()) s.append("No self-written memory yet; no pre-experiment experiences are assumed.\n");
        else s.append("Last updated after simulation day ").append(c.memorySummaryDay()).append(".\n").append(c.memorySummary()).append('\n');
        if(c.day()==0) s.append("No prior execution days exist yet.\n");
        else s.append("The factual records below include the recent window and all available executions after the last summary, through simulation day ")
                .append(c.day()-1).append(". Summary and records may overlap; count each dated execution only once.\n");
        appendExperiences(s, decisionVisibleFacts(c), "YOUR MOST RECENT PERSONAL EXPERIENCES, OLDEST FIRST (ACTUAL EXECUTED RESULTS)", compact,
                compact ? c.plannedDepartureSeconds() : null, compact);
        TravelerFactLedger.append(s, c.ledger(), c.day()-1);
        s.append(c.departureOptions().isEmpty() ? "Choose one of these routes for this trip; return routeId and one short reason only.\n"
                : "Choose one listed departureSeconds and one listed routeId together; return those two fields and one short reason only.\n");
        return s.toString();
    }

    private static void appendChoices(StringBuilder s, TravelerDecisionPolicy.Context c,
                                      List<TravelerDecisionPolicy.DepartureOption> displayedDepartures) {
        boolean joint = !c.departureOptions().isEmpty();
        var planDeparture = new TravelerDecisionPolicy.DepartureOption(c.plannedDepartureSeconds(), c.candidates());
        var canonicalChoices = joint ? c.departureOptions() : List.of(planDeparture);
        // Some saved contexts have a reference estimate distinct from the grid's original slot.
        var reference = joint && !sameOriginalEstimates(c) ? List.of(planDeparture) : List.<TravelerDecisionPolicy.DepartureOption>of();
        var observationIds = sharedTollObservations(c) ? appendTollObservationTable(s, c, canonicalChoices, reference) : null;
        boolean compact = compactTables(c);
        s.append(joint ? "JOINT TIME AND ROUTE OPTIONS\n" : "ROUTE ESTIMATES AT PLANNED DEPARTURE\n");
        s.append("PREDICTIONS: the following rows are estimates, not actual executed results. Units follow FACT_RULES.\n");
        if (compact) {
            s.append("Historical navigation estimates use completed days only. drive_s excludes entry waiting and walking; door_s includes them. Free-flow/zero-wait fallbacks do not imply clear roads.\n");
            s.append("estWaitOpen_s estimates seconds before destination opening; estLate_m estimates minutes after the arrival deadline (0 means on time). These columns are omitted when the relevant limit is unavailable. estArrival is door-to-door arrival HH:MM:SS.\n");
            appendYesterday(s, c);
            appendCompactChoiceRows(s, joint ? displayedDepartures : canonicalChoices, c);
        } else {
            s.append(navigationVisible(c)
                    ? "Historical navigation estimates use completed days only. drive_s excludes entry waiting and walking. door_s includes them. Some road times fall back to free flow; unobserved entry waiting falls back to zero. These fallbacks do not imply clear roads. forecastDay is the latest day used for that estimate, or null for an entirely free-flow fallback.\n"
                    : c.information()==null ? "forecastDay=null: initial estimate without prior traffic observations; otherwise the simulation day supplying traffic observations.\n"
                    : "Static free-flow estimates; no observed network congestion.\n");
            if (scheduleConsequencesVisible(c)) {
                s.append("departureShift_s is relative to the initial scheduled departure: negative is earlier, positive is later. ")
                        .append("estWaitBeforeOpen_s and estLate_s estimate seconds before opening and after the latest start, respectively. ")
                        .append("A null means that time limit is unavailable. estArrivalClock is the estimated door-to-door arrival in HH:MM:SS.\n");
            }
            appendChoiceRows(s, joint ? displayedDepartures : canonicalChoices, c);
        }
        appendPricingDetails(s, canonicalChoices, c, observationIds);
        if (!reference.isEmpty()) {
            s.append("ORIGINAL PLAN REFERENCE ESTIMATES (not additional actions)\n");
            if (compact) appendCompactChoiceRows(s, reference, c);
            else appendChoiceRows(s, reference, c);
            appendPricingDetails(s, reference, c, observationIds);
        }
    }

    private static Map<TravelerDecisionPolicy.TollObservation, Integer> appendTollObservationTable(
            StringBuilder s, TravelerDecisionPolicy.Context c, List<TravelerDecisionPolicy.DepartureOption> choices,
            List<TravelerDecisionPolicy.DepartureOption> reference) {
        var ids = new LinkedHashMap<TravelerDecisionPolicy.TollObservation, Integer>();
        if (c.departureOptions().isEmpty()) {
            for (var observation : c.information().personalPayments()) ids.computeIfAbsent(observation, ignored -> ids.size());
        }
        for (var table : List.of(choices, reference)) for (var departure : table) for (var route : departure.routes()) {
            if (route.pricingKnowledge() == null) continue;
            for (var observation : route.pricingKnowledge().observations()) {
                ids.computeIfAbsent(observation, ignored -> ids.size());
            }
        }
        if (!ids.isEmpty()) {
            boolean compact = compactTables(c);
            s.append("YOUR OWN TOLL OBSERVATIONS BEFORE TODAY\n")
                    .append("columns=[observationId,day,linkId,entry_s,amount]\n")
                    .append("Each observationId identifies one actual historical point observation for you. Route cost details reference these IDs.\n");
            ids.forEach((e, id) -> s.append(Json.write(List.of(id, e.day(), e.linkId(),
                    formatTime(e.time(), compact), formatMoney(e.amount(), compact)))).append('\n'));
        }
        return ids;
    }

    private static boolean sameOriginalEstimates(TravelerDecisionPolicy.Context c) {
        var original = c.departureOptions().stream().filter(d -> d.departureSeconds()==c.plannedDepartureSeconds()).findFirst().orElseThrow().routes();
        for (int i=0;i<original.size();i++) {
            var a=original.get(i); var b=c.candidates().get(i);
            if (a.expectedCarSeconds()!=b.expectedCarSeconds() || a.expectedArrivalSeconds()!=b.expectedArrivalSeconds()
                    || a.distanceMeters()!=b.distanceMeters() || !Objects.equals(a.estimatedMonetaryCost(),b.estimatedMonetaryCost())
                    || !Objects.equals(a.estimatedToll(),b.estimatedToll()) || !Objects.equals(a.tollPolicyId(),b.tollPolicyId())
                    || a.tollPolicyVersion()!=b.tollPolicyVersion() || !Objects.equals(a.forecastObservedDay(),b.forecastObservedDay())
                    || !Objects.equals(a.pricingKnowledge(),b.pricingKnowledge()) || !Objects.equals(a.navigationEta(),b.navigationEta())) return false;
        }
        return true;
    }

    private static void appendChoiceRows(StringBuilder s, List<TravelerDecisionPolicy.DepartureOption> choices, TravelerDecisionPolicy.Context c) {
        var options = choices.stream().flatMap(d -> d.routes().stream()).toList();
        var sources = options.stream().map(o -> o.pricingKnowledge()==null ? "traffic_service" : o.pricingKnowledge().source()).distinct().toList();
        boolean sourceColumn = sources.size()>1;
        var policies = options.stream().map(o -> Arrays.asList(o.tollPolicyId(),o.tollPolicyVersion())).distinct().toList();
        boolean policyPresent = options.stream().anyMatch(o -> o.tollPolicyId()!=null), policyColumn = policyPresent && policies.size()>1;
        boolean navigation = navigationVisible(c);
        boolean scheduleConsequences = scheduleConsequencesVisible(c);
        Double opening = scheduleConsequences ? scheduleTime(c.schedule(), DESTINATION_OPENING) : null;
        boolean forecastColumn = c.information()==null || navigation;
        if (!sourceColumn) s.append("Cost source: ").append(sources.getFirst()).append('\n');
        if (policyPresent && !policyColumn) s.append("Public policy (id,version) for this estimate table: ").append(Json.write(policies.getFirst())).append('\n');
        if (sources.contains("personal_history_zero_prior")) s.append("Current toll: unknown. Estimates use your latest own observed charge in the same ")
                .append(c.information().tollHistoryBinSeconds()).append("-second time-of-day bin; unobserved entries use an uncertain zero default.\n");
        else if (sources.contains("own_historical_payments")) s.append("Current toll: unknown. Toll/total estimates use your latest own paid entry on each road in the same ")
                .append(c.information().tollHistoryBinSeconds()).append("-second time-of-day bin; they may be outdated. Unknown does not mean free.\n");
        var columns = new ArrayList<>(List.of("departure_s","routeId","drive_s","arrival_s","estimatedToll","estimatedTotalCost"));
        if (sourceColumn) columns.add("costSource");
        if (forecastColumn) columns.add("forecastDay");
        if (navigation) columns.addAll(List.of("entryWait_s", "door_s", "waitSource", "adjacentRoadSegments", "fallbackRoadSegments"));
        if (policyColumn) columns.addAll(List.of("publicPolicyId","publicPolicyVersion"));
        if (scheduleConsequences) columns.addAll(List.of("departureShift_s", "estWaitBeforeOpen_s", "estLate_s", "estArrivalClock"));
        s.append("columns=").append(Json.write(columns)).append('\n');
        for (var d : choices) for (var o : d.routes()) {
            var row = new ArrayList<>(Arrays.asList(d.departureSeconds(), o.routeId(),
                    displaySeconds(o.expectedCarSeconds(), scheduleConsequences),
                    displaySeconds(o.expectedArrivalSeconds(), scheduleConsequences), o.estimatedToll(), o.estimatedMonetaryCost()));
            if (sourceColumn) row.add(o.pricingKnowledge()==null ? "traffic_service" : o.pricingKnowledge().source());
            if (forecastColumn) row.add(o.forecastObservedDay());
            if (navigation) {
                var eta = o.navigationEta();
                row.addAll(List.of(displaySeconds(eta.entryWaitSeconds(), scheduleConsequences),
                        displaySeconds(eta.doorSeconds(), scheduleConsequences), eta.waitSource(),
                        eta.adjacentRoadSegments(), eta.fallbackRoadSegments()));
            }
            if (policyColumn) row.addAll(Arrays.asList(o.tollPolicyId(),o.tollPolicyVersion()));
            if (scheduleConsequences) {
                double arrival = o.expectedArrivalSeconds();
                row.add(Math.round(d.departureSeconds() - c.plannedDepartureSeconds()));
                row.add(opening == null ? null : Math.round(Math.max(0, opening - arrival)));
                row.add(c.latestArrivalSeconds() == null ? null : Math.round(Math.max(0, arrival - c.latestArrivalSeconds())));
                row.add(clock(arrival));
            }
            s.append(Json.write(row)).append('\n');
        }
    }

    private static void appendCompactChoiceRows(StringBuilder s, List<TravelerDecisionPolicy.DepartureOption> choices, TravelerDecisionPolicy.Context c) {
        var options = choices.stream().flatMap(d -> d.routes().stream()).toList();
        var sources = options.stream().map(o -> o.pricingKnowledge()==null ? "traffic_service" : o.pricingKnowledge().source()).distinct().toList();
        boolean sourceColumn = sources.size() > 1;
        var policies = options.stream().map(o -> Arrays.asList(o.tollPolicyId(), o.tollPolicyVersion())).distinct().toList();
        boolean policyPresent = options.stream().anyMatch(o -> o.tollPolicyId() != null);
        boolean policyColumn = policyPresent && policies.size() > 1;
        boolean allZeroToll = options.stream().allMatch(o -> o.estimatedToll() != null && o.estimatedToll() == 0.0);
        var forecastDays = options.stream().map(TravelerDecisionPolicy.Option::forecastObservedDay).distinct().toList();
        boolean forecastColumn = forecastDays.size() > 1;
        boolean allExactNav = options.stream().allMatch(o -> {
            var eta = o.navigationEta();
            return "exact".equals(eta.waitSource()) && eta.adjacentRoadSegments() == 0 && eta.fallbackRoadSegments() == 0;
        });
        Double opening = scheduleTime(c.schedule(), DESTINATION_OPENING);
        boolean openColumn = opening != null;
        boolean lateColumn = c.latestArrivalSeconds() != null;

        if (!sourceColumn) s.append("Cost source: ").append(sources.getFirst()).append('\n');
        if (policyPresent && !policyColumn) s.append("Public policy (id,version) for this estimate table: ").append(Json.write(policies.getFirst())).append('\n');
        if (sources.contains("personal_history_zero_prior")) s.append("Current toll: unknown. Estimates use your latest own observed charge in the same ")
                .append(c.information().tollHistoryBinSeconds()).append("-second time-of-day bin; unobserved entries use an uncertain zero default.\n");
        else if (sources.contains("own_historical_payments")) s.append("Current toll: unknown. Toll/total estimates use your latest own paid entry on each road in the same ")
                .append(c.information().tollHistoryBinSeconds()).append("-second time-of-day bin; they may be outdated. Unknown does not mean free.\n");
        if (allZeroToll) s.append("Estimated toll: 0 for all rows.\n");
        if (!forecastColumn) s.append("Latest forecast day (all rows): ").append(forecastDays.getFirst() == null ? "null (free-flow fallback)" : forecastDays.getFirst()).append(".\n");
        if (allExactNav) s.append("Navigation coverage (all rows): exact observed wait and all road segments.\n");
        else s.append("navCov: ok=exact wait & roads; w=wait(e/a/f), aN=adjacent, fN=fallback segments.\n");

        var columns = new ArrayList<>(List.of("departure_s", "depClock", "shift_m", "routeId", "drive_s", "entryWait_s", "door_s"));
        boolean fifoColumn = choices.stream().flatMap(d -> d.routes().stream())
                .anyMatch(o -> o.navigationEta().fifoAdjustmentSeconds() > 0);
        if (fifoColumn) {
            columns.add("fifoAdjustment_s");
            s.append("fifoAdjustment_s is already included in door_s to keep predicted arrivals ordered on the same route.\n");
        }
        if (!allZeroToll) columns.add("estToll");
        columns.add("estCost");
        if (sourceColumn) columns.add("costSource");
        if (forecastColumn) columns.add("forecastDay");
        if (!allExactNav) columns.add("navCov");
        if (policyColumn) columns.addAll(List.of("publicPolicyId", "publicPolicyVersion"));
        if (openColumn) columns.add("estWaitOpen_s");
        if (lateColumn) columns.add("estLate_m");
        columns.add("estArrival");
        s.append("columns=").append(Json.write(columns)).append('\n');

        for (var d : choices) for (var o : d.routes()) {
            var eta = o.navigationEta();
            var row = new ArrayList<Object>(columns.size());
            row.add(compactNumber(d.departureSeconds()));
            row.add(clockHm(d.departureSeconds()));
            row.add(shiftMinutes(d.departureSeconds() - c.plannedDepartureSeconds()));
            row.add(o.routeId());
            row.add(Math.round(o.expectedCarSeconds()));
            row.add(Math.round(eta.entryWaitSeconds()));
            row.add(Math.round(eta.doorSeconds()));
            if (fifoColumn) row.add(Math.round(eta.fifoAdjustmentSeconds()));
            if (!allZeroToll) row.add(compactMoney(o.estimatedToll()));
            row.add(compactMoney(o.estimatedMonetaryCost()));
            if (sourceColumn) row.add(o.pricingKnowledge()==null ? "traffic_service" : o.pricingKnowledge().source());
            if (forecastColumn) row.add(o.forecastObservedDay());
            if (!allExactNav) row.add(navCoverageCode(eta));
            if (policyColumn) row.addAll(Arrays.asList(o.tollPolicyId(), o.tollPolicyVersion()));
            double arrival = o.expectedArrivalSeconds();
            if (openColumn) row.add(Math.round(Math.max(0, opening - arrival)));
            if (lateColumn) {
                double lateSeconds = Math.max(0, arrival - c.latestArrivalSeconds());
                row.add(lateSeconds > 0 && lateSeconds < 0.6 ? 0.01 : shiftMinutes(lateSeconds));
            }
            row.add(clock(arrival));
            s.append(Json.write(row)).append('\n');
        }
    }

    private static String navCoverageCode(TravelerDecisionPolicy.NavigationEta eta) {
        if ("exact".equals(eta.waitSource()) && eta.adjacentRoadSegments() == 0 && eta.fallbackRoadSegments() == 0) return "ok";
        var sb = new StringBuilder();
        sb.append(switch (eta.waitSource()) { case "exact" -> "e"; case "adjacent" -> "a"; default -> "f"; });
        if (eta.adjacentRoadSegments() > 0) sb.append(",a").append(eta.adjacentRoadSegments());
        if (eta.fallbackRoadSegments() > 0) sb.append(",f").append(eta.fallbackRoadSegments());
        return sb.toString();
    }

    private record PricingDetail(Double historicalToll, Double historicalCostSubtotal, List<String> unknownLinks,
                                 List<TravelerDecisionPolicy.TollObservation> observations, List<TravelerDecisionPolicy.AnnouncedToll> announcement,
                                 Double differentBaseCost, Double differentDistance) {}

    private static void appendPricingDetails(StringBuilder s, List<TravelerDecisionPolicy.DepartureOption> choices,
                                             TravelerDecisionPolicy.Context c,
                                             Map<TravelerDecisionPolicy.TollObservation, Integer> observationIds) {
        boolean header = false;
        for (var original : c.candidates()) {
            var groups = new LinkedHashMap<PricingDetail,List<Double>>();
            for (var d : choices) {
                var o = d.routes().stream().filter(r -> r.routeId().equals(original.routeId())).findFirst().orElseThrow();
                var k = o.pricingKnowledge(); boolean history = k!=null && (k.source().equals("own_historical_payments") || k.source().equals("personal_history_zero_prior"));
                var detail = new PricingDetail(history?k.knownTollSubtotal():null, history?k.baseMonetaryCost()+k.knownTollSubtotal():null,
                        history?k.unknownLinks():List.of(),history?k.observations():List.of(),k==null?List.of():k.announcement(),
                        k!=null && (original.pricingKnowledge()==null || k.baseMonetaryCost()!=original.pricingKnowledge().baseMonetaryCost())?k.baseMonetaryCost():null,
                        o.distanceMeters()!=original.distanceMeters()?o.distanceMeters():null);
                if (history || !detail.announcement().isEmpty() || detail.differentBaseCost()!=null || detail.differentDistance()!=null)
                    groups.computeIfAbsent(detail, ignored -> new ArrayList<>()).add(d.departureSeconds());
            }
            for (var entry : groups.entrySet()) {
                if (!header) {
                    s.append("VISIBLE ROUTE COST DETAILS\ncolumns=[routeId,departures_s,historicalToll,historicalCostSubtotal,unknownRoads,")
                            .append(observationIds == null ? "ownPaymentRows" : "ownObservationIds")
                            .append(",announcedRuleRows,overrideBaseCost,overrideDistance_m]\n")
                            .append("departures_s=\"all_listed\" applies to every departure in the preceding estimate table. Announced rule rows=[linkId,start_s,end_s,amount]. Empty unknownRoads does not certify a current price; read costSource. Null overrides use ROUTE ATTRIBUTES.\n");
                    header = true;
                }
                var detail = entry.getKey();
                boolean compact = compactTables(c);
                var observationColumn = observationIds == null
                        ? detail.observations().stream().map(e -> paymentRow(e, compact)).toList()
                        : detail.observations().stream().map(observationIds::get).toList();
                Object departuresVal = entry.getValue().size() == choices.size() ? "all_listed"
                        : compact ? entry.getValue().stream().map(TravelerPromptRenderer::compactNumber).toList() : entry.getValue();
                s.append(Json.write(Arrays.asList(original.routeId(), departuresVal,
                        formatMoney(detail.historicalToll(), compact), formatMoney(detail.historicalCostSubtotal(), compact),
                        detail.unknownLinks(), observationColumn,
                        detail.announcement().stream().map(r -> List.of(r.linkId(),
                                formatTime(r.startSeconds(), compact), formatTime(r.endSeconds(), compact),
                                formatMoney(r.amount(), compact))).toList(),
                        formatMoney(detail.differentBaseCost(), compact),
                        formatDistance(detail.differentDistance(), compact)))).append('\n');
            }
        }
    }

    private static void appendActionSpace(StringBuilder s, TravelerDecisionPolicy.Context c,
                                          List<TravelerDecisionPolicy.DepartureOption> displayedDepartures, boolean compact) {
        s.append("AVAILABLE ACTIONS FOR THIS TRIP: ")
                .append(Json.write(c.candidates().stream().map(TravelerDecisionPolicy.Option::routeId).toList())).append(".\n");
        if (c.candidates().size() == 1) s.append("There is exactly one available route: ")
                .append(c.candidates().getFirst().routeId())
                .append(c.departureOptions().isEmpty() ? ". No alternative is offered. You cannot change departure time or invent a route to avoid lateness.\n"
                        : ". Only this route is legal; departure-time options are still available.\n");
        if (!c.departureOptions().isEmpty()) {
            s.append("Allowed departureSeconds: ")
                    .append(Json.write(displayedDepartures.stream().map(TravelerDecisionPolicy.DepartureOption::departureSeconds).toList()))
                    .append(".\n");
            if (compact) {
                s.append("Departure shifts from planned (min): ")
                        .append(Json.write(displayedDepartures.stream().map(d -> shiftMinutes(d.departureSeconds() - c.plannedDepartureSeconds())).toList()))
                        .append(".\n");
            }
        }
    }

    static void appendPersonalInformation(StringBuilder s, Map<String, Object> attributes, TravelerProfile profile, String destination) {
        s.append("PERSONAL INFORMATION\n");
        // Explicit input facts only. Do not expose routing IDs, scoring coefficients or arbitrary technical attributes.
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("age", "Age"); labels.put("sex", "Sex"); labels.put("employment", "Employment");
        labels.put("employed", "Employment status"); labels.put("carAvail", "Car availability");
        labels.put("income", "Income (units as supplied)"); labels.put("incomeUnits", "Income units");
        labels.put("lateToleranceMinutes", "Stated lateness tolerance in minutes");
        labels.put("valueOfTime", "Stated value of time (units as supplied)");
        labels.put("preferences", "Stated preferences"); labels.put("scheduleRequirements", "Stated schedule requirements");
        boolean supplied = false;
        for (var entry : labels.entrySet()) if (attributes.containsKey(entry.getKey()) && attributes.get(entry.getKey()) != null) {
            s.append(entry.getValue()).append(": ").append(attributes.get(entry.getKey())).append(".\n"); supplied = true;
        }
        if (!supplied) s.append("No additional personal attributes are supplied.\n");
        if (profile == null) s.append("Unspecified income, lateness tolerance and time-money preferences are unknown. Do not infer them from demographic facts.\n");
        else {
            s.append("FIXED SYNTHETIC PROFILE (experiment assumptions, not measured attributes)\n")
                    .append("Income category: ").append(profile.income()).append("; ").append(profile.incomeDescription()).append(".\n")
                    .append("Decision style: ").append(profile.decisionStyle()).append("; ").append(profile.decisionStyleDescription()).append(".\n");
            if (destination.equals("work")) s.append("Work timeliness: ").append(profile.workTimeliness()).append("; ").append(switch (profile.workTimeliness()) {
                case MUST_ON_TIME -> "Meeting the stated work deadline is a high priority for you.";
                case SLIGHT_LATE -> "You are less concerned about small lateness than large lateness; the stated deadline is unchanged and any arrival after it is still late.";
                case EARLY_ARRIVAL -> "You prefer time to settle before work; no numerical preparation period is assumed.";
            }).append('\n');
            else s.append("Work-timeliness preferences do not create a work deadline for this non-work destination.\n");
        }
    }

    static void appendExperiences(StringBuilder s, List<TravelerMemory.Experience> experiences, String title, boolean compact,
                                  Double plannedDepartureSeconds, boolean readableOutcomes) {
        s.append(title).append('\n');
        if (experiences.isEmpty()) {
            s.append("No previous personal experiences are recorded. No pre-experiment habits are assumed.\n");
            return;
        }
        if (!compact) {
            var columns = new ArrayList<>(List.of("day", "routeId", "selectedDeparture_s"));
            if (plannedDepartureSeconds != null) columns.addAll(List.of("depClock", "shift_m"));
            columns.addAll(List.of("actualDeparture_s", "drive_s", "door_s"));
            columns.addAll(readableOutcomes ? List.of("arrClock", "punctuality") : List.of("arrival_s", "late_s"));
            columns.addAll(List.of("unfinished", "stuck", "tollPaid", "paymentRows"));
            s.append("columns=").append(!readableOutcomes && plannedDepartureSeconds == null
                    ? "[" + String.join(",", columns) + "]" : Json.write(columns)).append('\n');
            experiences.forEach(e -> appendExperience(s, e, plannedDepartureSeconds, readableOutcomes));
            return;
        }
        boolean anyFailure = experiences.stream().anyMatch(e -> e.arrivalSeconds() == null || e.stuck());
        boolean anyPayments = experiences.stream().anyMatch(e -> !e.tollObservations().isEmpty());
        boolean allTollZero = experiences.stream().allMatch(e -> e.tollPaid() != null && e.tollPaid() == 0.0);
        boolean allTollNull = experiences.stream().allMatch(e -> e.tollPaid() == null);
        boolean tollColumn = !allTollZero && !allTollNull;
        if (!anyFailure) s.append("All recent experiences completed normally (unfinished=false, stuck=false).\n");
        if (allTollZero && !anyPayments) s.append("Toll paid: 0 with no road payment rows in these records.\n");
        else if (allTollNull && !anyPayments) s.append("No road toll payments in these records.\n");
        var columns = new ArrayList<>(List.of("day", "routeId", "selectedDeparture_s"));
        if (plannedDepartureSeconds != null) columns.addAll(List.of("depClock", "shift_m"));
        columns.addAll(List.of("actualDeparture_s", "drive_s", "door_s", "arrClock", "punctuality"));
        if (anyFailure) columns.addAll(List.of("unfinished", "stuck"));
        if (tollColumn) columns.add("tollPaid");
        if (anyPayments) columns.add("paymentRows");
        s.append("columns=").append(Json.write(columns)).append('\n');
        for (var e : experiences) {
            var row = new ArrayList<Object>(columns.size());
            row.add(e.day()); row.add(e.routeId());
            Double selected = e.selectedDepartureSeconds();
            row.add(compactNumber(selected));
            if (plannedDepartureSeconds != null) {
                row.add(selected == null ? null : clockHm(selected));
                row.add(selected == null ? null : shiftMinutes(selected - plannedDepartureSeconds));
            }
            row.add(compactNumber(e.departureSeconds()));
            row.add(compactNumber(e.carSeconds())); row.add(compactNumber(e.doorSeconds()));
            row.add(arrivalClock(e)); row.add(punctuality(e));
            if (anyFailure) { row.add(e.arrivalSeconds() == null); row.add(e.stuck()); }
            if (tollColumn) row.add(compactMoney(e.tollPaid()));
            if (anyPayments) row.add(e.tollObservations().stream().map(p -> paymentRow(p, true)).toList());
            s.append(Json.write(row)).append('\n');
        }
    }

    static List<TravelerMemory.Experience> recentFacts(List<TravelerMemory.Experience> facts,int day,boolean includeToday,int days) {
        int end=includeToday?day:day-1, start=Math.max(0,end-days+1);
        return facts.stream().filter(e -> e.day()>=start && e.day()<=end).toList();
    }

    /** Recent facts plus every fact not yet covered by the last committed summary. */
    static List<TravelerMemory.Experience> decisionFacts(TravelerMemory memory, int day, int historyDays, int reflectionInterval) {
        if (day < 0 || historyDays < 1 || historyDays > RECENT_FACT_DAYS || reflectionInterval < 1)
            throw new IllegalArgumentException("Invalid decision history bounds");
        Integer summaryDay = memory.summaryDay();
        if (summaryDay != null && summaryDay >= day) throw new IllegalArgumentException("Future summary in decision context");
        long unsummarized = summaryDay == null ? (long) day : (long) day - summaryDay - 1;
        int count = (int) Math.min(memory.size(), Math.max((long) historyDays, unsummarized));
        if (count == 0) return List.of();
        int start = summaryDay == null ? 0 : Math.min(Math.max(0, day-historyDays), summaryDay+1);
        return memory.recent(count).stream().filter(e -> e.day() >= start && e.day() < day).toList();
    }

    static List<TravelerMemory.Experience> decisionVisibleFacts(TravelerDecisionPolicy.Context c) {
        int recentStart = Math.max(0, c.day() - RECENT_FACT_DAYS);
        int start = c.memorySummaryDay() == null ? 0 : Math.min(recentStart, c.memorySummaryDay() + 1);
        return c.history().stream().filter(e -> e.day() >= start && e.day() < c.day()).toList();
    }

    private static void appendExperience(StringBuilder s, TravelerMemory.Experience e, Double plannedDepartureSeconds,
                                         boolean readableOutcomes) {
        Double selected = e.selectedDepartureSeconds();
        var row = new ArrayList<Object>(Arrays.asList(e.day(), e.routeId(), selected));
        if (plannedDepartureSeconds != null) {
            row.add(selected == null ? null : clockHm(selected));
            row.add(selected == null ? null : shiftMinutes(selected - plannedDepartureSeconds));
        }
        row.addAll(Arrays.asList(e.departureSeconds(), e.carSeconds(), e.doorSeconds(),
                readableOutcomes ? arrivalClock(e) : e.arrivalSeconds(),
                readableOutcomes ? punctuality(e) : e.lateSeconds(),
                e.arrivalSeconds() == null, e.stuck(), e.tollPaid(),
                e.tollObservations().stream().map(TravelerPromptRenderer::paymentRow).toList()));
        s.append(Json.write(row)).append('\n');
    }

    static void appendPayment(StringBuilder s, TravelerDecisionPolicy.TollObservation e) {
        s.append(Json.write(paymentRow(e))).append('\n');
    }

    private static List<Object> paymentRow(TravelerDecisionPolicy.TollObservation e) {
        return paymentRow(e, false);
    }

    private static List<Object> paymentRow(TravelerDecisionPolicy.TollObservation e, boolean compact) {
        return List.of(e.day(), e.linkId(), formatTime(e.time(), compact), formatMoney(e.amount(), compact));
    }

    static void validatePayment(TravelerDecisionPolicy.TollObservation e, int beforeDay) {
        if (e.day() < 0 || e.day() >= beforeDay || e.linkId() == null || e.linkId().isBlank()
                || !Double.isFinite(e.amount()) || e.amount() < 0) throw new IllegalArgumentException("Invalid/future personal toll observation");
        requireTime(e.time());
    }

    public static void validate(TravelerDecisionPolicy.Context c) {
        if (c.day() < 0 || c.candidates().isEmpty() || c.candidates().size() > 4)
            throw new IllegalArgumentException("Invalid day or candidate count");
        requireTime(c.plannedDepartureSeconds());
        if (c.latestArrivalSeconds() != null) requireTime(c.latestArrivalSeconds());
        if (c.memorySummary().isBlank() != (c.memorySummaryDay() == null)
                || c.memorySummaryDay() != null && (c.memorySummaryDay() < 0 || c.memorySummaryDay() >= c.day()))
            throw new IllegalArgumentException("Same-day/future or undated memory summary in route context");
        Set<String> ids = new HashSet<>();
        var information = c.information();
        if (information != null) {
            if (!Set.of("informed", "uninformed").contains(information.group())
                    || information.currentAnnouncementVisible() != information.group().equals("informed")
                    || information.tollHistoryBinSeconds() < 1 || information.personalPayments() == null)
                throw new IllegalArgumentException("Invalid traveler information boundary");
            information.personalPayments().forEach(e -> validatePayment(e, c.day()));
            if (!information.currentAnnouncementVisible() && information.currentNetworkTolls() != null && !information.currentNetworkTolls().isEmpty())
                throw new IllegalArgumentException("Network toll announcement leaked to uninformed traveler");
            if (information.currentNetworkTolls() != null) information.currentNetworkTolls().forEach(r -> {
                if (r.linkId() == null || r.linkId().isBlank() || !Double.isFinite(r.amount()) || r.amount() < 0
                        || !Double.isFinite(r.startSeconds()) || !Double.isFinite(r.endSeconds())
                        || r.startSeconds() < 0 || r.endSeconds() <= r.startSeconds())
                    throw new IllegalArgumentException("Invalid network toll announcement");
            });
        }
        for (var o : c.candidates()) {
            if (o.routeId() == null || !o.routeId().matches("[A-Za-z0-9_-]{1,64}") || !ids.add(o.routeId())
                    || o.chosenCount() < 0 || o.experiencedCount() < 0 || o.experiencedCount() > o.chosenCount()
                    || o.estimatedMonetaryCost() != null && !Double.isFinite(o.estimatedMonetaryCost())) throw new IllegalArgumentException("Invalid route facts");
            if (o.estimatedToll() != null && (!Double.isFinite(o.estimatedToll()) || o.estimatedToll() < 0) || o.tollPolicyVersion() < 0)
                throw new IllegalArgumentException("Invalid public toll forecast");
            validateKnowledge(c, o);
            requireTime(o.expectedCarSeconds()); requireTime(o.expectedArrivalSeconds());
            validateNavigation(c, o);
            if (o.forecastObservedDay() != null && o.forecastObservedDay() >= c.day()
                    || o.lastPersonalExperienceDay() != null && o.lastPersonalExperienceDay() >= c.day())
                throw new IllegalArgumentException("Same-day/future information in route context");
        }
        int last = -1;
        for (var e : c.history()) {
            if (e.day() <= last || e.day() >= c.day()) throw new IllegalArgumentException("Same-day/future or unordered personal experience");
            last = e.day();
            for (Double value : Arrays.asList(e.carSeconds(), e.arrivalSeconds(), e.lateSeconds(), e.departureSeconds(), e.doorSeconds()))
                if (value != null) requireTime(value);
            if (e.tollPaid() != null) requireTime(e.tollPaid());
            e.tollObservations().forEach(p -> { validatePayment(p, c.day()); if (p.day() != e.day()) throw new IllegalArgumentException("Payment and experience day mismatch"); });
        }
        double previousDeparture = -1;
        for (var d : c.departureOptions()) {
            requireTime(d.departureSeconds());
            if (d.departureSeconds() <= previousDeparture) throw new IllegalArgumentException("Departure options must be unique and ordered");
            previousDeparture = d.departureSeconds();
            if (!d.routes().stream().map(TravelerDecisionPolicy.Option::routeId).toList().equals(c.candidates().stream().map(TravelerDecisionPolicy.Option::routeId).toList()))
                throw new IllegalArgumentException("Joint options must retain the same ordered route pool");
            validate(new TravelerDecisionPolicy.Context(c.day(), c.tripId(), c.personId(), c.originPurpose(), c.destinationPurpose(),
                    d.departureSeconds(), c.latestArrivalSeconds(), c.personAttributes(), c.schedule(), d.routes(), c.history(),
                    c.profile(), c.memorySummary(), c.memorySummaryDay(), c.information()));
        }
        if (!c.departureOptions().isEmpty() && c.departureOptions().stream().noneMatch(d -> d.departureSeconds() == c.plannedDepartureSeconds()))
            throw new IllegalArgumentException("Original departure must remain an option");
    }

    private static void validateNavigation(TravelerDecisionPolicy.Context c, TravelerDecisionPolicy.Option o) {
        var eta = o.navigationEta();
        if (!navigationVisible(c)) {
            if (eta != null) throw new IllegalArgumentException("Unexpected navigation data in free-flow context");
            return;
        }
        if (eta == null || !Objects.equals(o.estimateSource(), o.forecastObservedDay() == null
                ? HistoricalNavigationEta.FALLBACK : HistoricalNavigationEta.HISTORICAL))
            throw new IllegalArgumentException("Missing navigation estimates or source");
        requireTime(eta.fifoAdjustmentSeconds()); requireTime(eta.rawDoorSeconds());
        requireTime(eta.doorSeconds()); requireTime(eta.entryWaitSeconds()); requireTime(eta.freeFlowDriveSeconds());
        int segments = o.links().size()-1;
        boolean anyObserved = !"fallback".equals(eta.waitSource()) || eta.fallbackRoadSegments() < segments;
        if (!Set.of("exact", "adjacent", "fallback").contains(eta.waitSource()) || eta.adjacentRoadSegments() < 0
                || eta.fallbackRoadSegments() < 0 || eta.fallbackRoadSegments() + eta.adjacentRoadSegments() > segments
                || anyObserved != (o.forecastObservedDay() != null) || o.forecastObservedDay() != null && o.forecastObservedDay() < 0
                || "fallback".equals(eta.waitSource()) && eta.entryWaitSeconds() != 0
                || eta.rawDoorSeconds() + 1e-8 < eta.entryWaitSeconds() + o.expectedCarSeconds()
                || o.expectedCarSeconds() + 1e-8 < eta.freeFlowDriveSeconds()
                || Math.abs(o.expectedArrivalSeconds() - (c.plannedDepartureSeconds() + eta.doorSeconds())) > 1e-8)
            throw new IllegalArgumentException("Inconsistent navigation estimate or fallback coverage");
    }

    public static TravelerDecisionPolicy.Context order(TravelerDecisionPolicy.Context c, String mode, long seed) {
        var options = new ArrayList<>(c.candidates());
        switch (mode) {
            case "original" -> { }
            case "reverse" -> Collections.reverse(options);
            case "shuffle" -> Collections.shuffle(options, new Random(seed ^ ((long)c.day() << 32) ^ c.tripId().hashCode()));
            default -> throw new IllegalArgumentException("Order must be original, reverse or shuffle");
        }
        return new TravelerDecisionPolicy.Context(c.day(), c.tripId(), c.personId(), c.originPurpose(), c.destinationPurpose(),
                c.plannedDepartureSeconds(), c.latestArrivalSeconds(), c.personAttributes(), c.schedule(), List.copyOf(options), c.history(),
                c.profile(), c.memorySummary(), c.memorySummaryDay(), c.information(), c.departureOptions().stream()
                .map(d -> new TravelerDecisionPolicy.DepartureOption(d.departureSeconds(), options.stream().map(o -> d.routes().stream()
                        .filter(r -> r.routeId().equals(o.routeId())).findFirst().orElseThrow()).toList())).toList(), c.ledger());
    }

    private static void validateKnowledge(TravelerDecisionPolicy.Context c, TravelerDecisionPolicy.Option o) {
        var k = o.pricingKnowledge();
        if (c.information() == null) {
            if (o.estimatedMonetaryCost() == null || o.estimatedToll() == null || k != null)
                throw new IllegalArgumentException("Missing legacy route estimates");
            return;
        }
        var i = c.information();
        if (k == null || !k.group().equals(i.group()) || !Set.of("current_announcement", "own_historical_payments", "personal_history_zero_prior", "bounded_personal_memory", "charging_disabled").contains(k.source())
                || !Double.isFinite(k.baseMonetaryCost()) || !Double.isFinite(k.knownTollSubtotal()) || k.knownTollSubtotal() < 0
                || k.unknownLinks() == null || k.observations() == null || k.announcement() == null
                || !o.links().containsAll(k.unknownLinks()) || !navigationVisible(c)
                   && (o.forecastObservedDay() != null || !o.estimateSource().equals("static_free_flow")))
            throw new IllegalArgumentException("Invalid visible cost/traffic knowledge");
        if (i.group().equals("uninformed") && (o.tollPolicyId() != null || o.tollPolicyVersion() != 0 || !k.announcement().isEmpty()
                || k.source().equals("current_announcement"))) throw new IllegalArgumentException("Latest policy leaked to uninformed traveler");
        if ((k.source().equals("own_historical_payments") || k.source().equals("personal_history_zero_prior")) && i.currentAnnouncementVisible()
                || k.source().equals("current_announcement") && !i.currentAnnouncementVisible())
            throw new IllegalArgumentException("Toll source disagrees with information group");
        for (var observation : k.observations()) {
            validatePayment(observation, c.day());
            if (!o.links().contains(observation.linkId()) || !i.personalPayments().contains(observation))
                throw new IllegalArgumentException("Toll estimate lacks own actual-payment provenance");
        }
        if (k.source().equals("own_historical_payments") || k.source().equals("personal_history_zero_prior")) {
            double observedSubtotal = k.observations().stream().mapToDouble(TravelerDecisionPolicy.TollObservation::amount).sum();
            var accountedLinks = new ArrayList<>(k.unknownLinks());
            k.observations().forEach(e -> accountedLinks.add(e.linkId()));
            var expectedLinks = new ArrayList<>(o.links()); Collections.sort(expectedLinks); Collections.sort(accountedLinks);
            if (Math.abs(k.knownTollSubtotal() - observedSubtotal) > 1e-8 || !expectedLinks.equals(accountedLinks))
                throw new IllegalArgumentException("Historical costs must account for every observed and unknown route entry");
        } else if (k.source().equals("bounded_personal_memory")) {
            if (!i.group().equals("uninformed") || !k.unknownLinks().equals(o.links()) || !k.observations().isEmpty()
                    || !i.personalPayments().isEmpty() || k.knownTollSubtotal() != 0)
                throw new IllegalArgumentException("Bounded memory must not retrieve exact long-term toll facts");
        } else if (!k.unknownLinks().isEmpty() || !k.observations().isEmpty())
            throw new IllegalArgumentException("Public/disabled toll estimates must not mix private historical components");
        for (var rule : k.announcement()) {
            if (!o.links().contains(rule.linkId()) || !Double.isFinite(rule.amount()) || rule.amount() < 0
                    || !Double.isFinite(rule.startSeconds()) || !Double.isFinite(rule.endSeconds())
                    || rule.startSeconds() < 0 || rule.endSeconds() <= rule.startSeconds())
                throw new IllegalArgumentException("Invalid visible announcement");
        }
        boolean complete = k.unknownLinks().isEmpty() || k.source().equals("personal_history_zero_prior");
        if (complete != (o.estimatedToll() != null) || complete != (o.estimatedMonetaryCost() != null))
            throw new IllegalArgumentException("Unknown tolls must remain null, not zero");
        if (complete && (o.estimatedToll() != k.knownTollSubtotal()
                || Math.abs(o.estimatedMonetaryCost() - k.baseMonetaryCost() - k.knownTollSubtotal()) > 1e-8))
            throw new IllegalArgumentException("Visible route cost components disagree");
    }

    public static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static void requireTime(double value) {
        if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Invalid time fact");
    }
    private static Double scheduleTime(Map<?, ?> a, String key) {
        if (a.get(key) instanceof Number n) { requireTime(n.doubleValue()); return n.doubleValue(); }
        return null;
    }
    private static Number displaySeconds(double seconds, boolean round) {
        if (round) return Math.round(seconds);
        return seconds;
    }
    private static Number formatTime(Double value, boolean compact) {
        if (!compact) return value;
        return compactNumber(value);
    }
    private static Number formatMoney(Double value, boolean compact) {
        if (!compact) return value;
        return compactMoney(value);
    }
    private static Number formatDistance(Double value, boolean compact) {
        if (value == null) return null;
        if (compact) return Math.round(value);
        return value;
    }
    private static Number compactNumber(Double value) {
        if (value == null) return null;
        double v = value;
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return (long) v;
        return value;
    }
    private static Number compactMoney(Double value) {
        if (value == null) return null;
        double v = value;
        if (v == 0.0) return 0L;
        var scaled = BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        if (v > 0 && scaled.signum() == 0) return v;
        if (scaled.scale() <= 0) return scaled.longValueExact();
        return scaled.doubleValue();
    }
    private static String purpose(String p) {
        return switch (p) { case "home" -> "home"; case "work" -> "work"; case "secondary" -> "other activity"; default -> p; };
    }
    private static void appendYesterday(StringBuilder s, TravelerDecisionPolicy.Context c) {
        var facts = decisionVisibleFacts(c);
        if (facts.isEmpty() || facts.getLast().day() != c.day() - 1) return;
        var last = facts.getLast();
        s.append("Yesterday (day ").append(last.day()).append("): route ").append(last.routeId());
        if (last.selectedDepartureSeconds() != null) {
            double selected = last.selectedDepartureSeconds();
            s.append(", chose ").append(clock(selected)).append(" (")
                    .append(shiftMinutes(selected - c.plannedDepartureSeconds())).append(" min from original plan)");
        }
        if (last.departureSeconds() != null) s.append(", departed ").append(clock(last.departureSeconds()));
        s.append(", ").append(arrivalOutcome(last));
        if (last.doorSeconds() != null) s.append(", door ").append(Math.round(last.doorSeconds() / 60.0)).append('m');
        if (last.tollPaid() != null) s.append(", toll ").append(compactMoney(last.tollPaid()));
        s.append(".\n");
    }

    private static String arrivalClock(TravelerMemory.Experience e) {
        return e.arrivalSeconds() == null ? null : clock(e.arrivalSeconds());
    }

    static Double assessedLateness(TravelerMemory.Experience e) {
        return e.arrivalSeconds() == null || e.stuck() ? null : e.lateSeconds();
    }

    private static String punctuality(TravelerMemory.Experience e) {
        Double late = assessedLateness(e);
        if (late == null) return null;
        return late == 0 ? "ON_TIME" : "LATE " + latenessMinutes(late);
    }

    static String latenessMinutes(double seconds) {
        return seconds < 60 ? "+<1m" : "+" + Math.round(seconds / 60.0) + "m";
    }

    static String arrivalOutcome(TravelerMemory.Experience e) {
        String arrival = arrivalClock(e);
        if (arrival == null) return "unfinished";
        String status = punctuality(e);
        return "arrived " + arrival + (status == null ? "" : " (" + status + ")");
    }

    private static Number shiftMinutes(double seconds) {
        return compactNumber(BigDecimal.valueOf(seconds / 60.0).setScale(2, RoundingMode.HALF_UP).doubleValue());
    }

    private static String clockHm(double seconds) {
        String time = clock(seconds);
        return time.substring(0, time.lastIndexOf(':'));
    }

    static String clock(double seconds) {
        long t = Math.round(seconds);
        return String.format(Locale.ROOT, "%02d:%02d:%02d", t / 3600, t / 60 % 60, t % 60);
    }
}
