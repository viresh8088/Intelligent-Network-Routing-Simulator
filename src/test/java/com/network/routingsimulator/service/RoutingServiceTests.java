package com.network.routingsimulator.service;

import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.dto.RouteResult;
import com.network.routingsimulator.model.Edge;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoutingServiceTests {

    private static final String EDGE_COST_RANGE_MESSAGE =
            "Edge cost is outside the supported integer range.";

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

    @Test
    void allAlgorithmsRejectActiveOutOfRangeEdge() {
        assertAllAlgorithmsRangeFail(
                new Edge("S", "T", 5),
                outOfRangeEdge("X", "Y")
        );
    }

    @Test
    void bfsRejectsOutOfRangeEdgeInUnreachableComponent() {
        GraphRequest request = request(
                "BFS",
                "S",
                "T",
                new Edge("S", "T", 5),
                outOfRangeEdge("X", "Y")
        );
        request.setUseTraffic(true);

        assertRangeFailure("BFS", routingService.route(request));
    }

    @Test
    void bfsRejectsOutOfRangeEdgeToAlreadyVisitedNode() {
        GraphRequest request = request(
                "BFS",
                "S",
                "T",
                new Edge("S", "A", 1),
                new Edge("S", "T", 5),
                outOfRangeEdge("A", "S")
        );
        request.setUseTraffic(true);

        assertRangeFailure("BFS", routingService.route(request));
    }

    @Test
    void allAlgorithmsRejectNegativeEffectiveCostUnderflow() {
        assertAllAlgorithmsRangeFail(
                new Edge("S", "T", 5),
                underflowEdge("X", "Y")
        );
    }

    @Test
    void disabledOutOfRangeEdgeIsIgnoredByAllAlgorithms() {
        Edge disabled = outOfRangeEdge("X", "Y");
        disabled.setDisabled(true);
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "T", 5),
                disabled
        );

        assertAllAlgorithmsFindDirectRoute(request, true, 5);
    }

    @Test
    void failedOutOfRangeEdgeIsIgnoredByAllAlgorithms() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "T", 5),
                outOfRangeEdge("X", "Y")
        );
        request.setFailedEdges(List.of("X->Y"));

        assertAllAlgorithmsFindDirectRoute(request, true, 5);
    }

    @Test
    void edgeTouchingFailedNodeIsIgnoredByAllAlgorithms() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "T", 5),
                outOfRangeEdge("X", "Y")
        );
        request.setFailedNodes(List.of("X"));

        assertAllAlgorithmsFindDirectRoute(request, true, 5);
    }

    @Test
    void endpointValidationPrecedesRangeValidationForAllAlgorithms() {
        GraphRequest request = request(
                "DIJKSTRA",
                "MISSING",
                "T",
                new Edge("S", "T", 5),
                outOfRangeEdge("X", "Y")
        );
        request.setUseTraffic(true);
        request.setFailedNodes(List.of("MISSING"));

        for (String algorithm : RoutingService.ALGORITHMS) {
            request.setAlgorithm(algorithm);
            RouteResult result = routingService.route(request);

            assertEquals(algorithm, result.getAlgorithm());
            assertFalse(result.isFound(), algorithm);
            assertEquals(List.of(), result.getPath(), algorithm);
            assertEquals(
                    "Source or destination node is unavailable.",
                    result.getMessage(),
                    algorithm
            );
        }
    }

    @Test
    void compareAllReturnsFiveRangeFailuresWithoutException() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "T", 5),
                outOfRangeEdge("X", "Y")
        );
        request.setUseTraffic(true);

        List<RouteResult> results = assertDoesNotThrow(() -> routingService.compareAll(request));

        assertEquals(RoutingService.ALGORITHMS.size(), results.size());
        for (int i = 0; i < results.size(); i++) {
            assertRangeFailure(RoutingService.ALGORITHMS.get(i), results.get(i));
        }
    }

    @Test
    void compareAllIgnoresFilteredOutOfRangeEdges() {
        Edge disabled = outOfRangeEdge("X", "Y");
        disabled.setDisabled(true);
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "T", 5),
                disabled
        );
        request.setUseTraffic(true);

        List<RouteResult> results = routingService.compareAll(request);

        assertEquals(RoutingService.ALGORITHMS.size(), results.size());
        for (int i = 0; i < results.size(); i++) {
            RouteResult result = results.get(i);
            assertEquals(RoutingService.ALGORITHMS.get(i), result.getAlgorithm());
            assertTrue(result.isFound(), result.getAlgorithm());
            assertEquals(List.of("S", "T"), result.getPath());
            assertEquals(5, result.getCost());
        }
    }

    @Test
    void bellmanFordAndFloydWarshallUseExactTrafficPenalties() {
        Edge medium = new Edge("S", "A", 4);
        medium.setTrafficLevel("MEDIUM");

        for (String algorithm : List.of("BELLMAN_FORD", "FLOYD_WARSHALL")) {
            GraphRequest request = request(
                    algorithm,
                    "S",
                    "T",
                    new Edge("S", "T", 10),
                    medium,
                    new Edge("A", "T", 1)
            );
            request.setUseTraffic(true);

            RouteResult result = routingService.route(request);

            assertTrue(result.isFound(), algorithm);
            assertEquals(List.of("S", "A", "T"), result.getPath(), algorithm);
            assertEquals(6, result.getCost(), algorithm);
            assertEquals(2, result.getHops(), algorithm);
        }
    }

    @Test
    void trafficDisabledUsesRawWeightForAllAlgorithms() {
        Edge edge = new Edge("S", "T", 10);
        edge.setLatency(100);
        edge.setTrafficLevel("HIGH");
        GraphRequest request = request("DIJKSTRA", "S", "T", edge);

        assertAllAlgorithmsFindDirectRoute(request, false, 10);
    }

    private void assertAllAlgorithmsRangeFail(Edge... edges) {
        for (String algorithm : RoutingService.ALGORITHMS) {
            GraphRequest request = request(algorithm, "S", "T", edges);
            request.setUseTraffic(true);
            assertRangeFailure(algorithm, routingService.route(request));
        }
    }

    private void assertAllAlgorithmsFindDirectRoute(
            GraphRequest request,
            boolean useTraffic,
            int expectedCost) {

        request.setUseTraffic(useTraffic);
        for (String algorithm : RoutingService.ALGORITHMS) {
            request.setAlgorithm(algorithm);
            RouteResult result = routingService.route(request);

            assertEquals(algorithm, result.getAlgorithm());
            assertTrue(result.isFound(), algorithm);
            assertEquals(List.of("S", "T"), result.getPath(), algorithm);
            assertEquals(expectedCost, result.getCost(), algorithm);
            assertEquals(1, result.getHops(), algorithm);
        }
    }

    private void assertRangeFailure(String algorithm, RouteResult result) {
        assertEquals(algorithm, result.getAlgorithm());
        assertFalse(result.isFound(), algorithm);
        assertEquals(List.of(), result.getPath(), algorithm);
        assertEquals(EDGE_COST_RANGE_MESSAGE, result.getMessage(), algorithm);
    }

    private Edge outOfRangeEdge(String source, String destination) {
        Edge edge = new Edge(source, destination, Integer.MAX_VALUE);
        edge.setLatency(1);
        return edge;
    }

    private Edge underflowEdge(String source, String destination) {
        Edge edge = new Edge(source, destination, Integer.MIN_VALUE);
        edge.setLatency(-1);
        return edge;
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
