package com.network.routingsimulator.service;

import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.dto.RouteResult;
import com.network.routingsimulator.dto.YenResult;
import com.network.routingsimulator.model.Edge;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class RoutingService {

    public static final List<String> ALGORITHMS =
            List.of("DIJKSTRA", "BFS", "BELLMAN_FORD", "A_STAR", "FLOYD_WARSHALL");

    private static final String NEGATIVE_CYCLE_MESSAGE =
            "Negative cycle detected; routing cannot proceed.";

    private static final String EDGE_COST_RANGE_MESSAGE =
            "Edge cost is outside the supported integer range.";

    private static final String ROUTE_COST_RANGE_MESSAGE =
            "Route cost is outside the supported integer range.";
    private static final int MAX_YEN_K = 100;

    /* =====================================================
       PUBLIC API
    ===================================================== */

    public RouteResult route(GraphRequest request) {
        return computeRoute(request).result();
    }

    RouteComputation computeRoute(GraphRequest request) {

        String algorithm = request.getAlgorithm() == null
                ? "DIJKSTRA"
                : request.getAlgorithm().toUpperCase(Locale.ROOT);

        long start = System.nanoTime();
        RouteComputation computation;
        try {
            computation = switch (algorithm) {
                case "BFS" -> bfs(request);
                case "BELLMAN_FORD" -> bellmanFord(request);
                case "A_STAR" -> aStar(request);
                case "FLOYD_WARSHALL" -> floydWarshall(request);
                default -> dijkstra(request);
            };
        } catch (EdgeCostRangeException ex) {
            computation = emptyComputation(baseResult(request, algorithm));
            computation.result().setMessage(EDGE_COST_RANGE_MESSAGE);
        } catch (DistanceRangeException ex) {
            computation = emptyComputation(baseResult(request, algorithm));
            computation.result().setMessage(ROUTE_COST_RANGE_MESSAGE);
        }
        long elapsed = System.nanoTime() - start;

        RouteResult result = computation.result();
        result.setExecutionTimeMs(Math.max(elapsed / 1_000_000.0, 0.01));

        if (result.isFound()) {
            Map<String, Object> metrics = routeMetricsExact(computation.selectedEdges(), request);
            result.setMetrics(metrics);
            result.setDecision(buildDecision(result, request, metrics));
        }

        return computation;
    }

    /* =====================================================
       ROUTE METRICS + INTELLIGENT DECISION
    ===================================================== */

    private Edge findEdge(String from, String to, GraphRequest request) {

        if (request.getEdges() == null) {
            return null;
        }

        for (Edge edge : request.getEdges()) {
            if (edge.getSource().equals(from) && edge.getDestination().equals(to)) {
                return edge;
            }
            if (!request.isDirected()
                    && edge.getSource().equals(to) && edge.getDestination().equals(from)) {
                return edge;
            }
        }

        return null;
    }

    /**
     * Physical quality metrics of a chosen path:
     * end-to-end latency, bottleneck capacity and average utilization.
     */
    public Map<String, Object> routeMetrics(List<String> path, GraphRequest request) {

        List<Edge> edges = new ArrayList<>();
        for (int i = 0; path != null && i < path.size() - 1; i++) {
            Edge edge = findEdge(path.get(i), path.get(i + 1), request);
            if (edge != null) {
                edges.add(edge);
            }
        }
        return metricsFor(edges);
    }

    private Map<String, Object> routeMetricsExact(List<EdgeRef> selectedEdges, GraphRequest request) {

        List<Edge> requestEdges = request.getEdges() == null ? List.of() : request.getEdges();
        List<Edge> edges = new ArrayList<>(selectedEdges.size());
        for (EdgeRef edgeRef : selectedEdges) {
            edges.add(requestEdges.get(edgeRef.requestIndex()));
        }
        return metricsFor(edges);
    }

    private Map<String, Object> metricsFor(List<Edge> edges) {

        long latency = 0L;
        int bottleneck = Integer.MAX_VALUE;
        long utilizationSum = 0L;
        int links = 0;
        boolean high = false;
        boolean medium = false;

        for (Edge edge : edges) {
            links++;
            latency += Math.max(edge.getLatency(), 0);
            bottleneck = Math.min(bottleneck, Math.max(edge.getCapacity(), 0));
            utilizationSum = addUtilization(utilizationSum, utilizationOf(edge));

            String level = edge.getTrafficLevel() == null ? "LOW" : edge.getTrafficLevel().toUpperCase(Locale.ROOT);
            if ("HIGH".equals(level)) high = true;
            if ("MEDIUM".equals(level)) medium = true;
        }

        String traffic = high ? "HIGH" : medium ? "MEDIUM" : "LOW";

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("totalLatencyMs", latency);
        metrics.put("bottleneckCapacity", links == 0 ? 0 : bottleneck);
        metrics.put("averageCapacity", links == 0 ? 0 : Math.round(utilizationSum / (double) links));
        metrics.put("trafficLevel", traffic);
        metrics.put("linkCount", links);
        return metrics;
    }

    private int utilizationOf(Edge edge) {
        return switch (edge.getTrafficLevel() == null ? "LOW" : edge.getTrafficLevel().toUpperCase(Locale.ROOT)) {
            case "HIGH" -> 85;
            case "MEDIUM" -> 55;
            default -> 15;
        };
    }

    static long addUtilization(long currentSum, int utilization) {
        return currentSum + utilization;
    }

    /**
     * Explains WHY the route was selected — the factors evaluated by the
     * dynamic cost engine — instead of just "an algorithm found a path".
     */
    private Map<String, Object> buildDecision(RouteResult result,
                                              GraphRequest request,
                                              Map<String, Object> metrics) {

        List<String> failed = request.getFailedEdges() == null ? List.of() : request.getFailedEdges();
        boolean congestionAware = request.isUseTraffic();
        boolean failureAware = (request.getFailedNodes() != null && !request.getFailedNodes().isEmpty())
                || !failed.isEmpty()
                || (request.getEdges() != null && request.getEdges().stream().anyMatch(edge -> edge.isDisabled()));

        List<Map<String, Object>> factors = List.of(
                Map.of("name", "Distance (base link cost)", "applied", true),
                Map.of("name", "Latency weighting", "applied",
                        request.getEdges() != null && request.getEdges().stream().anyMatch(e -> e.getLatency() > 0)),
                Map.of("name", "Traffic congestion penalty", "applied", congestionAware),
                Map.of("name", "Link availability (failure bypass)", "applied", failureAware),
                Map.of("name", "Link capacity awareness", "applied",
                        request.getEdges() != null && request.getEdges().stream().anyMatch(e -> e.getCapacity() != 100))
        );

        List<String> reasons = new ArrayList<>();
        reasons.add("Lowest total cost (" + result.getCost() + ") across " + result.getHops() + " hop(s).");
        if (congestionAware) {
            reasons.add("Traffic penalties included — congested links were deprioritized.");
        }
        if (failureAware) {
            reasons.add("Failed nodes/links excluded from the search space.");
        }
        reasons.add("End-to-end latency: " + metrics.get("totalLatencyMs") + " ms.");

        Map<String, Object> decision = new LinkedHashMap<>();
        decision.put("algorithm", prettyName(result.getAlgorithm()));
        decision.put("factors", factors);
        decision.put("reasons", reasons);
        decision.put("route", String.join(" -> ", result.getPath()));
        decision.put("cost", result.getCost());
        decision.put("latencyMs", metrics.get("totalLatencyMs"));
        decision.put("capacity", metrics.get("averageCapacity") + "%");
        decision.put("traffic", metrics.get("trafficLevel"));
        return decision;
    }

    public List<RouteResult> compareAll(GraphRequest request) {

        List<RouteResult> results = new ArrayList<>();

        for (String algorithm : ALGORITHMS) {
            GraphRequest copy = copyForAlgorithm(request, algorithm);
            results.add(route(copy));
        }

        return results;
    }

    private GraphRequest copyForAlgorithm(GraphRequest source, String algorithm) {

        GraphRequest copy = new GraphRequest();
        copy.setEdges(source.getEdges());
        copy.setNodes(source.getNodes());
        copy.setSource(source.getSource());
        copy.setDestination(source.getDestination());
        copy.setDirected(source.isDirected());
        copy.setUseTraffic(source.isUseTraffic());
        copy.setFailedNodes(source.getFailedNodes());
        copy.setFailedEdges(source.getFailedEdges());
        copy.setAlgorithm(algorithm);
        return copy;
    }

    public YenResult yenKShortest(GraphRequest request, int k) {

        long start = System.nanoTime();
        YenResult response = new YenResult();
        response.setSource(request.getSource());
        response.setDestination(request.getDestination());
        response.setRequestedK(k);

        if (k < 1 || k > MAX_YEN_K) {
            response.setMessage("K must be between 1 and " + MAX_YEN_K + ".");
            return response;
        }

        Set<String> nodes = collectNodes(request);
        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            response.setMessage("Source or destination node is unavailable.");
            return response;
        }

        Map<String, List<EdgeRef>> graph = buildAdjacency(request);
        try {
            validateActiveEdgeCostRange(graph, request);
        } catch (EdgeCostRangeException ex) {
            response.setMessage(EDGE_COST_RANGE_MESSAGE);
            return response;
        }

        if (hasNegativeEdgeCost(graph, request)) {
            response.setMessage("Yen's algorithm requires non-negative edge costs.");
            return response;
        }

        List<Edge> requestEdges = request.getEdges() == null ? List.of() : request.getEdges();
        YenCandidate first;
        try {
            first = shortestYenPath(
                    graph, nodes, request.getSource(), request.getDestination(),
                    request, requestEdges, Set.of(), Set.of());
        } catch (DistanceRangeException ex) {
            response.setMessage(ROUTE_COST_RANGE_MESSAGE);
            return response;
        }

        if (first == null) {
            response.setMessage("No route available between " + request.getSource()
                    + " and " + request.getDestination() + ".");
            return response;
        }
        if (first.cost() < Integer.MIN_VALUE || first.cost() > Integer.MAX_VALUE) {
            response.setMessage(ROUTE_COST_RANGE_MESSAGE);
            return response;
        }

        List<YenCandidate> accepted = new ArrayList<>();
        Set<List<EdgeRef>> acceptedEdges = new HashSet<>();
        PriorityQueue<YenCandidate> candidates = new PriorityQueue<>(
                Comparator.comparingLong((YenCandidate candidate) -> candidate.cost())
                        .thenComparingInt((YenCandidate candidate) -> candidate.sequence()));
        List<RouteResult> paths = new ArrayList<>();
        int sequence = 0;

        accepted.add(first);
        acceptedEdges.add(first.path().edges());
        paths.add(yenRoute(request, first));
        sequence = addYenCandidates(
                first, accepted, candidates, sequence, graph, nodes, request, requestEdges);

        while (paths.size() < k && !candidates.isEmpty()) {
            YenCandidate candidate = candidates.poll();
            if (!acceptedEdges.add(candidate.path().edges())) {
                continue;
            }
            if (candidate.cost() < Integer.MIN_VALUE || candidate.cost() > Integer.MAX_VALUE) {
                continue;
            }

            accepted.add(candidate);
            paths.add(yenRoute(request, candidate));
            if (paths.size() == k) {
                break;
            }

            sequence = addYenCandidates(
                    candidate, accepted, candidates, sequence, graph, nodes, request, requestEdges);
        }

        long elapsed = System.nanoTime() - start;
        double executionTimeMs = Math.max(elapsed / 1_000_000.0, 0.01);
        paths.forEach(path -> path.setExecutionTimeMs(executionTimeMs));
        response.setFound(!paths.isEmpty());
        response.setPaths(paths);
        response.setMessage(paths.isEmpty()
                ? "No additional loop-free route was found."
                : "Found " + paths.size() + " loop-free route(s) ordered by total cost.");
        return response;
    }

    private int addYenCandidates(YenCandidate candidate,
                                 List<YenCandidate> accepted,
                                 PriorityQueue<YenCandidate> candidates,
                                 int sequence,
                                 Map<String, List<EdgeRef>> graph,
                                 Set<String> nodes,
                                 GraphRequest request,
                                 List<Edge> requestEdges) {

        for (int spurIndex = 0; spurIndex < candidate.path().nodes().size() - 1; spurIndex++) {
            List<String> rootNodes = candidate.path().nodes().subList(0, spurIndex + 1);
            List<EdgeRef> rootEdges = candidate.path().edges().subList(0, spurIndex);
            Set<String> bannedNodes = new HashSet<>(rootNodes.subList(0, spurIndex));
            Set<Integer> bannedEdges = new HashSet<>();

            for (YenCandidate prior : accepted) {
                if (prior.path().nodes().size() <= spurIndex
                        || !prior.path().nodes().subList(0, rootNodes.size()).equals(rootNodes)) {
                    continue;
                }
                bannedEdges.add(prior.path().edges().get(spurIndex).requestIndex());
            }

            long rootCost = 0L;
            try {
                for (EdgeRef edgeRef : rootEdges) {
                    rootCost = addDistance(rootCost, costOf(edgeRef.edge(), request));
                }
                YenCandidate spur = shortestYenPath(
                        graph, nodes, rootNodes.get(rootNodes.size() - 1), request.getDestination(),
                        request, requestEdges, bannedNodes, bannedEdges);
                if (spur == null) {
                    continue;
                }

                List<String> combinedNodes = new ArrayList<>(rootNodes);
                combinedNodes.addAll(spur.path().nodes().subList(1, spur.path().nodes().size()));
                List<EdgeRef> combinedEdges = new ArrayList<>(rootEdges);
                combinedEdges.addAll(spur.path().edges());
                long totalCost = addDistance(rootCost, spur.cost());
                candidates.add(new YenCandidate(
                        totalCost, sequence++, new PathSelection(combinedNodes, combinedEdges)));
            } catch (DistanceRangeException ex) {
                // An overflowing alternative cannot be represented by RouteResult.
            }
        }
        return sequence;
    }

    private YenCandidate shortestYenPath(Map<String, List<EdgeRef>> graph,
                                          Set<String> nodes,
                                          String source,
                                          String destination,
                                          GraphRequest request,
                                          List<Edge> requestEdges,
                                          Set<String> bannedNodes,
                                          Set<Integer> bannedEdges) {

        if (bannedNodes.contains(source) || bannedNodes.contains(destination)) {
            return null;
        }
        if (source.equals(destination)) {
            return new YenCandidate(0L, 0, new PathSelection(List.of(source), List.of()));
        }

        Map<String, Long> distance = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();
        Map<String, EdgeRef> previousEdges = new HashMap<>();
        Set<String> visited = new LinkedHashSet<>();
        nodes.forEach(node -> distance.put(node, Long.MAX_VALUE));
        distance.put(source, 0L);

        PriorityQueue<DistanceEntry> open = new PriorityQueue<>(
                Comparator.comparingLong(entry -> entry.distance()));
        open.add(new DistanceEntry(source, 0L));

        while (!open.isEmpty()) {
            DistanceEntry entry = open.poll();
            String current = entry.node();
            if (visited.contains(current) || entry.distance() != distance.get(current)) {
                continue;
            }
            visited.add(current);
            if (current.equals(destination)) {
                break;
            }

            for (EdgeRef edgeRef : graph.getOrDefault(current, List.of())) {
                Edge edge = edgeRef.edge();
                if (bannedNodes.contains(edge.getDestination())
                        || bannedEdges.contains(edgeRef.requestIndex())) {
                    continue;
                }
                long candidate = addDistance(distance.get(current), costOf(edge, request));
                if (candidate < distance.get(edge.getDestination())) {
                    distance.put(edge.getDestination(), candidate);
                    previous.put(edge.getDestination(), current);
                    previousEdges.put(edge.getDestination(), edgeRef);
                    open.add(new DistanceEntry(edge.getDestination(), candidate));
                }
            }
        }

        Long destinationCost = distance.get(destination);
        if (destinationCost == null || destinationCost == Long.MAX_VALUE) {
            return null;
        }
        PathSelection path = reconstructPathSafely(
                source, destination, previous, previousEdges, nodes, requestEdges);
        return path == null ? null : new YenCandidate(destinationCost, 0, path);
    }

    private RouteResult yenRoute(GraphRequest request, YenCandidate candidate) {

        RouteResult result = baseResult(request, "YEN");
        result.setFound(true);
        result.setPath(candidate.path().nodes());
        result.setCost((int) candidate.cost());
        result.setHops(Math.max(candidate.path().nodes().size() - 1, 0));
        result.setVisitedNodes(candidate.path().nodes().size());
        result.setMessage("Loop-free route found using Yen's K-shortest paths.");
        result.setMetrics(routeMetricsExact(candidate.path().edges(), request));

        Map<String, Object> decision = new LinkedHashMap<>();
        decision.put("algorithm", prettyName("YEN"));
        decision.put("route", String.join(" -> ", candidate.path().nodes()));
        decision.put("cost", result.getCost());
        decision.put("latencyMs", result.getMetrics().get("totalLatencyMs"));
        decision.put("capacity", result.getMetrics().get("averageCapacity") + "%");
        decision.put("traffic", result.getMetrics().get("trafficLevel"));
        decision.put("reasons", List.of("Loop-free path ordered by total effective cost."));
        result.setDecision(decision);
        return result;
    }

    /* =====================================================
       GRAPH HELPERS
    ===================================================== */

    private Set<String> collectNodes(GraphRequest request) {

        Set<String> all = new LinkedHashSet<>();

        if (request.getNodes() != null) {
            all.addAll(request.getNodes());
        }

        if (request.getEdges() != null) {
            for (Edge edge : request.getEdges()) {
                all.add(edge.getSource());
                all.add(edge.getDestination());
            }
        }

        if (request.getFailedNodes() != null) {
            all.removeAll(request.getFailedNodes());
        }

        return all;
    }

    private boolean edgeBlocked(Edge edge, GraphRequest request) {

        if (edge.isDisabled()) {
            return true;
        }

        List<String> failed = request.getFailedEdges();

        if (failed != null && !failed.isEmpty()) {
            String key = edge.getSource() + "->" + edge.getDestination();
            String reverse = edge.getDestination() + "->" + edge.getSource();
            if (failed.contains(key) || (!request.isDirected() && failed.contains(reverse))) {
                return true;
            }
        }

        return false;
    }

    private long exactCostOf(Edge edge, GraphRequest request) {
        return request.isUseTraffic() ? edge.effectiveCostExact() : edge.getWeight();
    }

    private int costOf(Edge edge, GraphRequest request) {
        long cost = exactCostOf(edge, request);
        if (cost < Integer.MIN_VALUE || cost > Integer.MAX_VALUE) {
            throw new EdgeCostRangeException();
        }
        return (int) cost;
    }

    private void validateActiveEdgeCostRange(
            Map<String, List<EdgeRef>> graph,
            GraphRequest request) {

        for (List<EdgeRef> edges : graph.values()) {
            for (EdgeRef edgeRef : edges) {
                costOf(edgeRef.edge(), request);
            }
        }
    }

    private static final class EdgeCostRangeException extends RuntimeException {
        private EdgeCostRangeException() {
            super(EDGE_COST_RANGE_MESSAGE);
        }
    }

    private static final class DistanceRangeException extends RuntimeException {
        private DistanceRangeException() {
            super(ROUTE_COST_RANGE_MESSAGE);
        }
    }

    record EdgeRef(int requestIndex, Edge edge, boolean reversed) {
    }

    record RouteComputation(RouteResult result, List<EdgeRef> selectedEdges) {
        RouteComputation {
            selectedEdges = List.copyOf(selectedEdges);
        }
    }

    private record PathSelection(List<String> nodes, List<EdgeRef> edges) {
        private PathSelection {
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
        }
    }

    private record YenCandidate(long cost, int sequence, PathSelection path) {
    }

    private record DistanceEntry(String node, long distance) {
    }

    private record AStarEntry(String node, long fScore) {
    }

    private static long addDistance(long current, long edgeCost) {
        try {
            return Math.addExact(current, edgeCost);
        } catch (ArithmeticException ex) {
            throw new DistanceRangeException();
        }
    }

    private static long multiplyDistance(long first, long second) {
        try {
            return Math.multiplyExact(first, second);
        } catch (ArithmeticException ex) {
            throw new DistanceRangeException();
        }
    }

    /**
     * Converts a long distance to the existing int-based animation format.
     * Finite values outside the int range are clamped for display only.
     * Under the current API, a finite -1 and the unreachable -1 marker are
     * indistinguishable.
     */
    private static int toAnimationDistance(long distance) {
        if (distance == Long.MAX_VALUE) {
            return -1;
        }
        if (distance > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (distance < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) distance;
    }

    private boolean hasNegativeEdgeCost(
            Map<String, List<EdgeRef>> graph,
            GraphRequest request) {

        return graph.values().stream()
                .flatMap(edgeList -> edgeList.stream())
                .anyMatch(edgeRef -> costOf(edgeRef.edge(), request) < 0);
    }

    private Map<String, List<EdgeRef>> buildAdjacency(GraphRequest request) {

        Map<String, List<EdgeRef>> graph = new HashMap<>();

        if (request.getEdges() == null) {
            return graph;
        }

        Set<String> alive = collectNodes(request);
        Set<String> failedEdges = new HashSet<>(
                request.getFailedEdges() == null ? List.of() : request.getFailedEdges());

        int requestIndex = 0;
        for (Edge edge : request.getEdges()) {
            int currentIndex = requestIndex++;

            if (edgeBlocked(edge, request)) {
                continue;
            }

            if (!alive.contains(edge.getSource()) || !alive.contains(edge.getDestination())) {
                continue;
            }

            graph.computeIfAbsent(edge.getSource(), k -> new ArrayList<>())
                    .add(new EdgeRef(currentIndex, edge, false));

            if (!request.isDirected()) {
                String reverseKey = edge.getDestination() + "->" + edge.getSource();
                if (!failedEdges.contains(reverseKey)) {
                    Edge reversed = new Edge(edge.getDestination(), edge.getSource(), edge.getWeight());
                    reversed.setLatency(edge.getLatency());
                    reversed.setTrafficLevel(edge.getTrafficLevel());
                    reversed.setCapacity(edge.getCapacity());
                    graph.computeIfAbsent(edge.getDestination(), k -> new ArrayList<>())
                            .add(new EdgeRef(currentIndex, reversed, true));
                }
            }
        }

        return graph;
    }

    private RouteResult baseResult(GraphRequest request, String algorithm) {

        RouteResult result = new RouteResult();
        result.setAlgorithm(algorithm);
        result.setSource(request.getSource());
        result.setDestination(request.getDestination());
        result.setPath(List.of());
        result.setAnimation(new ArrayList<>());
        result.setFound(false);
        return result;
    }

    private static RouteComputation emptyComputation(RouteResult result) {
        return new RouteComputation(result, List.of());
    }

    private RouteComputation finishLong(RouteResult result,
                                        Map<String, String> previous,
                                        Map<String, EdgeRef> previousEdges,
                                        Map<String, Long> distance,
                                        Set<String> nodes,
                                        GraphRequest request) {

        String source = result.getSource();
        String destination = result.getDestination();

        if (source != null && source.equals(destination)) {
            result.setFound(true);
            result.setPath(List.of(source));
            result.setCost(0);
            result.setHops(0);
            result.setMessage("Route found using " + prettyName(result.getAlgorithm()) + ".");
            return emptyComputation(result);
        }

        Long destinationCost = distance.get(destination);
        if (destination == null || destinationCost == null || destinationCost == Long.MAX_VALUE) {
            result.setFound(false);
            result.setMessage("No route available between " + source
                    + " and " + destination + ".");
            return emptyComputation(result);
        }

        if (destinationCost < Integer.MIN_VALUE || destinationCost > Integer.MAX_VALUE) {
            result.setFound(false);
            result.setPath(List.of());
            result.setMessage(ROUTE_COST_RANGE_MESSAGE);
            return emptyComputation(result);
        }

        List<Edge> requestEdges = request.getEdges() == null ? List.of() : request.getEdges();
        PathSelection selection = reconstructPathSafely(
                source, destination, previous, previousEdges, nodes, requestEdges);
        if (selection == null) {
            result.setFound(false);
            result.setPath(List.of());
            result.setMessage("No route available.");
            return emptyComputation(result);
        }

        result.setFound(true);
        result.setPath(selection.nodes());
        result.setCost(destinationCost.intValue());
        result.setHops(Math.max(selection.nodes().size() - 1, 0));
        result.setMessage("Route found using " + prettyName(result.getAlgorithm()) + ".");
        return new RouteComputation(result, selection.edges());
    }

    // Retained for reflective compatibility tests.
    @SuppressWarnings("unused")
    private static List<String> reconstructPathSafely(
            String source,
            String destination,
            Map<String, String> previous,
            Set<String> nodes) {

        PathSelection selection = reconstructPathSafely(
                source, destination, previous, null, nodes, List.of());
        return selection == null ? null : selection.nodes();
    }

    private static PathSelection reconstructPathSafely(
            String source,
            String destination,
            Map<String, String> previous,
            Map<String, EdgeRef> previousEdges,
            Set<String> nodes,
            List<Edge> requestEdges) {

        if (source == null || destination == null
                || !nodes.contains(source) || !nodes.contains(destination)) {
            return null;
        }

        if (source.equals(destination)) {
            return new PathSelection(List.of(source), List.of());
        }

        List<String> path = new ArrayList<>();
        List<EdgeRef> reverseEdges = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String current = destination;

        while (current != null) {
            if (!nodes.contains(current) || !seen.add(current) || path.size() >= nodes.size()) {
                return null;
            }
            path.add(current);

            String parent = previous.get(current);
            if (parent != null && previousEdges != null) {
                EdgeRef edgeRef = previousEdges.get(current);
                if (!isValidTransition(parent, current, edgeRef, requestEdges)) {
                    return null;
                }
                reverseEdges.add(edgeRef);
            }
            current = parent;
        }

        Collections.reverse(path);
        Collections.reverse(reverseEdges);
        if (path.isEmpty() || !path.get(0).equals(source)) {
            return null;
        }
        if (previousEdges != null && reverseEdges.size() != path.size() - 1) {
            return null;
        }
        return new PathSelection(path, reverseEdges);
    }

    private static boolean isValidTransition(String from,
                                              String to,
                                              EdgeRef edgeRef,
                                              List<Edge> requestEdges) {

        if (edgeRef == null || edgeRef.edge() == null
                || !Objects.equals(edgeRef.edge().getSource(), from)
                || !Objects.equals(edgeRef.edge().getDestination(), to)) {
            return false;
        }

        int requestIndex = edgeRef.requestIndex();
        if (requestIndex < 0 || requestIndex >= requestEdges.size()) {
            return false;
        }

        Edge original = requestEdges.get(requestIndex);
        if (original == null) {
            return false;
        }

        if (edgeRef.reversed()) {
            return Objects.equals(original.getDestination(), from)
                    && Objects.equals(original.getSource(), to);
        }
        return Objects.equals(original.getSource(), from)
                && Objects.equals(original.getDestination(), to);
    }

    public static String prettyName(String algorithm) {
        return switch (algorithm) {
            case "BFS" -> "Breadth-First Search";
            case "BELLMAN_FORD" -> "Bellman-Ford";
            case "A_STAR" -> "A* Search";
            case "FLOYD_WARSHALL" -> "Floyd-Warshall";
            case "YEN" -> "Yen's K-Shortest Simple Paths";
            default -> "Dijkstra's Algorithm";
        };
    }

    private RouteResult.AnimationStep stepLong(int number,
                                               String currentNode,
                                               Set<String> visited,
                                               Collection<String> frontier,
                                               List<String> relaxed,
                                               Map<String, Long> distance,
                                               String message) {

        RouteResult.AnimationStep step = new RouteResult.AnimationStep();
        step.setStepNumber(number);
        step.setCurrentNode(currentNode);
        step.setVisited(new ArrayList<>(visited));
        step.setFrontier(new ArrayList<>(frontier));
        step.setRelaxedEdges(relaxed);

        Map<String, Integer> snapshot = new LinkedHashMap<>();
        List<String> unreachable = new ArrayList<>();
        distance.forEach((k, v) -> {
            if (v == Long.MAX_VALUE) {
                unreachable.add(k);
            }
            snapshot.put(k, toAnimationDistance(v));
        });
        step.setDistances(snapshot);
        step.setUnreachableNodes(unreachable);

        step.setMessage(message);
        return step;
    }

    /* =====================================================
       DIJKSTRA (with animation trace)
    ===================================================== */

    private RouteComputation dijkstra(GraphRequest request) {

        RouteResult result = baseResult(request, "DIJKSTRA");

        Map<String, List<EdgeRef>> graph = buildAdjacency(request);
        Set<String> nodes = collectNodes(request);

        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return emptyComputation(result);
        }

        validateActiveEdgeCostRange(graph, request);

        if (hasNegativeEdgeCost(graph, request)) {
            result.setMessage(
                    "Dijkstra cannot process negative edge costs. Use Bellman-Ford instead."
            );
            return emptyComputation(result);
        }

        Map<String, Long> distance = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();
        Map<String, EdgeRef> previousEdges = new HashMap<>();
        Set<String> visited = new LinkedHashSet<>();

        nodes.forEach(node -> distance.put(node, Long.MAX_VALUE));
        distance.put(request.getSource(), 0L);

        PriorityQueue<DistanceEntry> pq = new PriorityQueue<>(
                Comparator.comparingLong(entry -> entry.distance()));
        pq.add(new DistanceEntry(request.getSource(), 0L));

        int stepNumber = 1;

        while (!pq.isEmpty()) {

            DistanceEntry entry = pq.poll();
            String current = entry.node();

            if (visited.contains(current) || entry.distance() != distance.get(current)) {
                continue;
            }

            visited.add(current);

            List<String> relaxed = new ArrayList<>();
            List<String> frontier = new ArrayList<>();

            for (EdgeRef edgeRef : graph.getOrDefault(current, List.of())) {
                Edge edge = edgeRef.edge();

                long candidate = addDistance(distance.get(current), costOf(edge, request));

                if (candidate < distance.get(edge.getDestination())) {
                    distance.put(edge.getDestination(), candidate);
                    previous.put(edge.getDestination(), current);
                    previousEdges.put(edge.getDestination(), edgeRef);
                    relaxed.add(current + "->" + edge.getDestination());
                    pq.add(new DistanceEntry(edge.getDestination(), candidate));
                }

                if (!visited.contains(edge.getDestination())) {
                    frontier.add(edge.getDestination());
                }
            }

            result.getAnimation().add(stepLong(
                    stepNumber++,
                    current,
                    visited,
                    frontier,
                    relaxed,
                    distance,
                    "Visiting " + current + " (cost " + distance.get(current) + ")."
            ));
        }

        RouteComputation finished = finishLong(
                result, previous, previousEdges, distance, nodes, request);
        finished.result().setVisitedNodes(visited.size());
        return finished;
    }

    /* =====================================================
       BFS (fewest hops)
    ===================================================== */

    private RouteComputation bfs(GraphRequest request) {

        RouteResult result = baseResult(request, "BFS");

        Map<String, List<EdgeRef>> graph = buildAdjacency(request);
        Set<String> nodes = collectNodes(request);

        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return emptyComputation(result);
        }

        validateActiveEdgeCostRange(graph, request);

        // Early return for source equals destination (preserve order of checks)
        if (request.getSource() != null && request.getSource().equals(request.getDestination())) {
            result.setFound(true);
            result.setPath(List.of(request.getSource()));
            result.setCost(0);
            result.setHops(0);
            result.setMessage("Route found using " + prettyName(result.getAlgorithm()) + ".");
            return emptyComputation(result);
        }

        Map<String, Long> distance = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();
        Map<String, EdgeRef> previousEdges = new HashMap<>();
        Set<String> visited = new LinkedHashSet<>();

        nodes.forEach(node -> distance.put(node, Long.MAX_VALUE));
        distance.put(request.getSource(), 0L);

        Queue<String> queue = new LinkedList<>();
        queue.add(request.getSource());

        int stepNumber = 1;

        while (!queue.isEmpty()) {

            String current = queue.poll();

            if (visited.contains(current)) {
                continue;
            }

            visited.add(current);

            List<String> relaxed = new ArrayList<>();
            List<String> frontier = new ArrayList<>();

            for (EdgeRef edgeRef : graph.getOrDefault(current, List.of())) {
                Edge edge = edgeRef.edge();

                if (!visited.contains(edge.getDestination())
                        && distance.get(edge.getDestination()) == Long.MAX_VALUE) {

                    long newDist = addDistance(distance.get(current), costOf(edge, request));
                    distance.put(edge.getDestination(), newDist);
                    previous.put(edge.getDestination(), current);
                    previousEdges.put(edge.getDestination(), edgeRef);
                    relaxed.add(current + "->" + edge.getDestination());
                    frontier.add(edge.getDestination());
                    queue.add(edge.getDestination());
                }
            }

            result.getAnimation().add(stepLong(
                    stepNumber++,
                    current,
                    visited,
                    frontier,
                    relaxed,
                    distance,
                    "Exploring neighbours of " + current + "."
            ));
        }

        // Use long‑distance finaliser for safe path reconstruction
        RouteComputation finished = finishLong(
                result, previous, previousEdges, distance, nodes, request);
        finished.result().setVisitedNodes(visited.size());

        return finished;
    }

    /* =====================================================
       BELLMAN-FORD
    ===================================================== */

    private RouteComputation bellmanFord(GraphRequest request) {

        RouteResult result = baseResult(request, "BELLMAN_FORD");

        Map<String, List<EdgeRef>> graph = buildAdjacency(request);
        Set<String> nodes = collectNodes(request);

        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return emptyComputation(result);
        }

        validateActiveEdgeCostRange(graph, request);

        Map<String, Long> distance = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();
        Map<String, EdgeRef> previousEdges = new HashMap<>();

        nodes.forEach(node -> distance.put(node, Long.MAX_VALUE));
        distance.put(request.getSource(), 0L);

        List<EdgeRef> allEdges = graph.values().stream().flatMap(edgeList -> edgeList.stream()).toList();

        Set<String> emptyVisited = new LinkedHashSet<>();
        int stepNumber = 1;

        for (int iteration = 0; iteration < nodes.size() - 1; iteration++) {

            boolean changed = false;
            List<String> relaxed = new ArrayList<>();

            for (EdgeRef edgeRef : allEdges) {
                Edge edge = edgeRef.edge();

                long fromCost = distance.get(edge.getSource());

                if (fromCost == Long.MAX_VALUE) {
                    continue;
                }

                long candidate = addDistance(fromCost, costOf(edge, request));

                if (candidate < distance.get(edge.getDestination())) {
                    distance.put(edge.getDestination(), candidate);
                    previous.put(edge.getDestination(), edge.getSource());
                    previousEdges.put(edge.getDestination(), edgeRef);
                    relaxed.add(edge.getSource() + "->" + edge.getDestination());
                    changed = true;
                }
            }

            result.getAnimation().add(stepLong(
                    stepNumber++,
                    null,
                    emptyVisited,
                    List.of(),
                    relaxed,
                    distance,
                    "Relaxation round " + iteration + " (" + relaxed.size() + " updates)."
            ));

            if (!changed) {
                break;
            }
        }

        for (EdgeRef edgeRef : allEdges) {
            Edge edge = edgeRef.edge();
            long fromCost = distance.get(edge.getSource());

            if (fromCost == Long.MAX_VALUE) {
                continue;
            }

            if (addDistance(fromCost, costOf(edge, request)) < distance.get(edge.getDestination())) {
                result.setMessage(NEGATIVE_CYCLE_MESSAGE);
                result.setFound(false);
                return emptyComputation(result);
            }
        }

        RouteComputation finished = finishLong(
                result, previous, previousEdges, distance, nodes, request);
        finished.result().setVisitedNodes(nodes.size());
        return finished;
    }

    /* =====================================================
       A* (admissible hop-based heuristic)
    ===================================================== */

    private RouteComputation aStar(GraphRequest request) {

        RouteResult result = baseResult(request, "A_STAR");

        Map<String, List<EdgeRef>> graph = buildAdjacency(request);
        Set<String> nodes = collectNodes(request);

        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return emptyComputation(result);
        }

        validateActiveEdgeCostRange(graph, request);

        if (hasNegativeEdgeCost(graph, request)) {
            result.setMessage(
                    "A* requires non-negative edge costs. Use Bellman-Ford for negative weights."
            );
            return emptyComputation(result);
        }

        // Heuristic: minEdgeWeight * hopDistanceToDestination (admissible)
        int minEdge = graph.values().stream()
                .flatMap(edgeList -> edgeList.stream())
                .mapToInt(edgeRef -> costOf(edgeRef.edge(), request))
                .min()
                .orElse(0);

        Map<String, Integer> hopHeuristic = hopDistanceTo(request, graph, request.getDestination());

        Map<String, Long> gScore = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();
        Map<String, EdgeRef> previousEdges = new HashMap<>();
        Set<String> visited = new LinkedHashSet<>();

        nodes.forEach(node -> gScore.put(node, Long.MAX_VALUE));
        gScore.put(request.getSource(), 0L);

        Comparator<AStarEntry> byF = Comparator.comparingLong((AStarEntry entry) -> entry.fScore())
                .thenComparing((AStarEntry entry) -> entry.node());

        PriorityQueue<AStarEntry> open = new PriorityQueue<>(byF);
        open.add(new AStarEntry(
                request.getSource(),
                fValue(request.getSource(), gScore, hopHeuristic, minEdge)
        ));

        int stepNumber = 1;

        while (!open.isEmpty()) {

            AStarEntry entry = open.poll();
            String current = entry.node();

            if (visited.contains(current)) {
                continue;
            }

            long currentF = fValue(current, gScore, hopHeuristic, minEdge);
            if (entry.fScore() != currentF) {
                continue;
            }

            visited.add(current);

            List<String> relaxed = new ArrayList<>();
            List<String> frontier = new ArrayList<>();

            for (EdgeRef edgeRef : graph.getOrDefault(current, List.of())) {
                Edge edge = edgeRef.edge();

                long candidate = addDistance(gScore.get(current), costOf(edge, request));

                if (candidate < gScore.get(edge.getDestination())) {
                    gScore.put(edge.getDestination(), candidate);
                    previous.put(edge.getDestination(), current);
                    previousEdges.put(edge.getDestination(), edgeRef);
                    relaxed.add(current + "->" + edge.getDestination());
                    open.add(new AStarEntry(
                            edge.getDestination(),
                            fValue(edge.getDestination(), gScore, hopHeuristic, minEdge)
                    ));
                }

                if (!visited.contains(edge.getDestination())) {
                    frontier.add(edge.getDestination());
                }
            }

            result.getAnimation().add(stepLong(
                    stepNumber++,
                    current,
                    visited,
                    frontier,
                    relaxed,
                    gScore,
                    "Expanding " + current + " using A* heuristic."
            ));

            if (current.equals(request.getDestination())) {
                break;
            }
        }

        RouteComputation finished = finishLong(
                result, previous, previousEdges, gScore, nodes, request);
        finished.result().setVisitedNodes(visited.size());
        return finished;
    }

    private long fValue(String node,
                        Map<String, Long> gScore,
                        Map<String, Integer> heuristic,
                        int minEdge) {

        long g = gScore.getOrDefault(node, Long.MAX_VALUE);

        if (g == Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }

        long h = heuristic.getOrDefault(node, 0);
        return addDistance(g, multiplyDistance(h, minEdge));
    }

    private Map<String, Integer> hopDistanceTo(GraphRequest request,
                                               Map<String, List<EdgeRef>> graph,
                                               String target) {

        // Reverse BFS to count hops from every node to the target
        Map<String, List<String>> reverse = new HashMap<>();

        graph.forEach((from, edgeList) ->
                edgeList.forEach(edgeRef ->
                        reverse.computeIfAbsent(edgeRef.edge().getDestination(), k -> new ArrayList<>())
                                .add(from)));

        Map<String, Integer> hops = new HashMap<>();
        Queue<String> queue = new LinkedList<>();

        hops.put(target, 0);
        queue.add(target);

        while (!queue.isEmpty()) {

            String current = queue.poll();

            for (String prev : reverse.getOrDefault(current, List.of())) {
                if (!hops.containsKey(prev)) {
                    hops.put(prev, hops.get(current) + 1);
                    queue.add(prev);
                }
            }
        }

        return hops;
    }

    /* =====================================================
       FLOYD-WARSHALL (all pairs)
    ===================================================== */

    private RouteComputation floydWarshall(GraphRequest request) {

        RouteResult result = baseResult(request, "FLOYD_WARSHALL");

        Map<String, List<EdgeRef>> graph = buildAdjacency(request);
        List<String> nodes = new ArrayList<>(collectNodes(request));

        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return emptyComputation(result);
        }

        validateActiveEdgeCostRange(graph, request);

        int n = nodes.size();
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < n; i++) {
            index.put(nodes.get(i), i);
        }

        long[][] dist = new long[n][n];
        int[][] next = new int[n][n];
        EdgeRef[][] firstEdge = new EdgeRef[n][n];

        for (long[] row : dist) {
            Arrays.fill(row, Long.MAX_VALUE);
        }
        for (int[] row : next) {
            Arrays.fill(row, -1);
        }
        for (int i = 0; i < n; i++) {
            dist[i][i] = 0L;
        }

        for (EdgeRef edgeRef : graph.values().stream().flatMap(edgeList -> edgeList.stream()).toList()) {
            Edge edge = edgeRef.edge();
            int u = index.get(edge.getSource());
            int v = index.get(edge.getDestination());
            int cost = costOf(edge, request);
            if (cost < dist[u][v]) {
                dist[u][v] = cost;
                next[u][v] = v;
                firstEdge[u][v] = edgeRef;
            }
        }

        Set<String> emptyVisited = new LinkedHashSet<>();
        int stepNumber = 1;

        for (int k = 0; k < n; k++) {
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if (dist[i][k] == Long.MAX_VALUE || dist[k][j] == Long.MAX_VALUE) {
                        continue;
                    }

                    long candidate = addDistance(dist[i][k], dist[k][j]);
                    if (candidate < dist[i][j]) {
                        dist[i][j] = candidate;
                        next[i][j] = next[i][k];
                        firstEdge[i][j] = firstEdge[i][k];
                    }
                }
            }

            Map<String, Long> distanceSnapshot = new LinkedHashMap<>();
            int s = index.get(request.getSource());
            for (int j = 0; j < n; j++) {
                distanceSnapshot.put(nodes.get(j), dist[s][j]);
            }

            result.getAnimation().add(stepLong(
                    stepNumber++,
                    nodes.get(k),
                    emptyVisited,
                    List.of(),
                    List.of(),
                    distanceSnapshot,
                    "Intermediate node: " + nodes.get(k)
            ));
        }

        int s = index.get(request.getSource());
        int t = index.get(request.getDestination());

        for (int k = 0; k < n; k++) {
            if (dist[s][k] != Long.MAX_VALUE
                    && dist[k][k] < 0
                    && dist[k][t] != Long.MAX_VALUE) {
                result.setMessage(NEGATIVE_CYCLE_MESSAGE);
                result.setFound(false);
                return emptyComputation(result);
            }
        }

        if (dist[s][t] == Long.MAX_VALUE) {
            result.setMessage("No route available between " + request.getSource()
                    + " and " + request.getDestination() + ".");
            return emptyComputation(result);
        }

        List<Edge> requestEdges = request.getEdges() == null ? List.of() : request.getEdges();
        PathSelection selection = reconstructFloydPathSafely(
                s, t, nodes, next, firstEdge, requestEdges);
        if (selection == null) {
            result.setFound(false);
            result.setPath(List.of());
            result.setMessage("No route available.");
            return emptyComputation(result);
        }

        Map<String, Long> distance = new HashMap<>();
        distance.put(request.getDestination(), dist[s][t]);

        Map<String, String> previous = new HashMap<>();
        Map<String, EdgeRef> previousEdges = new HashMap<>();
        for (int i = 0; i < selection.nodes().size() - 1; i++) {
            previous.put(selection.nodes().get(i + 1), selection.nodes().get(i));
            previousEdges.put(selection.nodes().get(i + 1), selection.edges().get(i));
        }

        RouteComputation finished = finishLong(
                result, previous, previousEdges, distance, new LinkedHashSet<>(nodes), request);
        finished.result().setVisitedNodes(n * n); // all-pairs matrix cells evaluated
        return finished;
    }

    // Retained for reflective compatibility tests.
    @SuppressWarnings("unused")
    private static List<String> reconstructFloydPathSafely(
            int source,
            int target,
            List<String> nodes,
            int[][] next) {

        PathSelection selection = reconstructFloydPathSafely(
                source, target, nodes, next, null, List.of());
        return selection == null ? null : selection.nodes();
    }

    private static PathSelection reconstructFloydPathSafely(
            int source,
            int target,
            List<String> nodes,
            int[][] next,
            EdgeRef[][] firstEdges,
            List<Edge> requestEdges) {

        int n = nodes.size();
        if (source < 0 || source >= n || target < 0 || target >= n) {
            return null;
        }

        if (source == target) {
            return new PathSelection(List.of(nodes.get(source)), List.of());
        }

        List<String> path = new ArrayList<>();
        List<EdgeRef> edges = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        int current = source;

        while (true) {
            if (current < 0 || current >= n || !seen.add(current) || path.size() >= n) {
                return null;
            }

            path.add(nodes.get(current));
            if (current == target) {
                return new PathSelection(path, edges);
            }

            int nextNode = next[current][target];
            if (nextNode < 0 || nextNode >= n) {
                return null;
            }

            if (firstEdges != null) {
                EdgeRef edgeRef = firstEdges[current][target];
                if (!isValidTransition(
                        nodes.get(current), nodes.get(nextNode), edgeRef, requestEdges)) {
                    return null;
                }
                edges.add(edgeRef);
            }
            current = nextNode;
        }
    }
}
