package ly.count.sdk.java.ai.openai;

import com.openai.core.http.StreamResponse;
import com.openai.errors.InternalServerException;
import com.openai.errors.SseException;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.responses.ResponseCreateParams;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What is read from a chat completion, whole or streamed.
 */
public class OpenAiChatTests {

    private FakeOpenAi api;

    /**
     * Starts the local API server and the SDK at observability level 2.
     *
     * @throws IOException when the server or the SDK can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeOpenAi();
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
     * A gateway to other providers can answer with the status 200 and put the provider's error into the body, for the answer
     * or for its choice. An empty error is none.
     */
    @Test
    public void anErrorInsideAnAnswer_isAnError() {
        String error = ",'error':{'code':502,'message':'The provider is down'}";
        complete("null", error);
        complete("[{'index':0,'message':{'role':'assistant','content':'Hel'},'finish_reason':'error'" + error + "}]", "");
        complete("[{'index':0,'message':{'role':'assistant','content':'Hello'},'finish_reason':'stop'}]", ",'error':{}");
        stream("{'content':'Hel'}", null, "", "{}", "error", error);

        Assert.assertEquals(Arrays.asList("error The provider is down not_reported", "error The provider is down error", "success null stop",
            "error The provider is down error"), FakeOpenAi.calls("status", "error", "finish_reason"));
    }

    /**
     * A stream can break with an error event, which the library throws. The record has the provider's own text, also when the
     * app reads the body itself.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void aStreamThatBreaksWithAnError_hasTheTextOfTheProvider() throws IOException {
        String[] errors = { "{'error':{'code':502,'message':'The provider is down'}}", "{'error':'The provider is down'}",
            "{'error':{'content':[{'type':'text','text':'The provider'},{'type':'image'},{'type':'text','text':'is down'}]}}", "{'error':{'code':502}}" };
        for (String error : errors) {
            api.stream(FakeOpenAi.chunk("Hel", null), FakeOpenAi.json(error));
            Assert.assertThrows(SseException.class, () -> read(api.client().chat().completions().createStreaming(FakeOpenAi.chat())));
        }
        api.stream(FakeOpenAi.chunk("Hel", null), FakeOpenAi.json(errors[0]));
        InputStream body = api.client().chat().completions().withRawResponse().createStreaming(FakeOpenAi.chat()).body();
        int read = 0;
        while (read >= 0) {
            read = body.read(new byte[4096]);
        }

        Assert.assertEquals(Arrays.asList("error The provider is down Hel", "error The provider is down Hel", "error The provider\nis down Hel",
            "error {\"code\":502} Hel", "error The provider is down Hel"), FakeOpenAi.calls("status", "error", "text_output_preview"));
    }

    /**
     * Some gateways answer with an empty model name. The call belongs to the model that was asked for then.
     */
    @Test
    public void anAnswerWithoutAModelName_belongsToTheRequestedModel() {
        String choice = "[{'index':0,'message':{'role':'assistant','content':'Hello'},'finish_reason':'stop'}]";
        complete(choice, ",'model':''");
        api.stream(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk("lo", "stop").replace("gpt-4o-mini-2024-07-18", ""));
        read(api.client().chat().completions().createStreaming(FakeOpenAi.chat()));

        Assert.assertEquals(Arrays.asList("gpt-4o-mini null", "gpt-4o-mini-2024-07-18 gpt-4o-mini"), FakeOpenAi.calls("model", "model_requested"));
    }

    /**
     * A custom tool is a tool call like a function. Its input is a text.
     */
    @Test
    public void aCustomTool_isAToolCall() {
        complete("[{'index':0,'message':{'role':'assistant','content':null,'tool_calls':["
            + "{'id':'call_1','type':'custom','custom':{'name':'run_sql','input':'SELECT 1'}},"
            + "{'id':'call_2','type':'function','function':{'name':'lookup','arguments':'{\\'id\\':\\'A-7\\'}'}},"
            + "{'id':'call_3','type':'function','function':{'name':'','arguments':'{}'}}]},'finish_reason':'tool_calls'}]", "");
        String call = "{'tool_calls':[{'index':0,";
        stream(call + "'id':'c1','type':'custom','custom':{'name':'run_sql','input':''}}]}", null, "", call + "'custom':{'input':'SELECT '}}]}", null, "",
            call + "'custom':{'input':'1'}}]}", null, "", "{}", "tool_calls", "");

        Assert.assertEquals(Arrays.asList("run_sql function_call call_1 unknown null input=SELECT 1", "lookup function_call call_2 unknown null id=A-7",
            "run_sql function_call c1 unknown null input=SELECT 1"), FakeOpenAi.tools());
    }

