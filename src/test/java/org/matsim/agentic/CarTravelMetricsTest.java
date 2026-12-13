package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.*;

import static org.junit.jupiter.api.Assertions.*;

class CarTravelMetricsTest {
    @Test void entryCountsFollowEventTimeAndMatchedWaitsFollowAttemptTime() {
        var metrics = new CarTravelMetrics();
        var a = Id.createPersonId("a"); var b = Id.createPersonId("b"); var c = Id.createPersonId("c");
        var origin = Id.createLinkId("origin");
        metrics.handle(new PersonDepartureEvent(880, c, origin, "car", "car"));
        metrics.handle(new PersonDepartureEvent(890, a, origin, "car", "car"));
        metrics.handle(new PersonDepartureEvent(895, b, origin, "car", "car"));
        metrics.handle(new VehicleEntersTrafficEvent(899, a, origin, Id.createVehicleId("a"), "car", 1));
        metrics.handle(new PersonStuckEvent(910, c, origin, "car"));
        metrics.handle(new VehicleEntersTrafficEvent(920, b, origin, Id.createVehicleId("b"), "car", 1));

        var bins = metrics.entryQueues.snapshot();
        var attemptBin = bins.get(new EntryQueueMetrics.Bin("origin", 0));
        assertEquals(new EntryQueueMetrics.Counts(3, 1, 2, 34), attemptBin);
        assertEquals(17., attemptBin.meanWait());
        var entryBin = bins.get(new EntryQueueMetrics.Bin("origin", 900));
        assertEquals(new EntryQueueMetrics.Counts(0, 1, 0, 0), entryBin);
        assertNull(entryBin.meanWait());
        var archive = Json.readTree(Json.write(metrics.entryQueues.researchDay(0)));
        assertEquals(25., archive.at("/rows/0/7").asDouble());
        assertTrue(archive.at("/rows/1/7").isNull());
        metrics.reset();
        assertTrue(metrics.entryQueues.snapshot().isEmpty());
    }

    @Test void totalIncludesPreTrafficQueueAndMeasuresAllTripsOfTheDay() {
        var metrics = new CarTravelMetrics(); metrics.reset(); metrics.expectCarLegs(2);
        var person = Id.createPersonId("p"); var link = Id.createLinkId("l"); var vehicle = Id.createVehicleId("v");
        metrics.handle(new PersonDepartureEvent(100, person, link, "car", "car"));
        metrics.handle(new VehicleEntersTrafficEvent(400, person, link, vehicle, "car", 1));
        metrics.handle(new VehicleLeavesTrafficEvent(700, person, link, vehicle, "car", 1));
        metrics.handle(new PersonArrivalEvent(700, person, link, "car"));
        metrics.handle(new PersonDepartureEvent(2000, person, link, "car", "car"));
        metrics.handle(new VehicleEntersTrafficEvent(2600, person, link, vehicle, "car", 1));
        metrics.handle(new VehicleLeavesTrafficEvent(2900, person, link, vehicle, "car", 1));
        metrics.handle(new PersonArrivalEvent(2900, person, link, "car"));
        var result = metrics.summary(3000);
        assertEquals(true, result.get("allPlannedCarLegsCompleted"));
        assertEquals(1500. / 3600, (Double) result.get("carPersonHours"), 1e-12);
        assertEquals(900. / 3600, (Double) result.get("completedPreTrafficWaitPersonHours"), 1e-12);
        assertEquals(450., result.get("meanCompletedPreTrafficWaitSeconds"));
        assertEquals(750., result.get("meanCompletedCarSeconds"));
    }

    @Test void abortUnfinishedAndNotStartedRemainFailuresInsteadOfZeroCost() {
        var metrics = new CarTravelMetrics(); metrics.reset(); metrics.expectCarLegs(4);
        var p = Id.createPersonId("p"); var q = Id.createPersonId("q"); var link = Id.createLinkId("l"); var v = Id.createVehicleId("v");
        metrics.handle(new PersonDepartureEvent(10, p, link, "car", "car"));
        metrics.handle(new VehicleEntersTrafficEvent(20, p, link, v, "car", 1));
        metrics.handle(new PersonArrivalEvent(30, p, link, "car"));
        metrics.handle(new PersonDepartureEvent(100, p, link, "car", "car"));
        metrics.handle(new VehicleEntersTrafficEvent(200, p, link, v, "car", 1));
        metrics.handle(new PersonDepartureEvent(300, q, link, "car", "car")); // Still waiting to enter traffic.
        metrics.handle(new PersonStuckEvent(400, p, link, "car"));
        metrics.handle(new VehicleAbortsEvent(400, v, link)); // Must not count the same failure twice.
        var result = metrics.summary(1000);
        assertEquals(false, result.get("allPlannedCarLegsCompleted")); assertNull(result.get("carPersonHours"));
        assertEquals(1L, result.get("completedCarLegs")); assertEquals(1L, result.get("abortedCarLegs"));
        assertEquals(1, result.get("unfinishedCarLegs")); assertEquals(1L, result.get("notStartedCarLegs"));
        assertEquals(.25, result.get("completionFractionAll"));
        assertEquals(1020. / 3600, (Double) result.get("observedCarPersonHoursLowerBound"), 1e-12);
        assertEquals(20., result.get("meanCompletedCarSeconds"));
        metrics.reset(); metrics.expectCarLegs(1);
        assertEquals(0., metrics.summary(1000).get("completedCarPersonHours"));
        assertNull(metrics.summary(1000).get("carPersonHours"));
    }
}
