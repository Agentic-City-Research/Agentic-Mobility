package org.matsim.agentic;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.*;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.events.handler.BasicEventHandler;

import java.util.*;

/** Public, time-of-day estimates from completed simulation days. Never exposes the current event buffer. */
final class HistoricalNavigationEta implements BasicEventHandler {
    static final String HISTORICAL = "historical_eta";
    static final String FALLBACK = "historical_eta_free_flow_fallback";
    private record Key(Id<Link> link, int bin) {}
    private record CarDeparture(Id<Link> origin, double time) {}
    private record Sample(long count, double sum, int day) {
        Sample plus(Sample other) { return new Sample(count + other.count, sum + other.sum, Math.max(day, other.day)); }
    }
    private record WeightedSample(long count, double weightedSeconds, double weight, int day) {
        static final WeightedSample EMPTY = new WeightedSample(0, 0, 0, -1);
        WeightedSample plus(WeightedSample other) {
            return new WeightedSample(count + other.count, weightedSeconds + other.weightedSeconds,
                    weight + other.weight, Math.max(day, other.day));
        }
        Value value(String source) { return new Value(weightedSeconds / weight, day, source); }
    }
    private record Value(double seconds, int day, String source) {}
    private record Daily(Map<Key, Sample> travel, Map<Key, Sample> originWait) {}
    record Estimate(double driveSeconds, TravelerDecisionPolicy.NavigationEta detail, Integer latestObservedDay) {
        String source() { return latestObservedDay == null ? FALLBACK : HISTORICAL; }
    }

    private final Network network;
    private final int days, binSeconds, minSamples;
    private final double horizon;
    private final double decay;
    private final boolean equalDay;
    private final LinkTrafficMetrics linkEvents;
    private final Map<Id<Person>, CarDeparture> waiting = new HashMap<>();
    private final Map<Key, Sample> waitEvents = new HashMap<>();
    private final NavigableMap<Integer, Daily> completed = new TreeMap<>();
    private Map<Key, WeightedSample> travelProfile = Map.of(), waitProfile = Map.of();
    private int decisionDay = -1, eventDay = -1, lastCommitted = -1;

    HistoricalNavigationEta(Network network, double horizon, int days, int binSeconds, int minSamples) {
        this(network, horizon, days, binSeconds, minSamples, 0.0, false);
    }

    HistoricalNavigationEta(Network network, double horizon, int days, int binSeconds, int minSamples, double decay, boolean equalDay) {
        if (!Double.isFinite(decay) || decay < 0 || decay > 0.9)
            throw new IllegalArgumentException("ETA decay must be in [0, 0.9]");
        this.decay = decay;
        this.equalDay = equalDay;
        this.network = network; this.horizon = horizon; this.days = days; this.binSeconds = binSeconds; this.minSamples = minSamples;
        linkEvents = new LinkTrafficMetrics(network, binSeconds);
    }

    @Override public void reset(int iteration) {
        eventDay = iteration;
        waiting.clear(); waitEvents.clear(); linkEvents.reset();
    }

    @Override public void handleEvent(Event event) {
        linkEvents.handle(event);
        if (event instanceof PersonDepartureEvent e && "car".equals(e.getLegMode())) {
            waiting.put(e.getPersonId(), new CarDeparture(e.getLinkId(), e.getTime()));
        } else if (event instanceof VehicleEntersTrafficEvent e && "car".equals(e.getNetworkMode())) {
            var departure = waiting.remove(e.getPersonId());
            if (departure != null && departure.origin().equals(e.getLinkId()) && e.getTime() >= departure.time()) {
                waitEvents.merge(new Key(departure.origin(), bin(departure.time())),
                        new Sample(1, e.getTime() - departure.time(), eventDay), Sample::plus);
            }
        } else if (event instanceof PersonStuckEvent e) {
            waiting.remove(e.getPersonId());
        } else if (event instanceof PersonArrivalEvent e && "car".equals(e.getLegMode())) {
            waiting.remove(e.getPersonId());
        }
    }

    void freezeForDay(int day) {
        if (day <= decisionDay || day <= lastCommitted) throw new IllegalStateException("ETA freeze must precede today's observations");
        completed.headMap(day - days, false).clear();
        var travel = new HashMap<Key, WeightedSample>();
        var wait = new HashMap<Key, WeightedSample>();
        for (var previous : completed.values()) {
            previous.travel().forEach((k, v) -> travel.merge(k, weighted(v, day), WeightedSample::plus));
            previous.originWait().forEach((k, v) -> wait.merge(k, weighted(v, day), WeightedSample::plus));
        }
        travelProfile = Map.copyOf(travel); waitProfile = Map.copyOf(wait); decisionDay = day;
    }

