package ly.count.sdk.java.ai.openai;

import com.openai.core.http.StreamResponse;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseStreamEvent;
import java.io.IOException;
import java.util.Arrays;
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
