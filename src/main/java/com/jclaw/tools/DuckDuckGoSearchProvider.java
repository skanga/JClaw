package com.jclaw.tools;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.util.HttpClientSupport;
import com.jclaw.util.OkHttpClients;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DuckDuckGoSearchProvider implements SearchProvider {
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern LINK_PATTERN = Pattern.compile("<a[^>]*class=\"[^\"]*result__a[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>");
    private static final Pattern SNIPPET_PATTERN = Pattern.compile("<a class=\"result__snippet[^\"]*\".*?>([\\s\\S]*?)</a>");
    private static final Pattern TAG_PATTERN = Pattern.compile("<[^>]+>");

    private final OkHttpClient client;

    public DuckDuckGoSearchProvider() {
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
        String url = "https://html.duckduckgo.com/html/?q=" + encodedQuery;

        Request request = new Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build();

        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                String body = HttpResponseReader.readBodyAsString(response.body());
                throw new Exception("DuckDuckGo returned " + response.code() + " " + body);
            }

            String html = HttpResponseReader.readBodyAsString(response.body());
            return extractResults(html, count, query);
        }
    }

    private String extractResults(String html, int count, String query) {
        Matcher linkMatcher = LINK_PATTERN.matcher(html);
        Matcher snippetMatcher = SNIPPET_PATTERN.matcher(html);

        List<String[]> linkMatches = new ArrayList<>();
        while (linkMatcher.find() && linkMatches.size() < count + 5) {
            linkMatches.add(new String[]{linkMatcher.group(1), linkMatcher.group(2)});
        }

        List<String> snippetMatches = new ArrayList<>();
        while (snippetMatcher.find() && snippetMatches.size() < count + 5) {
            snippetMatches.add(snippetMatcher.group(1));
        }

        if (linkMatches.isEmpty()) {
            return "No results found or extraction failed. Query: " + query;
        }

        List<String> lines = new ArrayList<>();
        lines.add("Results for: " + query + " (via DuckDuckGo)");

        int maxItems = Math.min(linkMatches.size(), count);
        for (int i = 0; i < maxItems; i++) {
            String[] match = linkMatches.get(i);
            String urlStr = match[0];
            String title = stripTags(match[1]).trim();

            // URL decoding for DuckDuckGo redirects
            if (urlStr.contains("uddg=")) {
                try {
                    String decoded = URLDecoder.decode(urlStr, StandardCharsets.UTF_8);
                    int idx = decoded.indexOf("uddg=");
                    if (idx != -1) {
                        urlStr = decoded.substring(idx + 5);
                    }
                } catch (Exception ignored) {
                }
            }

            lines.add(String.format("%d. %s", i + 1, title));
            lines.add("   " + urlStr);

            if (i < snippetMatches.size()) {
                String snippet = stripTags(snippetMatches.get(i)).trim();
                if (!snippet.isEmpty()) {
                    lines.add("   " + snippet);
                }
            }
        }

        return String.join("\n", lines);
    }

    private String stripTags(String content) {
        return TAG_PATTERN.matcher(content).replaceAll("");
    }
}
