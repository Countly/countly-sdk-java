package ly.count.sdk.java.ai.openai;

import com.openai.core.http.StreamResponse;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseStreamEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What is read from a response of the Responses API, whole or streamed.
 */
public class OpenAiResponsesTests {

    private static final ResponseCreateParams REQUEST = ResponseCreateParams.builder().model("gpt-4o").input("Hi").build();
    private static final String CREATED = FakeOpenAi.event("response.created", ",'response':" + FakeOpenAi.response("in_progress", "[]", ""));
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
     * An error event is the error of the call. The failed response that can follow it is still read, and its own text wins.
     */
    @Test
    public void anErrorEvent_isTheErrorOfTheCall() {
        String error = FakeOpenAi.event("error", ",'code':'server_error','message':'The server had an error','param':null");
        String usage = ",'usage':{'input_tokens':7,'output_tokens':3,'total_tokens':10}";
        stream(CREATED, error);
        stream(CREATED, error, FakeOpenAi.event("response.failed", ",'response':" + FakeOpenAi.response("failed", "[]", ",'error':null" + usage)));
        stream(CREATED, error, FakeOpenAi.event("response.failed",
            ",'response':" + FakeOpenAi.response("failed", "[]", ",'error':{'code':'server_error','message':'It broke'}" + usage)));

        Assert.assertEquals(Arrays.asList("error The server had an error null", "error The server had an error 10", "error It broke 10"),
            FakeOpenAi.calls("status", "error", "usage_total"));
    }

    /**
     * The error of a tool that ran on the server is a text or an object with a message or with content.
     */
    @Test
    public void theErrorOfAServerTool_isReadFromATextOrAnObject() {
        String mcp = "{'type':'mcp_call','id':'mcp_1','name':'crm_lookup','server_label':'crm','arguments':'{}','error':";
        respond("[" + mcp + "'timeout'}," + mcp + "{'type':'protocol_error','code':-32601,'message':'no such tool'}}," + mcp
            + "{'type':'mcp_tool_execution_error','content':[{'type':'text','text':'no order'},{'type':'image'},{'type':'text','text':'try A-7'}]}}," + mcp
            + "{'type':'mcp_tool_execution_error','content':'no order'}}," + mcp + "{'type':'http_error'}},"
            + "{'type':'image_generation_call','id':'ig_1','status':'failed','error':{'code':'moderation_blocked','message':'The image was blocked'}}]");

        Assert.assertEquals(Arrays.asList("crm_lookup mcp_tool_call mcp_1 error timeout", "crm_lookup mcp_tool_call mcp_1 error no such tool",
            "crm_lookup mcp_tool_call mcp_1 error no order\ntry A-7", "crm_lookup mcp_tool_call mcp_1 error no order",
            "crm_lookup mcp_tool_call mcp_1 error {\"type\":\"http_error\"}", "image_generation function_call ig_1 error The image was blocked"), FakeOpenAi.tools());
    }

    /**
     * Every item that is a call is a tool call of the response, the calls that a later version of the API adds too.
     */
    @Test
    public void everyCallItem_isAToolCall() {
        String ids = "'id':'i1','call_id':'call_1',";
        respond("[{'type':'function_call_output','id':'o1','call_id':'call_0','output':'done','status':'completed'},"
            + "{'type':'mcp_approval_request','id':'a1','name':'delete','server_label':'crm','arguments':'{}'},"
            + "{" + ids + "'type':'computer_call','action':{'type':'click','x':1,'y':2}},"
            + "{" + ids + "'type':'computer_call','action':{'type':'move'},'actions':[{'type':'move'},{'type':'wait'}]},"
            + "{" + ids + "'type':'local_shell_call','action':{'type':'exec','command':['ls','-l']}},"
            + "{" + ids + "'type':'shell_call','action':{'commands':['ls']}},"
            + "{" + ids + "'type':'apply_patch_call','operation':{'type':'delete_file','path':'a.txt'}},"
            + "{" + ids + "'type':'tool_search_call','arguments':{'query':'crm'},'execution':'server'},"
            + "{" + ids + "'type':'clock_call'},{" + ids + "'type':'not_known_yet_call'},"
            + "{" + ids + "'type':'custom_tool_call','name':'run_sql','input':'SELECT 1'},{" + ids + "'type':'function_call','name':'','arguments':'{}'}]");

        List<String> names = new ArrayList<>();
        for (Map<String, Object> tool : AiTestSdk.events(FakeOpenAi.TOOL_USED)) {
            names.add(tool.get("tool_name") + " " + tool.get("type") + " " + tool.get("call_id") + " " + tool.get("status"));
        }
        List<String> arguments = new ArrayList<>();
        for (Map<String, Object> argument : AiTestSdk.events(FakeOpenAi.PARAM)) {
            arguments.add(argument.get("tool_name") + " " + argument.get("param_name") + "=" + argument.get("param_value"));
        }
        String same = " function_call call_1 unknown";
        Assert.assertEquals(Arrays.asList("computer" + same, "computer" + same, "shell" + same, "shell" + same, "apply_patch" + same, "tool_search" + same,
            "clock" + same, "not_known_yet" + same, "run_sql" + same), names);
        Collections.sort(arguments);
        Assert.assertEquals(Arrays.asList("apply_patch path=a.txt", "apply_patch type=delete_file", "computer input=[{\"type\":\"move\"},{\"type\":\"wait\"}]",
            "computer type=click", "computer x=1", "computer y=2", "run_sql input=SELECT 1", "shell command=[\"ls\",\"-l\"]", "shell commands=[\"ls\"]", "shell type=exec",
            "tool_search query=crm"), arguments);
    }

