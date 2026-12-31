package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.UserMessage;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * The LangChain4j adapter against the real LangChain4j, its OpenAI model and its AI services, with the HTTP answers of
 * the API played by a local server.
 */
public class CountlyLangChain4jTests {

    private static final String INTERACTION = "[CLY]_llm_interaction";
    private static final String TOOL_USED = "[CLY]_llm_tool_used";
    private static final String PARAM = "[CLY]_llm_tool_usage_parameter";

    private MockWebServer server;
    private CountlyLangChain4j countly;

    /**
     * An AI service with one method.
     */
    interface Assistant {
        /**
         * Answers a message.
         *
         * @param message the message
         * @return the answer
         */
        String chat(String message);
    }

    /**
     * An AI service whose calls carry invocation parameters.
     */
    interface ParameterizedAssistant {
        /**
         * Answers a message.
         *
         * @param message the message
         * @param parameters the invocation parameters
         * @return the answer
         */
        String chat(@UserMessage String message, InvocationParameters parameters);
    }

    /**
     * The tools of the AI service tests.
     */
    static final class Tools {
        /**
         * Looks an order up.
         *
         * @param orderId the order
         * @return the state of the order
         */
        @Tool("Looks an order up")
        String lookupOrder(String orderId) {
            if ("broken".equals(orderId)) {
                throw new IllegalStateException("lookup failed");
            }
            return "shipped";
        }
    }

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
        countly = new CountlyLangChain4j(null, null, "https://api.openai.com/v1");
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
     * A model called on its own is recorded when it answers.
     */
    @Test
    public void aModelCalledOnItsOwn_isRecordedWhenItAnswers() {
        server.enqueue(json(answer("Hello there", null, "stop")));

        String text = model().chat("Hi");

        Assert.assertEquals("Hello there", text);
        Assert.assertEquals(Collections.singletonList(INTERACTION), AiTestSdk.keys());
        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "sdk_adapter", "langchain4j", "sdk_version", CountlyLangChain4j.VERSION, "model", "gpt-4o-mini-2024-07-18", "provider", "openai",
            "api_host_type", "vendor_direct", "status", "success", "finish_reason", "stop", "usage_input", 30L, "usage_output", 5L, "generation_index", 0,
            "text_input_preview", "Hi", "text_output_preview", "Hello there", "response_id", "chatcmpl-1");
        Assert.assertTrue(((Number) row.get("latency_total")).doubleValue() >= 0);
    }

    /**
     * A run with two model calls and a tool is recorded when it ends: one run ID, the generation indexes, the run's
     * duration, and the tool's outcome on the call that asked for it.
     */
    @Test
    public void aRunWithTwoModelCallsAndATool_isRecordedWhenItEnds() {
        server.enqueue(json(answer(null, "{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"lookupOrder\",\"arguments\":\"{\\\"arg0\\\":\\\"A-7\\\"}\"}}", "tool_calls")));
        server.enqueue(json(answer("It shipped.", null, "stop")));
        Assistant assistant = AiServices.builder(Assistant.class).chatModel(model()).tools(new Tools()).registerListeners(countly.aiServiceListeners()).build();

        Assert.assertEquals("It shipped.", assistant.chat("Where is A-7?"));

        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, PARAM, INTERACTION), AiTestSdk.keys());
        List<Map<String, Object>> rows = AiTestSdk.events(INTERACTION);
        Assert.assertEquals(rows.get(0).get("run_id"), rows.get(1).get("run_id"));
        assertFields(rows.get(0), "generation_index", 0, "finish_reason", "tool_calls", "tools_requested", "lookupOrder");
        assertFields(rows.get(1), "generation_index", 1, "finish_reason", "stop", "text_output_preview", "It shipped.");
        for (Map<String, Object> row : rows) {
            Assert.assertTrue(((Number) row.get("run_latency_total")).doubleValue() >= ((Number) row.get("latency_total")).doubleValue());
            Assert.assertEquals(row.get("run_id"), row.get("trace_id"));
        }
        Map<String, Object> tool = AiTestSdk.events(TOOL_USED).get(0);
        assertFields(tool, "tool_name", "lookupOrder", "call_id", "call_1", "status", "success", "prompt_id", rows.get(0).get("event_id"));
        assertFields(AiTestSdk.events(PARAM).get(0), "param_name", "arg0", "param_value", "A-7");
    }

    /**
     * A tool that fails is recorded as an error on the call that asked for it.
     */
    @Test
    public void aFailedTool_isRecordedAsAnError() {
        server.enqueue(json(answer(null, "{\"id\":\"call_2\",\"type\":\"function\",\"function\":{\"name\":\"lookupOrder\",\"arguments\":\"{\\\"arg0\\\":\\\"broken\\\"}\"}}", "tool_calls")));
        server.enqueue(json(answer("Sorry.", null, "stop")));
        Assistant assistant = AiServices.builder(Assistant.class).chatModel(model()).tools(new Tools()).registerListeners(countly.aiServiceListeners()).build();

        assistant.chat("Where is it?");

        Map<String, Object> tool = AiTestSdk.events(TOOL_USED).get(0);
        assertFields(tool, "tool_name", "lookupOrder", "status", "error");
        Assert.assertTrue((String) tool.get("error"), ((String) tool.get("error")).contains("lookup failed"));
    }

    /**
     * A model that fails is recorded as an error, and the error reaches the app.
     */
    @Test
    public void aFailedModel_isRecordedAsAnError() {
        server.enqueue(new MockResponse().setResponseCode(400).setHeader("content-type", "application/json")
            .setBody("{\"error\":{\"message\":\"bad model\",\"type\":\"invalid_request_error\"}}"));

        try {
            model().chat("Hi");
            Assert.fail("the error must reach the app");
        } catch (RuntimeException expected) {
            Assert.assertNotNull(expected.getMessage());
        }

        Map<String, Object> row = AiTestSdk.events(INTERACTION).get(0);
        assertFields(row, "status", "error", "model", "gpt-4o-mini", "usage_state", "not_reported");
    }

    /**
     * In backend mode the run's device ID and conversation come from the invocation parameters.
     *
     * @throws IOException when the SDK cannot start
     */
    @Test
    public void backendMode_readsTheDeviceIdFromTheInvocationParameters() throws IOException {
        AiTestSdk.start(Config::enableBackendMode);
        server.enqueue(json(answer("Hi user", null, "stop")));
        ParameterizedAssistant assistant = AiServices.builder(ParameterizedAssistant.class).chatModel(model()).registerListeners(countly.aiServiceListeners())
            .build();

        InvocationParameters parameters = new InvocationParameters();
        parameters.put("countly_device_id", "user-42");
        parameters.put("countly_thread_id", "thread-9");
        assistant.chat("Hello", parameters);

        Map<String, List<Map<String, Object>>> found = AiTestSdk.backendEvents();
        Assert.assertEquals(Collections.singleton("user-42"), found.keySet());
        assertFields(found.get("user-42").get(0), "thread_id", "thread-9", "sdk_adapter", "langchain4j");
    }

    /**
     * The OpenAI chat model of the tests, calling the local server, with the listener.
     *
     * @return the model
     */
    private ChatModel model() {
        return OpenAiChatModel.builder().baseUrl(server.url("/v1").toString()).apiKey("sk-test").modelName("gpt-4o-mini").maxRetries(0)
            .listeners(Collections.singletonList(countly)).build();
    }

    /**
     * A chat completion answer.
     *
     * @param content the text, {@code null} for none
     * @param toolCall the JSON of one tool call, {@code null} for none
     * @param finishReason the finish reason
     * @return the JSON
     */
    private static String answer(String content, String toolCall, String finishReason) {
        return "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"gpt-4o-mini-2024-07-18\",\"choices\":[{\"index\":0,\"message\":{"
            + "\"role\":\"assistant\",\"content\":" + (content == null ? "null" : "\"" + content + "\"")
            + (toolCall == null ? "" : ",\"tool_calls\":[" + toolCall + "]") + "},\"finish_reason\":\"" + finishReason + "\"}],"
            + "\"usage\":{\"prompt_tokens\":30,\"completion_tokens\":5,\"total_tokens\":35}}";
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
