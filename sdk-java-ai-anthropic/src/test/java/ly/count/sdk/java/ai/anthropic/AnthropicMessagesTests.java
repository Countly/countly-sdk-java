package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.SseException;
import com.anthropic.models.messages.RawMessageStreamEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What is read from a message, whole or streamed.
 */
public class AnthropicMessagesTests {

    private FakeAnthropic api;

    /**
     * Starts the local API server and the SDK at observability level 2.
     *
     * @throws IOException when the server or the SDK can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeAnthropic();
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
    }

    /**
     * Stops the SDK and the server.
     *
     * @throws IOException when the server can't stop
     */
    @After
    public void tearDown() throws IOException {
        AiTestSdk.stop();
        api.stop();
    }

    /**
     * A stream can break with an error event, which the library throws. The record has the provider's own text.
     */
    @Test
    public void aStreamThatBreaksWithAnError_hasTheTextOfTheProvider() {
        String[] started = FakeAnthropic.started("Hel");
        api.stream(started[0], started[1], started[2], FakeAnthropic.json("{'type':'error','error':{'type':'overloaded_error','message':'Overloaded'}}"));

        Assert.assertThrows(SseException.class, () -> read(api.client().messages().createStreaming(FakeAnthropic.message())));

        Assert.assertEquals(Collections.singletonList("error Overloaded Hel"), FakeAnthropic.calls("status", "error", "text_output_preview"));
    }

    /**
     * Other vendors and gateways offer the same API: the vendor in the name of the model that answered is the provider, else the
     * one in the name of the requested model, else Anthropic.
     */
    @Test
    public void theProvider_isTheVendorInTheModelName() {
        String[][] models = { { "deepseek-chat", "deepseek-chat" }, { "my-deployment", "grok-4" }, { "meta-llama/llama-3.3-70b", "served-model" },
            { "my-deployment", "served-model" } };
        for (String[] model : models) {
            api.answer(FakeAnthropic.MESSAGE.replace("claude-sonnet-4-5-20250929", model[1]));
            api.client().messages().create(FakeAnthropic.message().toBuilder().model(model[0]).build());
        }

        Assert.assertEquals(Arrays.asList("deepseek", "xai", "meta", "anthropic"), FakeAnthropic.calls("provider"));
    }

    /**
     * The output count at the start of a stream is a placeholder. A stream that is left before the real one came has no output
     * count, and a server that reports no input count gets none made up.
     */
    @Test
    public void countsThatTheAnswerDoesNotState_areLeftOut() {
        api.stream(FakeAnthropic.started("Hel"));
        read(api.client().messages().createStreaming(FakeAnthropic.message()));
        String[] whole = FakeAnthropic.whole("Hello");
        whole[0] = whole[0].replace("\"input_tokens\":20,", "");
        api.stream(whole);
        read(api.client().messages().createStreaming(FakeAnthropic.message()));
        api.answer(FakeAnthropic.message("[]", "{'cache_read_input_tokens':5,'output_tokens':2}"));
        api.client().messages().create(FakeAnthropic.message());

        Assert.assertEquals(Arrays.asList("20 null 20 priced", "null 2 2 no_usage", "null 2 2 no_usage"),
            FakeAnthropic.calls("usage_input", "usage_output", "usage_total", "cost_priced"));
    }

    /**
     * The thinking tokens are the reasoning part of the output, whole or streamed.
     */
    @Test
    public void thinkingTokens_areTheReasoningPartOfTheOutput() {
        String output = "'output_tokens':100,'output_tokens_details':{'thinking_tokens':60}}";
        api.answer(FakeAnthropic.message("[]", "{'input_tokens':20," + output));
        api.client().messages().create(FakeAnthropic.message());
        String[] whole = FakeAnthropic.whole("Hello");
        whole[4] = whole[4].replace("{\"output_tokens\":2}", FakeAnthropic.json("{" + output));
        api.stream(whole);
        read(api.client().messages().createStreaming(FakeAnthropic.message()));

        Assert.assertEquals(Collections.nCopies(2, "20 100 40 60 120"),
            FakeAnthropic.calls("usage_input", "usage_output", "usage_output_text", "usage_reasoning", "usage_total"));
    }

