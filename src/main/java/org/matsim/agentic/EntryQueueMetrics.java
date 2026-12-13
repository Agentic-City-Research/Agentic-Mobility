package org.matsim.agentic;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;

import java.util.*;

/** Full-day network entry demand, actual entry, and waits attributed to the departure bin. */
final class EntryQueueMetrics {
    static final int BIN_SECONDS = ManagerPolicyRules.OBSERVATION_BIN_SECONDS;

    record Bin(String linkId, int startSeconds) {
        static final Comparator<Bin> ORDER = Comparator.comparing(Bin::linkId).thenComparingInt(Bin::startSeconds);
        int endSeconds() { return startSeconds + BIN_SECONDS; }
    }

    record Counts(long entryDemand, long enteredTraffic, long waitSamples, double waitSeconds) {
        static final Counts ZERO = new Counts(0, 0, 0, 0);

        Counts plus(Counts other) {
            return new Counts(entryDemand + other.entryDemand, enteredTraffic + other.enteredTraffic,
                    waitSamples + other.waitSamples, waitSeconds + other.waitSeconds);
        }

        Double meanWait() { return waitSamples == 0 ? null : waitSeconds / waitSamples; }
    }

    private static final class Events {
        long demand, entered;
        double waitSeconds;
        final List<Double> waits = new ArrayList<>();

        Counts counts() { return new Counts(demand, entered, waits.size(), waitSeconds); }
    }

    private final Map<Bin, Events> bins = new TreeMap<>(Bin.ORDER);

    private Events at(Id<Link> link, double time) {
        var bin = new Bin(link.toString(), (int) (time / BIN_SECONDS) * BIN_SECONDS);
        return bins.computeIfAbsent(bin, ignored -> new Events());
    }

    void reset() { bins.clear(); }
    void attempt(Id<Link> origin, double time) { at(origin, time).demand++; }
    void enter(Id<Link> link, double time) { at(link, time).entered++; }

    void waitCompleted(Id<Link> origin, double departure, double entry) {
        var bin = at(origin, departure);
        double wait = entry - departure;
        bin.waits.add(wait);
        bin.waitSeconds += wait;
    }

    /** The public projection receives sufficient statistics only, with no wait distribution or personal identifiers. */
    Map<Bin, Counts> snapshot() {
        var result = new LinkedHashMap<Bin, Counts>();
        bins.forEach((bin, events) -> result.put(bin, events.counts()));
        return Collections.unmodifiableMap(result);
    }

    Map<String, Object> researchDay(int day) {
        var rows = new ArrayList<List<Object>>(bins.size());
        bins.forEach((bin, events) -> {
            var counts = events.counts();
            events.waits.sort(Comparator.naturalOrder());
            Double p95 = events.waits.isEmpty() ? null : events.waits.get((int) Math.ceil(.95 * events.waits.size()) - 1);
            rows.add(Arrays.asList(bin.linkId(), bin.startSeconds(), bin.endSeconds(), counts.entryDemand(),
                    counts.enteredTraffic(), counts.meanWait(), counts.waitSamples(), p95));
        });
        return Map.of("day", day, "binSeconds", BIN_SECONDS, "columns",
                List.of("linkId", "startSeconds", "endSeconds", "entryDemand", "enteredTraffic",
                        "meanEntryWaitSeconds", "matchedWaitSamples", "p95EntryWaitSeconds"),
                "rows", rows);
    }
}
