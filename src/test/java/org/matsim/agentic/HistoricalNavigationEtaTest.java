package org.matsim.agentic;

import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.*;
import org.matsim.core.network.NetworkUtils;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class HistoricalNavigationEtaTest {
    @Test void usesOnlyPastDaysAndPropagatesArrivalToNextRoadBin() {
        var network = NetworkUtils.createNetwork(); var f = network.getFactory();
        var a = f.createNode(Id.createNodeId("a"),new Coord(0,0));
        var b = f.createNode(Id.createNodeId("b"),new Coord(100,0));
        var c = f.createNode(Id.createNodeId("c"),new Coord(200,0));
        var d = f.createNode(Id.createNodeId("d"),new Coord(300,0));
        for (var node : List.of(a,b,c,d)) network.addNode(node);
        var origin = f.createLink(Id.createLinkId("origin"),a,b);
        var first = f.createLink(Id.createLinkId("first"),b,c);
        var second = f.createLink(Id.createLinkId("second"),c,d);
        for (var link : List.of(origin,first,second)) {
            link.setLength(100); link.setFreespeed(10); link.setAllowedModes(Set.of("car")); network.addLink(link);
        }
        var route = List.of(origin.getId(),first.getId(),second.getId());
        var eta = new HistoricalNavigationEta(network, 3600, 1, 900, 2);
        eta.freezeForDay(0); eta.reset(0);
        for (int x=0; x<2; x++) {
            var p=Id.createPersonId(x); var v=Id.createVehicleId(x);
            eta.handleEvent(new PersonDepartureEvent(810,p,origin.getId(),"car","car"));
            eta.handleEvent(new VehicleEntersTrafficEvent(830,p,origin.getId(),v,"car",.5));
            eta.handleEvent(new LinkEnterEvent(830,v,first.getId()));
            eta.handleEvent(new LinkLeaveEvent(950,v,first.getId()));
            eta.handleEvent(new LinkEnterEvent(950,v,second.getId()));
            eta.handleEvent(new LinkLeaveEvent(1210,v,second.getId()));
            eta.handleEvent(new VehicleLeavesTrafficEvent(1210,p,second.getId(),v,"car",1));
        }
        var firstDay=eta.estimate(0,route,810,35);
        assertNull(firstDay.latestObservedDay()); assertEquals(55,firstDay.detail().doorSeconds(),1e-9);
        eta.commitCompletedDay(0,null);
        eta.freezeForDay(1); eta.reset(1);
        var prediction=eta.estimate(1,route,810,35);
        assertEquals(0,prediction.latestObservedDay());
        assertEquals(20,prediction.detail().entryWaitSeconds(),1e-9);
        assertEquals(380,prediction.driveSeconds(),1e-9);
        assertEquals(435,prediction.detail().doorSeconds(),1e-9);
        assertEquals(0,prediction.detail().adjacentRoadSegments());
        assertEquals(0,prediction.detail().fallbackRoadSegments());
        assertEquals("adjacent",eta.estimate(1,route,1000,0).detail().waitSource());
        assertEquals("fallback",eta.estimate(1,route,2100,0).detail().waitSource());
        eta.commitCompletedDay(1,null);
        eta.freezeForDay(2);
        assertNull(eta.estimate(2,route,810,35).latestObservedDay(),"Day 0 is outside the rolling window");
    }
}