    void commitCompletedDay(int day, OutputWriter output) {
        if (day != decisionDay || day != eventDay || day <= lastCommitted)
            throw new IllegalStateException("ETA observations may only be committed once after execution");
        var travel = new HashMap<Key, Sample>();
        for (var r : linkEvents.snapshot()) {
            long n = ((Number)r.get("completed")).longValue();
            if (n > 0) travel.put(new Key(Id.createLinkId((String)r.get("link_id")),
                    ((Number)r.get("start")).intValue() / binSeconds),
                    new Sample(n, ((Number)r.get("total_travel_time")).doubleValue(), day));
        }
        var waits = Map.copyOf(waitEvents);
        completed.put(day, new Daily(Map.copyOf(travel), waits));
        lastCommitted = day;
        if (output != null) {
            archive(output, day, "link_traversal", travel);
            archive(output, day, "origin_wait", waits);
        }
    }

    private void archive(OutputWriter output, int day, String kind, Map<Key, Sample> data) {
        data.entrySet().stream().sorted(Comparator.comparing((Map.Entry<Key, Sample> e) -> e.getKey().link().toString())
                .thenComparingInt(e -> e.getKey().bin())).forEach(e -> {
            var k = e.getKey(); var v = e.getValue(); int start = k.bin() * binSeconds;
            output.appendLine("navigation-observations.jsonl", Map.of("day", day, "kind", kind,
                    "linkId", k.link().toString(), "startSeconds", start, "endSeconds", start + binSeconds,
                    "count", v.count(), "totalSeconds", v.sum()));
        });
    }

    Estimate estimate(int day, List<Id<Link>> route, double carDeparture, double nonCarSeconds) {
        if (day != decisionDay) throw new IllegalStateException("Use the frozen ETA view for this day");
        var wait = lookup(waitProfile, route.getFirst(), carDeparture, 0);
        double time = carDeparture + wait.seconds(), freeFlow = 0;
        int latest = wait.day(), adjacent = 0, fallback = 0;
        // The origin is a partial link; use the same road-distance convention as the free-flow arm.
        for (int i = 1; i < route.size(); i++) {
            var id = route.get(i);
            double free = MatsimOdCandidates.freeFlow(network.getLinks().get(id));
            var value = lookup(travelProfile, id, time, free);
            freeFlow += free;
            time += Math.max(free, value.seconds());
            latest = Math.max(latest, value.day());
            if (value.source().equals("adjacent")) adjacent++;
            if (value.source().equals("fallback")) fallback++;
        }
        double drive = time - (carDeparture + wait.seconds());
        return new Estimate(drive, new TravelerDecisionPolicy.NavigationEta(wait.seconds(), drive + wait.seconds() + nonCarSeconds,
                freeFlow, wait.source(), adjacent, fallback), latest < 0 ? null : latest);
    }

    private int bin(double time) { return (int)(time / binSeconds); }

    private WeightedSample weighted(Sample sample, int day) {
        double weight = Math.pow(1.0 - decay, day - 1 - sample.day());
        if (equalDay) return new WeightedSample(sample.count(), weight * (sample.sum() / sample.count()), weight, sample.day());
        return new WeightedSample(sample.count(), weight * sample.sum(), weight * sample.count(), sample.day());
    }

    private Value lookup(Map<Key, WeightedSample> profile, Id<Link> id, double time, double fallback) {
        if (time < 0 || time >= horizon) return new Value(fallback, -1, "fallback");
        int b = bin(time);
        var exact = profile.get(new Key(id,b));
        if (exact != null && exact.count() >= minSamples) return exact.value("exact");
        WeightedSample pool = WeightedSample.EMPTY;
        // Match the calibrated estimator: sum the adjacent bins' already weighted observations.
        for (int near = Math.max(0, b - 1); near <= b + 1 && (double) near * binSeconds < horizon; near++) {
            var sample = profile.get(new Key(id, near));
            if (sample != null) pool = pool.plus(sample);
        }
        if (pool.count() >= minSamples) return pool.value("adjacent");
        return new Value(fallback, -1, "fallback");
    }
}
