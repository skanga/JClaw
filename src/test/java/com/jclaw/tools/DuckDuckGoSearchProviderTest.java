package com.jclaw.tools;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DuckDuckGoSearchProviderTest {

    @Test
    void testExtractResultsFormatsMatchesAndSkipsMissingSnippets() throws Exception {
        DuckDuckGoSearchProvider provider = new DuckDuckGoSearchProvider();
        Method extract = DuckDuckGoSearchProvider.class.getDeclaredMethod("extractResults", String.class, int.class, String.class);
        extract.setAccessible(true);

        String html = """
            <div>
              <a class=\"result__a\" href=\"https://example.com/first\" ><span>First Result</span></a>
              <a class=\"result__snippet\">First snippet</a>
              <a class=\"result__a\" href=\"https://duckduckgo.com/l/?uddg=https%3A%2F%2Fsecond.example%2Fpath\">Second</a>
              <a class=\"result__snippet\"></a>
              <a class=\"result__a\" href=\"https://ignore.me\">Third</a>
            </div>
            """;

        String rendered = (String) extract.invoke(provider, html, 2, "duck");

        assertTrue(rendered.contains("Results for: duck (via DuckDuckGo)"));
        assertTrue(rendered.contains("1. First Result"));
        assertTrue(rendered.contains("https://example.com/first"));
        assertTrue(rendered.contains("First snippet"));
        assertTrue(rendered.contains("2. Second"));
        assertTrue(rendered.contains("https://second.example/path"));
        assertFalse(rendered.contains("Third"));
    }

    @Test
    void testExtractResultsReturnsNoResultsMessageWhenLinksMissing() throws Exception {
        DuckDuckGoSearchProvider provider = new DuckDuckGoSearchProvider();
        Method extract = DuckDuckGoSearchProvider.class.getDeclaredMethod("extractResults", String.class, int.class, String.class);
        extract.setAccessible(true);

        String rendered = (String) extract.invoke(provider, "<html></html>", 3, "empty");
        assertEquals("No results found or extraction failed. Query: empty", rendered);
    }

    @Test
    void testStripTagsRemovesMarkup() throws Exception {
        DuckDuckGoSearchProvider provider = new DuckDuckGoSearchProvider();
        Method strip = DuckDuckGoSearchProvider.class.getDeclaredMethod("stripTags", String.class);
        strip.setAccessible(true);

        String stripped = (String) strip.invoke(provider, "A<b>mixed</b> <i>line</i>");
        assertEquals("Amixed line", stripped);
    }
}