    /**
     * Parallel calls are put together by their IDs: some servers stream every call under index 0, others repeat the ID in every
     * piece.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void streamedCalls_arePutTogetherByTheirIds() throws IOException {
        String[][] streams = {
            { "{'index':0,'id':'a','function':{'name':'lookup','arguments':'{\\'id\\':1}'}}", "{'index':0,'id':'b','function':{'name':'lookup','arguments':'{\\'id\\':2}'}}" },
            { "{'index':0,'id':'a','function':{'name':'lookup','arguments':'{\\'id\\''}}", "{'index':1,'id':'b','function':{'name':'lookup','arguments':'{\\'id\\''}}",
                "{'index':0,'function':{'arguments':':1}'}}", "{'index':1,'function':{'arguments':':2}'}}" },
            { "{'index':0,'id':'a','function':{'name':'lookup','arguments':'{\\'id\\''}}", "{'index':0,'id':'a','function':{'arguments':':1}'}}",
                "{'id':'b','function':{'name':'lookup','arguments':'{\\'id\\''}}", "{'index':0,'id':'','function':{'arguments':':2}'}}" } };
        for (String[] pieces : streams) {
            AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
            String[] chunks = new String[3 * pieces.length + 3];
            Arrays.fill(chunks, "");
            for (int i = 0; i < pieces.length; i++) {
                chunks[3 * i] = "{'tool_calls':[" + pieces[i] + "]}";
                chunks[3 * i + 1] = null;
            }
            chunks[3 * pieces.length] = "{}";
            chunks[3 * pieces.length + 1] = "tool_calls";
            stream(chunks);

            Assert.assertEquals(Arrays.asList("lookup function_call a unknown null id=1", "lookup function_call b unknown null id=2"), FakeOpenAi.tools());
        }
    }

    /**
     * Cache writes and images are parts of the input, with their own counts.
     */
    @Test
    public void cacheWritesAndImages_arePartsOfTheInput() {
        complete("[{'index':0,'message':{'role':'assistant','content':'Hi'},'finish_reason':'stop'}]", ",'model':'gpt-5.6-terra','usage':{'prompt_tokens':100,"
            + "'completion_tokens':5,'total_tokens':105,'prompt_tokens_details':{'cached_tokens':20,'cache_write_tokens':30,'image_tokens':10}}");

        Assert.assertEquals(Collections.singletonList("100 40 20 30 10 5 105"),
            FakeOpenAi.calls("usage_input", "usage_input_fresh", "usage_cache_read", "usage_cache_write", "usage_input_image", "usage_output", "usage_total"));
        Map<String, Object> row = AiTestSdk.events(FakeOpenAi.INTERACTION).get(0);
        Assert.assertEquals(0.000239, ((Number) row.get("cost_total")).doubleValue(), 1e-12);
    }

    /**
     * Of a call that asks for several answers, only the first one is read: a later one can come first, and end first.
     */
    @Test
    public void onlyTheFirstOfSeveralChoices_isRead() {
        String tool = "'tool_calls':[{'index':0,'id':'call_1','type':'function','function':{'name':'lookup','arguments':'{}'}}]";
        complete("[{'index':1,'message':{'role':'assistant','content':'Second'," + tool + "},'finish_reason':'tool_calls'},"
            + "{'index':0,'message':{'role':'assistant','content':'First'},'finish_reason':'stop'}]", "");
        complete("[{'message':{'role':'assistant','content':'First'},'finish_reason':'stop'}]", "");
        String[] chunks = { "{'index':1,'delta':{'content':'Sec'},'finish_reason':null},{'index':0,'delta':{'content':'Fir'},'finish_reason':null}",
            "{'index':1,'delta':{'content':'ond'," + tool + "},'finish_reason':null}", "{'index':0,'delta':{'content':'st'},'finish_reason':null}",
            "{'index':1,'delta':{},'finish_reason':'tool_calls'}", "{'index':0,'delta':{},'finish_reason':'stop'}" };
        streamChoices(chunks);
        streamChoices(Arrays.copyOf(chunks, 4));

        Assert.assertEquals(Arrays.asList("success stop First", "success stop First", "success stop First", "incomplete not_reported First"),
            FakeOpenAi.calls("status", "finish_reason", "text_output_preview"));
        Assert.assertEquals(Collections.emptyList(), FakeOpenAi.tools());
    }

