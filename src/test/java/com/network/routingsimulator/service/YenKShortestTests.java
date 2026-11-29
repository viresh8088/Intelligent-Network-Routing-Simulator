package com.network.routingsimulator.service;

import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.dto.RouteResult;
import com.network.routingsimulator.dto.YenResult;
import com.network.routingsimulator.model.Edge;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YenKShortestTests {

    private final RoutingService routingService = new RoutingService();

    @Test
    void returnsUpToKPathsOrderedByTotalCost() {
        GraphRequest request = request(true, false, "S", "T",
                edge("S", "A", 1, 0, "LOW"),
                edge("A", "T", 1, 0, "LOW"),
                edge("S", "B", 2, 0, "LOW"),
                edge("B", "T", 2, 0, "LOW"),
                edge("S", "T", 5, 0, "LOW"));

        YenResult result = routingService.yenKShortest(request, 3);

        assertTrue(result.isFound());
        assertEquals(3, result.getCount());
        assertEquals(List.of(2, 4, 5), result.getPaths().stream().map(route -> route.getCost()).toList());
        assertEquals(List.of(List.of("S", "A", "T"), List.of("S", "B", "T"), List.of("S", "T")),
                result.getPaths().stream().map(route -> route.getPath()).toList());
    }

    @Test
    void returnsFewerPathsWhenGraphHasFewerDistinctRoutes() {
        GraphRequest request = request(true, false, "S", "T",
                edge("S", "A", 1, 0, "LOW"),
                edge("A", "T", 1, 0, "LOW"),
                edge("S", "B", 1, 0, "LOW"),
                edge("B", "T", 1, 0, "LOW"));

        YenResult result = routingService.yenKShortest(request, 5);

        assertTrue(result.isFound());
        assertEquals(2, result.getCount());
        assertEquals(1, result.getPaths().stream().map(route -> route.getCost()).distinct().count());
    }

    @Test
    void unreachableDestinationReturnsNoPaths() {
        GraphRequest request = request(true, false, "S", "T", edge("S", "A", 1, 0, "LOW"));

        YenResult result = routingService.yenKShortest(request, 3);

        assertFalse(result.isFound());
        assertEquals(0, result.getCount());
        assertNotNull(result.getMessage());
    }

    @Test
    void equalCostParallelEdgesAreDistinctPathsWithExactMetrics() {
        Edge first = edge("S", "T", 5, 5, "LOW");
        Edge second = edge("S", "T", 5, 1, "LOW");
        GraphRequest request = request(true, false, "S", "T", first, second);

        YenResult result = routingService.yenKShortest(request, 2);

        assertTrue(result.isFound());
        assertEquals(2, result.getCount());
        assertEquals(List.of("S", "T"), result.getPaths().get(0).getPath());
        assertEquals(List.of("S", "T"), result.getPaths().get(1).getPath());
        assertEquals(5, result.getPaths().get(0).getCost());
        assertEquals(5, result.getPaths().get(1).getCost());
        assertEquals(5L, result.getPaths().get(0).getMetrics().get("totalLatencyMs"));
        assertEquals(1L, result.getPaths().get(1).getMetrics().get("totalLatencyMs"));
    }

    @Test
    void differentCostParallelEdgesAreOrderedByCost() {
        GraphRequest request = request(true, false, "S", "T",
                edge("S", "T", 5, 0, "LOW"), edge("S", "T", 2, 0, "LOW"));

        YenResult result = routingService.yenKShortest(request, 2);

        assertEquals(List.of(2, 5), result.getPaths().stream().map(route -> route.getCost()).toList());
    }

    @Test
    void disabledAndFailedEdgesUseExistingFilteringSemantics() {
        Edge disabled = edge("S", "T", 1, 0, "LOW");
        disabled.setDisabled(true);
        GraphRequest disabledRequest = request(true, false, "S", "T",
                disabled, edge("S", "T", 3, 0, "LOW"));
        YenResult disabledResult = routingService.yenKShortest(disabledRequest, 2);
        assertEquals(List.of(3), disabledResult.getPaths().stream().map(route -> route.getCost()).toList());

        GraphRequest failedRequest = request(true, false, "S", "T",
                edge("S", "T", 1, 0, "LOW"),
                edge("S", "T", 2, 0, "LOW"),
                edge("S", "A", 2, 0, "LOW"),
                edge("A", "T", 2, 0, "LOW"));
        failedRequest.setFailedEdges(List.of("S->T"));
        YenResult failedResult = routingService.yenKShortest(failedRequest, 3);
        assertEquals(List.of(4), failedResult.getPaths().stream().map(route -> route.getCost()).toList());
        assertEquals(List.of("S", "A", "T"), failedResult.getPaths().get(0).getPath());
    }

    @Test
    void trafficAwareCostsDrivePathOrdering() {
        GraphRequest request = request(true, true, "S", "T",
                edge("S", "T", 5, 10, "HIGH"),
                edge("S", "T", 10, 0, "LOW"));

        YenResult result = routingService.yenKShortest(request, 2);

        assertEquals(List.of(10, 19), result.getPaths().stream().map(route -> route.getCost()).toList());
        assertEquals("LOW", result.getPaths().get(0).getMetrics().get("trafficLevel"));
        assertEquals("HIGH", result.getPaths().get(1).getMetrics().get("trafficLevel"));
    }

    @Test
    void undirectedReverseTraversalUsesOriginalEdgeMetrics() {
        Edge original = edge("T", "S", 4, 11, "MEDIUM");
        original.setCapacity(250);
        GraphRequest request = request(false, false, "S", "T", original);

        YenResult result = routingService.yenKShortest(request, 2);

        assertEquals(1, result.getCount());
        assertEquals(List.of("S", "T"), result.getPaths().get(0).getPath());
        assertEquals(4, result.getPaths().get(0).getCost());
        assertEquals(11L, result.getPaths().get(0).getMetrics().get("totalLatencyMs"));
        assertEquals(250, result.getPaths().get(0).getMetrics().get("bottleneckCapacity"));
    }

    @Test
    void sourceEqualsDestinationReturnsSingleZeroCostPath() {
        GraphRequest request = request(true, false, "S", "S");

        YenResult result = routingService.yenKShortest(request, 3);

        assertTrue(result.isFound());
        assertEquals(1, result.getCount());
        assertEquals(List.of("S"), result.getPaths().get(0).getPath());
        assertEquals(0, result.getPaths().get(0).getCost());
        assertEquals(0, result.getPaths().get(0).getHops());
    }

    @Test
    void invalidKIsRejected() {
        GraphRequest request = request(true, false, "S", "T", edge("S", "T", 1, 0, "LOW"));

        for (int k : List.of(0, -1, 101)) {
            YenResult result = routingService.yenKShortest(request, k);
            assertFalse(result.isFound());
            assertEquals(k, result.getRequestedK());
            assertTrue(result.getMessage().contains("K must be between"));
        }
    }

    @Test
    void negativeCostsAreRejectedForYen() {
        GraphRequest request = request(true, false, "S", "T", edge("S", "T", -1, 0, "LOW"));

        YenResult result = routingService.yenKShortest(request, 2);

        assertFalse(result.isFound());
        assertTrue(result.getMessage().contains("non-negative"));
    }

    @Test
    void activeOutOfRangeCostReturnsControlledError() {
        Edge oversized = edge("S", "T", Integer.MAX_VALUE, 1, "LOW");
        GraphRequest request = request(true, true, "S", "T", oversized);

        YenResult result = routingService.yenKShortest(request, 2);

        assertFalse(result.isFound());
        assertEquals("Edge cost is outside the supported integer range.", result.getMessage());
    }

    @Test
    void allReturnedPathsAreLoopFreeAndUnique() {
        GraphRequest request = request(true, false, "S", "T",
                edge("S", "A", 0, 0, "LOW"),
                edge("A", "S", 0, 0, "LOW"),
                edge("A", "B", 0, 0, "LOW"),
                edge("B", "A", 0, 0, "LOW"),
                edge("B", "T", 0, 0, "LOW"),
                edge("S", "T", 1, 0, "LOW"));

        YenResult result = routingService.yenKShortest(request, 5);

        assertTrue(result.isFound());
        Set<List<String>> unique = new LinkedHashSet<>();
        for (RouteResult path : result.getPaths()) {
            List<String> nodePath = path.getPath();
            assertEquals(nodePath.size(), new LinkedHashSet<>(nodePath).size(), nodePath.toString());
            assertTrue(unique.add(nodePath), "Duplicate path: " + nodePath);
        }
    }

    private Edge edge(String source, String destination, int weight,
                      int latency, String trafficLevel) {
        Edge edge = new Edge(source, destination, weight);
        edge.setLatency(latency);
        edge.setCapacity(100);
        edge.setTrafficLevel(trafficLevel);
        return edge;
    }

    private GraphRequest request(boolean directed, boolean useTraffic,
                                 String source, String destination, Edge... edges) {
        LinkedHashSet<String> nodes = new LinkedHashSet<>();
        nodes.add(source);
        nodes.add(destination);
        for (Edge edge : edges) {
            nodes.add(edge.getSource());
            nodes.add(edge.getDestination());
        }

        GraphRequest request = new GraphRequest();
        request.setDirected(directed);
        request.setUseTraffic(useTraffic);
        request.setSource(source);
        request.setDestination(destination);
        request.setNodes(List.copyOf(nodes));
        request.setEdges(List.of(edges));
        return request;
    }
}
