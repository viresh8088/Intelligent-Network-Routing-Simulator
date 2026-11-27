package com.network.routingsimulator.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EdgeTests {

    @Test
    void lowTrafficAddsWeightAndLatency() {
        Edge edge = edge(10, 5, "LOW");

        assertEquals(15L, edge.effectiveCostExact());
        assertEquals(15, edge.effectiveCost());
    }

    @Test
    void mediumTrafficPreservesPenaltyRounding() {
        assertEquals(18L, edge(10, 5, "MEDIUM").effectiveCostExact());
        assertEquals(7L, edge(5, 0, "MEDIUM").effectiveCostExact());
    }

    @Test
    void highTrafficPreservesPenaltyRounding() {
        assertEquals(23L, edge(10, 5, "HIGH").effectiveCostExact());
        assertEquals(9L, edge(5, 0, "HIGH").effectiveCostExact());
    }

    @Test
    void negativeWeightsPreserveMathRoundSemantics() {
        assertEquals(-6L, edge(-5, 0, "MEDIUM").effectiveCostExact());
        assertEquals(-9L, edge(-5, 0, "HIGH").effectiveCostExact());
    }

    @Test
    void nullTrafficLevelUsesNoPenalty() {
        assertEquals(9L, edge(7, 2, null).effectiveCostExact());
    }

    @Test
    void exactCostSupportsPositiveOverflow() {
        Edge edge = edge(Integer.MAX_VALUE, 1, "LOW");

        assertEquals(2147483648L, edge.effectiveCostExact());
        assertThrows(ArithmeticException.class, edge::effectiveCost);
    }

    @Test
    void exactCostIncludesHighTrafficPenaltyBeyondIntRange() {
        Edge edge = edge(Integer.MAX_VALUE, 0, "HIGH");

        assertEquals(3865470565L, edge.effectiveCostExact());
        assertThrows(ArithmeticException.class, edge::effectiveCost);
    }

    @Test
    void exactCostSupportsNegativeUnderflow() {
        Edge edge = edge(Integer.MIN_VALUE, -1, "LOW");

        assertEquals(-2147483649L, edge.effectiveCostExact());
        assertThrows(ArithmeticException.class, edge::effectiveCost);
    }

    @Test
    void exactCostIncludesNegativeHighTrafficPenalty() {
        Edge edge = edge(Integer.MIN_VALUE, 0, "HIGH");

        assertEquals(-3865470566L, edge.effectiveCostExact());
        assertThrows(ArithmeticException.class, edge::effectiveCost);
    }

    @Test
    void intCompatibilityMethodAcceptsBoundaryValues() {
        assertEquals(Integer.MAX_VALUE,
                edge(Integer.MAX_VALUE - 1, 1, "LOW").effectiveCost());
        assertEquals(Integer.MIN_VALUE,
                edge(Integer.MIN_VALUE + 1, -1, "LOW").effectiveCost());
    }

    private Edge edge(int weight, int latency, String trafficLevel) {
        Edge edge = new Edge("S", "T", weight);
        edge.setLatency(latency);
        edge.setTrafficLevel(trafficLevel);
        return edge;
    }
}
