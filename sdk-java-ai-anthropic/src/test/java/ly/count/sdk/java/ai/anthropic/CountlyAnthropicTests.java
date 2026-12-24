package ly.count.sdk.java.ai.anthropic;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.http.HttpResponseFor;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.RawMessageStreamEvent;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * The Anthropic adapter against the real Anthropic library, with the HTTP answers of the API played by a local
 * server.
 */
public class CountlyAnthropicTests {

    private static final String INTERACTION = "[CLY]_llm_interaction";
    private static final String TOOL_USED = "[CLY]_llm_tool_used";
    private static final String PARAM = "[CLY]_llm_tool_usage_parameter";
    private static final String MESSAGE = "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-sonnet-4-5-20250929\","
        + "\"content\":[{\"type\":\"thinking\",\"thinking\":\"Look it up\",\"signature\":\"s\"},{\"type\":\"text\",\"text\":\"Let me check.\"},"
        + "{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_order\",\"input\":{\"order_id\":\"A-7\"}}],\"stop_reason\":\"tool_use\",\"stop_sequence\":null,"
        + "\"usage\":{\"input_tokens\":2000,\"output_tokens\":100,\"cache_read_input_tokens\":6000,\"cache_creation_input_tokens\":2000}}";

    private MockWebServer server;

    /**
     * Starts the local API server and the SDK at observability level 2.
     *
     * @throws IOException when the server cannot start
     */
    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
    }

    /**
     * Stops the SDK and the server.
     *
     * @throws IOException when the server cannot stop
     */
    @After
    public void tearDown() throws IOException {
        AiTestSdk.stop();
        server.shutdown();
    }

    /**
     * A message with cache tokens is priced with the cache rates; its input count holds the cache reads and writes.
     */
    @Test
    public void aMessageWithCacheTokens_isPricedWithTheCacheRates() {
        server.enqueue(json(MESSAGE));
        AnthropicClient client = CountlyAnthropic.observe(client());

        Message result = client.messages().create(params().system("Be brief").build());

        Assert.assertEquals("msg_1", result.id());
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, PARAM), AiTestSdk.keys());
        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "usage_input", 10_000L, "usage_input_fresh", 2000L, "usage_cache_read", 6000L, "usage_cache_write", 2000L,
            "cost_input", 0.006, "cost_cache_read", 0.0018, "cost_cache_write", 0.0075, "cost_output", 0.0015, "cost_total", 0.0168, "cost_cache_saved", 0.0162,
            "provider", "anthropic", "model", "claude-sonnet-4-5-20250929", "model_requested", "claude-sonnet-4-5", "finish_reason", "tool_calls",
            "config_max_tokens", 1024L, "api_host_type", "local_infra", "sdk_adapter", "anthropic", "sdk_version", CountlyAnthropic.VERSION,
            "text_input_preview", "Where is A-7?", "text_output_preview", "Let me check.", "text_reasoning_preview", "Look it up", "response_id", "msg_1");
        Assert.assertEquals(server.getHostName(), row.get("api_host"));
        Assert.assertEquals("A-7", AiTestSdk.events(PARAM).get(0).get("param_value"));
        Assert.assertEquals("toolu_1", AiTestSdk.events(TOOL_USED).get(0).get("call_id"));
    }

    /**
     * A streamed message collects its text, the input of its tool call from its pieces, and its usage.
     */
    @Test
    public void aStreamedMessage_collectsTextToolInputAndUsage() {
        server.enqueue(stream(streamEvents()));
        AnthropicClient client = CountlyAnthropic.observe(client());

        List<RawMessageStreamEvent> events;
        try (StreamResponse<RawMessageStreamEvent> stream = client.messages().createStreaming(params().maxTokens(100).build())) {
            Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());
            events = stream.stream().collect(Collectors.toList());
        }

        Assert.assertTrue(events.get(events.size() - 1).isMessageStop());
        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "status", "success", "finish_reason", "tool_calls", "usage_input", 25L, "usage_output", 15L, "text_output_preview", "Hello",
            "config_stream", true);
        Assert.assertTrue(row.containsKey("latency_ttft"));
        Map<String, Object> param = AiTestSdk.events(PARAM).get(0);
        assertFields(param, "tool_name", "lookup", "param_name", "q", "param_value", "abc");
    }

    /**
     * A call through withRawResponse() is recorded with its real usage when it is parsed.
     */
    @Test
    public void aRawResponse_isRecordedWithItsRealUsage() {
        server.enqueue(json(MESSAGE));
        AnthropicClient client = CountlyAnthropic.observe(client());

        try (HttpResponseFor<Message> raw = client.withRawResponse().messages().create(params().build())) {
            Assert.assertEquals("msg_1", raw.parse().id());
        }

        assertFields(AiTestSdk.events(INTERACTION).get(0), "status", "success", "usage_state", "reported", "usage_input", 10_000L, "usage_output", 100L);
    }

    /**
     * An overloaded answer is recorded as an error, and the library's error reaches the app.
     */
    @Test
    public void anOverloadedAnswer_isRecordedAsAnError() {
        server.enqueue(new MockResponse().setResponseCode(529).setHeader("content-type", "application/json")
            .setBody("{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}"));
        AnthropicClient client = CountlyAnthropic.observe(client());

        try {
            client.messages().create(params().build());
            Assert.fail("the library's error must reach the app");
        } catch (AnthropicServiceException expected) {
            Assert.assertEquals(529, expected.statusCode());
        }

        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "status", "error", "model", "claude-sonnet-4-5", "usage_state", "not_reported");
        Assert.assertTrue((String) row.get("error"), ((String) row.get("error")).contains("Overloaded"));
    }

    /**
     * A client is observed once, and its other services reach the library unchanged.
     */
    @Test
    public void aClientIsObservedOnce() {
        AnthropicClient client = CountlyAnthropic.observe(client());

        Assert.assertSame(client, CountlyAnthropic.observe(client));
        Assert.assertNull(CountlyAnthropic.observe((AnthropicClient) null));
        Assert.assertNotNull(client.models());
        Assert.assertEquals(server.url("/").toString().replaceAll("/$", ""), client.options().baseUrl().replaceAll("/$", ""));
    }

    /**
     * A client of the library that calls the local server.
     *
     * @return the client
     */
    private AnthropicClient client() {
        return AnthropicOkHttpClient.builder().apiKey("k").baseUrl(server.url("/").toString()).maxRetries(0).build();
    }

    /**
     * The request of the tests: one user message.
     *
     * @return the request builder
     */
    private static MessageCreateParams.Builder params() {
        return MessageCreateParams.builder().model("claude-sonnet-4-5").maxTokens(1024).addUserMessage("Where is A-7?");
    }

    /**
     * A JSON answer.
     *
     * @param body the body
     * @return the answer
     */
    private static MockResponse json(String body) {
        return new MockResponse().setHeader("content-type", "application/json").setBody(body);
    }

    /**
     * A server-sent events answer.
     *
     * @param events each event as its name and its JSON
     * @return the answer
     */
    private static MockResponse stream(List<String[]> events) {
        StringBuilder body = new StringBuilder();
        for (String[] event : events) {
            body.append("event: ").append(event[0]).append("\ndata: ").append(event[1]).append("\n\n");
        }
        return new MockResponse().setHeader("content-type", "text/event-stream").setBody(body.toString());
    }

    /**
     * The events of a streamed message with text and a tool call.
     *
     * @return the events
     */
    private static List<String[]> streamEvents() {
        return Arrays.asList(
            new String[] { "message_start", "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_2\",\"type\":\"message\",\"role\":\"assistant\","
                + "\"model\":\"claude-sonnet-4-5-20250929\",\"content\":[],\"stop_reason\":null,\"stop_sequence\":null,\"usage\":{\"input_tokens\":25,\"output_tokens\":1}}}" },
            new String[] { "content_block_start", "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}" },
            new String[] { "content_block_delta", "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hello\"}}" },
            new String[] { "content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}" },
            new String[] { "content_block_start", "{\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_2\","
                + "\"name\":\"lookup\",\"input\":{}}}" },
            new String[] { "content_block_delta", "{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"q\\\": \\\"ab\"}}" },
            new String[] { "content_block_delta", "{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"c\\\"}\"}}" },
            new String[] { "content_block_stop", "{\"type\":\"content_block_stop\",\"index\":1}" },
            new String[] { "message_delta", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\",\"stop_sequence\":null},\"usage\":{\"output_tokens\":15}}" },
            new String[] { "message_stop", "{\"type\":\"message_stop\"}" });
    }

    /**
     * Asserts some fields of a segmentation; numbers by value.
     *
     * @param row the segmentation
     * @param expected names and values, in pairs
     */
    private static void assertFields(Map<String, Object> row, Object... expected) {
        for (int i = 0; i < expected.length; i += 2) {
            String name = (String) expected[i];
            Object value = row.get(name);
            if (expected[i + 1] instanceof Number) {
                Assert.assertTrue(name + " is a number: " + value, value instanceof Number);
                Assert.assertEquals(name, ((Number) expected[i + 1]).doubleValue(), ((Number) value).doubleValue(), 1e-12);
            } else {
                Assert.assertEquals(name, expected[i + 1], value);
            }
        }
    }
}
