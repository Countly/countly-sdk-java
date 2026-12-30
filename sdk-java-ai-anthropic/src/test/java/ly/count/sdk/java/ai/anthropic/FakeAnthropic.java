package ly.count.sdk.java.ai.anthropic;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

/**
 * What the tests of the Anthropic adapter share: a local server that answers like the API, and the recorded calls.
 */
final class FakeAnthropic {

    static final String INTERACTION = "[CLY]_llm_interaction";
    static final String TOOL_USED = "[CLY]_llm_tool_used";
    static final String PARAM = "[CLY]_llm_tool_usage_parameter";

    static final String MESSAGE = "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-sonnet-4-5-20250929\","
        + "\"content\":[{\"type\":\"text\",\"text\":\"Hel}lo\",\"citations\":null}],\"stop_reason\":\"end_turn\",\"stop_sequence\":null,"
        + "\"usage\":{\"input_tokens\":20,\"output_tokens\":2}}";

    final MockWebServer server = new MockWebServer();

    /**
     * Starts the server.
     *
     * @throws IOException when it can't start
     */
    FakeAnthropic() throws IOException {
        server.start();
    }

    /**
     * Stops the server.
     *
     * @throws IOException when it can't stop
     */
    void stop() throws IOException {
        server.shutdown();
    }

    /**
     * Answers the next request with JSON.
     *
     * @param body the JSON
     */
    void answer(String body) {
        server.enqueue(new MockResponse().setHeader("content-type", "application/json").setBody(body));
    }

    /**
     * Answers the next request with server-sent events.
     *
     * @param events the JSON of each event, which names its type
     */
    void stream(String... events) {
        server.enqueue(new MockResponse().setHeader("content-type", "text/event-stream").setBody(body(events)));
    }

    /**
     * The body of a stream.
     *
     * @param events the JSON of each event, which names its type
     * @return the server-sent events
     */
    static String body(String... events) {
        StringBuilder body = new StringBuilder();
        for (String event : events) {
            String type = event.replaceFirst("^\\{\"type\":\"([a-z_]+)\".*$", "$1");
            body.append("event: ").append(type).append("\ndata: ").append(event).append("\n\n");
        }
        return body.toString();
    }

    /**
     * The library's own client for the server, without retries.
     *
     * @return the client
     */
    AnthropicClient library() {
        return AnthropicOkHttpClient.builder().apiKey("sk-test").baseUrl(server.url("/").toString()).maxRetries(0).build();
    }

    /**
     * An observed client for the server.
     *
     * @return the client
     */
    AnthropicClient client() {
        return CountlyAnthropic.observe(library());
    }

    /**
     * An observed client whose messages return an answer that a test makes, without a server.
     *
     * @param answer makes the answer of each call
     * @return the client
     */
    static AnthropicClient clientReturning(Supplier<Object> answer) {
        return CountlyAnthropic.observe((AnthropicClient) returning(AnthropicClient.class, answer));
    }

    /**
     * A client or a service of the library, down to the model call.
     *
     * @param type its interface
     * @param answer makes what the model call returns
     * @return the object
     */
    private static Object returning(Class<?> type, Supplier<Object> answer) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
            (proxy, method, args) -> method.getName().startsWith("create") ? answer.get() : returning(method.getReturnType(), answer));
    }

    /**
     * The request of a message.
     *
     * @return the request
     */
    static MessageCreateParams message() {
        return MessageCreateParams.builder().model("claude-sonnet-4-5").maxTokens(1024).addUserMessage("Hi").build();
    }

    /**
     * The events of a short streamed message, without the ones that end it.
     *
     * @param text the text of the message
     * @return the JSON of the events
     */
    static String[] started(String text) {
        return new String[] {
            "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_2\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-sonnet-4-5-20250929\",\"content\":[],"
                + "\"stop_reason\":null,\"stop_sequence\":null,\"usage\":{\"input_tokens\":20,\"output_tokens\":1}}}",
            "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}",
            "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"" + text + "\"}}",
            "{\"type\":\"content_block_stop\",\"index\":0}" };
    }

    /**
     * The events of a whole streamed message.
     *
     * @param text the text of the message
     * @return the JSON of the events
     */
    static String[] whole(String text) {
        String[] started = started(text);
        return new String[] { started[0], started[1], started[2], started[3],
            "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\",\"stop_sequence\":null},\"usage\":{\"output_tokens\":2}}",
            "{\"type\":\"message_stop\"}" };
    }

    /**
     * JSON that a test writes with single quotes.
     *
     * @param text the text
     * @return the JSON
     */
    static String json(String text) {
        return text.replace('\'', '"');
    }

    /**
     * The JSON of a whole message.
     *
     * @param content its content blocks, with single quotes
     * @param usage its token counts, with single quotes
     * @return the JSON
     */
    static String message(String content, String usage) {
        return json("{'id':'msg_1','type':'message','role':'assistant','model':'claude-sonnet-4-5-20250929','content':" + content
            + ",'stop_reason':'end_turn','stop_sequence':null,'usage':" + usage + "}");
    }

    /**
     * The recorded tool calls in short: the name, type, ID, status, error and arguments of each.
     *
     * @return the tool calls
     */
    static List<String> tools() {
        List<String> tools = new ArrayList<>();
        for (Map<String, Object> tool : AiTestSdk.events(TOOL_USED)) {
            StringBuilder call = new StringBuilder();
            for (String name : new String[] { "tool_name", "type", "call_id", "status", "error" }) {
                call.append(call.length() == 0 ? "" : " ").append(tool.get(name));
            }
            for (Map<String, Object> argument : AiTestSdk.events(PARAM)) {
                if (Objects.equals(tool.get("call_id"), argument.get("call_id"))) {
                    call.append(' ').append(argument.get("param_name")).append('=').append(argument.get("param_value"));
                }
            }
            tools.add(call.toString());
        }
        return tools;
    }

    /**
     * The recorded calls in short: some fields of each, in order.
     *
     * @param names the names of the fields
     * @return the values of each call, with a space between them
     */
    static List<String> calls(String... names) {
        return calls(AiTestSdk.events(INTERACTION), names);
    }

    /**
     * The calls that are recorded for a user in short: some fields of each, in order.
     *
     * @param deviceId the device ID of the user
     * @param names the names of the fields
     * @return the values of each call, with a space between them
     */
    static List<String> callsOf(String deviceId, String... names) {
        return calls(AiTestSdk.eventsOf(deviceId, INTERACTION), names);
    }

    /**
     * Recorded calls in short: some fields of each, in order.
     *
     * @param rows the segmentation of each call
     * @param names the names of the fields
     * @return the values of each call, with a space between them
     */
    private static List<String> calls(List<Map<String, Object>> rows, String... names) {
        List<String> calls = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            StringBuilder call = new StringBuilder();
            for (String name : names) {
                call.append(call.length() == 0 ? "" : " ").append(row.get(name));
            }
            calls.add(call.toString());
        }
        return calls;
    }
}
