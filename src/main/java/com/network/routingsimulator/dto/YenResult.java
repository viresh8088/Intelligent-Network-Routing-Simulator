package com.network.routingsimulator.dto;

import java.util.List;

/**
 * Response for Yen's K-shortest simple paths endpoint.
 */
public class YenResult {

    private boolean found;
    private String algorithm = "YEN";
    private String source;
    private String destination;
    private int requestedK;
    private List<RouteResult> paths = List.of();
    private String message;

    public boolean isFound() {
        return found;
    }

    public void setFound(boolean found) {
        this.found = found;
    }

    public String getAlgorithm() {
        return algorithm;
    }

    public void setAlgorithm(String algorithm) {
        this.algorithm = algorithm;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getDestination() {
        return destination;
    }

    public void setDestination(String destination) {
        this.destination = destination;
    }

    public int getRequestedK() {
        return requestedK;
    }

    public void setRequestedK(int requestedK) {
        this.requestedK = requestedK;
    }

    public int getCount() {
        return paths.size();
    }

    public List<RouteResult> getPaths() {
        return paths;
    }

    public void setPaths(List<RouteResult> paths) {
        this.paths = paths == null ? List.of() : List.copyOf(paths);
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
