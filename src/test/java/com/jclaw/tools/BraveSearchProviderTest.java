package com.jclaw.tools;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BraveSearchProviderTest {
    @Test
    void testSearchReturnsFormattedResults() throws Exception {
        Map<String, String> headers = new HashMap<>();

        OkHttpClient client = new OkHttpClient.Builder()
            .addInterceptor(interceptorForBody(
                200,
                """
                    {
                      "web": {
                        "results": [
                          {
                            "title": "OpenAI Brave",
                            "url": "https://example.com/one",
                            "description": "Search engine"
                          },
                          {
                            "title": "Empty description",
                            "url": "https://example.com/two"
                          }
                        ]
                      }
                    }
                    """,
                headers
            ))
            .build();

        BraveSearchProvider provider = newProvider("api-key", client);
        String result = provider.search("java tips", 1);

        assertEquals(
            """
            Results for: java tips
            1. OpenAI Brave
               https://example.com/one
               Search engine
            """.stripTrailing(),
            result
        );
        assertEquals("application/json", headers.get("Accept"));
        assertEquals("api-key", headers.get("X-Subscription-Token"));
    }

    @Test
    void testSearchReturnsNoResultsMessage() throws Exception {
        OkHttpClient client = new OkHttpClient.Builder()
            .addInterceptor(interceptorForBody(
                200,
                """
                    {
                      "web": {
                        "results": []
                      }
                    }
                    """,
                null
            ))
            .build();

        BraveSearchProvider provider = newProvider("api-key", client);
        String result = provider.search("q with spaces", 3);

        assertEquals("No results for: q with spaces", result);
    }

    @Test
    void testSearchThrowsOnHttpError() throws Exception {
        OkHttpClient client = new OkHttpClient.Builder()
            .addInterceptor(interceptorForBody(500, "{}", null))
            .build();

        BraveSearchProvider provider = newProvider("api-key", client);

        Exception ex = assertThrows(Exception.class, () -> provider.search("broken", 1));
        assertTrue(ex.getMessage().contains("Brave API returned 500"));
    }

    private static BraveSearchProvider newProvider(String apiKey, OkHttpClient client) throws Exception {
        BraveSearchProvider provider = new BraveSearchProvider(apiKey);
        Field field = BraveSearchProvider.class.getDeclaredField("client");
        field.setAccessible(true);
        field.set(provider, client);
        return provider;
    }

    private static Interceptor interceptorForBody(int code, String json, Map<String, String> capturedHeaders) {
        return chain -> {
            Request request = chain.request();
            if (capturedHeaders != null) {
                capturedHeaders.put("Accept", request.header("Accept"));
                capturedHeaders.put("X-Subscription-Token", request.header("X-Subscription-Token"));
            }

            return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("stub")
                .body(ResponseBody.create(json, MediaType.parse("application/json")))
                .build();
        };
    }
}
