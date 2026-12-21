package org.matsim.agentic;

import java.util.*;

/** Factual public aggregates are independent of the manager's self-written notes. */
final class ManagerFeedback {
    static final String VERSION = "morning-public-policy-feedback-v6-full-day-car";
    private static final List<String> METRICS = List.of("totalLinkDelaySeconds", "totalLinkTravelSeconds",
            "enteredFullLinkTraversals", "completedFullLinkTraversals", "abortedFullLinkTraversals",
            "unfinishedFullLinkTraversals", "partialLinkTraversals");
    private static final List<String> SPATIAL_GROUPS = List.of(
            "network", "pricedLinksFullDay", "pricedChargingWindow", "pricedOutsideWindow", "otherLinksFullDay");
    private record Sample(int day, TollSystem.State state, Map<String, Double> metrics,
                          Map<String,Map<String,Double>> spatial, Map<String,Object> carTrips,
                          DayLinkData linkData, Double revenue, Map<String,Object> fullDayCarTravel) {}
    private final List<Sample> samples = new ArrayList<>();
    private final List<String> linkDictionary = new ArrayList<>();
    private final Map<String, Integer> linkToIndex = new HashMap<>();
    private final int populationSize;

    ManagerFeedback(int populationSize) { this.populationSize = populationSize; }

    private int internLinkId(String linkId) {
        Integer existing = linkToIndex.get(linkId);
        if (existing != null) return existing;
        int idx = linkDictionary.size();
        linkDictionary.add(linkId);
        linkToIndex.put(linkId, idx);
        return idx;
    }

    /** Compact primitive storage for one day's link-bin rows plus per-link daily sums. */
    private static final class DayLinkData {
        final int rowCount;
        final double minStart;
        final double maxEnd;
        final double[] networkTotals; // length 7 in METRICS order
        final Map<Integer, double[]> byLink; // interned linkIndex -> length 7 in METRICS order
        // Primitive bin arrays (no per-row Maps or boxed Numbers -> ~13x smaller & zero GC pointer tracing)
        final short[] shortLinkIdx; // non-null when link dictionary fits in short
        final int[] intLinkIdx;     // fallback if > 32767 links
        final int[] intStart, intEnd;
        final double[] doubleStart, doubleEnd;
        final int[] intEntered, intCompleted, intAborted, intUnfinished, intPartial;
        final double[] doubleEntered, doubleCompleted, doubleAborted, doubleUnfinished, doublePartial;
        final double[] totalDelay, totalTravel;

        DayLinkData(List<Map<String, Object>> rows, ManagerFeedback owner) {
            int n = rows.size();
            this.rowCount = n;
            this.networkTotals = new double[7];
            this.byLink = new LinkedHashMap<>();
            if (n == 0) {
                this.minStart = Double.NaN;
                this.maxEnd = Double.NaN;
                this.shortLinkIdx = new short[0]; this.intLinkIdx = null;
                this.intStart = new int[0]; this.intEnd = new int[0];
                this.doubleStart = null; this.doubleEnd = null;
                this.intEntered = new int[0]; this.intCompleted = new int[0];
                this.intAborted = new int[0]; this.intUnfinished = new int[0]; this.intPartial = new int[0];
                this.doubleEntered = null; this.doubleCompleted = null;
                this.doubleAborted = null; this.doubleUnfinished = null; this.doublePartial = null;
                this.totalDelay = new double[0]; this.totalTravel = new double[0];
                return;
            }
            int[] linkIndices = new int[n];
            double[] starts = new double[n], ends = new double[n];
            double[] delays = new double[n], travels = new double[n];
            double[] ent = new double[n], comp = new double[n], abo = new double[n], unf = new double[n], part = new double[n];
            boolean allIntTime = true, allIntCounts = true;
            int maxLinkIdx = 0;
            double minS = Double.POSITIVE_INFINITY, maxE = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                var r = rows.get(i);
                int lid = owner.internLinkId((String) r.get("link_id"));
                linkIndices[i] = lid;
                if (lid > maxLinkIdx) maxLinkIdx = lid;
                double s = ((Number) r.get("start")).doubleValue();
                double e = ((Number) r.get("end")).doubleValue();
                starts[i] = s; ends[i] = e;
                if (s < minS) minS = s;
                if (e > maxE) maxE = e;
                if (allIntTime && (!isExactInt(s) || !isExactInt(e))) allIntTime = false;
                double d = ((Number) r.get("total_delay")).doubleValue();
                double t = ((Number) r.get("total_travel_time")).doubleValue();
                double vEnt = ((Number) r.get("entered")).doubleValue();
                double vComp = ((Number) r.get("completed")).doubleValue();
                double vAbo = ((Number) r.get("aborted")).doubleValue();
                double vUnf = ((Number) r.get("unfinished")).doubleValue();
                double vPart = ((Number) r.get("partial")).doubleValue();
                delays[i] = d; travels[i] = t;
                ent[i] = vEnt; comp[i] = vComp; abo[i] = vAbo; unf[i] = vUnf; part[i] = vPart;
                if (allIntCounts && (!isExactInt(vEnt) || !isExactInt(vComp) || !isExactInt(vAbo)
                        || !isExactInt(vUnf) || !isExactInt(vPart))) allIntCounts = false;
                networkTotals[0] += d; networkTotals[1] += t; networkTotals[2] += vEnt;
                networkTotals[3] += vComp; networkTotals[4] += vAbo; networkTotals[5] += vUnf; networkTotals[6] += vPart;
                double[] ls = byLink.computeIfAbsent(lid, ignored -> new double[7]);
                ls[0] += d; ls[1] += t; ls[2] += vEnt; ls[3] += vComp; ls[4] += vAbo; ls[5] += vUnf; ls[6] += vPart;
            }
            this.minStart = minS;
            this.maxEnd = maxE;
            this.totalDelay = delays;
            this.totalTravel = travels;
            if (maxLinkIdx <= Short.MAX_VALUE) {
                short[] sIdx = new short[n];
                for (int i = 0; i < n; i++) sIdx[i] = (short) linkIndices[i];
                this.shortLinkIdx = sIdx; this.intLinkIdx = null;
            } else {
                this.shortLinkIdx = null; this.intLinkIdx = linkIndices;
            }
            if (allIntTime) {
                this.intStart = toIntArray(starts); this.intEnd = toIntArray(ends);
                this.doubleStart = null; this.doubleEnd = null;
            } else {
                this.intStart = null; this.intEnd = null;
                this.doubleStart = starts; this.doubleEnd = ends;
            }
            if (allIntCounts) {
                this.intEntered = toIntArray(ent); this.intCompleted = toIntArray(comp);
                this.intAborted = toIntArray(abo); this.intUnfinished = toIntArray(unf); this.intPartial = toIntArray(part);
                this.doubleEntered = null; this.doubleCompleted = null;
                this.doubleAborted = null; this.doubleUnfinished = null; this.doublePartial = null;
            } else {
                this.intEntered = null; this.intCompleted = null;
                this.intAborted = null; this.intUnfinished = null; this.intPartial = null;
                this.doubleEntered = ent; this.doubleCompleted = comp;
                this.doubleAborted = abo; this.doubleUnfinished = unf; this.doublePartial = part;
            }
        }

