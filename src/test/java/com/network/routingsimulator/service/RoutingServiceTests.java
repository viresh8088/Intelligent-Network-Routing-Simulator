package com.network.routingsimulator.service;

import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.dto.RouteResult;
import com.network.routingsimulator.model.Edge;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoutingServiceTests {

    private static final String EDGE_COST_RANGE_MESSAGE =
            "Edge cost is outside the supported integer range.";

    private static final String ROUTE_COST_RANGE_MESSAGE =
            "Route cost is outside the supported integer range.";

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
    void aStarAcceptsExactIntegerMaxValueRoute() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE - 1),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE, result.getCost());
        assertEquals(2, result.getHops());
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("T"))));
    }

    @Test
    void aStarRejectsPositiveAccumulatedOverflow() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );

        assertRouteRangeFailure("A_STAR", routingService.route(request));
    }

    @Test
    void aStarAllowsFScoreAboveIntWhenValidRouteExists() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(5, result.getCost());
        assertEquals(1, result.getHops());
    }

    @Test
    void aStarAllowsHeuristicMultiplicationBeyondIntWithValidRoute() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "T", Integer.MAX_VALUE),
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "B", Integer.MAX_VALUE),
                new Edge("B", "T", Integer.MAX_VALUE)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE, result.getCost());
        assertEquals(1, result.getHops());
    }

    @Test
    void aStarSkipsStalePriorityQueueEntries() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "A", 10),
                new Edge("S", "B", 1),
                new Edge("B", "A", 1),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "B", "A", "T"), result.getPath());
        assertEquals(3, result.getCost());
        assertEquals(3, result.getHops());
    }

    @Test
    void aStarZeroWeightCycleDoesNotLoop() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "A", 0),
                new Edge("A", "S", 0),
                new Edge("A", "T", 0)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(0, result.getCost());
        assertEquals(2, result.getHops());
    }

    @Test
    void aStarDeadEndHeuristicStillReturnsOptimalRoute() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "A", 1),
                new Edge("A", "T", 1),
                new Edge("S", "X", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(2, result.getCost());
        assertEquals(2, result.getHops());
    }

    @Test
    void aStarSourceEqualsDestinationReturnsZeroCost() {
        GraphRequest request = request("A_STAR", "S", "S");

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S"), result.getPath());
        assertEquals(0, result.getCost());
        assertEquals(0, result.getHops());
    }

    @Test
    void aStarAnimationMapsSentinelAndClampsLongGScore() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );
        request.setNodes(List.of("S", "T", "A", "X"));

        RouteResult result = routingService.route(request);

        assertRouteRangeFailure("A_STAR", result);
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("X"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("A"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("T"))));
    }

    @Test
    void aStarUnreachableDestinationUsesLongSentinel() {
        GraphRequest request = request("A_STAR", "S", "T");

        RouteResult result = routingService.route(request);

        assertFalse(result.isFound());
        assertEquals(List.of(), result.getPath());
        assertEquals("No route available between S and T.", result.getMessage());
    }

    @Test
    void aStarCompareAllContainsControlledRangeFailure() {
        GraphRequest request = request(
                "A_STAR",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );

        List<RouteResult> results = assertDoesNotThrow(() -> routingService.compareAll(request));

        assertEquals(RoutingService.ALGORITHMS.size(), results.size());
        RouteResult aStar = results.stream()
                .filter(result -> "A_STAR".equals(result.getAlgorithm()))
                .findFirst()
                .orElseThrow();
        assertRouteRangeFailure("A_STAR", aStar);
    }

    @Test
    void bfsExactIntegerMaxValueEdge() {
        GraphRequest request = request("BFS", "S", "T",
                new Edge("S", "T", Integer.MAX_VALUE));
        RouteResult result = routingService.route(request);
        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE, result.getCost());
        assertEquals(1, result.getHops());
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("T"))));
    }

    @Test
    void bfsMultiEdgeExactIntegerMaxValuePath() {
        GraphRequest request = request("BFS", "S", "T",
                new Edge("S", "A", Integer.MAX_VALUE - 5),
                new Edge("A", "T", 5));
        RouteResult result = routingService.route(request);
        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE, result.getCost());
    }

    @Test
    void bfsPositiveAccumulatedOverflow() {
        GraphRequest request = request("BFS", "S", "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1));
        assertRouteRangeFailure("BFS", routingService.route(request));
    }

    @Test
    void bfsNegativeAccumulatedUnderflow() {
        GraphRequest request = request("BFS", "S", "T",
                new Edge("S", "A", Integer.MIN_VALUE),
                new Edge("A", "T", -1));
        assertRouteRangeFailure("BFS", routingService.route(request));
    }

    @Test
    void bfsIntermediateOverflowButFinalWithinRange() {
        GraphRequest request = request("BFS", "S", "B",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "B", -(Integer.MAX_VALUE - 10)));
        RouteResult result = routingService.route(request);
        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "B"), result.getPath());
        assertEquals(10, result.getCost());
    }

    @Test
    void bfsSourceEqualsDestination() {
        GraphRequest request = request("BFS", "S", "S");
        RouteResult result = routingService.route(request);
        assertTrue(result.isFound());
        assertEquals(List.of("S"), result.getPath());
        assertEquals(0, result.getCost());
        assertEquals(0, result.getHops());
    }

    @Test
    void bfsUnreachableDestination() {
        GraphRequest request = request("BFS", "S", "T");
        RouteResult result = routingService.route(request);
        assertFalse(result.isFound());
        assertEquals(List.of(), result.getPath());
        assertEquals("No route available between S and T.", result.getMessage());
    }

    @Test
    void bfsAnimationSentinelAndClamping() {
        GraphRequest request = request("BFS", "S", "T",
                new Edge("S", "A", Integer.MAX_VALUE));
        request.setNodes(List.of("S", "A", "T", "X"));
        RouteResult result = routingService.route(request);
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("X"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("A"))));
    }

    @Test
    void bfsCompareAllContainsControlledRangeFailure() {
        GraphRequest request = request("BFS", "S", "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1));
        List<RouteResult> results = assertDoesNotThrow(() -> routingService.compareAll(request));
        assertEquals(RoutingService.ALGORITHMS.size(), results.size());
        RouteResult bfs = results.stream()
                .filter(r -> "BFS".equals(r.getAlgorithm()))
                .findFirst().orElseThrow();
        assertRouteRangeFailure("BFS", bfs);
    }

    @Test
    void bfsOverflowTerminatesWithinTimeout() {
        GraphRequest overflow = request("BFS", "S", "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1));
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertDoesNotThrow(() -> routingService.route(overflow));
        });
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
    void floydWarshallAcceptsDirectIntegerMaxValueRoute() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "T", Integer.MAX_VALUE)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE, result.getCost());
        assertEquals(1, result.getHops());
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("T"))));
    }

    @Test
    void floydWarshallAcceptsPathTotalingIntegerMaxValue() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE - 1),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE, result.getCost());
        assertEquals(2, result.getHops());
    }

    @Test
    void floydWarshallAcceptsExactIntegerMinValueRoute() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "T", Integer.MIN_VALUE)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(Integer.MIN_VALUE, result.getCost());
        assertEquals(1, result.getHops());
    }

    @Test
    void floydWarshallAcceptsIntermediateAboveIntWithFinalInsideRange() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE - 1),
                new Edge("A", "B", 2),
                new Edge("B", "T", -1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "B", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE, result.getCost());
        assertEquals(3, result.getHops());
    }

    @Test
    void floydWarshallRejectsPositiveAccumulatedOverflow() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE - 1),
                new Edge("A", "B", 2),
                new Edge("B", "T", 1)
        );

        assertRouteRangeFailure("FLOYD_WARSHALL", routingService.route(request));
    }

    @Test
    void floydWarshallRejectsNegativeAccumulatedUnderflow() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", Integer.MIN_VALUE),
                new Edge("A", "T", -1)
        );

        assertRouteRangeFailure("FLOYD_WARSHALL", routingService.route(request));
    }

    @Test
    void floydWarshallDoesNotReportFalseNegativeCycleAfterPositiveOverflow() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", 0),
                new Edge("A", "B", Integer.MAX_VALUE - 1),
                new Edge("B", "A", 2),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(1, result.getCost());
        assertEquals(2, result.getHops());
    }

    @Test
    void floydWarshallDetectsTrueNegativeCycleBeyondIntRange() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", 0),
                new Edge("A", "B", Integer.MIN_VALUE),
                new Edge("B", "A", Integer.MIN_VALUE),
                new Edge("A", "T", 1)
        );

        assertNegativeCycle(routingService.route(request));
    }

    @Test
    void floydWarshallIgnoresReachableCycleThatCannotReachDestination() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", 1),
                new Edge("A", "B", 1),
                new Edge("B", "A", -2),
                new Edge("S", "T", 5)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(5, result.getCost());
        assertEquals(1, result.getHops());
    }

    @Test
    void floydWarshallIgnoresUnreachableCycleThatCanReachDestination() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("A", "B", 1),
                new Edge("B", "A", -2),
                new Edge("B", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(5, result.getCost());
        assertEquals(1, result.getHops());
    }

    @Test
    void floydWarshallSourceEqualsDestinationReturnsZeroCost() {
        GraphRequest request = request("FLOYD_WARSHALL", "S", "S");

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S"), result.getPath());
        assertEquals(0, result.getCost());
        assertEquals(0, result.getHops());
    }

    @Test
    void floydWarshallSourceEqualsDestinationRejectsNegativeCycle() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "S",
                new Edge("S", "S", -1)
        );

        assertNegativeCycle(routingService.route(request));
    }

    @Test
    void floydWarshallAnimationMapsSentinelAndClampsPositiveDistance() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "B", 1)
        );
        request.setNodes(List.of("S", "T", "A", "B", "X"));

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(5, result.getCost());
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("X"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("A"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("B"))));
    }

    @Test
    void floydWarshallAnimationClampsNegativeDistance() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("S", "A", Integer.MIN_VALUE),
                new Edge("A", "B", -1),
                new Edge("S", "C", -1)
        );
        request.setNodes(List.of("S", "T", "A", "B", "C", "X"));

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(5, result.getCost());
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MIN_VALUE).equals(step.getDistances().get("B"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("C"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("X"))));
    }

    @Test
    void floydWarshallUnreachableDestinationUsesLongSentinel() {
        GraphRequest request = request("FLOYD_WARSHALL", "S", "T");

        RouteResult result = routingService.route(request);

        assertFalse(result.isFound());
        assertEquals(List.of(), result.getPath());
        assertEquals("No route available between S and T.", result.getMessage());
    }

    @Test
    void floydWarshallCompareAllContainsControlledRangeFailure() {
        GraphRequest request = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE - 1),
                new Edge("A", "B", 2),
                new Edge("B", "T", 1)
        );

        List<RouteResult> results = assertDoesNotThrow(() -> routingService.compareAll(request));

        assertEquals(RoutingService.ALGORITHMS.size(), results.size());
        RouteResult floydWarshall = results.stream()
                .filter(result -> "FLOYD_WARSHALL".equals(result.getAlgorithm()))
                .findFirst()
                .orElseThrow();
        assertRouteRangeFailure("FLOYD_WARSHALL", floydWarshall);
    }

    @Test
    void floydWarshallOverflowAndCycleRequestsTerminateWithinTimeout() {
        GraphRequest overflow = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE - 1),
                new Edge("A", "B", 2),
                new Edge("B", "T", 1)
        );
        GraphRequest negativeCycle = request(
                "FLOYD_WARSHALL",
                "S",
                "T",
                new Edge("S", "A", 0),
                new Edge("A", "B", Integer.MIN_VALUE),
                new Edge("B", "A", Integer.MIN_VALUE),
                new Edge("A", "T", 1)
        );

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertDoesNotThrow(() -> routingService.route(overflow));
            assertDoesNotThrow(() -> routingService.route(negativeCycle));
        });
    }

    @Test
    void reconstructFloydPathSafelyHandlesValidAndInvalidChains() throws Exception {
        List<String> nodes = List.of("S", "A", "T");
        int[][] valid = {
                {-1, -1, 1},
                {-1, -1, 2},
                {-1, -1, -1}
        };
        int[][] repeated = {
                {-1, -1, 1},
                {-1, -1, 0},
                {-1, -1, -1}
        };
        int[][] invalidIndex = {
                {-1, -1, 3},
                {-1, -1, -1},
                {-1, -1, -1}
        };
        int[][] terminated = {
                {-1, -1, -1},
                {-1, -1, -1},
                {-1, -1, -1}
        };

        assertEquals(List.of("S", "A", "T"), reconstructFloydPathSafely(0, 2, nodes, valid));
        assertEquals(List.of("S"), reconstructFloydPathSafely(0, 0, nodes, terminated));
        assertNull(reconstructFloydPathSafely(0, 2, nodes, repeated));
        assertNull(reconstructFloydPathSafely(0, 2, nodes, invalidIndex));
        assertNull(reconstructFloydPathSafely(0, 2, nodes, terminated));
        assertNull(reconstructFloydPathSafely(-1, 2, nodes, valid));
        assertNull(reconstructFloydPathSafely(0, 3, nodes, valid));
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

    @Test
    void dijkstraAcceptsExactIntegerMaxValueRoute() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE - 1),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE, result.getCost());
        assertEquals(2, result.getHops());
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("T"))));
    }

    @Test
    void bellmanFordAcceptsExactIntegerMinValueRoute() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "T", Integer.MIN_VALUE)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(Integer.MIN_VALUE, result.getCost());
        assertEquals(1, result.getHops());
    }

    @Test
    void dijkstraRejectsPositiveAccumulatedOverflow() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );

        assertRouteRangeFailure("DIJKSTRA", routingService.route(request));
    }

    @Test
    void bellmanFordRejectsPositiveOverflowWithoutFalseNegativeCycle() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );

        assertRouteRangeFailure("BELLMAN_FORD", routingService.route(request));
    }

    @Test
    void bellmanFordRejectsNegativeAccumulatedUnderflow() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", Integer.MIN_VALUE),
                new Edge("A", "T", -1)
        );

        assertRouteRangeFailure("BELLMAN_FORD", routingService.route(request));
    }

    @Test
    void bellmanFordAcceptsIntermediateAboveIntWithFinalInsideRange() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", -1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(Integer.MAX_VALUE - 1, result.getCost());
        assertEquals(2, result.getHops());
    }

    @Test
    void dijkstraSkipsStalePriorityQueueEntries() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "A", 10),
                new Edge("S", "B", 1),
                new Edge("B", "A", 1),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "B", "A", "T"), result.getPath());
        assertEquals(3, result.getCost());
        assertEquals(3, result.getHops());
    }

    @Test
    void dijkstraReturnsValidRouteAlongsideOversizedAlternative() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(List.of("S", "T"), result.getPath());
        assertEquals(5, result.getCost());
        assertEquals(1, result.getHops());
    }

    @Test
    void bellmanFordDetectsTrueNegativeCycleBeyondIntRange() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", 0),
                new Edge("A", "B", Integer.MIN_VALUE),
                new Edge("B", "A", Integer.MIN_VALUE),
                new Edge("A", "T", 1)
        );

        assertNegativeCycle(routingService.route(request));
    }

    @Test
    void dijkstraAnimationMapsSentinelAndClampsPositiveOverflow() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "B", 1)
        );
        request.setNodes(List.of("S", "T", "A", "B", "X"));

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(5, result.getCost());
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("X"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("A"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MAX_VALUE).equals(step.getDistances().get("B"))));
    }

    @Test
    void bellmanFordAnimationClampsNegativeUnderflowAndKeepsFiniteMinusOne() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "T", 5),
                new Edge("S", "A", Integer.MIN_VALUE),
                new Edge("A", "B", -1),
                new Edge("S", "C", -1)
        );
        request.setNodes(List.of("S", "T", "A", "B", "C", "X"));

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals(5, result.getCost());
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(Integer.MIN_VALUE).equals(step.getDistances().get("B"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("C"))));
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("X"))));
    }

    @Test
    void sourceEqualsDestinationReturnsZeroCostForLongAlgorithms() {
        for (String algorithm : List.of("DIJKSTRA", "BELLMAN_FORD")) {
            GraphRequest request = request(algorithm, "S", "S");

            RouteResult result = routingService.route(request);

            assertEquals(algorithm, result.getAlgorithm());
            assertTrue(result.isFound(), algorithm);
            assertEquals(List.of("S"), result.getPath(), algorithm);
            assertEquals(0, result.getCost(), algorithm);
            assertEquals(0, result.getHops(), algorithm);
        }
    }

    @Test
    void bellmanFordSourceEqualsDestinationStillDetectsNegativeCycle() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "S",
                new Edge("S", "S", -1)
        );

        assertNegativeCycle(routingService.route(request));
    }

    @Test
    void reconstructPathSafelyHandlesValidAndInvalidChains() throws Exception {
        Set<String> nodes = Set.of("S", "A", "T");

        assertEquals(List.of("S", "A", "T"), reconstructPathSafely(
                "S", "T", Map.of("T", "A", "A", "S"), nodes));
        assertEquals(List.of("S"), reconstructPathSafely(
                "S", "S", Map.of(), Set.of("S")));
        assertNull(reconstructPathSafely(
                "S", "T", Map.of("T", "A", "A", "T"), nodes));
        assertNull(reconstructPathSafely(
                "S", "T", Map.of("T", "C", "C", "B", "B", "A", "A", "S"), nodes));
        assertNull(reconstructPathSafely(
                "S", "T", Map.of("T", "A"), nodes));
    }

    @Test
    void overflowAndNegativeCycleRequestsTerminateWithinTimeout() {
        GraphRequest dijkstraOverflow = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );
        GraphRequest bellmanFordOverflow = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );
        GraphRequest negativeCycle = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", 0),
                new Edge("A", "B", Integer.MIN_VALUE),
                new Edge("B", "A", Integer.MIN_VALUE),
                new Edge("A", "T", 1)
        );

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertDoesNotThrow(() -> routingService.route(dijkstraOverflow));
            assertDoesNotThrow(() -> routingService.route(bellmanFordOverflow));
            assertDoesNotThrow(() -> routingService.route(negativeCycle));
        });
    }

    @Test
    void compareAllConvertsLongDistanceFailuresWithoutEscapingExceptions() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "A", Integer.MAX_VALUE),
                new Edge("A", "T", 1)
        );

        List<RouteResult> results = assertDoesNotThrow(() -> routingService.compareAll(request));

        assertEquals(RoutingService.ALGORITHMS.size(), results.size());
        RouteResult dijkstra = results.stream()
                .filter(result -> "DIJKSTRA".equals(result.getAlgorithm()))
                .findFirst()
                .orElseThrow();
        RouteResult bellmanFord = results.stream()
                .filter(result -> "BELLMAN_FORD".equals(result.getAlgorithm()))
                .findFirst()
                .orElseThrow();
        assertRouteRangeFailure("DIJKSTRA", dijkstra);
        assertRouteRangeFailure("BELLMAN_FORD", bellmanFord);
    }

    private void assertRouteRangeFailure(String algorithm, RouteResult result) {
        assertEquals(algorithm, result.getAlgorithm());
        assertFalse(result.isFound(), algorithm);
        assertEquals(List.of(), result.getPath(), algorithm);
        assertEquals(ROUTE_COST_RANGE_MESSAGE, result.getMessage(), algorithm);
    }

    @SuppressWarnings("unchecked")
    private List<String> reconstructPathSafely(
            String source,
            String destination,
            Map<String, String> previous,
            Set<String> nodes) throws ReflectiveOperationException {

        Method method = RoutingService.class.getDeclaredMethod(
                "reconstructPathSafely",
                String.class,
                String.class,
                Map.class,
                Set.class
        );
        method.setAccessible(true);
        return (List<String>) method.invoke(
                routingService, source, destination, previous, nodes);
    }

    @SuppressWarnings("unchecked")
    private List<String> reconstructFloydPathSafely(
            int source,
            int target,
            List<String> nodes,
            int[][] next) throws ReflectiveOperationException {

        Method method = RoutingService.class.getDeclaredMethod(
                "reconstructFloydPathSafely",
                int.class,
                int.class,
                List.class,
                int[][].class
        );
        method.setAccessible(true);
        return (List<String>) method.invoke(routingService, source, target, nodes, next);
    }

    private void assertAllAlgorithmsRangeFail(Edge... edges) {
        for (String algorithm : RoutingService.ALGORITHMS) {
            GraphRequest request = request(algorithm, "S", "T", edges);
            request.setUseTraffic(true);
            assertRangeFailure(algorithm, routingService.route(request));
        }
    }

    @Test
    void routeMetricsLargeLatencyAccumulatesCorrectly() {
        Edge first = new Edge("S", "A", 1);
        first.setLatency(Integer.MAX_VALUE);
        Edge second = new Edge("A", "T", 1);
        second.setLatency(Integer.MAX_VALUE);
        GraphRequest request = request("DIJKSTRA", "S", "T", first, second);

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertEquals((long) Integer.MAX_VALUE * 2, result.getMetrics().get("totalLatencyMs"));
    }

    @Test
    void sumUtilizationForHighLinkCountExceedsIntRange() {
        long result = RoutingService.addUtilization(Integer.MAX_VALUE, 85);

        assertEquals((long) Integer.MAX_VALUE + 85L, result);
        assertTrue(result > Integer.MAX_VALUE);
    }

    @Test
    void animationUnreachableNodeDistinguishedFromFiniteNegativeDistance() {
        GraphRequest request = request(
                "BELLMAN_FORD",
                "S",
                "T",
                new Edge("S", "A", -1),
                new Edge("A", "T", 1)
        );
        request.setDirected(true);
        request.setNodes(List.of("S", "A", "T", "X"));

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        boolean distinguishingFrameExists = result.getAnimation().stream()
                .anyMatch(step -> Integer.valueOf(-1).equals(step.getDistances().get("A"))
                        && step.getUnreachableNodes() != null
                        && !step.getUnreachableNodes().contains("A")
                        && step.getUnreachableNodes().contains("X"));
        assertTrue(distinguishingFrameExists);
    }

    @Test
    void animationStepsContainAllRequiredFields() {
        GraphRequest request = request(
                "DIJKSTRA",
                "S",
                "T",
                new Edge("S", "A", 1),
                new Edge("A", "T", 2)
        );
        request.setNodes(List.of("S", "A", "T", "X"));

        RouteResult result = routingService.route(request);

        assertTrue(result.isFound());
        assertFalse(result.getAnimation().isEmpty());
        for (RouteResult.AnimationStep step : result.getAnimation()) {
            assertNotNull(step.getDistances());
            assertNotNull(step.getVisited());
            assertNotNull(step.getFrontier());
            assertNotNull(step.getRelaxedEdges());
            assertNotNull(step.getUnreachableNodes());
            assertNotNull(step.getMessage());
            assertTrue(step.getStepNumber() > 0);
        }
        assertTrue(result.getAnimation().stream()
                .anyMatch(step -> step.getUnreachableNodes().contains("X")));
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
