package com.network.routingsimulator.service;

import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.dto.RouteResult;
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

    /* =====================================================
       PUBLIC API
    ===================================================== */

    public RouteResult route(GraphRequest request) {

        String algorithm = request.getAlgorithm() == null
                ? "DIJKSTRA"
                : request.getAlgorithm().toUpperCase();

        long start = System.nanoTime();
        RouteResult result;
        try {
            result = switch (algorithm) {
                case "BFS" -> bfs(request);
                case "BELLMAN_FORD" -> bellmanFord(request);
                case "A_STAR" -> aStar(request);
                case "FLOYD_WARSHALL" -> floydWarshall(request);
                default -> dijkstra(request);
            };
        } catch (EdgeCostRangeException ex) {
            result = baseResult(request, algorithm);
            result.setMessage(EDGE_COST_RANGE_MESSAGE);
        } catch (DistanceRangeException ex) {
            result = baseResult(request, algorithm);
            result.setMessage(ROUTE_COST_RANGE_MESSAGE);
        }
        long elapsed = System.nanoTime() - start;

        result.setExecutionTimeMs(Math.max(elapsed / 1_000_000.0, 0.01));

        if (result.isFound()) {
            Map<String, Object> metrics = routeMetrics(result.getPath(), request);
            result.setMetrics(metrics);
            result.setDecision(buildDecision(result, request, metrics));
        }

        return result;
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

        int latency = 0;
        int bottleneck = Integer.MAX_VALUE;
        int utilizationSum = 0;
        int links = 0;
        boolean high = false;
        boolean medium = false;

        for (int i = 0; path != null && i < path.size() - 1; i++) {

            Edge edge = findEdge(path.get(i), path.get(i + 1), request);

            if (edge == null) {
                continue;
            }

            links++;
            latency += Math.max(edge.getLatency(), 0);
            bottleneck = Math.min(bottleneck, Math.max(edge.getCapacity(), 0));
            utilizationSum += utilizationOf(edge);

            String level = edge.getTrafficLevel() == null ? "LOW" : edge.getTrafficLevel().toUpperCase();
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
        return switch (edge.getTrafficLevel() == null ? "LOW" : edge.getTrafficLevel().toUpperCase()) {
            case "HIGH" -> 85;
            case "MEDIUM" -> 55;
            default -> 15;
        };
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
                || (request.getEdges() != null && request.getEdges().stream().anyMatch(Edge::isDisabled));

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
            Map<String, List<Edge>> graph,
            GraphRequest request) {

        for (List<Edge> edges : graph.values()) {
            for (Edge edge : edges) {
                costOf(edge, request);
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
            Map<String, List<Edge>> graph,
            GraphRequest request) {

        return graph.values().stream()
                .flatMap(List::stream)
                .anyMatch(edge -> costOf(edge, request) < 0);
    }

    private Map<String, List<Edge>> buildAdjacency(GraphRequest request) {

        Map<String, List<Edge>> graph = new HashMap<>();

        if (request.getEdges() == null) {
            return graph;
        }

        Set<String> alive = collectNodes(request);
        Set<String> failedEdges = new HashSet<>(
                request.getFailedEdges() == null ? List.of() : request.getFailedEdges());

        for (Edge edge : request.getEdges()) {

            if (edgeBlocked(edge, request)) {
                continue;
            }

            if (!alive.contains(edge.getSource()) || !alive.contains(edge.getDestination())) {
                continue;
            }

            graph.computeIfAbsent(edge.getSource(), k -> new ArrayList<>()).add(edge);

            if (!request.isDirected()) {
                String reverseKey = edge.getDestination() + "->" + edge.getSource();
                if (!failedEdges.contains(reverseKey)) {
                    Edge reversed = new Edge(edge.getDestination(), edge.getSource(), edge.getWeight());
                    reversed.setLatency(edge.getLatency());
                    reversed.setTrafficLevel(edge.getTrafficLevel());
                    reversed.setCapacity(edge.getCapacity());
                    graph.computeIfAbsent(edge.getDestination(), k -> new ArrayList<>()).add(reversed);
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

    private RouteResult finish(RouteResult result,
                               Map<String, String> previous,
                               Map<String, Integer> distance,
                               Set<String> nodes) {

        String destination = result.getDestination();

        if (destination == null || !distance.containsKey(destination)
                || distance.get(destination) == null
                || distance.get(destination) >= Integer.MAX_VALUE) {
            result.setFound(false);
            result.setMessage("No route available between " + result.getSource()
                    + " and " + result.getDestination() + ".");
            return result;
        }

        List<String> path = new ArrayList<>();
        String current = destination;

        while (current != null) {
            path.add(current);
            current = previous.get(current);
        }

        Collections.reverse(path);

        if (path.isEmpty() || !path.get(0).equals(result.getSource())) {
            result.setFound(false);
            result.setMessage("No route available.");
            return result;
        }

        result.setFound(true);
        result.setPath(path);
        result.setCost(distance.get(destination));
        result.setHops(Math.max(path.size() - 1, 0));
        result.setMessage("Route found using " + prettyName(result.getAlgorithm()) + ".");
        return result;
    }

    private RouteResult finishLong(RouteResult result,
                                   Map<String, String> previous,
                                   Map<String, Long> distance,
                                   Set<String> nodes) {

        String source = result.getSource();
        String destination = result.getDestination();

        if (source != null && source.equals(destination)) {
            result.setFound(true);
            result.setPath(List.of(source));
            result.setCost(0);
            result.setHops(0);
            result.setMessage("Route found using " + prettyName(result.getAlgorithm()) + ".");
            return result;
        }

        Long destinationCost = distance.get(destination);
        if (destination == null || destinationCost == null || destinationCost == Long.MAX_VALUE) {
            result.setFound(false);
            result.setMessage("No route available between " + source
                    + " and " + destination + ".");
            return result;
        }

        if (destinationCost < Integer.MIN_VALUE || destinationCost > Integer.MAX_VALUE) {
            result.setFound(false);
            result.setPath(List.of());
            result.setMessage(ROUTE_COST_RANGE_MESSAGE);
            return result;
        }

        List<String> path = reconstructPathSafely(source, destination, previous, nodes);
        if (path == null) {
            result.setFound(false);
            result.setPath(List.of());
            result.setMessage("No route available.");
            return result;
        }

        result.setFound(true);
        result.setPath(path);
        result.setCost(destinationCost.intValue());
        result.setHops(Math.max(path.size() - 1, 0));
        result.setMessage("Route found using " + prettyName(result.getAlgorithm()) + ".");
        return result;
    }

    private static List<String> reconstructPathSafely(
            String source,
            String destination,
            Map<String, String> previous,
            Set<String> nodes) {

        if (source == null || destination == null
                || !nodes.contains(source) || !nodes.contains(destination)) {
            return null;
        }

        if (source.equals(destination)) {
            return List.of(source);
        }

        List<String> path = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String current = destination;

        while (current != null) {
            if (!nodes.contains(current) || !seen.add(current) || path.size() >= nodes.size()) {
                return null;
            }
            path.add(current);
            current = previous.get(current);
        }

        Collections.reverse(path);
        if (path.isEmpty() || !path.get(0).equals(source)) {
            return null;
        }
        return path;
    }

    public static String prettyName(String algorithm) {
        return switch (algorithm) {
            case "BFS" -> "Breadth-First Search";
            case "BELLMAN_FORD" -> "Bellman-Ford";
            case "A_STAR" -> "A* Search";
            case "FLOYD_WARSHALL" -> "Floyd-Warshall";
            default -> "Dijkstra's Algorithm";
        };
    }

    private RouteResult.AnimationStep step(int number,
                                           String currentNode,
                                           Set<String> visited,
                                           Collection<String> frontier,
                                           List<String> relaxed,
                                           Map<String, Integer> distance,
                                           String message) {

        RouteResult.AnimationStep step = new RouteResult.AnimationStep();
        step.setStepNumber(number);
        step.setCurrentNode(currentNode);
        step.setVisited(new ArrayList<>(visited));
        step.setFrontier(new ArrayList<>(frontier));
        step.setRelaxedEdges(relaxed);

        Map<String, Integer> snapshot = new LinkedHashMap<>();
        distance.forEach((k, v) -> snapshot.put(k, v >= Integer.MAX_VALUE ? -1 : v));
        step.setDistances(snapshot);

        step.setMessage(message);
        return step;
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
        distance.forEach((k, v) -> snapshot.put(k, toAnimationDistance(v)));
        step.setDistances(snapshot);

        step.setMessage(message);
        return step;
    }

    /* =====================================================
       DIJKSTRA (with animation trace)
    ===================================================== */

    private RouteResult dijkstra(GraphRequest request) {

        RouteResult result = baseResult(request, "DIJKSTRA");

        Map<String, List<Edge>> graph = buildAdjacency(request);
        Set<String> nodes = collectNodes(request);
+        // Ensure source and destination are present even if request.setNodes omitted them
+        if (request.getSource() != null) {
+            nodes.add(request.getSource());
+        }
+        if (request.getDestination() != null) {
+            nodes.add(request.getDestination());
+        }


        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return result;
        }

        validateActiveEdgeCostRange(graph, request);

        if (hasNegativeEdgeCost(graph, request)) {
            result.setMessage(
                    "Dijkstra cannot process negative edge costs. Use Bellman-Ford instead."
            );
            return result;
        }

        Map<String, Long> distance = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();
        Set<String> visited = new LinkedHashSet<>();

        nodes.forEach(node -> distance.put(node, Long.MAX_VALUE));
        distance.put(request.getSource(), 0L);

        PriorityQueue<DistanceEntry> pq = new PriorityQueue<>(
                Comparator.comparingLong(DistanceEntry::distance));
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

            for (Edge edge : graph.getOrDefault(current, List.of())) {

                long candidate = addDistance(distance.get(current), costOf(edge, request));

                if (candidate < distance.get(edge.getDestination())) {
                    distance.put(edge.getDestination(), candidate);
                    previous.put(edge.getDestination(), current);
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

        RouteResult finished = finishLong(result, previous, distance, nodes);
        finished.setVisitedNodes(visited.size());
        return finished;
    }

    /* =====================================================
       BFS (fewest hops)
    ===================================================== */

    private RouteResult bfs(GraphRequest request) {

        RouteResult result = baseResult(request, "BFS");

        Map<String, List<Edge>> graph = buildAdjacency(request);
        Set<String> nodes = collectNodes(request);
+        // Ensure source and destination are present even if request.setNodes omitted them
+        if (request.getSource() != null) {
+            nodes.add(request.getSource());
+        }
+        if (request.getDestination() != null) {
+            nodes.add(request.getDestination());
+        }


        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return result;
        }

        validateActiveEdgeCostRange(graph, request);

        // Early return for source equals destination (preserve order of checks)
        if (request.getSource() != null && request.getSource().equals(request.getDestination())) {
            result.setFound(true);
            result.setPath(List.of(request.getSource()));
            result.setCost(0);
            result.setHops(0);
            result.setMessage("Route found using " + prettyName(result.getAlgorithm()) + ".");
            return result;
        }

        Map<String, Long> distance = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();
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

            for (Edge edge : graph.getOrDefault(current, List.of())) {

                if (!visited.contains(edge.getDestination())
                        && distance.get(edge.getDestination()) == Long.MAX_VALUE) {

                    long newDist = addDistance(distance.get(current), costOf(edge, request));
                    distance.put(edge.getDestination(), newDist);
                    previous.put(edge.getDestination(), current);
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
        RouteResult finished = finishLong(result, previous, distance, nodes);
        finished.setVisitedNodes(visited.size());

        return finished;
    }

    private int pathCost(List<String> path,
                         Map<String, List<Edge>> graph,
                         GraphRequest request) {

        int total = 0;

        for (int i = 0; i < path.size() - 1; i++) {

            final String from = path.get(i);
            final String to = path.get(i + 1);

            Optional<Edge> match = graph.getOrDefault(from, List.of()).stream()
                    .filter(e -> e.getDestination().equals(to))
                    .findFirst();

            total += match.map(edge -> costOf(edge, request)).orElse(0);
        }

        return total;
    }

    /* =====================================================
       BELLMAN-FORD
    ===================================================== */

    private RouteResult bellmanFord(GraphRequest request) {

        RouteResult result = baseResult(request, "BELLMAN_FORD");

        Map<String, List<Edge>> graph = buildAdjacency(request);
        Set<String> nodes = collectNodes(request);
+        // Ensure source and destination are present even if request.setNodes omitted them
+        if (request.getSource() != null) {
+            nodes.add(request.getSource());
+        }
+        if (request.getDestination() != null) {
+            nodes.add(request.getDestination());
+        }


        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return result;
        }

        validateActiveEdgeCostRange(graph, request);

        Map<String, Long> distance = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();

        nodes.forEach(node -> distance.put(node, Long.MAX_VALUE));
        distance.put(request.getSource(), 0L);

        List<Edge> allEdges = graph.values().stream().flatMap(List::stream).toList();

        Set<String> emptyVisited = new LinkedHashSet<>();
        int stepNumber = 1;

        for (int iteration = 0; iteration < nodes.size() - 1; iteration++) {

            boolean changed = false;
            List<String> relaxed = new ArrayList<>();

            for (Edge edge : allEdges) {

                long fromCost = distance.get(edge.getSource());

                if (fromCost == Long.MAX_VALUE) {
                    continue;
                }

                long candidate = addDistance(fromCost, costOf(edge, request));

                if (candidate < distance.get(edge.getDestination())) {
                    distance.put(edge.getDestination(), candidate);
                    previous.put(edge.getDestination(), edge.getSource());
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

        for (Edge edge : allEdges) {
            long fromCost = distance.get(edge.getSource());

            if (fromCost == Long.MAX_VALUE) {
                continue;
            }

            if (addDistance(fromCost, costOf(edge, request)) < distance.get(edge.getDestination())) {
                result.setMessage(NEGATIVE_CYCLE_MESSAGE);
                result.setFound(false);
                return result;
            }
        }

        RouteResult finished = finishLong(result, previous, distance, nodes);
        finished.setVisitedNodes(nodes.size());
        return finished;
    }

    /* =====================================================
       A* (admissible hop-based heuristic)
    ===================================================== */

    private RouteResult aStar(GraphRequest request) {

        RouteResult result = baseResult(request, "A_STAR");

        Map<String, List<Edge>> graph = buildAdjacency(request);
        Set<String> nodes = collectNodes(request);
+        // Ensure source and destination are present even if request.setNodes omitted them
+        if (request.getSource() != null) {
+            nodes.add(request.getSource());
+        }
+        if (request.getDestination() != null) {
+            nodes.add(request.getDestination());
+        }


        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return result;
        }

        validateActiveEdgeCostRange(graph, request);

        if (hasNegativeEdgeCost(graph, request)) {
            result.setMessage(
                    "A* requires non-negative edge costs. Use Bellman-Ford for negative weights."
            );
            return result;
        }

        // Heuristic: minEdgeWeight * hopDistanceToDestination (admissible)
        int minEdge = graph.values().stream()
                .flatMap(List::stream)
                .mapToInt(e -> costOf(e, request))
                .min()
                .orElse(0);

        Map<String, Integer> hopHeuristic = hopDistanceTo(request, graph, request.getDestination());

        Map<String, Long> gScore = new LinkedHashMap<>();
        Map<String, String> previous = new HashMap<>();
        Set<String> visited = new LinkedHashSet<>();

        nodes.forEach(node -> gScore.put(node, Long.MAX_VALUE));
        gScore.put(request.getSource(), 0L);

        Comparator<AStarEntry> byF = Comparator.comparingLong(AStarEntry::fScore)
                .thenComparing(AStarEntry::node);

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

            for (Edge edge : graph.getOrDefault(current, List.of())) {

                long candidate = addDistance(gScore.get(current), costOf(edge, request));

                if (candidate < gScore.get(edge.getDestination())) {
                    gScore.put(edge.getDestination(), candidate);
                    previous.put(edge.getDestination(), current);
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

        RouteResult finished = finishLong(result, previous, gScore, nodes);
        finished.setVisitedNodes(visited.size());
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
                                               Map<String, List<Edge>> graph,
                                               String target) {

        // Reverse BFS to count hops from every node to the target
        Map<String, List<String>> reverse = new HashMap<>();

        graph.forEach((from, edgeList) ->
                edgeList.forEach(edge ->
                        reverse.computeIfAbsent(edge.getDestination(), k -> new ArrayList<>())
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

    private RouteResult floydWarshall(GraphRequest request) {

        RouteResult result = baseResult(request, "FLOYD_WARSHALL");

        Map<String, List<Edge>> graph = buildAdjacency(request);
        List<String> nodes = new ArrayList<>(collectNodes(request));

        if (!nodes.contains(request.getSource()) || !nodes.contains(request.getDestination())) {
            result.setMessage("Source or destination node is unavailable.");
            return result;
        }

        validateActiveEdgeCostRange(graph, request);

        int n = nodes.size();
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < n; i++) {
            index.put(nodes.get(i), i);
        }

        long[][] dist = new long[n][n];
        int[][] next = new int[n][n];

        for (long[] row : dist) {
            Arrays.fill(row, Long.MAX_VALUE);
        }
        for (int[] row : next) {
            Arrays.fill(row, -1);
        }
        for (int i = 0; i < n; i++) {
            dist[i][i] = 0L;
        }

        for (Edge edge : graph.values().stream().flatMap(List::stream).toList()) {
            int u = index.get(edge.getSource());
            int v = index.get(edge.getDestination());
            int cost = costOf(edge, request);
            if (cost < dist[u][v]) {
                dist[u][v] = cost;
                next[u][v] = v;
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
                return result;
            }
        }

        if (dist[s][t] == Long.MAX_VALUE) {
            result.setMessage("No route available between " + request.getSource()
                    + " and " + request.getDestination() + ".");
            return result;
        }

        List<String> path = reconstructFloydPathSafely(s, t, nodes, next);
        if (path == null) {
            result.setFound(false);
            result.setPath(List.of());
            result.setMessage("No route available.");
            return result;
        }

        Map<String, Long> distance = new HashMap<>();
        distance.put(request.getDestination(), dist[s][t]);

        Map<String, String> previous = new HashMap<>();
        for (int i = 0; i < path.size() - 1; i++) {
            previous.put(path.get(i + 1), path.get(i));
        }

        RouteResult finished = finishLong(result, previous, distance, new LinkedHashSet<>(nodes));
        finished.setVisitedNodes(n * n); // all-pairs matrix cells evaluated
        return finished;
    }

    private static List<String> reconstructFloydPathSafely(
            int source,
            int target,
            List<String> nodes,
            int[][] next) {

        int n = nodes.size();
        if (source < 0 || source >= n || target < 0 || target >= n) {
            return null;
        }

        if (source == target) {
            return List.of(nodes.get(source));
        }

        List<String> path = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        int current = source;

        while (true) {
            if (current < 0 || current >= n || !seen.add(current) || path.size() >= n) {
                return null;
            }

            path.add(nodes.get(current));
            if (current == target) {
                return path;
            }
            current = next[current][target];
        }
    }
}
