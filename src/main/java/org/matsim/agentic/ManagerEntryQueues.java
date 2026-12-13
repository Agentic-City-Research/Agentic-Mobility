package org.matsim.agentic;

import java.util.*;
import java.util.function.ToDoubleFunction;

/** Bounded, aligned comparisons of origin-entry bins for the Manager. */
final class ManagerEntryQueues {
    private static final int PERIOD_DAYS = 7;
    private static final int BINS_PER_RANKING = 8;
    private final NavigableMap<Integer, Map<EntryQueueMetrics.Bin, EntryQueueMetrics.Counts>> history = new TreeMap<>();

    void observe(int day, Map<EntryQueueMetrics.Bin, EntryQueueMetrics.Counts> bins) {
        history.put(day, bins);
        if (history.size() > 2 * PERIOD_DAYS) history.pollFirstEntry();
    }

    void addPolicyContext(Map<String, Object> context, int day) {
        addComparison(context, history.headMap(day, false), PERIOD_DAYS);
    }

    void addReflectionContext(Map<String, Object> context, int day) {
        addComparison(context, history.headMap(day, true), 1);
    }

    private void addComparison(Map<String, Object> context,
                               NavigableMap<Integer, Map<EntryQueueMetrics.Bin, EntryQueueMetrics.Counts>> days,
                               int periodLength) {
        if (days.isEmpty()) return;
        var dates = new ArrayList<>(days.navigableKeySet());
        int split = Math.max(0, dates.size() - periodLength);
        var recent = period(days, dates.subList(split, dates.size()));
        var previous = period(days, dates.subList(Math.max(0, split - periodLength), split));
        var available = new TreeSet<>(EntryQueueMetrics.Bin.ORDER);
        available.addAll(recent.bins().keySet()); available.addAll(previous.bins().keySet());

        var anchors = new HashSet<EntryQueueMetrics.Bin>();
        select(available, anchors, bin -> Math.max(recent.waitPerDay(bin), previous.waitPerDay(bin)), false);
        select(available, anchors, bin -> Math.max(recent.gapPerDay(bin), previous.gapPerDay(bin)), true);
        var selected = new TreeSet<>(EntryQueueMetrics.Bin.ORDER);
        for (var bin : anchors) {
            selected.add(bin);
            for (int offset : new int[]{-EntryQueueMetrics.BIN_SECONDS, EntryQueueMetrics.BIN_SECONDS}) {
                var adjacent = new EntryQueueMetrics.Bin(bin.linkId(), bin.startSeconds() + offset);
                if (available.contains(adjacent)) selected.add(adjacent);
            }
        }

        var rows = selected.stream().map(bin -> Arrays.asList(bin.linkId(), bin.startSeconds(), bin.endSeconds(),
                recent.values(bin), previous.values(bin))).toList();
        context.put("entryQueueTraffic", Map.of(
                "binSeconds", EntryQueueMetrics.BIN_SECONDS,
                "recentPeriod", recent.dates(), "previousPeriod", previous.dates(),
                "columns", List.of("linkId", "startSeconds", "endSeconds", "recent", "previous"),
                "metricColumns", List.of("entryDemand", "enteredTraffic", "meanEntryWaitSeconds"),
                "rows", rows));
    }

    private static void select(Set<EntryQueueMetrics.Bin> available, Set<EntryQueueMetrics.Bin> selected,
                               ToDoubleFunction<EntryQueueMetrics.Bin> score, boolean positiveOnly) {
        available.stream().filter(bin -> !positiveOnly || score.applyAsDouble(bin) > 0)
                .sorted(Comparator.comparingDouble(score).reversed().thenComparing(EntryQueueMetrics.Bin.ORDER))
                .limit(BINS_PER_RANKING).forEach(selected::add);
    }

    private static Period period(Map<Integer, Map<EntryQueueMetrics.Bin, EntryQueueMetrics.Counts>> history,
                                 List<Integer> days) {
        var bins = new HashMap<EntryQueueMetrics.Bin, EntryQueueMetrics.Counts>();
        for (int day : days) history.get(day).forEach((bin, counts) -> bins.merge(bin, counts, EntryQueueMetrics.Counts::plus));
        return new Period(days, bins);
    }

    private record Period(List<Integer> days, Map<EntryQueueMetrics.Bin, EntryQueueMetrics.Counts> bins) {
        Map<String, Object> dates() {
            return days.isEmpty() ? Map.of("observedDays", 0)
                    : Map.of("observedDays", days.size(), "firstObservedDay", days.getFirst(), "lastObservedDay", days.getLast());
        }

        EntryQueueMetrics.Counts at(EntryQueueMetrics.Bin bin) {
            return bins.getOrDefault(bin, EntryQueueMetrics.Counts.ZERO);
        }

        double waitPerDay(EntryQueueMetrics.Bin bin) { return at(bin).waitSeconds() / Math.max(1, days.size()); }
        double gapPerDay(EntryQueueMetrics.Bin bin) {
            var counts = at(bin);
            return (counts.entryDemand() - counts.enteredTraffic()) / (double) Math.max(1, days.size());
        }

        List<Object> values(EntryQueueMetrics.Bin bin) {
            if (days.isEmpty()) return null;
            var counts = at(bin);
            return Arrays.asList(counts.entryDemand(), counts.enteredTraffic(), counts.meanWait());
        }
    }
}
