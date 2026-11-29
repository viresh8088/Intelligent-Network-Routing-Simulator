package com.network.routingsimulator.service;

import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.model.Edge;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MonitorServiceTests {

    private final RoutingService routingService = new RoutingService();
    private final MonitorService monitorService = new MonitorService(routingService);

    @Test
    void requestedAlgorithmIsUsedForBaselineAndReroute() {
        Edge direct = edge("S", "T", 10, 0, "LOW");
        Edge first = edge("S", "A", 1, 0, "LOW");
        Edge second = edge("A", "T", 1, 0, "LOW");
        GraphRequest request = request("BFS", true, "S", "T", direct, first, second);

        Map<String, Object> healthy = monitorService.watchCycle(request);
        assertEquals("MONITORING", healthy.get("status"));
        assertEquals("S → T", healthy.get("activePath"));
        assertEquals(10, healthy.get("cost"));

        direct.setDisabled(true);
        Map<String, Object> rerouted = monitorService.watchCycle(request);
        assertEquals("REROUTED", rerouted.get("status"));
        assertEquals(Boolean.TRUE, rerouted.get("rerouted"));
        assertEquals("S → T", rerouted.get("oldPath"));
        assertEquals("S → A → T", rerouted.get("newPath"));
        assertEquals(1, monitorService.rerouteCount());
    }

    @Test
    void healthySecondParallelEdgeDoesNotInspectDisabledFirstEdge() {
        Edge disabledFirst = edge("S", "T", 10, 0, "HIGH");
        disabledFirst.setDisabled(true);
        Edge healthySecond = edge("S", "T", 5, 0, "LOW");
        GraphRequest request = request("DIJKSTRA", true, "S", "T", disabledFirst, healthySecond);

        Map<String, Object> response = monitorService.watchCycle(request);

        assertEquals("MONITORING", response.get("status"));
        assertEquals("S → T", response.get("activePath"));
        assertEquals(5, response.get("cost"));
        assertEquals(Boolean.FALSE, response.get("rerouted"));
        assertEquals(0, monitorService.rerouteCount());
    }

    @Test
    void disabledSelectedParallelEdgeReroutesOnSameNodePath() {
        Edge healthyFirst = edge("S", "T", 10, 0, "LOW");
        Edge disabledSecond = edge("S", "T", 5, 0, "HIGH");
        disabledSecond.setDisabled(true);
        GraphRequest request = request("DIJKSTRA", true, "S", "T", healthyFirst, disabledSecond);

        Map<String, Object> response = monitorService.watchCycle(request);

        assertEquals("REROUTED", response.get("status"));
        assertEquals(Boolean.TRUE, response.get("rerouted"));
        assertEquals("LINK_FAILURE", response.get("trigger"));
        assertEquals("S → T", response.get("oldPath"));
        assertEquals("S → T", response.get("newPath"));
        assertEquals(5, response.get("oldCost"));
        assertEquals(10, response.get("newCost"));
        assertEquals(1, monitorService.rerouteCount());
    }

    @Test
    void congestedSelectedParallelEdgeReroutesOnSameNodePath() {
        Edge healthyFirst = edge("S", "T", 10, 0, "LOW");
        Edge congestedSecond = edge("S", "T", 5, 10, "HIGH");
        GraphRequest request = request("DIJKSTRA", true, "S", "T", healthyFirst, congestedSecond);

        Map<String, Object> response = monitorService.watchCycle(request);

        assertEquals("REROUTED", response.get("status"));
        assertEquals(Boolean.TRUE, response.get("rerouted"));
        assertEquals("CONGESTION", response.get("trigger"));
        assertEquals("S → T", response.get("oldPath"));
        assertEquals("S → T", response.get("newPath"));
        assertEquals(5, response.get("oldCost"));
        assertEquals(10, response.get("newCost"));
        assertEquals(1, monitorService.rerouteCount());
    }

    @Test
    void failedEdgePairBlocksAllParallelsAndUsesAlternateRoute() {
        Edge first = edge("S", "T", 1, 0, "LOW");
        Edge second = edge("S", "T", 2, 0, "LOW");
        Edge alternateFirst = edge("S", "A", 2, 0, "LOW");
        Edge alternateSecond = edge("A", "T", 2, 0, "LOW");
        GraphRequest request = request(
                "DIJKSTRA", true, "S", "T", first, second, alternateFirst, alternateSecond);
        request.setFailedEdges(List.of("S->T"));

        Map<String, Object> response = monitorService.watchCycle(request);

        assertEquals("REROUTED", response.get("status"));
        assertEquals("LINK_FAILURE", response.get("trigger"));
        assertEquals("S → T", response.get("oldPath"));
        assertEquals("S → A → T", response.get("newPath"));
        assertEquals(1, response.get("oldCost"));
        assertEquals(4, response.get("newCost"));
    }

    @Test
    void undirectedReverseTraversalInspectsOriginalSelectedEdge() {
        Edge original = edge("T", "S", 5, 0, "LOW");
        original.setDisabled(true);
        GraphRequest request = request("DIJKSTRA", false, "S", "T", original);

        Map<String, Object> response = monitorService.watchCycle(request);

        assertEquals("ISOLATED", response.get("status"));
        assertEquals("LINK_FAILURE", response.get("trigger"));
        assertEquals("S → T", response.get("oldPath"));
        assertFalse((Boolean) response.get("rerouted"));
    }

    @Test
    void healthyParallelEdgesDoNotCreateRerouteEvents() {
        Edge first = edge("S", "T", 5, 0, "LOW");
        Edge second = edge("S", "T", 6, 0, "LOW");
        GraphRequest request = request("DIJKSTRA", true, "S", "T", first, second);

        Map<String, Object> response = monitorService.watchCycle(request);

        assertEquals("MONITORING", response.get("status"));
        assertEquals(Boolean.FALSE, response.get("rerouted"));
        assertEquals(0, monitorService.rerouteCount());
    }

    @Test
    void nullAlgorithmDefaultsToDijkstra() {
        Edge direct = edge("S", "T", 10, 0, "LOW");
        Edge first = edge("S", "A", 1, 0, "LOW");
        Edge second = edge("A", "T", 1, 0, "LOW");
        GraphRequest request = request(null, true, "S", "T", direct, first, second);

        Map<String, Object> response = monitorService.watchCycle(request);

        assertEquals("MONITORING", response.get("status"));
        assertEquals("S → A → T", response.get("activePath"));
        assertEquals(2, response.get("cost"));
    }

    @Test
    void allParallelEdgesDisabledProducesIsolatedStatus() {
        Edge first = edge("S", "T", 1, 0, "LOW");
        Edge second = edge("S", "T", 2, 0, "LOW");
        first.setDisabled(true);
        second.setDisabled(true);
        GraphRequest request = request("DIJKSTRA", true, "S", "T", first, second);

        Map<String, Object> response = monitorService.watchCycle(request);

        assertEquals("ISOLATED", response.get("status"));
        assertEquals("LINK_FAILURE", response.get("trigger"));
        assertTrue(response.get("message").toString().contains("no alternate route"));
    }

    private Edge edge(String source, String destination, int weight,
                      int latency, String trafficLevel) {
        Edge edge = new Edge(source, destination, weight);
        edge.setLatency(latency);
        edge.setTrafficLevel(trafficLevel);
        return edge;
    }

    private GraphRequest request(String algorithm, boolean directed,
                                 String source, String destination, Edge... edges) {
        LinkedHashSet<String> nodes = new LinkedHashSet<>();
        nodes.add(source);
        nodes.add(destination);
        for (Edge edge : edges) {
            nodes.add(edge.getSource());
            nodes.add(edge.getDestination());
        }

        GraphRequest request = new GraphRequest();
        request.setAlgorithm(algorithm);
        request.setDirected(directed);
        request.setUseTraffic(false);
        request.setSource(source);
        request.setDestination(destination);
        request.setNodes(List.copyOf(nodes));
        request.setEdges(List.of(edges));
        return request;
    }
}
