package com.network.routingsimulator.service;

import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.dto.RouteResult;
import com.network.routingsimulator.model.Edge;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoutingServiceTests {

    private final RoutingService routingService = new RoutingService();

    @Test
    void aStarFindsOptimalPathWithZeroWeightEdges() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "B",
                new Edge("S", "B", 1),
                new Edge("S", "Z", 0),
                new Edge("Z", "B", 0)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "Z", "B"), result.getPath());
        assertEquals(0, result.getCost());
        assertEquals(2, result.getHops());
    }

    @Test
    void dijkstraRejectsNegativeEffectiveEdgeCost() {
        Edge edge = new Edge("S", "T", 1);
        edge.setLatency(-2);
        GraphRequest request = request("DIJKSTRA", "S", "T", edge);
        request.setUseTraffic(true);

        RouteResult result = routingService.route(request);

        assertFalse(result.isFound());
        assertEquals(List.of(), result.getPath());
        assertEquals(
                "Dijkstra cannot process negative edge costs. Use Bellman-Ford instead.",
                result.getMessage()
        );
    }

    @Test
    void aStarRejectsNegativeEffectiveEdgeCost() {
        Edge edge = new Edge("S", "T", 1);
        edge.setLatency(-2);
        GraphRequest request = request("A_STAR", "S", "T", edge);
        request.setUseTraffic(true);

        RouteResult result = routingService.route(request);

        assertFalse(result.isFound());
        assertEquals(List.of(), result.getPath());
        assertEquals(
                "A* requires non-negative edge costs. Use Bellman-Ford for negative weights.",
                result.getMessage()
        );
    }

    @Test
    void bellmanFordFindsOptimalPathWithNegativeEdgeAndNoNegativeCycle() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", 4),
                new Edge("S", "B", 5),
                new Edge("B", "A", -4),
                new Edge("A", "T", 3)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "B", "A", "T"), result.getPath());
        assertEquals(4, result.getCost());
        assertEquals(3, result.getHops());
    }

    @Test
    void bellmanFordDetectsReachableNegativeCycle() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", 1),
                new Edge("A", "S", -2),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertNegativeCycle(result);
    }

    @Test
    void bellmanFordDoesNotRejectUnreachableNegativeCycle() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("A", "B", 1),
                new Edge("B", "A", -2)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(5, result.getCost());
    }

    @Test
    void floydWarshallDetectsNegativeCycleAffectingRequestedRoute() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", 1),
                new Edge("A", "S", -2),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertNegativeCycle(result);
    }

    @Test
    void floydWarshallIgnoresDisconnectedNegativeCycle() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("A", "B", 1),
                new Edge("B", "A", -2)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(5, result.getCost());
        assertEquals(1, result.getHops());
    }

    @Test
    void floydWarshallReturnsCorrectRouteWithoutNegativeCycle() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", 2),
                new Edge("A", "T", 3),
                new Edge("S", "T", 10)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(5, result.getCost());
        assertEquals(2, result.getHops());
    }

    private void assertNegativeCycle(RouteResult result) {
        assertFalse(result.isFound());
        assertEquals(List.of(), result.getPath());
        assertEquals(
                "Negative cycle detected; routing cannot proceed.",
                result.getMessage()
        );
    }

    private GraphRequest request(
            String algorithm,
            String source,
            String destination,
            Edge... edges) {

        LinkedHashSet<String> nodes = new LinkedHashSet<>();
        nodes.add(source);
        nodes.add(destination);
        for (Edge edge : edges) {
            nodes.add(edge.getSource());
            nodes.add(edge.getDestination());
        }

        GraphRequest request = new GraphRequest();
        request.setAlgorithm(algorithm);
        request.setSource(source);
        request.setDestination(destination);
        request.setNodes(List.copyOf(nodes));
        request.setEdges(List.of(edges));
        return request;
    }
}