    /**
     * An MCP call has a status only in newer answers. Without one it is over, because the answer came after it.
     */
    @Test
    public void anMcpCall_hasTheOutcomeThatItsStatusStates() {
        String mcp = "{'type':'mcp_call','id':'mcp_1','name':'crm_lookup','server_label':'crm','arguments':'{}'";
        respond("[" + mcp + "}," + mcp + ",'status':'completed'}," + mcp + ",'status':'failed'}," + mcp + ",'status':'incomplete'}," + mcp + ",'status':'calling'}]");

        String same = "crm_lookup mcp_tool_call mcp_1 ";
        Assert.assertEquals(Arrays.asList(same + "success null", same + "success null", same + "error null", same + "error null", same + "unknown null"), FakeOpenAi.tools());
    }

    /**
     * A response stops for tool calls only when the app has to act: to run a call whose result is not in the same answer, or to
     * approve one. Everything else ran on the server.
     */
    @Test
    public void toolCallsAreTheFinishReason_onlyWhenTheAppHasToAct() {
        String function = "{'type':'function_call','call_id':'call_1','name':'lookup','arguments':'{}'}";
        String search = "{'type':'tool_search_call','call_id':'call_1','arguments':{'query':'crm'}";
        String[] act = { function, "{'type':'custom_tool_call','call_id':'call_1','name':'run_sql','input':'SELECT 1'}",
            "{'type':'computer_call','call_id':'call_1','action':{'type':'wait'}}", "{'type':'local_shell_call','call_id':'call_1','action':{'type':'exec','command':['ls']}}",
            "{'type':'shell_call','call_id':'call_1','action':{'commands':['ls']}}", "{'type':'apply_patch_call','call_id':'call_1','operation':{'type':'delete_file','path':'a'}}",
            search + ",'execution':'client'}", "{'type':'mcp_approval_request','id':'a1','name':'delete','server_label':'crm','arguments':'{}'}",
            function + ",{'type':'function_call_output','call_id':'call_2','output':'found'}",
            "{'type':'function_call','name':'lookup','arguments':'{}'},{'type':'function_call_output','output':'found'}" };
        String[] stop = { search + ",'execution':'server'}", "{'type':'clock_call','call_id':'call_1'}",
            "{'type':'web_search_call','id':'w1','status':'completed','action':{'type':'search','query':'x'}}",
            "{'type':'mcp_call','id':'m1','name':'lookup','server_label':'crm','arguments':'{}'}", function + ",{'type':'function_call_output','call_id':'call_1','output':'found'}",
            "{'type':'shell_call','call_id':'call_1','action':{'commands':['ls']}},{'type':'shell_call_output','call_id':'call_1','output':[]}", "" };
        for (String output : act) {
            respond("[" + output + "]");
        }
        for (String output : stop) {
            respond("[" + output + "]");
        }

        List<String> expected = new ArrayList<>(Collections.nCopies(act.length, "tool_calls"));
        expected.addAll(Collections.nCopies(stop.length, "stop"));
        Assert.assertEquals(expected, FakeOpenAi.calls("finish_reason"));
    }

    /**
     * The cache writes of a response are a part of its input.
     */
    @Test
    public void cacheWrites_areAPartOfTheInput() {
        api.answer(FakeOpenAi.response("completed", "[]", ",'model':'gpt-5.6-terra','usage':{'input_tokens':100,"
            + "'input_tokens_details':{'cached_tokens':20,'cache_write_tokens':30},'output_tokens':5,'output_tokens_details':{'reasoning_tokens':0},'total_tokens':105}"));
        api.client().responses().create(REQUEST);

        Assert.assertEquals(Collections.singletonList("100 50 20 30 5 0 105"),
            FakeOpenAi.calls("usage_input", "usage_input_fresh", "usage_cache_read", "usage_cache_write", "usage_output", "usage_reasoning", "usage_total"));
        Map<String, Object> row = AiTestSdk.events(FakeOpenAi.INTERACTION).get(0);
        Assert.assertEquals(0.000239, ((Number) row.get("cost_total")).doubleValue(), 1e-12);
    }