    /**
     * Other vendors and gateways offer the same API: the vendor in the name of the model that answered is the provider, else the
     * one in the name of the requested model, else OpenAI.
     */
    @Test
    public void theProvider_isTheVendorInTheModelName() {
        String[][] models = { { "deepseek-chat", "deepseek-chat" }, { "my-deployment", "grok-4" }, { "meta-llama/llama-3.3-70b", "served-model" },
            { "my-deployment", "served-model" } };
        for (String[] model : models) {
            api.answer(FakeOpenAi.completion("[]", ",'model':'" + model[1] + "'"));
            api.client().chat().completions().create(FakeOpenAi.chat().toBuilder().model(model[0]).build());
            api.answer(FakeOpenAi.response("completed", "[]", ",'model':'" + model[1] + "'"));
            api.client().responses().create(ResponseCreateParams.builder().model(model[0]).input("Hi").build());
        }
        api.server.enqueue(new MockResponse().setResponseCode(503).setBody("{}"));
        Assert.assertThrows(InternalServerException.class,
            () -> api.client().chat().completions().create(FakeOpenAi.chat().toBuilder().model("deepseek-chat").build()));

        Assert.assertEquals(Arrays.asList("deepseek", "deepseek", "xai", "xai", "meta", "meta", "openai", "openai", "deepseek"), FakeOpenAi.calls("provider"));
    }

    /**
     * OpenAI compatible servers add the reasoning text of a model under one of two names, or under both. It counts as the first
     * output of a stream.
     */
    @Test
    public void theReasoningTextOfACompatibleServer_isRecorded() {
        for (String fields : new String[] { "'reasoning_content':'Six times seven'", "'reasoning':'Six times seven'",
            "'reasoning_content':'Six times seven','reasoning':'Six times seven'", "'reasoning_content':'','reasoning':'Six times seven'" }) {
            complete("[{'index':0,'message':{'role':'assistant','content':'42'," + fields + "},'finish_reason':'stop'}]", "");
            stream("{" + fields + "}", null, "", "{'content':'42'}", "stop", "");
        }
        Assert.assertEquals(Collections.nCopies(8, "42 Six times seven"), FakeOpenAi.calls("text_output_preview", "text_reasoning_preview"));

        stream("{'reasoning':'Six '}", null, "", "{'reasoning':'times'}", null, "");
        stream("{'role':'assistant','reasoning':{'effort':'low'}}", null, "", "{'reasoning':''}", null, "", "{'reasoning':null}", null, "");
        Assert.assertEquals(Arrays.asList("null Six times", "null null"), FakeOpenAi.calls("text_output_preview", "text_reasoning_preview").subList(8, 10));
        List<Map<String, Object>> rows = AiTestSdk.events(FakeOpenAi.INTERACTION);
        Assert.assertTrue(rows.get(8).containsKey("latency_ttft"));
        Assert.assertFalse(rows.get(9).containsKey("latency_ttft"));
    }

    /**
     * A count that is larger than any number of tokens is left out, instead of being recorded as another number.
     */
    @Test
    public void aCountThatNoNumberCanHold_isLeftOut() {
        complete("[]", ",'usage':{'prompt_tokens':99999999999999999999,'completion_tokens':2}");

        Assert.assertEquals(Collections.singletonList("null 2 2"), FakeOpenAi.calls("usage_input", "usage_output", "usage_total"));
    }

    /**
     * Makes a chat call that gets an answer.
     *
     * @param choices the choices, with single quotes
     * @param more more fields of the answer
     */
    private void complete(String choices, String more) {
        api.answer(FakeOpenAi.completion(choices, more));
        api.client().chat().completions().create(FakeOpenAi.chat());
    }

    /**
     * Makes a streamed chat call and reads it to its end.
     *
     * @param chunks for each chunk its delta with single quotes, its finish reason or null, and more fields of its choice
     */
    private void stream(String... chunks) {
        String[] choices = new String[chunks.length / 3];
        for (int i = 0; i < choices.length; i++) {
            choices[i] = "{'index':0,'delta':" + chunks[3 * i] + ",'finish_reason':" + (chunks[3 * i + 1] == null ? "null" : "'" + chunks[3 * i + 1] + "'") + chunks[3 * i + 2] + "}";
        }
        streamChoices(choices);
    }

    /**
     * Makes a streamed chat call and reads it to its end.
     *
     * @param chunks the choices of each chunk, with single quotes
     */
    private void streamChoices(String... chunks) {
        String[] events = new String[chunks.length];
        for (int i = 0; i < events.length; i++) {
            events[i] = FakeOpenAi.json("{'id':'chatcmpl-2','object':'chat.completion.chunk','created':1,'model':'gpt-4o-mini-2024-07-18','choices':[" + chunks[i] + "]}");
        }
        api.stream(events);
        read(api.client().chat().completions().createStreaming(FakeOpenAi.chat()));
    }

    /**
     * Reads a stream to its end.
     *
     * @param stream the stream
     */
    private static void read(StreamResponse<ChatCompletionChunk> stream) {
        try (Stream<ChatCompletionChunk> chunks = stream.stream()) {
            chunks.forEach(chunk -> {
            });
        }
    }
}
