package com.jclaw.tools;

public interface SearchProvider {
    /**
     * Search for results
     * @param query Search query
     * @param count Number of results to return
     * @return Formatted search results
     */
    String search(String query, int count) throws Exception;
}
