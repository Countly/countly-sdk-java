package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.http.HttpResponseFor;
import com.openai.core.http.StreamResponse;
import com.openai.errors.BadRequestException;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionStreamOptions;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseStreamEvent;
import java.io.IOException;
import java.util.ArrayList;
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
 * The OpenAI adapter against the real OpenAI library, with the HTTP answers of the API played by a local server.
 */
public class CountlyOpenAITests {

    private static final String INTERACTION = "[CLY]_llm_interaction";
    private static final String TOOL_USED = "[CLY]_llm_tool_used";
    private static final String PARAM = "[CLY]_llm_tool_usage_parameter";
    private static final String CHAT = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1761638400,\"model\":\"gpt-4o-mini-2024-07-18\","
        + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call_7Qx2\",\"type\":\"function\","
        + "\"function\":{\"name\":\"search_orders\",\"arguments\":\"{\\\"customer_id\\\":\\\"C-1042\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}],"
        + "\"usage\":{\"prompt_tokens\":1200,\"completion_tokens\":310,\"total_tokens\":1510,\"prompt_tokens_details\":{\"cached_tokens\":1024},"
        + "\"completion_tokens_details\":{\"reasoning_tokens\":0}}}";
    private static final String RESPONSE = "{\"id\":\"resp_1\",\"object\":\"response\",\"created_at\":1761638400,\"status\":\"completed\","
        + "\"model\":\"o4-mini-2025-04-16\",\"output\":[{\"type\":\"reasoning\",\"id\":\"rs_1\",\"summary\":[{\"type\":\"summary_text\",\"text\":\"Check the weather\"}]},"
        + "{\"type\":\"function_call\",\"id\":\"fc_1\",\"call_id\":\"call_9\",\"name\":\"get_weather\",\"arguments\":\"{\\\"city\\\":\\\"Berlin\\\"}\",\"status\":\"completed\"},"
        + "{\"type\":\"web_search_call\",\"id\":\"ws_1\",\"status\":\"completed\",\"action\":{\"type\":\"search\",\"query\":\"x\"}},"
        + "{\"type\":\"message\",\"id\":\"msg_1\",\"role\":\"assistant\",\"status\":\"completed\",\"content\":[{\"type\":\"output_text\",\"text\":\"Checking.\",\"annotations\":[]}]}],"
        + "\"usage\":{\"input_tokens\":50,\"input_tokens_details\":{\"cached_tokens\":0},\"output_tokens\":120,\"output_tokens_details\":{\"reasoning_tokens\":100},"
        + "\"total_tokens\":170},\"parallel_tool_calls\":true,\"tool_choice\":\"auto\",\"tools\":[]}";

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
     * A chat completion is recorded with the contract fields, and the app gets the library's answer unchanged.
     */
    @Test
    public void aChatCompletion_isRecorded_andReturnedUnchanged() {
        server.enqueue(json(CHAT));
        OpenAIClient client = CountlyOpenAI.observe(client(), "https://api.openai.com/v1");

        ChatCompletion result = client.chat().completions().create(chatParams().temperature(0.2).build());

        Assert.assertEquals("chatcmpl-1", result.id().orElse(null));
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, PARAM), AiTestSdk.keys());
        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        Assert.assertTrue(((Number) row.get("latency_total")).doubleValue() >= 0);
        Assert.assertEquals("openai", row.get("sdk_adapter"));
        Assert.assertEquals(CountlyOpenAI.VERSION, row.get("sdk_version"));
        Assert.assertNotEquals("unknown", CountlyOpenAI.VERSION);
        assertFields(row, "model", "gpt-4o-mini-2024-07-18", "model_requested", "gpt-4o-mini", "provider", "openai", "api_host_type", "vendor_direct",
            "api_host", "api.openai.com", "status", "success", "finish_reason", "tool_calls", "usage_state", "reported", "cost_priced", "priced",
            "usage_input", 1200L, "usage_input_fresh", 176L, "usage_cache_read", 1024L, "usage_output", 310L, "usage_reasoning", 0L, "usage_total", 1510L,
            "response_id", "chatcmpl-1", "config_temperature", 0.2, "tools_requested", "search_orders", "tool_request_count", 1,
            "text_input_preview", "Where is order C-1042?", "text_input_preview_state", "complete");
        Assert.assertFalse(row.containsKey("latency_ttft"));
        Assert.assertFalse(row.containsKey("config_stream"));
        Assert.assertEquals(0.000_289_2, ((Number) row.get("cost_total")).doubleValue(), 1e-12);
        Assert.assertEquals("C-1042", AiTestSdk.events(PARAM).get(0).get("param_value"));
        Assert.assertEquals("call_7Qx2", AiTestSdk.events(TOOL_USED).get(0).get("call_id"));
    }

    /**
     * A stream is recorded when it ends, with its text, its usage from the last chunk and its time to the first
     * token.
     */
    @Test
    public void aStream_isRecordedWhenItEnds() {
        server.enqueue(stream(chatStream()));
        OpenAIClient client = CountlyOpenAI.observe(client());

        List<String> texts = new ArrayList<>();
        try (StreamResponse<ChatCompletionChunk> stream = client.chat().completions()
            .createStreaming(chatParams().streamOptions(ChatCompletionStreamOptions.builder().includeUsage(true).build()).build())) {
            Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());
            stream.stream().forEach(chunk -> chunk.choices().orElse(Collections.emptyList()).stream().findFirst()
                .ifPresent(choice -> texts.add(choice.delta().flatMap(delta -> delta.content()).orElse(null))));
        }

        Assert.assertEquals(Arrays.asList("", "Hel", "lo", null), texts);
        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "status", "success", "finish_reason", "stop", "text_output_preview", "Hello", "usage_input", 20L, "usage_output", 2L,
            "config_stream", true, "api_host_type", "local_infra");
        Assert.assertTrue(((Number) row.get("latency_ttft")).doubleValue() <= ((Number) row.get("latency_total")).doubleValue());
        Assert.assertEquals(1, AiTestSdk.events(INTERACTION).size());
    }

    /**
     * A stream closed before its end is recorded as incomplete, with the text read so far and no usage.
     */
    @Test
    public void aStreamClosedEarly_isRecordedAsIncomplete() {
        server.enqueue(stream(chatStream()));
        OpenAIClient client = CountlyOpenAI.observe(client());

        try (StreamResponse<ChatCompletionChunk> stream = client.chat().completions().createStreaming(chatParams().build())) {
            stream.stream().filter(chunk -> chunk.choices().orElse(Collections.emptyList()).stream()
                .anyMatch(choice -> "Hel".equals(choice.delta().flatMap(delta -> delta.content()).orElse(null)))).findFirst();
        }

        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "status", "incomplete", "text_output_preview", "Hel", "usage_state", "not_reported");
    }

    /**
     * A failed call is recorded as an error, and the library's error reaches the app.
     */
    @Test
    public void aFailedCall_isRecorded_andTheErrorReachesTheApp() {
        server.enqueue(new MockResponse().setResponseCode(400).setHeader("content-type", "application/json")
            .setBody("{\"error\":{\"message\":\"bad model\",\"type\":\"invalid_request_error\"}}"));
        OpenAIClient client = CountlyOpenAI.observe(client());

        try {
            client.chat().completions().create(ChatCompletionCreateParams.builder().model("gpt-unknown").addUserMessage("Hi").build());
            Assert.fail("the library's error must reach the app");
        } catch (BadRequestException expected) {
            Assert.assertEquals(400, expected.statusCode());
        }

        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "status", "error", "model", "gpt-unknown", "usage_state", "not_reported");
        Assert.assertTrue((String) row.get("error"), ((String) row.get("error")).contains("bad model"));
    }

    /**
     * A response with reasoning, a function call and a hosted tool is recorded from its output.
     */
    @Test
    public void aResponseWithReasoningAndTools_isRecorded() {
        server.enqueue(json(RESPONSE));
        OpenAIClient client = CountlyOpenAI.observe(client());

        Response result = client.responses().create(ResponseCreateParams.builder().model("o4-mini").input("Weather in Berlin?").maxOutputTokens(500L).build());

        Assert.assertEquals("resp_1", result.id().orElse(null));
        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "model", "o4-mini-2025-04-16", "status", "success", "finish_reason", "tool_calls", "usage_reasoning", 100L, "config_max_tokens", 500L,
            "text_output_preview", "Checking.", "text_reasoning_preview", "Check the weather", "tools_requested", "get_weather,web_search",
            "text_input_preview", "Weather in Berlin?");
        Assert.assertFalse(row.containsKey("cost_reason"));
        List<Map<String, Object>> tools = AiTestSdk.events(TOOL_USED);
        Assert.assertEquals(Arrays.asList("get_weather", "web_search"), tools.stream().map(t -> t.get("tool_name")).collect(Collectors.toList()));
        Assert.assertEquals(Arrays.asList("function_call", "retrieval"), tools.stream().map(t -> t.get("type")).collect(Collectors.toList()));
        Assert.assertEquals(Arrays.asList("unknown", "success"), tools.stream().map(t -> t.get("status")).collect(Collectors.toList()));
    }

    /**
     * A streamed response is recorded from its final event.
     */
    @Test
    public void aStreamedResponse_isRecordedFromItsFinalEvent() {
        String incomplete = RESPONSE.replace("\"status\":\"completed\",\"model\"", "\"status\":\"incomplete\",\"incomplete_details\":{\"reason\":\"max_output_tokens\"},\"model\"");
        server.enqueue(stream(Arrays.asList(
            "event: response.created\ndata: {\"type\":\"response.created\",\"sequence_number\":0,\"response\":"
                + RESPONSE.replace("\"status\":\"completed\",\"model\"", "\"status\":\"in_progress\",\"model\"") + "}",
            "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"sequence_number\":1,\"item_id\":\"msg_1\",\"output_index\":0,"
                + "\"content_index\":0,\"delta\":\"Che\",\"logprobs\":[]}",
            "event: response.incomplete\ndata: {\"type\":\"response.incomplete\",\"sequence_number\":2,\"response\":" + incomplete + "}")));
        OpenAIClient client = CountlyOpenAI.observe(client());

        try (StreamResponse<ResponseStreamEvent> stream = client.responses().createStreaming(ResponseCreateParams.builder().model("o4-mini").input("Weather?").build())) {
            stream.stream().forEach(event -> {
            });
        }

        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "status", "incomplete", "finish_reason", "length", "usage_output", 120L, "config_stream", true);
        Assert.assertTrue(row.containsKey("latency_ttft"));
    }

    /**
     * Calls through withRawResponse() are recorded with their real usage: when the answer is parsed, and when it is
     * only closed. An app that took the body and closed it unread left the answer. The raw service can be taken from the
     * client or from any service on the way.
     */
    @Test
    public void rawResponses_areRecordedWithTheirRealUsage() {
        server.enqueue(json(CHAT));
        server.enqueue(json(CHAT));
        server.enqueue(json(CHAT));
        OpenAIClient client = CountlyOpenAI.observe(client());

        HttpResponseFor<ChatCompletion> parsed = client.withRawResponse().chat().completions().create(chatParams().build());
        Assert.assertEquals(200, parsed.statusCode());
        Assert.assertEquals("chatcmpl-1", parsed.parse().id().orElse(null));
        Assert.assertSame(parsed.parse(), parsed.parse());
        parsed.close();
        try (HttpResponseFor<ChatCompletion> closed = client.chat().completions().withRawResponse().create(chatParams().build())) {
            Assert.assertEquals(200, closed.statusCode());
        }
        try (HttpResponseFor<ChatCompletion> read = client.chat().withRawResponse().completions().create(chatParams().build())) {
            Assert.assertTrue(read.body() != null);
        }

        List<Map<String, Object>> rows = AiTestSdk.events(INTERACTION);
        Assert.assertEquals(3, rows.size());
        for (int i = 0; i < 2; i++) {
            assertFields(rows.get(i), "status", "success", "usage_state", "reported", "usage_input", 1200L, "usage_output", 310L, "model", "gpt-4o-mini-2024-07-18",
                "cost_priced", "priced", "response_id", "chatcmpl-1");
        }
        assertFields(rows.get(2), "status", "incomplete", "usage_state", "not_reported", "model", "gpt-4o-mini", "cost_priced", "no_usage");
    }

    /**
     * A raw stream is recorded when the parsed stream ends.
     */
    @Test
    public void aRawStream_isRecordedWhenItEnds() {
        server.enqueue(stream(chatStream()));
        OpenAIClient client = CountlyOpenAI.observe(client());

        try (HttpResponseFor<StreamResponse<ChatCompletionChunk>> raw = client.withRawResponse().chat().completions()
            .createStreaming(chatParams().streamOptions(ChatCompletionStreamOptions.builder().includeUsage(true).build()).build())) {
            Assert.assertSame(raw.parse(), raw.parse());
            Assert.assertEquals(5, raw.parse().stream().count());
        }

        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "status", "success", "usage_input", 20L, "text_output_preview", "Hello", "config_stream", true);
    }

    /**
     * Streamed tool calls are put together from their pieces.
     */
    @Test
    public void streamedToolCalls_arePutTogetherFromTheirPieces() {
        server.enqueue(stream(Arrays.asList(
            chunk("{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"search\",\"arguments\":\"\"}}]}", null),
            chunk("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"q\\\":\"}}]}", null),
            chunk("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"shoes\\\"}\"}}]}", null),
            chunk("{}", "\"tool_calls\""),
            "data: [DONE]")));
        OpenAIClient client = CountlyOpenAI.observe(client());

        try (StreamResponse<ChatCompletionChunk> stream = client.chat().completions().createStreaming(chatParams().build())) {
            stream.stream().forEach(chunk -> {
            });
        }

        assertFields(AiTestSdk.events(TOOL_USED).get(0), "tool_name", "search", "call_id", "call_1");
        Map<String, Object> param = AiTestSdk.events(PARAM).get(0);
        assertFields(param, "param_name", "q", "param_value", "shoes");
        Assert.assertEquals("tool_calls", AiTestSdk.events(INTERACTION).get(0).get("finish_reason"));
    }

    /**
     * A client is observed once, the other services and methods reach the library unchanged, and calls made while the
     * SDK does not run are not recorded but still work.
     */
    @Test
    public void aClientIsObservedOnce_andCallsWithoutTheSdkStillWork() {
        server.enqueue(json(CHAT));
        OpenAIClient client = CountlyOpenAI.observe(client());

        Assert.assertSame(client, CountlyOpenAI.observe(client));
        Assert.assertNull(CountlyOpenAI.observe((OpenAIClient) null));
        Assert.assertEquals(client, client);
        Assert.assertNotNull(client.models());
        Assert.assertSame(client.chat().completions().getClass(), client.withOptions(options -> {
        }).chat().completions().getClass());
        AiTestSdk.stop();

        Assert.assertEquals("chatcmpl-1", client.chat().completions().create(chatParams().build()).id().orElse(null));
        Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());
    }

    /**
     * An Azure endpoint is classified as Azure.
     */
    @Test
    public void anAzureEndpoint_isClassifiedAsAzure() {
        server.enqueue(json(CHAT));
        OpenAIClient client = CountlyOpenAI.observe(client(), "https://my-res.openai.azure.com/openai");

        client.chat().completions().create(chatParams().build());

        assertFields(AiTestSdk.events(INTERACTION).get(0), "api_host_type", "azure_openai", "api_host", "my-res.openai.azure.com");
    }

    /**
     * A client of the library that calls the local server.
     *
     * @return the client
     */
    private OpenAIClient client() {
        return OpenAIOkHttpClient.builder().apiKey("sk-test").baseUrl(server.url("/v1").toString()).maxRetries(0).build();
    }

    /**
     * The request of the chat tests: a system and a user message.
     *
     * @return the request builder
     */
    private static ChatCompletionCreateParams.Builder chatParams() {
        return ChatCompletionCreateParams.builder().model("gpt-4o-mini").addSystemMessage("Be brief").addUserMessage("Where is order C-1042?");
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
     * @param events each event, its lines without the blank line that ends it
     * @return the answer
     */
    private static MockResponse stream(List<String> events) {
        StringBuilder body = new StringBuilder();
        for (String event : events) {
            body.append(event).append("\n\n");
        }
        return new MockResponse().setHeader("content-type", "text/event-stream").setBody(body.toString());
    }

    /**
     * The chunks of a streamed chat completion, with the usage in a last chunk without choices.
     *
     * @return the events
     */
    private static List<String> chatStream() {
        return Arrays.asList(chunk("{\"role\":\"assistant\",\"content\":\"\"}", null), chunk("{\"content\":\"Hel\"}", null), chunk("{\"content\":\"lo\"}", null),
            chunk("{}", "\"stop\""),
            "data: {\"id\":\"chatcmpl-2\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-4o-mini-2024-07-18\",\"choices\":[],"
                + "\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":2,\"total_tokens\":22}}",
            "data: [DONE]");
    }

    /**
     * One chunk of a streamed chat completion.
     *
     * @param delta the JSON of the delta
     * @param finish the JSON of the finish reason, {@code null} for none
     * @return the event
     */
    private static String chunk(String delta, String finish) {
        return "data: {\"id\":\"chatcmpl-2\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-4o-mini-2024-07-18\",\"choices\":[{\"index\":0,\"delta\":"
            + delta + ",\"finish_reason\":" + (finish == null ? "null" : finish) + "}]}";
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
