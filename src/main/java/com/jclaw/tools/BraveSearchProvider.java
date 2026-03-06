package com.jclaw.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.util.HttpClientSupport;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.OkHttpClients;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class BraveSearchProvider implements SearchProvider {
    private static final String API_URL = "https://api.search.brave.com/res/v1/web/search";
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private final String apiKey;
    private final OkHttpClient client;

    public BraveSearchProvider(String apiKey) {
        this.apiKey = apiKey;
        this.client = HttpClientSupport.applyResponseLimits(
            OkHttpClients.pooledBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS),
            HttpResponseReader.DEFAULT_MAX_BYTES,
            null,
            null,
            null
        ).build();
    }

    @Override
    public String search(String query, int count) throws Exception {
        String encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8);
        String url = String.format("%s?q=%s&count=%d", API_URL, encodedQuery, count);

        Request request = new Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-Subscription-Token", apiKey)
            .build();

        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                String body = HttpResponseReader.readBodyAsString(response.body());
                throw new Exception("Brave API returned " + response.code() + " " + body);
            }

            String body = HttpResponseReader.readBodyAsString(response.body());
            JsonNode root = MAPPER.readTree(body);
            JsonNode results = root.path("web").path("results");

            if (results.isEmpty()) {
                return "No results for: " + query;
            }

            List<String> lines = new ArrayList<>();
            lines.add("Results for: " + query);

            int resultCount = Math.min(results.size(), count);
            for (int i = 0; i < resultCount; i++) {
                JsonNode item = results.get(i);
                String title = item.path("title").asText();
                String itemUrl = item.path("url").asText();
                String description = item.path("description").asText();

                lines.add(String.format("%d. %s", i + 1, title));
                lines.add("   " + itemUrl);
                if (!description.isEmpty()) {
                    lines.add("   " + description);
                }
            }

            return String.join("\n", lines);
        }
    }
}
