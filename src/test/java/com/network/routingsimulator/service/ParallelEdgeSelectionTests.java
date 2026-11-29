package com.network.routingsimulator.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.dto.RouteResult;
import com.network.routingsimulator.model.Edge;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParallelEdgeSelectionTests {

    private final RoutingService routingService = new RoutingService();
    private final JsonMapper objectMapper = JsonMapper.builder().build();

    @Test
    void differentCostParallelEdgesUseAlgorithmSpecificSelection() {
        Edge expensive = edge("S", "T", 10, 100, 10, "HIGH");
        Edge cheap = edge("S", "T", 2, 7, 200, "LOW");

        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, true, false, "S", "T", expensive, cheap));

            assertTrue(result.isFound(), algorithm);
            assertEquals(List.of("S", "T"), result.getPath(), algorithm);
            if ("BFS".equals(algorithm)) {
                assertEquals(10, result.getCost(), algorithm);
                assertMetrics(result, 100, 10, 85, "HIGH", 1, algorithm);
            } else {
                assertEquals(2, result.getCost(), algorithm);
                assertMetrics(result, 7, 200, 15, "LOW", 1, algorithm);
            }
        }
    }

    @Test
    void trafficAwareParallelEdgesUseEffectiveCostSelection() {
        Edge congested = edge("S", "T", 5, 20, 50, "HIGH");
        Edge alternative = edge("S", "T", 10, 0, 500, "LOW");

        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, true, true, "S", "T", congested, alternative));

            assertTrue(result.isFound(), algorithm);
            if ("BFS".equals(algorithm)) {
                assertEquals(29, result.getCost(), algorithm);
                assertMetrics(result, 20, 50, 85, "HIGH", 1, algorithm);
            } else {
                assertEquals(10, result.getCost(), algorithm);
                assertMetrics(result, 0, 500, 15, "LOW", 1, algorithm);
            }
        }
    }

    @Test
    void trafficDisabledParallelEdgesUseRawWeightSelection() {
        Edge congested = edge("S", "T", 5, 20, 50, "HIGH");
        Edge alternative = edge("S", "T", 10, 0, 500, "LOW");

        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, true, false, "S", "T", congested, alternative));

            assertTrue(result.isFound(), algorithm);
            assertEquals(5, result.getCost(), algorithm);
            assertMetrics(result, 20, 50, 85, "HIGH", 1, algorithm);
        }
    }

    @Test
    void disabledFirstParallelEdgeIsExcludedFromSelectionAndMetrics() {
        Edge disabled = edge("S", "T", 1, 100, 10, "HIGH");
        disabled.setDisabled(true);
        Edge active = edge("S", "T", 5, 3, 300, "MEDIUM");

        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, true, false, "S", "T", disabled, active));

            assertTrue(result.isFound(), algorithm);
            assertEquals(5, result.getCost(), algorithm);
            assertMetrics(result, 3, 300, 55, "MEDIUM", 1, algorithm);
        }
    }

    @Test
    void equalCostParallelEdgesPreserveFirstEncounteredTieBreak() {
        Edge first = edge("S", "T", 5, 1, 100, "MEDIUM");
        Edge second = edge("S", "T", 5, 9, 900, "LOW");

        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, true, false, "S", "T", first, second));
            assertTrue(result.isFound(), algorithm);
            assertEquals(5, result.getCost(), algorithm);
            assertMetrics(result, 1, 100, 55, "MEDIUM", 1, algorithm);

            RouteResult reversed = routingService.route(request(
                    algorithm, true, false, "S", "T", second, first));
            assertTrue(reversed.isFound(), algorithm);
            assertEquals(5, reversed.getCost(), algorithm);
            assertMetrics(reversed, 9, 900, 15, "LOW", 1, algorithm);
        }
    }

    @Test
    void undirectedReverseCloneRetainsOriginalEdgeMetrics() {
        Edge original = edge("T", "S", 4, 11, 250, "MEDIUM");

        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, false, false, "S", "T", original));

            assertTrue(result.isFound(), algorithm);
            assertEquals(List.of("S", "T"), result.getPath(), algorithm);
            assertEquals(4, result.getCost(), algorithm);
            assertMetrics(result, 11, 250, 55, "MEDIUM", 1, algorithm);
        }
    }

    @Test
    void undirectedOppositeOrientationParallelEdgesRemainDistinct() {
        Edge reverseOriented = edge("T", "S", 9, 1, 100, "LOW");
        Edge forwardOriented = edge("S", "T", 2, 8, 400, "HIGH");

        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, false, false, "S", "T", reverseOriented, forwardOriented));

            assertTrue(result.isFound(), algorithm);
            if ("BFS".equals(algorithm)) {
                assertEquals(9, result.getCost(), algorithm);
                assertMetrics(result, 1, 100, 15, "LOW", 1, algorithm);
            } else {
                assertEquals(2, result.getCost(), algorithm);
                assertMetrics(result, 8, 400, 85, "HIGH", 1, algorithm);
            }
        }
    }

    @Test
    void multiHopParallelSelectionsProduceOrderedAggregateMetrics() {
        Edge expensiveFirst = edge("S", "A", 9, 30, 10, "HIGH");
        Edge cheapFirst = edge("S", "A", 1, 3, 120, "MEDIUM");
        Edge expensiveSecond = edge("A", "T", 8, 40, 20, "HIGH");
        Edge cheapSecond = edge("A", "T", 2, 7, 80, "LOW");

        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, true, false, "S", "T",
                    expensiveFirst, cheapFirst, expensiveSecond, cheapSecond));

            assertTrue(result.isFound(), algorithm);
            assertEquals(List.of("S", "A", "T"), result.getPath(), algorithm);
            if ("BFS".equals(algorithm)) {
                assertEquals(17, result.getCost(), algorithm);
                assertMetrics(result, 70, 10, 85, "HIGH", 2, algorithm);
            } else {
                assertEquals(3, result.getCost(), algorithm);
                assertMetrics(result, 10, 80, 35, "MEDIUM", 2, algorithm);
            }
        }
    }

    @Test
    void sourceEqualsDestinationHasZeroLinkMetricsForAllAlgorithms() {
        for (String algorithm : RoutingService.ALGORITHMS) {
            RouteResult result = routingService.route(request(
                    algorithm, true, false, "S", "S"));

            assertTrue(result.isFound(), algorithm);
            assertEquals(List.of("S"), result.getPath(), algorithm);
            assertEquals(0, result.getCost(), algorithm);
            assertEquals(0, result.getHops(), algorithm);
            assertMetrics(result, 0, 0, 0, "LOW", 0, algorithm);
        }
    }

    @Test
    void failedEdgesPairStillBlocksEveryParallelEdge() {
        Edge first = edge("S", "T", 1, 1, 100, "LOW");
        Edge second = edge("S", "T", 2, 2, 200, "LOW");
        Edge alternateFirst = edge("S", "A", 2, 2, 100, "LOW");
        Edge alternateSecond = edge("A", "T", 2, 3, 200, "LOW");

        for (String algorithm : RoutingService.ALGORITHMS) {
            GraphRequest request = request(
                    algorithm, true, false, "S", "T",
                    first, second, alternateFirst, alternateSecond);
            request.setFailedEdges(List.of("S->T"));

            RouteResult result = routingService.route(request);
            assertTrue(result.isFound(), algorithm);
            assertEquals(List.of("S", "A", "T"), result.getPath(), algorithm);
            assertEquals(4, result.getCost(), algorithm);
            assertMetrics(result, 5, 100, 15, "LOW", 2, algorithm);

            GraphRequest isolated = request(
                    algorithm, true, false, "S", "T", first, second);
            isolated.setFailedEdges(List.of("S->T"));
            RouteResult noRoute = routingService.route(isolated);
            assertFalse(noRoute.isFound(), algorithm);
            assertEquals(List.of(), noRoute.getPath(), algorithm);
            assertNull(noRoute.getMetrics(), algorithm);
        }
    }

    @Test
    void floydWarshallPropagatesFirstEdgeThroughIntermediateRelaxation() {
        Edge direct = edge("S", "T", 20, 200, 10, "HIGH");
        Edge expensive = edge("S", "A", 9, 90, 20, "HIGH");
        Edge cheap = edge("S", "A", 1, 1, 100, "LOW");
        Edge finalEdge = edge("A", "T", 1, 1, 200, "LOW");

        RouteResult result = routingService.route(request(
                "FLOYD_WARSHALL", true, false, "S", "T",
                direct, expensive, cheap, finalEdge));

        assertTrue(result.isFound());
        assertEquals(List.of("S", "A", "T"), result.getPath());
        assertEquals(2, result.getCost());
        assertMetrics(result, 2, 100, 15, "LOW", 2, "FLOYD_WARSHALL");
    }

    @Test
    void compareAllKeepsPerAlgorithmSelectionsIndependent() {
        Edge expensive = edge("S", "T", 10, 100, 10, "HIGH");
        Edge cheap = edge("S", "T", 2, 7, 200, "LOW");
        GraphRequest request = request("DIJKSTRA", true, false, "S", "T", expensive, cheap);

        List<RouteResult> results = routingService.compareAll(request);
        assertEquals(RoutingService.ALGORITHMS.size(), results.size());
        for (RouteResult result : results) {
            assertTrue(result.isFound(), result.getAlgorithm());
            if ("BFS".equals(result.getAlgorithm())) {
                assertMetrics(result, 100, 10, 85, "HIGH", 1, "BFS");
            } else {
                assertMetrics(result, 7, 200, 15, "LOW", 1, result.getAlgorithm());
            }
        }

        request.setUseTraffic(true);
        RouteResult later = routingService.route(request);
        assertEquals(9, later.getCost());
        assertMetrics(later, 7, 200, 15, "LOW", 1, "DIJKSTRA");
        assertMetrics(results.get(0), 7, 200, 15, "LOW", 1, "DIJKSTRA");
    }

    @Test
    void publicRouteMetricsRetainsPathBasedCompatibility() {
        Edge disabled = edge("S", "T", 1, 100, 10, "HIGH");
        disabled.setDisabled(true);
        Edge active = edge("S", "T", 5, 3, 300, "MEDIUM");
        GraphRequest request = request("DIJKSTRA", true, false, "S", "T", disabled, active);

        Map<String, Object> legacy = routingService.routeMetrics(List.of("S", "T"), request);
        assertEquals(100L, legacy.get("totalLatencyMs"));
        assertEquals(10, legacy.get("bottleneckCapacity"));
        assertEquals(85L, legacy.get("averageCapacity"));
        assertEquals("HIGH", legacy.get("trafficLevel"));
        assertEquals(1, legacy.get("linkCount"));

        RouteResult exact = routingService.route(request);
        assertMetrics(exact, 3, 300, 55, "MEDIUM", 1, "DIJKSTRA");
    }

    @Test
    void routeResultJsonDoesNotExposeInternalSelectionState() throws Exception {
        Edge expensive = edge("S", "T", 10, 100, 10, "HIGH");
        Edge cheap = edge("S", "T", 2, 7, 200, "LOW");
        RouteResult result = routingService.route(request(
                "DIJKSTRA", true, false, "S", "T", expensive, cheap));

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(result));
        Set<String> fields = new LinkedHashSet<>();
        fields.addAll(json.propertyNames());
        assertEquals(Set.of(
                "found", "algorithm", "source", "destination", "path", "cost", "hops",
                "executionTimeMs", "message", "visitedNodes", "metrics", "decision", "animation"
        ), fields);
        assertFalse(json.has("selectedEdges"));
        assertFalse(json.has("edgeRefs"));
        assertFalse(json.has("requestIndex"));
    }

    @Test
    void duplicateEdgeObjectReferencesRetainDistinctOccurrenceIndexes() throws Exception {
        Edge shared = edge("S", "T", 5, 7, 200, "LOW");
        GraphRequest request = request("DIJKSTRA", true, false, "S", "T", shared, shared);

        Method buildAdjacency = RoutingService.class.getDeclaredMethod(
                "buildAdjacency", GraphRequest.class);
        buildAdjacency.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, List<?>> graph = (Map<String, List<?>>) buildAdjacency.invoke(routingService, request);
        List<?> refs = graph.get("S");
        assertEquals(2, refs.size());

        Class<?> refType = refs.get(0).getClass();
        Method requestIndex = refType.getDeclaredMethod("requestIndex");
        Method edge = refType.getDeclaredMethod("edge");
        requestIndex.setAccessible(true);
        edge.setAccessible(true);

        assertEquals(0, requestIndex.invoke(refs.get(0)));
        assertEquals(1, requestIndex.invoke(refs.get(1)));
        assertSame(shared, edge.invoke(refs.get(0)));
        assertSame(shared, edge.invoke(refs.get(1)));
    }

    @Test
    void edgeAwareReconstructionRejectsMissingInvalidAndMismatchedEdges() throws Exception {
        Class<?> refType = Class.forName(RoutingService.class.getName() + "$EdgeRef");
        Constructor<?> constructor = refType.getDeclaredConstructor(int.class, Edge.class, boolean.class);
        constructor.setAccessible(true);
        Edge original = edge("S", "T", 1, 1, 100, "LOW");
        Object validRef = constructor.newInstance(0, original, false);

        Method reconstruct = RoutingService.class.getDeclaredMethod(
                "reconstructPathSafely",
                String.class, String.class, Map.class, Map.class, Set.class, List.class);
        reconstruct.setAccessible(true);

        Map<String, String> previous = Map.of("T", "S");
        Set<String> nodes = Set.of("S", "T");
        List<Edge> requestEdges = List.of(original);

        Object valid = reconstruct.invoke(
                null, "S", "T", previous, Map.of("T", validRef), nodes, requestEdges);
        assertNotNull(valid);
        assertNull(reconstruct.invoke(
                null, "S", "T", previous, Map.of(), nodes, requestEdges));
        assertNull(reconstruct.invoke(
                null, "S", "T", previous,
                Map.of("T", constructor.newInstance(5, original, false)), nodes, requestEdges));
        assertNull(reconstruct.invoke(
                null, "S", "T", previous,
                Map.of("T", constructor.newInstance(0, edge("S", "A", 1, 1, 100, "LOW"), false)),
                nodes, requestEdges));
        assertNull(reconstruct.invoke(
                null, "S", "T", previous,
                Map.of("T", constructor.newInstance(0, original, true)), nodes, requestEdges));
        assertNull(reconstruct.invoke(
                null, "S", "T", Map.of("T", "S", "S", "T"),
                Map.of("T", validRef, "S", validRef), nodes, requestEdges));
    }

    @Test
    void floydReconstructionRejectsMissingAndInvalidFirstEdges() throws Exception {
        Class<?> refType = Class.forName(RoutingService.class.getName() + "$EdgeRef");
        Constructor<?> constructor = refType.getDeclaredConstructor(int.class, Edge.class, boolean.class);
        constructor.setAccessible(true);
        Edge original = edge("S", "T", 1, 1, 100, "LOW");
        Object validRef = constructor.newInstance(0, original, false);
        Object invalidRef = constructor.newInstance(4, original, false);

        Method reconstruct = RoutingService.class.getDeclaredMethod(
                "reconstructFloydPathSafely",
                int.class, int.class, List.class, int[][].class, Array.newInstance(refType, 0, 0).getClass(), List.class);
        reconstruct.setAccessible(true);

        List<String> nodes = List.of("S", "T");
        int[][] next = {{-1, 1}, {-1, -1}};
        Object firstEdges = Array.newInstance(refType, 2, 2);
        Array.set(Array.get(firstEdges, 0), 1, validRef);
        List<Edge> requestEdges = List.of(original);

        assertNotNull(reconstruct.invoke(null, 0, 1, nodes, next, firstEdges, requestEdges));
        assertNull(reconstruct.invoke(
                null, 0, 1, nodes, next, Array.newInstance(refType, 2, 2), requestEdges));

        Object invalidFirstEdges = Array.newInstance(refType, 2, 2);
        Array.set(Array.get(invalidFirstEdges, 0), 1, invalidRef);
        assertNull(reconstruct.invoke(null, 0, 1, nodes, next, invalidFirstEdges, requestEdges));
        assertNull(reconstruct.invoke(null, 0, 1, nodes, new int[][]{{-1, -1}, {-1, -1}},
                firstEdges, requestEdges));
    }

    private Edge edge(String source, String destination, int weight,
                      int latency, int capacity, String trafficLevel) {
        Edge edge = new Edge(source, destination, weight);
        edge.setLatency(latency);
        edge.setCapacity(capacity);
        edge.setTrafficLevel(trafficLevel);
        return edge;
    }

    private GraphRequest request(String algorithm, boolean directed, boolean useTraffic,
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
        request.setUseTraffic(useTraffic);
        request.setSource(source);
        request.setDestination(destination);
        request.setNodes(List.copyOf(nodes));
        request.setEdges(List.of(edges));
        return request;
    }

    private void assertMetrics(RouteResult result, long latency, int bottleneck,
                               int averageUtilization, String traffic, int links, String algorithm) {
        assertNotNull(result.getMetrics(), algorithm);
        assertEquals(latency, ((Number) result.getMetrics().get("totalLatencyMs")).longValue(), algorithm);
        assertEquals(bottleneck, ((Number) result.getMetrics().get("bottleneckCapacity")).intValue(), algorithm);
        assertEquals(averageUtilization, ((Number) result.getMetrics().get("averageCapacity")).intValue(), algorithm);
        assertEquals(traffic, result.getMetrics().get("trafficLevel"), algorithm);
        assertEquals(links, ((Number) result.getMetrics().get("linkCount")).intValue(), algorithm);
    }
}
