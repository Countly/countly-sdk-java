package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.ObjectMappers;
import com.openai.core.http.StreamResponse;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Stream;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

/**
 * What the tests of the OpenAI adapter share: a local server that answers like the API, a client whose answers a test
 * holds in its hand, and the recorded calls.
 */
final class FakeOpenAi {

    static final String INTERACTION = "[CLY]_llm_interaction";
    static final String TOOL_USED = "[CLY]_llm_tool_used";
    static final String PARAM = "[CLY]_llm_tool_usage_parameter";
    static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"gpt-4o-mini-2024-07-18\","
        + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"Hello\",\"refusal\":null},\"logprobs\":null,"
        + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":2,\"total_tokens\":22}}";
    static final String RESPONSE = "{\"id\":\"resp_1\",\"object\":\"response\",\"created_at\":1,\"status\":\"completed\",\"model\":\"gpt-4o-2024-08-06\","
        + "\"output\":[{\"type\":\"message\",\"id\":\"msg_1\",\"status\":\"completed\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\","
        + "\"text\":\"Hello\",\"annotations\":[],\"logprobs\":[]}]}],\"parallel_tool_calls\":true,\"tool_choice\":\"auto\",\"tools\":[],"
        + "\"usage\":{\"input_tokens\":7,\"input_tokens_details\":{\"cached_tokens\":0},\"output_tokens\":3,\"output_tokens_details\":{\"reasoning_tokens\":0},"
        + "\"total_tokens\":10}}";
    static final String USAGE_CHUNK = "{\"id\":\"chatcmpl-2\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-4o-mini-2024-07-18\","
        + "\"choices\":[],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":2,\"total_tokens\":22}}";

    final MockWebServer server = new MockWebServer();

    /**
     * Starts the server.
     *
     * @throws IOException when it can't start
     */
    FakeOpenAi() throws IOException {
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
     * @param events the JSON of each event, or "[DONE]"
     */
    void stream(String... events) {
        server.enqueue(new MockResponse().setHeader("content-type", "text/event-stream").setBody(body(events)));
    }

    /**
     * The body of a stream.
     *
     * @param events the JSON of each event, or "[DONE]"
     * @return the server-sent events
     */
    static String body(String... events) {
        StringBuilder body = new StringBuilder();
        for (String event : events) {
            body.append("data: ").append(event).append("\n\n");
        }
        return body.toString();
    }

    /**
     * The library's own client for the server, without retries.
     *
     * @return the client
     */
    OpenAIClient library() {
        return OpenAIOkHttpClient.builder().apiKey("sk-test").baseUrl(server.url("/v1").toString()).maxRetries(0).build();
    }

    /**
     * An observed client for the server.
     *
     * @return the client
     */
    OpenAIClient client() {
        return CountlyOpenAI.observe(library());
    }

    /**
     * An observed client whose chat completions return an answer that a test makes, without a server.
     *
     * @param answer makes the answer of each call
     * @return the client
     */
    static OpenAIClient clientReturning(Supplier<Object> answer) {
        return CountlyOpenAI.observe((OpenAIClient) returning(OpenAIClient.class, answer));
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
     * The request of a chat completion.
     *
     * @return the request
     */
    static ChatCompletionCreateParams chat() {
        return ChatCompletionCreateParams.builder().model("gpt-4o-mini").addUserMessage("Hi").build();
    }

    /**
     * The JSON of a chunk of a streamed chat completion.
     *
     * @param text the text it brings, {@code null} for none
     * @param finishReason the finish reason, {@code null} for none
     * @return the JSON
     */
    static String chunk(String text, String finishReason) {
        return "{\"id\":\"chatcmpl-2\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-4o-mini-2024-07-18\",\"choices\":[{\"index\":0,\"delta\":{"
            + (text == null ? "" : "\"content\":\"" + text + "\"") + "},\"finish_reason\":" + (finishReason == null ? "null" : "\"" + finishReason + "\"") + "}]}";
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
     * The JSON of a chat completion.
     *
     * @param choices its choices, with single quotes
     * @param more more of its fields, each with a comma before it
     * @return the JSON
     */
    static String completion(String choices, String more) {
        return json("{'id':'chatcmpl-1','object':'chat.completion','created':1,'model':'gpt-4o-mini-2024-07-18','choices':" + choices + more + "}");
    }

    /**
     * The JSON of a response.
     *
     * @param status its status
     * @param output its output items, with single quotes
     * @param more more of its fields, each with a comma before it
     * @return the JSON
     */
    static String response(String status, String output, String more) {
        return json("{'id':'resp_1','object':'response','created_at':1,'status':'" + status + "','model':'gpt-4o-2024-08-06','output':" + output
            + ",'parallel_tool_calls':true,'tool_choice':'auto','tools':[]" + more + "}");
    }

    /**
     * The JSON of an event in a stream of a response.
     *
     * @param type its type
     * @param more its other fields with single quotes, each with a comma before it
     * @return the JSON
     */
    static String event(String type, String more) {
        return json("{'type':'" + type + "','sequence_number':1" + more + "}");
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
     * One recorded call in short: some fields of each, in order.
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

    /**
     * A stream of the library that a test made. A test can replace what reading and closing do.
     */
    static class Chunks implements StreamResponse<ChatCompletionChunk> {
        private final List<ChatCompletionChunk> chunks = new ArrayList<>();

        /**
         * Makes a stream.
         *
         * @param chunks the JSON of its chunks
         */
        Chunks(String... chunks) {
            for (String chunk : chunks) {
                try {
                    this.chunks.add(ObjectMappers.jsonMapper().readValue(chunk, ChatCompletionChunk.class));
                } catch (IOException e) {
                    throw new IllegalArgumentException(Arrays.toString(chunks), e);
                }
            }
        }

        /**
         * The chunks.
         *
         * @return the stream
         */
        @Override
        public Stream<ChatCompletionChunk> stream() {
            return chunks.stream();
        }

        /**
         * Closes nothing.
         */
        @Override
        public void close() {
        }
    }
}