        private static boolean isExactInt(double v) {
            return Double.isFinite(v) && v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE && v == Math.rint(v);
        }

        private static int[] toIntArray(double[] src) {
            int[] dst = new int[src.length];
            for (int i = 0; i < src.length; i++) dst[i] = (int) src[i];
            return dst;
        }

        int linkIdxAt(int i) { return shortLinkIdx != null ? shortLinkIdx[i] : intLinkIdx[i]; }
        double startAt(int i) { return intStart != null ? intStart[i] : doubleStart[i]; }
        double endAt(int i) { return intEnd != null ? intEnd[i] : doubleEnd[i]; }
        double enteredAt(int i) { return intEntered != null ? intEntered[i] : doubleEntered[i]; }
        double completedAt(int i) { return intCompleted != null ? intCompleted[i] : doubleCompleted[i]; }
        double abortedAt(int i) { return intAborted != null ? intAborted[i] : doubleAborted[i]; }
        double unfinishedAt(int i) { return intUnfinished != null ? intUnfinished[i] : doubleUnfinished[i]; }
        double partialAt(int i) { return intPartial != null ? intPartial[i] : doublePartial[i]; }

        /** Accumulate spatial metrics for a single tracked window into phaseSums[5][7] with zero per-day Map allocations. */
        void accumulateTrackedWindow(int targetLinkIdx, double ruleStart, double ruleEnd, double[][] phaseSums) {
            if (rowCount == 0) return;
            // Fast path: full-day window covers all observed bins (always true under all-day pricing [0, horizon)).
            if (ruleStart <= minStart && ruleEnd >= maxEnd) {
                for (int m = 0; m < 7; m++) phaseSums[0][m] += networkTotals[m];
                double[] priced = byLink.get(targetLinkIdx);
                if (priced != null) {
                    for (int m = 0; m < 7; m++) {
                        phaseSums[1][m] += priced[m];
                        phaseSums[2][m] += priced[m];
                    }
                }
                for (var entry : byLink.entrySet()) {
                    if (entry.getKey().intValue() == targetLinkIdx) continue;
                    double[] v = entry.getValue();
                    for (int m = 0; m < 7; m++) phaseSums[4][m] += v[m];
                }
                return;
            }
            // General bin-level path for partial-day windows.
            for (int i = 0; i < rowCount; i++) {
                boolean selected = linkIdxAt(i) == targetLinkIdx;
                double s = startAt(i), e = endAt(i);
                boolean active = selected && ruleStart <= s && ruleEnd >= e;
                if (selected && !active && ruleStart < e && ruleEnd > s) {
                    throw new IllegalArgumentException("Pricing measurements require windows aligned with observed entry bins");
                }
                double d = totalDelay[i], t = totalTravel[i];
                double ent = enteredAt(i), comp = completedAt(i), abo = abortedAt(i), unf = unfinishedAt(i), part = partialAt(i);
                addMetric(phaseSums[0], d, t, ent, comp, abo, unf, part);
                addMetric(phaseSums[selected ? 1 : 4], d, t, ent, comp, abo, unf, part);
                if (selected) addMetric(phaseSums[active ? 2 : 3], d, t, ent, comp, abo, unf, part);
            }
        }

        private static void addMetric(double[] dst, double d, double t, double ent, double comp, double abo, double unf, double part) {
            dst[0] += d; dst[1] += t; dst[2] += ent; dst[3] += comp; dst[4] += abo; dst[5] += unf; dst[6] += part;
        }

