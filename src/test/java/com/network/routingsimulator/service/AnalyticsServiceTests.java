package com.network.routingsimulator.service;

import com.network.routingsimulator.dto.GraphRequest;
import com.network.routingsimulator.model.Edge;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalyticsServiceTests {

    private final AnalyticsService analyticsService = new AnalyticsService();

    @Test
    void averageEffectiveCostUsesLongForPositiveOverflow() {
        GraphRequest request = request(true,
                edge("S", "T", Integer.MAX_VALUE, 1, "LOW"));

        Map<String, Object> result = analyticsService.analyze(request);

        assertEquals(2147483648.0, result.get("averageEffectiveCost"));
    }

    @Test
    void averageEffectiveCostUsesLongForNegativeUnderflow() {
        GraphRequest request = request(true,
                edge("S", "T", Integer.MIN_VALUE, -1, "LOW"));

        Map<String, Object> result = analyticsService.analyze(request);

        assertEquals(-2147483649.0, result.get("averageEffectiveCost"));
    }

    @Test
    void averageEffectiveCostIncludesTrafficPenalties() {
        GraphRequest request = request(true,
                edge("S", "A", 10, 5, "MEDIUM"),
                edge("A", "T", 10, 5, "HIGH"));

        Map<String, Object> result = analyticsService.analyze(request);

        assertEquals(20.5, result.get("averageEffectiveCost"));
    }

    @Test
    void averageEffectiveCostAveragesMixedLargeValues() {
        GraphRequest request = request(true,
                edge("S", "A", Integer.MAX_VALUE, 1, "LOW"),
                edge("A", "T", Integer.MIN_VALUE, -1, "LOW"));

        Map<String, Object> result = analyticsService.analyze(request);

        assertEquals(-0.5, result.get("averageEffectiveCost"));
    }

    @Test
    void averageEffectiveCostUsesRawWeightWhenTrafficIsDisabled() {
        GraphRequest request = request(false,
                edge("S", "T", 10, 100, "HIGH"));

        Map<String, Object> result = analyticsService.analyze(request);

        assertEquals(10.0, result.get("averageEffectiveCost"));
    }

    @Test
    void computeDirectedDensityLargeNodeCountIsPositive() {
        double density = AnalyticsService.computeDirectedDensity(1, 46342);

        assertTrue(density > 0.0);
        assertTrue(density < 1.0);
    }

    private GraphRequest request(boolean useTraffic, Edge... edges) {
        GraphRequest request = new GraphRequest();
        request.setUseTraffic(useTraffic);
        request.setEdges(List.of(edges));
        return request;
    }

    private Edge edge(String source, String destination, int weight, int latency, String trafficLevel) {
        Edge edge = new Edge(source, destination, weight);
        edge.setLatency(latency);
        edge.setTrafficLevel(trafficLevel);
        return edge;
    }
}