    /**
     * The tools that run on the server are tool calls with the outcome that the same answer has for them, whole or streamed. An
     * outcome without its call adds none.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void toolsThatRanOnTheServer_areToolCallsWithTheirOutcome() throws IOException {
        String[] blocks = { use("tool_use", "get_order", "t1"), use("server_tool_use", "web_search", "t2"), result("web_search", "t2", "[]"),
            use("server_tool_use", "web_fetch", "t3"), result("web_fetch", "t3", "{'type':'web_fetch_tool_result_error','error_code':'url_not_accessible'}"),
            use("server_tool_use", "tool_search_tool_bm25", "t4"),
            result("tool_search", "t4", "{'type':'tool_search_tool_result_error','error_code':'unavailable','error_message':'The index is down'}"),
            use("server_tool_use", "bash_code_execution", "t5"),
            result("bash_code_execution", "t5", "{'type':'bash_code_execution_result','stdout':'1','stderr':'','return_code':0,'content':[]}"),
            use("mcp_tool_use", "crm_lookup", "t6"), result("mcp", "t6", "[{'type':'text','text':'no order'}],'is_error':true"),
            use("mcp_tool_use", "crm_update", "t7"), result("mcp", "t7", "[{'type':'text','text':'done'}],'is_error':false"),
            use("server_tool_use", "web_search", "t8"), result("web_search", "t9", "[]"), use("server_tool_use", "not_known_yet", "t10") };
        List<String> expected = Arrays.asList("get_order function_call t1 unknown null q=get_order", "web_search retrieval t2 success null q=web_search",
            "web_fetch retrieval t3 error url_not_accessible q=web_fetch", "tool_search_tool_bm25 retrieval t4 error The index is down q=tool_search_tool_bm25",
            "bash_code_execution code_interpreter t5 success null q=bash_code_execution", "crm_lookup mcp_tool_call t6 error no order q=crm_lookup",
            "crm_update mcp_tool_call t7 success null q=crm_update", "web_search retrieval t8 unknown null q=web_search", "not_known_yet retrieval t10 unknown null q=not_known_yet");

        api.answer(FakeAnthropic.message("[" + String.join(",", blocks) + "]", "{}"));
        api.client().messages().create(FakeAnthropic.message());
        Assert.assertEquals(expected, FakeAnthropic.tools());

        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        api.stream(streamed(blocks));
        read(api.client().messages().createStreaming(FakeAnthropic.message()));
        Assert.assertEquals(expected, FakeAnthropic.tools());
    }

    /**
     * A paused turn has no outcome yet, and the answer that brings it later adds no second row.
     */
    @Test
    public void aPausedTurn_hasNoOutcomeYet() {
        for (String block : new String[] { use("server_tool_use", "web_search", "t1"), result("web_search", "t1", "[]") }) {
            api.answer(FakeAnthropic.message("[" + block + "]", "{}"));
            api.client().messages().create(FakeAnthropic.message());
        }

        Assert.assertEquals(Collections.singletonList("web_search retrieval t1 unknown null q=web_search"), FakeAnthropic.tools());
    }

    /**
     * The JSON of a tool call.
     *
     * @param type the type of the block
     * @param name the name of the tool
     * @param id the ID of the call
     * @return the JSON with single quotes
     */
    private static String use(String type, String name, String id) {
        return "{'type':'" + type + "','id':'" + id + "','name':'" + name + "'" + ("mcp_tool_use".equals(type) ? ",'server_name':'crm'" : "") + ",'input':{'q':'" + name + "'}}";
    }

    /**
     * The JSON of the outcome of a tool that ran on the server.
     *
     * @param tool the kind of the tool
     * @param id the ID of its call
     * @param content its content, and more fields after it
     * @return the JSON with single quotes
     */
    private static String result(String tool, String id, String content) {
        return "{'type':'" + tool + "_tool_result','tool_use_id':'" + id + "','content':" + content + "}";
    }

    /**
     * The events of a streamed message: the input of a tool comes in two pieces after its block.
     *
     * @param blocks the content blocks, with single quotes
     * @return the JSON of the events
     */
    private static String[] streamed(String... blocks) {
        String[] whole = FakeAnthropic.whole("");
        List<String> events = new ArrayList<>(Collections.singletonList(whole[0]));
        for (int i = 0; i < blocks.length; i++) {
            String[] parts = blocks[i].split("(?<='input':)");
            String input = parts.length == 1 ? "" : parts[1].substring(0, parts[1].length() - 1);
            events.add("{'type':'content_block_start','index':" + i + ",'content_block':" + (parts.length == 1 ? blocks[i] : parts[0] + "{}}") + "}");
            for (String piece : parts.length == 1 ? new String[0] : new String[] { input.substring(0, 4), input.substring(4) }) {
                events.add("{'type':'content_block_delta','index':" + i + ",'delta':{'type':'input_json_delta','partial_json':'" + piece.replace("'", "\\'") + "'}}");
            }
            events.add("{'type':'content_block_stop','index':" + i + "}");
        }
        events.addAll(Arrays.asList(whole[4], whole[5]));
        return events.stream().map(FakeAnthropic::json).toArray(String[]::new);
    }

    /**
     * Reads a stream to its end.
     *
     * @param stream the stream
     */
    private static void read(StreamResponse<RawMessageStreamEvent> stream) {
        try (Stream<RawMessageStreamEvent> events = stream.stream()) {
            events.forEach(event -> {
            });
        }
    }
}