    /**
     * A stream that is left before its final event keeps what had arrived: the ID and the model of the response, its text, its
     * reasoning and its tool calls.
     */
    @Test
    public void aStreamLeftEarly_keepsWhatHadArrived() {
        String place = ",'item_id':'i1','output_index':1,'content_index':0,'logprobs':[],'delta':";
        String summary = ",'item_id':'rs_1','output_index':0,'summary_index':0,'delta':";
        String function = ",'output_index':2,'item':{'type':'function_call','id':'fc_1','call_id':'call_9','name':'lookup','status':'in_progress','arguments':";
        stream(CREATED, FakeOpenAi.event("response.output_item.added", ",'output_index':0,'item':{'type':'reasoning','id':'rs_1','summary':[]}"),
            FakeOpenAi.event("response.reasoning_summary_text.delta", summary + "'Check '"), FakeOpenAi.event("response.reasoning_summary_text.delta", summary + "'the order'"),
            FakeOpenAi.event("response.output_item.added", ",'output_index':1,'item':{'type':'message','id':'i1','role':'assistant','status':'in_progress','content':[]}"),
            FakeOpenAi.event("response.output_text.delta", place + "'Hel'"), FakeOpenAi.event("response.output_text.delta", place + "'lo'"),
            FakeOpenAi.event("response.output_item.added", function + "''}"), FakeOpenAi.event("response.output_item.done", function + "'{\\'id\\':\\'A-7\\'}'}"),
            FakeOpenAi.event("response.output_item.added",
                ",'output_index':3,'item':{'type':'mcp_call','id':'mcp_1','name':'crm_lookup','server_label':'crm','arguments':'','status':'in_progress'}"));

        Assert.assertEquals(Collections.singletonList("incomplete not_reported resp_1 gpt-4o-2024-08-06 gpt-4o Hello Check the order"), FakeOpenAi.calls("status", "finish_reason",
            "response_id", "model", "model_requested", "text_output_preview", "text_reasoning_preview"));
        Assert.assertEquals(Arrays.asList("lookup function_call call_9 unknown null id=A-7", "crm_lookup mcp_tool_call mcp_1 unknown null"), FakeOpenAi.tools());
    }

    /**
     * The final event has the whole answer, so it replaces what the stream had brought. A final event without an output, such as
     * the one of a failed response, does not.
     */
    @Test
    public void theFinalEvent_replacesWhatTheStreamBrought() {
        String delta = FakeOpenAi.event("response.output_text.delta", ",'item_id':'i1','output_index':0,'content_index':0,'logprobs':[],'delta':'Hel'");
        String message = "[{'type':'message','id':'i1','role':'assistant','status':'completed','content':[{'type':'output_text','text':'Hello','annotations':[]}]}]";
        stream(CREATED, delta, FakeOpenAi.event("response.completed", ",'response':" + FakeOpenAi.response("completed", message, "")));
        stream(CREATED, delta, FakeOpenAi.event("response.failed", ",'response':" + FakeOpenAi.response("failed", "[]", ",'error':{'code':'server_error','message':'It broke'}")));

        Assert.assertEquals(Arrays.asList("success Hello", "error Hel"), FakeOpenAi.calls("status", "text_output_preview"));
    }

    /**
     * The reasoning text of a response is its summary, or the whole text when it has no summary. A stream brings the whole text
     * in events of its own.
     */
    @Test
    public void theReasoning_isTheSummaryOrTheWholeText() {
        String content = ",'content':[{'type':'reasoning_text','text':'Six times seven'}]}]";
        respond("[{'type':'reasoning','id':'rs_1','summary':[]" + content);
        respond("[{'type':'reasoning','id':'rs_1','summary':[{'type':'summary_text','text':'A product'}]" + content);
        String place = ",'item_id':'rs_1','output_index':0,'content_index':0,'delta':";
        stream(CREATED, FakeOpenAi.event("response.reasoning_text.delta", place + "'Six times '"), FakeOpenAi.event("response.reasoning_text.delta", place + "'seven'"));

        Assert.assertEquals(Arrays.asList("Six times seven", "A product", "Six times seven"), FakeOpenAi.calls("text_reasoning_preview"));
    }

    /**
     * Makes a call that gets a completed response.
     *
     * @param output its output items, with single quotes
     */
    private void respond(String output) {
        api.answer(FakeOpenAi.response("completed", output, ""));
        api.client().responses().create(REQUEST);
    }

    /**
     * Makes a streamed call and reads it to its end.
     *
     * @param events the JSON of the events
     */
    private void stream(String... events) {
        api.stream(events);
        try (StreamResponse<ResponseStreamEvent> stream = api.client().responses().createStreaming(REQUEST)) {
            Assert.assertEquals(events.length, stream.stream().count());
        }
    }
}