        void appendAsMaps(List<Map<String, Object>> out, List<String> dict) {
            for (int i = 0; i < rowCount; i++) {
                var r = new LinkedHashMap<String, Object>();
                r.put("link_id", dict.get(linkIdxAt(i)));
                r.put("start", startAt(i)); r.put("end", endAt(i));
                r.put("entered", enteredAt(i)); r.put("completed", completedAt(i));
                r.put("aborted", abortedAt(i)); r.put("unfinished", unfinishedAt(i)); r.put("partial", partialAt(i));
                r.put("total_travel_time", totalTravel[i]); r.put("total_delay", totalDelay[i]);
                out.add(Collections.unmodifiableMap(r));
            }
        }
    }

    void observe(int day, TollSystem.State state, Map<String, Object> publicDaily) {
        observe(day, state, publicDaily, null);
    }

    void observe(int day, TollSystem.State state, Map<String, Object> publicDaily, List<Map<String,Object>> rows) {
        if (!samples.isEmpty() && day <= samples.getLast().day())
            throw new IllegalArgumentException("Manager observations must be chronological completed days");
        if (state.policy().day() > day) throw new IllegalArgumentException("Observed traffic precedes its policy");
        var clean = new LinkedHashMap<String, Double>();
        for (String metric : METRICS) {
            if (!(publicDaily.get(metric) instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < 0)
                throw new IllegalArgumentException("Invalid public daily traffic: " + metric);
            clean.put(metric, n.doubleValue());
        }
        var spatial = (Map<String,Map<String,Double>>)publicDaily.getOrDefault("pricingSpatial",Map.of("network",Collections.unmodifiableMap(clean)));
        var carTrips = (Map<String,Object>)publicDaily.getOrDefault("publicCarTrips",Map.of());
        Double revenue = publicDaily.get("tollRevenue") instanceof Number n ? n.doubleValue() : null;
        if(revenue != null && (!Double.isFinite(revenue) || revenue < 0)) throw new IllegalArgumentException("Invalid public toll revenue");
        var carTravel = publicDaily.get("fullDayCarTravel") instanceof Map<?,?> m ? sanitizeCarTravel(m) : null;
        samples.add(new Sample(day, state, Collections.unmodifiableMap(clean), spatial, carTrips,
                rows == null ? null : new DayLinkData(rows, this), revenue, carTravel));
    }

    /** Whitelist strictly public aggregate fields; never accept individual rows or policy details. */
    static Map<String,Object> sanitizeCarTravel(Map<?,?> input) {
        var out = new LinkedHashMap<String,Object>();
        for (String key : List.of("expectedCarLegs", "departedCarLegs", "completedCarLegs", "abortedCarLegs",
                "unfinishedCarLegs", "notStartedCarLegs", "completedCarLegsWithTrafficEntry")) {
            Object raw=input.get(key);
            if (!(raw instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue()<0 || n.doubleValue()!=Math.rint(n.doubleValue()))
                throw new IllegalArgumentException("Invalid aggregate car leg count: " + key);
            out.put(key, n.longValue());
        }
        if (!(input.get("allPlannedCarLegsCompleted") instanceof Boolean complete))
            throw new IllegalArgumentException("Missing aggregate car completion indicator");
        out.put("allPlannedCarLegsCompleted",complete);
        for (String key : List.of("carPersonHours", "completedCarPersonHours", "completedPreTrafficWaitPersonHours", "observedCarPersonHoursLowerBound")) {
            Object raw=input.get(key);
            if (key.equals("carPersonHours") && !complete && raw == null) { out.put(key, null); continue; }
            if (!(raw instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue()<0)
                throw new IllegalArgumentException("Invalid aggregate car time: " + key);
            out.put(key,n.doubleValue());
        }
        long expected=(long)out.get("expectedCarLegs"), completed=(long)out.get("completedCarLegs");
        long departed=(long)out.get("departedCarLegs"), aborted=(long)out.get("abortedCarLegs"), unfinished=(long)out.get("unfinishedCarLegs"), notStarted=(long)out.get("notStartedCarLegs");
        if (completed>departed || complete != (expected==completed && expected==departed && aborted==0 && unfinished==0 && notStarted==0)
                || !complete && out.get("carPersonHours")!=null || (long)out.get("completedCarLegsWithTrafficEntry")>completed)
            throw new IllegalArgumentException("Inconsistent aggregate completion or total car time");
        out.put("accountingExceedsPlanned",departed>expected || completed>expected);
        out.put("completionFractionAll",expected==0 || departed>expected || completed>expected?null:(double)completed/expected);
        out.put("scope", "All planned car legs, including non-target and background. If departures exceed the planned count, completionFractionAll is unavailable. Full carPersonHours is null unless all planned legs completed. Completed pre-traffic waiting is only for completed legs with observed traffic entry; not a complete network total.");
        return Collections.unmodifiableMap(out);
    }

    int observationsThroughDay() { return samples.isEmpty() ? -1 : samples.getLast().day(); }
    int observedDays() { return samples.size(); }

    long distinctPricedPoliciesExecuted() {
        return samples.stream()
                .filter(s -> positivePrices(s.state().policy()))
                .map(s -> s.state().policy().fingerprint())
                .distinct().count();
    }

    int daysUnderCurrentPolicy(TollPolicy current) {
        if (samples.isEmpty() || current == null) return 0;
        String fp = current.fingerprint();
        int count = 0;
        for (int i = samples.size() - 1; i >= 0; i--) {
            if (samples.get(i).state().policy().fingerprint().equals(fp)) count++;
            else break;
        }
        return count;
    }

    /** Bounded reflection facts: no topology, individual records or expansion of every historical road window. */
    Map<String,Object> reflectionContext(int day, int firstIteration, Integer previousMemoryDay) {
        if(samples.isEmpty() || samples.getLast().day()!=day || samples.getFirst().day()<firstIteration)
            throw new IllegalArgumentException("Reflect only after the current day is observed");
        var episodes=new ArrayList<List<Sample>>();
        for(var sample:samples) {
            if(episodes.isEmpty() || !episodes.getLast().getLast().state().policy().fingerprint().equals(sample.state().policy().fingerprint()))
                episodes.add(new ArrayList<>());
            episodes.getLast().add(sample);
        }
        var current=episodes.getLast(); int olderCount=Math.max(0,episodes.size()-2);
        var history=new ArrayList<Map<String,Object>>();
        for(var episode:episodes.subList(olderCount,episodes.size())) {
            var row=new LinkedHashMap<String,Object>();
            row.put("policyFingerprint",episode.getFirst().state().policy().fingerprint());
            row.put("firstPolicyVersion",episode.getFirst().state().version()); row.put("lastPolicyVersion",episode.getLast().state().version());
            row.put("observations",reflectionStatistics(episode)); history.add(row);
        }
        var free=samples.stream().filter(s -> s.day()<firstIteration+PricingManager.FREE_DAYS && !positivePrices(s.state().policy())).toList();
        var newSamples=samples.stream().filter(s -> previousMemoryDay==null || s.day()>previousMemoryDay).toList();
        int split=Math.max(0,samples.size()-7); var recent=samples.subList(split,samples.size());
        var previous=samples.subList(Math.max(0,split-7),split);
        var result=new LinkedHashMap<String,Object>();
        result.put("today", reflectionStatistics(List.of(samples.getLast())));
        if (newSamples.size() == 1 && newSamples.getFirst().day() == day) {
            result.put("newObservations", ManagerMemory.SAME_AS_TODAY);
        } else {
            result.put("newObservations", newSamples.isEmpty() ? null : reflectionStatistics(newSamples));
        }
        result.put("recentUpTo7ObservedDays",reflectionStatistics(recent));
        result.put("previousUpTo7ObservedDays",previous.isEmpty()?null:reflectionStatistics(previous));
        result.put("recentChangeFromPrevious",previous.isEmpty()?null:reflectionChanges(reflectionStatistics(recent),reflectionStatistics(previous)));
        result.put("freePeriodReference",free.isEmpty()?null:reflectionStatistics(free));
        result.put("currentPriceEpisode",history.getLast());
        result.put("previousPriceEpisode",history.size()<2?null:history.getFirst());
        var older=olderCount==0?List.<Sample>of():samples.stream().filter(s -> s.day()<episodes.get(olderCount).getFirst().day()).toList();
        result.put("olderPriceEpisodeCount",olderCount); result.put("olderObservations",older.isEmpty()?null:reflectionStatistics(older));
        result.put("currentChangeFromFreeReference",free.isEmpty()?null:reflectionChanges(reflectionStatistics(current),reflectionStatistics(free)));
        result.put("matchedNoPricingCounterfactualAvailable",false);
        return result;
    }

    private Map<String,Object> reflectionStatistics(List<Sample> period) {
        var full=statistics(period);
        var result=new LinkedHashMap<>(ManagerCompactContext.statistics(full));
        for(String key:List.of("delaySecondsPerCompletedTraversal","travelSecondsPerCompletedTraversal","tollRevenue"))
            result.put(key,full.get(key));
        var trips=(Map<String,Object>)full.get("publicCarTrips");
        result.put("completionRateAmongStartedCarTrips",trips.get("completionRateAmongStartedCarTrips"));
        return result;
    }

    private static Map<String,Object> reflectionChanges(Map<String,Object> current,Map<String,Object> reference) {
        var now=(List<?>)current.get("totals"); var before=(List<?>)reference.get("totals");
        double days=((Number)current.get("observedDays")).doubleValue(), refDays=((Number)reference.get("observedDays")).doubleValue();
        var absolute=new ArrayList<Double>(); var relative=new ArrayList<Double>();
        for(int i=0;i<now.size();i++) {
            double x=((Number)now.get(i)).doubleValue()/days, y=((Number)before.get(i)).doubleValue()/refDays;
            absolute.add(x-y); relative.add(y==0?null:100*(x/y-1));
        }
        return Map.of("meanDailyAbsoluteDifference",absolute,"meanDailyRelativePercent",relative);
    }

    List<Map<String,Object>> rowsSince(Integer previousMemoryDay) {
        var out = new ArrayList<Map<String, Object>>();
        for (var s : samples) {
            if ((previousMemoryDay == null || s.day() > previousMemoryDay) && s.linkData() != null) {
                s.linkData().appendAsMaps(out, linkDictionary);
            }
        }
        return out;
    }

    /** Per-link sums in [entered, completed, aborted, unfinished, partial, total_travel_time, total_delay] order. */
    Map<String, double[]> linkTotalsSince(Integer previousMemoryDay) {
        var totals = new TreeMap<String, double[]>();
        for (var s : samples) {
            if ((previousMemoryDay != null && s.day() <= previousMemoryDay) || s.linkData() == null) continue;
            for (var entry : s.linkData().byLink.entrySet()) {
                String linkId = linkDictionary.get(entry.getKey());
                double[] v = entry.getValue(); // [delay, travel, entered, completed, aborted, unfinished, partial]
                double[] dst = totals.computeIfAbsent(linkId, ignored -> new double[7]);
                dst[0] += v[2]; dst[1] += v[3]; dst[2] += v[4]; dst[3] += v[5]; dst[4] += v[6];
                dst[5] += v[1]; dst[6] += v[0];
            }
        }
        return totals;
    }

    Map<String, Object> context(int day, int firstIteration) {
        if (samples.stream().anyMatch(s -> s.day() >= day || s.day() < firstIteration))
            throw new IllegalArgumentException("Feedback requires completed past days within this run");
        var free = samples.stream().filter(s -> s.day() < firstIteration + PricingManager.FREE_DAYS
                && !s.state().policy().hasRules()).toList();
        var periods = new ArrayList<List<Sample>>();
        for (var sample : samples) {
            if (periods.isEmpty() || !samePolicy(periods.getLast().getLast().state(), sample.state()))
                periods.add(new ArrayList<>());
            periods.getLast().add(sample);
        }
        var freeStatistics = free.isEmpty() ? null : statistics(free);
        var rows = new ArrayList<Map<String, Object>>(); Map<String, Object> previous = null;
        for (var period : periods) {
            var state = period.getFirst().state();
            var stats = statistics(period);
            var row = new LinkedHashMap<String, Object>();
            row.put("policyId", state.policyId()); row.put("policyVersion", state.version());
            row.put("policyFingerprint", state.policy().fingerprint());
            row.put("effectiveFromDay", state.policy().day());
            row.put("ruleCount", state.policy().rules().size());
            row.put("pricedLinks", state.policy().rules().stream().filter(r -> r.amount() > 0).map(r -> r.linkId()).distinct().count());
            row.put("maximumLinkEntryAmount", state.policy().rules().stream().mapToDouble(r -> r.amount()).max().orElse(0));
            row.put("observations", stats);
            var tail = period.subList(Math.max(0, period.size() - 7), period.size());
            row.put("lastUpTo7ObservedDays", statistics(tail));
            row.put("changeFromPreviousObservedPolicyPeriod", previous == null ? null : changes(stats, previous));
            row.put("changeFromFreePeriodReference", freeStatistics == null ? null : changes(stats, freeStatistics));
            rows.add(row); previous = stats;
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("version", VERSION); result.put("observationsThroughDay", samples.isEmpty() ? null : observationsThroughDay());
        result.put("observedDays", samples.size()); result.put("freePeriodReference", freeStatistics);
        result.put("policyPeriods", rows); result.put("matchedNoPricingCounterfactualAvailable", false);
        result.put("trackedChargingWindows", trackedWindows());
        result.put("comparisonInterpretation", "Changes compare observed period means, not same-state no-pricing counterfactuals. Native learning, adaptation and unequal observation windows can explain changes, including improvement after the early free period. Consecutive days are not independent replications. Tail statistics describe up to seven observed days and do not certify convergence. Zero-reference percentage changes are null.");
        result.put("measurementScope", "Full-day car aggregate link traffic only. Travel/delay cover completed full links, not complete OD journeys or origin/destination partial time; aborted, unfinished and partial counts are separate. Traversals are not persons or OD trips.");
        result.put("successCriteria",List.of("Reduce total network delay without loss of car-trip completions",
                "Check mean delay per completed priced-link traversal, not only lower priced traffic or revenue",
                "Inspect other-link and outside-charging-window delay for displacement",
                "Early free-period improvements do not establish a causal pricing benefit"));
        return result;
    }

    /** Keep exactly the same road and time window visible before, during and after withdrawal. */
    private List<Map<String,Object>> trackedWindows() {
        var definitions = new LinkedHashMap<String,TollPolicy.TollRule>();
        for (var s : samples) for (var rule : s.state().policy().rules()) if (rule.amount() > 0)
            definitions.putIfAbsent(rule.linkId()+"/"+rule.startSec()+"/"+rule.endSec(), rule);
        var result = new ArrayList<Map<String,Object>>();
        for (var definition : definitions.values()) {
            Integer targetIdxObj = linkToIndex.get(definition.linkId().toString());
            int targetIdx = targetIdxObj == null ? -1 : targetIdxObj;
            int firstCharge = samples.stream().filter(s -> s.state().policy().rules().stream().anyMatch(r -> r.amount()>0
                    && r.linkId().equals(definition.linkId()) && r.startSec()<definition.endSec() && r.endSec()>definition.startSec()))
                    .mapToInt(Sample::day).min().orElseThrow();
            var phases = new ArrayList<Map<String,Object>>();
            String priorKey = null;
            double[][] phaseSums = null;
            int phaseDays = 0;
            Map<String,Object> phase = null;
            for (var s : samples) {
                if (s.linkData() == null) continue; // Historical tests/legacy logs lack window-level evidence.
                boolean priced = s.state().policy().rules().stream().anyMatch(r -> r.amount()>0 && r.linkId().equals(definition.linkId())
                        && r.startSec()<definition.endSec() && r.endSec()>definition.startSec());
                String status = priced ? "during_pricing" : s.day()<firstCharge ? "before_first_pricing" : "after_withdrawal";
                String key = status+"/"+s.state().policy().fingerprint();
                if (!key.equals(priorKey)) {
                    if (phase != null) phase.put("observations", spatialStatisticsFromSums(phaseSums, phaseDays));
                    phaseSums = new double[SPATIAL_GROUPS.size()][METRICS.size()];
                    phaseDays = 0;
                    phase = new LinkedHashMap<>(); phases.add(phase);
                    phase.put("stage", status); phase.put("firstObservedDay", s.day());
                    phase.put("executedPolicyFingerprint", s.state().policy().fingerprint());
                    phase.put("positivePricingOverlapsTrackedWindow", priced);
                    phase.put("actualRulesOnTrackedLink", s.state().policy().rules().stream()
                            .filter(r -> r.linkId().equals(definition.linkId())).map(r -> Map.of("link_id", r.linkId().toString(),
                                    "start", r.startSec(), "end", r.endSec(), "amount", r.amount())).toList());
                }
                phase.put("lastObservedDay", s.day());
                s.linkData().accumulateTrackedWindow(targetIdx, definition.startSec(), definition.endSec(), phaseSums);
                phaseDays++;
                phase.put("observedDays", phaseDays); priorKey = key;
            }
            if (phase != null) phase.put("observations", spatialStatisticsFromSums(phaseSums, phaseDays));
            result.add(Map.of("linkId", definition.linkId().toString(), "startSeconds", definition.startSec(),
                    "endSeconds", definition.endSec(), "firstPricedObservedDay", firstCharge, "phases", phases,
                    "interpretation", "Same entry-window and link across executed-policy phases. Zero observed traffic is included. Withdrawal does not remove monitoring. Changes are descriptive, not matched causal effects."));
        }
        return result;
    }

    private static Map<String, Object> spatialStatisticsFromSums(double[][] phaseSums, int phaseDays) {
        var result = new LinkedHashMap<String, Object>();
        if (phaseDays == 0) return result;
        for (int g = 0; g < SPATIAL_GROUPS.size(); g++) {
            var total = new LinkedHashMap<String, Double>();
            var mean = new LinkedHashMap<String, Double>();
            double[] vals = phaseSums[g];
            for (int i = 0; i < METRICS.size(); i++) {
                total.put(METRICS.get(i), vals[i]);
                mean.put(METRICS.get(i), vals[i] / phaseDays);
            }
            var r = new LinkedHashMap<String, Object>();
            r.put("totals", total); r.put("meanDaily", mean);
            double completed = vals[3];
            r.put("delaySecondsPerCompletedTraversal", completed == 0 ? null : vals[0] / completed);
            r.put("travelSecondsPerCompletedTraversal", completed == 0 ? null : vals[1] / completed);
            result.put(SPATIAL_GROUPS.get(g), r);
        }
        return result;
    }

    /** Recent executed versions plus a pooled summary of every older, non-overlapping observed day. */
    Map<String, Object> compactContext(Map<String, Object> full, TollPolicy current) {
        return compactContext(full, current, -1, false, false);
    }

    Map<String, Object> compactContext(Map<String, Object> full, TollPolicy current, int firstIteration,
                                       boolean includeEpisodeSummary, boolean compactHistoryNote) {
        var periods = (List<Map<String, Object>>) full.get("policyPeriods");
        int omitted = Math.max(0, periods.size() - 2);
        var recent = periods.subList(omitted, periods.size());
        int olderEnd = recent.isEmpty() ? -1
                : ((Number) ((Map<?, ?>) recent.getFirst().get("observations")).get("firstObservedDay")).intValue();
        var older = samples.stream().filter(s -> s.day() < olderEnd).toList();
        var result = new LinkedHashMap<String, Object>();
        for (String key : List.of("version", "observationsThroughDay", "observedDays", "freePeriodReference",
                "matchedNoPricingCounterfactualAvailable")) result.put(key, full.get(key));
        result.put("totalObservedPolicyPeriods", periods.size());
        result.put("policyPeriods", recent);
        var summary = new LinkedHashMap<String, Object>();
        summary.put("policyPeriods", omitted);
        summary.put("pricedObservedDays", older.stream().filter(s -> positivePrices(s.state().policy())).count());
        summary.put("observations", older.isEmpty() ? null : statistics(older));
        result.put("olderPolicySummary", summary);
        var definitions = recentPricingWindows(current);
        var tracked = new ArrayList<Map<String, Object>>();
        for (var source : (List<Map<String, Object>>) full.get("trackedChargingWindows")) {
            if (!definitions.stream().anyMatch(r -> r.linkId().toString().equals(source.get("linkId"))
                    && r.startSec() == ((Number) source.get("startSeconds")).doubleValue()
                    && r.endSec() == ((Number) source.get("endSeconds")).doubleValue())) continue;
            var row = new LinkedHashMap<>(source);
            var phases = (List<Map<String, Object>>) source.get("phases");
            var kept = new ArrayList<Map<String, Object>>();
            // Retain the original pre-pricing reference as well as the last two executed phases.
            if (phases.size() > 2 && phases.getFirst().get("stage").equals("before_first_pricing")) kept.add(phases.getFirst());
            kept.addAll(phases.subList(Math.max(0, phases.size() - 2), phases.size()));
            row.put("phases", kept); row.put("omittedPhases", phases.size() - kept.size());
            tracked.add(row);
        }
        result.put("trackedChargingWindows", tracked);
        if (includeEpisodeSummary) {
            result.put("episodeSummary", episodeSummary(firstIteration));
            result.put("historyPresentation", compactHistoryNote
                    ? "See episodeSummary for full distinct-policy history, post-warmup baseline, and intra-episode 30-day progression; policyPeriods retains the last two scheduled periods."
                    : "Last two executed policy-version periods plus episodeSummary grouped by distinct price functions; older days pooled once. Version changes alone are not price interventions. Tracked windows cover current prices and the last two distinct consecutive price episodes; full history archived separately.");
        } else {
            result.put("historyPresentation", "Last two executed policy-version periods; older days pooled once. Version changes alone are not price interventions. Tracked windows cover current prices and the last two distinct consecutive price episodes; retained pre-pricing reference and last two phases. Full history archived separately.");
        }
        return result;
    }

    /**
     * Distinct price-episode history, stable post-warmup pre-intervention baseline,
     * and intra-episode progression so consecutive holds never evict key references.
     */
    Map<String, Object> episodeSummary(int firstIteration) {
        var out = new LinkedHashMap<String, Object>();
        out.put("note", "Grouped by distinct executed price function (not version-only holds). "
                + "Days 0-19 are the initial simulation warmup transient; compare post-warmup periods "
                + "against post_warmup_no_toll_episode / preInterventionStableBaseline and "
                + "currentEpisode30DayProgression rather than Days 0-19 alone.");
        if (samples.isEmpty()) {
            out.put("distinctPolicyEpisodes", List.of());
            out.put("preInterventionStableBaseline", null);
            out.put("currentEpisode30DayProgression", List.of());
            return out;
        }
        int warmupEndExclusive = firstIteration + PricingManager.FREE_DAYS;
        // Group contiguous samples by actual price fingerprint (distinct price episodes)
        var episodes = new ArrayList<List<Sample>>();
        for (var sample : samples) {
            if (episodes.isEmpty() || !episodes.getLast().getLast().state().policy().fingerprint()
                    .equals(sample.state().policy().fingerprint()))
                episodes.add(new ArrayList<>());
            episodes.getLast().add(sample);
        }
        // Group contiguous samples by executed policy version (scheduled-period blocks)
        var versionPeriods = new ArrayList<List<Sample>>();
        for (var sample : samples) {
            if (versionPeriods.isEmpty() || !samePolicy(versionPeriods.getLast().getLast().state(), sample.state()))
                versionPeriods.add(new ArrayList<>());
            versionPeriods.getLast().add(sample);
        }

        var episodeRows = new ArrayList<Map<String, Object>>();
        int pricedCount = 0;
        int postWarmupFreeCount = 0;
        for (var ep : episodes) {
            boolean priced = positivePrices(ep.getFirst().state().policy());
            if (!priced) {
                var warmup = ep.stream().filter(s -> s.day() < warmupEndExclusive).toList();
                var postWarmup = ep.stream().filter(s -> s.day() >= warmupEndExclusive).toList();
                if (!warmup.isEmpty()) episodeRows.add(episodeRow(warmup, "initial_warmup_no_toll_days_0_19"));
                if (!postWarmup.isEmpty()) {
                    postWarmupFreeCount++;
                    String label = postWarmupFreeCount == 1
                            ? "post_warmup_no_toll_episode"
                            : "post_warmup_no_toll_episode_" + postWarmupFreeCount;
                    episodeRows.add(episodeRow(postWarmup, label));
                }
            } else {
                pricedCount++;
                episodeRows.add(episodeRow(ep, "priced_episode_" + pricedCount));
            }
        }
        // Bound very long runs with many distinct policy changes while keeping warmup + most recent episodes
        if (episodeRows.size() > 8) {
            var bounded = new ArrayList<Map<String, Object>>();
            bounded.add(episodeRows.getFirst());
            bounded.addAll(episodeRows.subList(episodeRows.size() - 7, episodeRows.size()));
            episodeRows = bounded;
        }

        boolean currentIsPriced = positivePrices(episodes.getLast().getFirst().state().policy());
        var postWarmupNoTollPeriods = versionPeriods.stream()
                .filter(p -> !positivePrices(p.getFirst().state().policy()) && p.getFirst().day() >= warmupEndExclusive)
                .toList();
        Map<String, Object> preBaseline = null;
        if (currentIsPriced && !postWarmupNoTollPeriods.isEmpty()) {
            preBaseline = periodSummaryRow(postWarmupNoTollPeriods.getLast());
        } else if (!currentIsPriced && postWarmupNoTollPeriods.size() >= 2) {
            preBaseline = periodSummaryRow(postWarmupNoTollPeriods.get(postWarmupNoTollPeriods.size() - 2));
        }

        // Intra-episode scheduled-period progression for the current contiguous episode (post-warmup)
        int currentEpStart = episodes.getLast().getFirst().day();
        var currentBlocks = new ArrayList<Map<String, Object>>();
        for (var vp : versionPeriods) {
            if (vp.getFirst().day() >= currentEpStart && vp.getFirst().day() >= warmupEndExclusive) {
                currentBlocks.add(periodSummaryRow(vp));
            }
        }
        if (currentBlocks.size() > 4) {
            currentBlocks = new ArrayList<>(List.of(
                    currentBlocks.getFirst(),
                    currentBlocks.get(currentBlocks.size() / 2),
                    currentBlocks.get(currentBlocks.size() - 2),
                    currentBlocks.getLast()));
        }

        out.put("distinctPolicyEpisodes", episodeRows);
        out.put("preInterventionStableBaseline", preBaseline);
        out.put("currentEpisode30DayProgression", currentBlocks);
        return out;
    }

    private Map<String, Object> episodeRow(List<Sample> period, String label) {
        var firstState = period.getFirst().state();
        var row = new LinkedHashMap<String, Object>();
        row.put("episodeLabel", label);
        row.put("policyFingerprint", firstState.policy().fingerprint());
        row.put("ruleCount", firstState.policy().rules().size());
        row.put("pricedLinks", firstState.policy().rules().stream().filter(r -> r.amount() > 0).map(TollPolicy.TollRule::linkId).distinct().count());
        row.put("maxAmount", firstState.policy().rules().stream().mapToDouble(TollPolicy.TollRule::amount).max().orElse(0.0));
        row.put("firstObservedDay", period.getFirst().day());
        row.put("lastObservedDay", period.getLast().day());
        row.put("observedDays", period.size());
        row.put("dailyMeans", compactDailyMeans(period));
        return row;
    }

    private Map<String, Object> periodSummaryRow(List<Sample> period) {
        var firstState = period.getFirst().state();
        var row = new LinkedHashMap<String, Object>();
        row.put("policyId", firstState.policyId());
        row.put("policyVersion", firstState.version());
        row.put("ruleCount", firstState.policy().rules().size());
        row.put("pricedLinks", firstState.policy().rules().stream().filter(r -> r.amount() > 0).map(TollPolicy.TollRule::linkId).distinct().count());
        row.put("maxAmount", firstState.policy().rules().stream().mapToDouble(TollPolicy.TollRule::amount).max().orElse(0.0));
        row.put("firstObservedDay", period.getFirst().day());
        row.put("lastObservedDay", period.getLast().day());
        row.put("observedDays", period.size());
        row.put("dailyMeans", compactDailyMeans(period));
        return row;
    }

    private Map<String, Object> compactDailyMeans(List<Sample> period) {
        int days = period.size();
        var means = new LinkedHashMap<String, Object>();
        double delaySec = period.stream().mapToDouble(s -> s.metrics().get("totalLinkDelaySeconds")).sum();
        double completedTrav = period.stream().mapToDouble(s -> s.metrics().get("completedFullLinkTraversals")).sum();
        means.put("inNetworkLinkDelayHours", ManagerCompactContext.round(delaySec / days / 3600.0, 2));
        means.put("delaySecondsPerCompletedTraversal", completedTrav == 0 ? null : ManagerCompactContext.round(delaySec / completedTrav, 2));
        var fd = fullDayStatistics(period);
        if (Boolean.TRUE.equals(fd.get("available"))) {
            var fdTotals = (Map<?, ?>) fd.get("totals");
            if (fd.get("meanDailyCarPersonHours") instanceof Number cph)
                means.put("carPersonHours", ManagerCompactContext.round(cph.doubleValue(), 2));
            else
                means.put("carPersonHours", null);
            if (fdTotals.get("completedPreTrafficWaitPersonHours") instanceof Number w)
                means.put("preTrafficWaitPersonHours", ManagerCompactContext.round(w.doubleValue() / days, 2));
            if (fd.get("completionFractionAll") instanceof Number cf)
                means.put("carLegCompletionFraction", ManagerCompactContext.round(cf.doubleValue(), 4));
        }
        boolean revAvailable = period.stream().allMatch(s -> s.revenue() != null);
        if (revAvailable) {
            double totalRev = period.stream().mapToDouble(Sample::revenue).sum();
            means.put("meanDailyTollRevenue", ManagerCompactContext.round(totalRev / days, 2));
        }
        return means;
    }

    /** Failed updates do not clear the input window; summarize exactly the same observed days. */
    Map<String, Object> windowSummary(int firstObservedDay) {
        var period = samples.stream().filter(s -> s.day() >= firstObservedDay).toList();
        var result = new LinkedHashMap<String, Object>();
        if (period.isEmpty()) return result;
        int split = Math.max(0, period.size() - 7);
        var recent = period.subList(split, period.size());
        var previous = period.subList(Math.max(0, split - 7), split);
        result.put("period", statistics(period));
        result.put("recentUpTo7ObservedDays", statistics(recent));
        result.put("previousUpTo7ObservedDays", previous.isEmpty() ? null : statistics(previous));
        result.put("recentChangeFromPrevious", previous.isEmpty() ? null : changes(statistics(recent), statistics(previous)));
        return result;
    }

    List<TollPolicy.TollRule> recentPricingWindows(TollPolicy current) {
        var episodes = new ArrayList<List<Sample>>();
        for (var sample : samples) {
            if (episodes.isEmpty() || !episodes.getLast().getLast().state().policy().fingerprint().equals(sample.state().policy().fingerprint()))
                episodes.add(new ArrayList<>());
            episodes.getLast().add(sample);
        }
        var definitions = new TreeMap<String, TollPolicy.TollRule>();
        var policies = new ArrayList<TollPolicy>(); policies.add(current);
        for (var episode : episodes.subList(Math.max(0, episodes.size() - 2), episodes.size()))
            policies.add(episode.getLast().state().policy());
        for (var policy : policies) for (var rule : policy.rules()) if (rule.amount() > 0)
            definitions.putIfAbsent(rule.linkId() + "/" + rule.startSec() + "/" + rule.endSec(), rule);
        return List.copyOf(definitions.values());
    }

    private static boolean positivePrices(TollPolicy policy) {
        return policy.rules().stream().anyMatch(r -> r.amount() > 0);
    }

    private static boolean samePolicy(TollSystem.State a, TollSystem.State b) {
        return a.version() == b.version() && a.policyId().equals(b.policyId());
    }

    private Map<String, Object> statistics(List<Sample> period) {
        var totals = new LinkedHashMap<String, Double>(); var means = new LinkedHashMap<String, Double>();
        for (String metric : METRICS) {
            double sum = period.stream().mapToDouble(s -> s.metrics().get(metric)).sum();
            totals.put(metric, sum); means.put(metric, sum / period.size());
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("firstObservedDay", period.getFirst().day()); result.put("lastObservedDay", period.getLast().day());
        result.put("observedDays", period.size()); result.put("calendarSpanDays", period.getLast().day() - period.getFirst().day() + 1);
        result.put("totals", totals); result.put("meanDaily", means);
        double completed = totals.get("completedFullLinkTraversals");
        result.put("delaySecondsPerCompletedTraversal", completed == 0 ? null : totals.get("totalLinkDelaySeconds") / completed);
        result.put("travelSecondsPerCompletedTraversal", completed == 0 ? null : totals.get("totalLinkTravelSeconds") / completed);
        result.put("delaySecondsPerPopulationDay", populationSize == 0 ? null : means.get("totalLinkDelaySeconds") / populationSize);
        result.put("travelSecondsPerPopulationDay", populationSize == 0 ? null : means.get("totalLinkTravelSeconds") / populationSize);
        result.put("pricingSpatial",ManagerMeasurements.statistics(period.stream().map(Sample::spatial).toList()));
        var trips=new LinkedHashMap<String,Double>();
        for(String field:List.of("carTripsStarted","carTripsCompleted","carTripsAborted","carTripsUnfinished")) {
            if(period.stream().allMatch(s -> s.carTrips().get(field) instanceof Number))
                trips.put(field,period.stream().mapToDouble(s -> ((Number)s.carTrips().get(field)).doubleValue()).sum());
        }
        var tripStats=new LinkedHashMap<String,Object>();tripStats.put("totals",trips);
        double started=trips.getOrDefault("carTripsStarted",0.0);
        tripStats.put("completionRateAmongStartedCarTrips",started==0?null:trips.get("carTripsCompleted")/started);
        tripStats.put("scope","All started car legs including background traffic; not a cohort or the completion rate of all planned OD trips.");
        result.put("publicCarTrips",tripStats);
        result.put("fullDayCarTravel", fullDayStatistics(period));
        var revenue=new LinkedHashMap<String,Object>();
        boolean available=period.stream().allMatch(s -> s.revenue()!=null);
        revenue.put("total",available?period.stream().mapToDouble(Sample::revenue).sum():null);
        revenue.put("meanDaily",available?period.stream().mapToDouble(Sample::revenue).sum()/period.size():null);
        result.put("tollRevenue",revenue);
        return result;
    }

    private static Map<String,Object> fullDayStatistics(List<Sample> period) {
        var out=new LinkedHashMap<String,Object>();
        boolean available=period.stream().allMatch(s -> s.fullDayCarTravel()!=null);
        out.put("available",available); out.put("observedDays",period.size());
        if (!available) { out.put("reason","Full-day aggregate unavailable for at least one day; do not treat as zero."); return out; }
        var totals=new LinkedHashMap<String,Object>();
        for(String key:List.of("expectedCarLegs","departedCarLegs","completedCarLegs","abortedCarLegs","unfinishedCarLegs","notStartedCarLegs","completedCarLegsWithTrafficEntry"))
            totals.put(key,period.stream().mapToLong(s -> ((Number)s.fullDayCarTravel().get(key)).longValue()).sum());
        for(String key:List.of("completedCarPersonHours","completedPreTrafficWaitPersonHours","observedCarPersonHoursLowerBound"))
            totals.put(key,period.stream().mapToDouble(s -> ((Number)s.fullDayCarTravel().get(key)).doubleValue()).sum());
        boolean complete=period.stream().allMatch(s -> Boolean.TRUE.equals(s.fullDayCarTravel().get("allPlannedCarLegsCompleted")));
        double expected=((Number)totals.get("expectedCarLegs")).doubleValue();
        totals.put("carPersonHours",complete?period.stream().mapToDouble(s -> ((Number)s.fullDayCarTravel().get("carPersonHours")).doubleValue()).sum():null);
        out.put("allDaysComplete",complete); out.put("totals",totals);
        boolean accountingMismatch=period.stream().anyMatch(s -> Boolean.TRUE.equals(s.fullDayCarTravel().get("accountingExceedsPlanned")));
        out.put("accountingExceedsPlanned",accountingMismatch);
        out.put("completionFractionAll",expected==0 || accountingMismatch?null:((Number)totals.get("completedCarLegs")).doubleValue()/expected);
        out.put("meanDailyCarPersonHours",complete?((Number)totals.get("carPersonHours")).doubleValue()/period.size():null);
        out.put("scope","Full car person-hours include pre-traffic wait and are null when any planned leg is incomplete. Completed pre-traffic wait covers completed legs with observed entry only. The observed total is a lower bound, not a failure penalty. Counts include all planned car legs and background.");
        return out;
    }

    private static Map<String, Object> changes(Map<String, Object> current, Map<String, Object> reference) {
        var now = (Map<?, ?>) current.get("meanDaily"); var before = (Map<?, ?>) reference.get("meanDaily");
        var changes = new LinkedHashMap<String, Object>();
        for (String metric : METRICS) {
            double a = ((Number) now.get(metric)).doubleValue(), b = ((Number) before.get(metric)).doubleValue();
            var change = new LinkedHashMap<String, Object>(); change.put("absoluteDifference", a - b);
            change.put("relativePercent", b == 0 ? null : 100 * (a / b - 1)); changes.put(metric, change);
        }
        return changes;
    }
}
