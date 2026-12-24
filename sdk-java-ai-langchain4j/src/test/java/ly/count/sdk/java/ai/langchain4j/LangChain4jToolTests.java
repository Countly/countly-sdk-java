package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Which tool call gets the outcome of a tool that ran. The server counts every tool event as a call, so each has one row.
 */
public class LangChain4jToolTests {

    private FakeLangChain4j library;

    /**
     * Starts the SDK at observability level 2.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        library = new FakeLangChain4j(new CountlyLangChain4j());
    }

    /**
     * Stops the SDK.
     */
    @After
    public void tearDown() {
        AiTestSdk.stop();
    }

    /**
     * Two calls of the same tool run at the same time, and the second one fails first. The app changed its arguments before
     * it ran, so only the ID tells whose outcome it is.
     */
    @Test
    public void parallelTools_haveTheirOwnOutcome() {
        InvocationContext run = asked(FakeLangChain4j.request("call_1", "look", "A-7"), FakeLangChain4j.request("call_2", "look", "B-1"));
        library.ran(run, FakeLangChain4j.request("call_2", "look", "b-1"), "no such order");
        library.ran(run, FakeLangChain4j.request("call_1", "look", "A-7"), null);
        library.completed(run);

        Assert.assertEquals(Arrays.asList("call_1 success null", "call_2 error no such order"), tools("call_id", "status", "error"));
    }

    /**
     * Not every provider gives its calls an ID. Then the arguments decide, and of two equal calls each has an outcome.
     */
    @Test
    public void withoutAnId_theArgumentsDecide() {
        InvocationContext run = asked(FakeLangChain4j.request(null, "look", "A-7"), FakeLangChain4j.request(null, "look", "B-1"),
            FakeLangChain4j.request(null, "look", "B-1"), FakeLangChain4j.request(null, "look", "C-3"));
        library.ran(run, FakeLangChain4j.request(null, "look", "B-1"), "first try of B-1");
        library.ran(run, ToolExecutionRequest.builder().name("look").arguments("{ \"order_id\" : \"C-3\" }").build(), "no such order");
        library.ran(run, FakeLangChain4j.request(null, "look", "B-1"), null);
        library.ran(run, FakeLangChain4j.request(null, "look", "A-7"), null);
        library.completed(run);

        Assert.assertEquals(Arrays.asList("success null", "error first try of B-1", "success null", "error no such order"), tools("status", "error"));
    }

    /**
     * The app can change the arguments of a call before the tool runs. Without an ID the name is what is left.
     */
    @Test
    public void withoutAnId_theNameDecidesWhenTheArgumentsChanged() {
        InvocationContext run = asked(FakeLangChain4j.request(null, "pay", "A-7"), FakeLangChain4j.request(null, "look", "A-7"));
        library.ran(run, FakeLangChain4j.request(null, "look", "a-7"), "no such order");
        library.completed(run);

        Assert.assertEquals(Arrays.asList("pay unknown null", "look error no such order"), tools("tool_name", "status", "error"));
    }

    /**
     * A tool that runs again replaces its first outcome, with an ID and without one, also when no model asked for it.
     */
    @Test
    public void aSecondTry_replacesTheFirstOutcome() {
        InvocationContext run = asked(FakeLangChain4j.request("call_1", "look", "A-7"), FakeLangChain4j.request(null, "pay", "A-7"));
        for (String error : new String[] { "timeout", null }) {
            library.ran(run, FakeLangChain4j.request("call_1", "look", "A-7"), error);
            library.ran(run, FakeLangChain4j.request(null, "pay", "A-7"), error);
            library.ran(run, FakeLangChain4j.request("call_9", "send", "A-7"), error);
        }
        library.completed(run);

        Assert.assertEquals(Arrays.asList("look success null", "pay success null", "send success null"), tools("tool_name", "status", "error"));
    }

    /**
     * Some servers number the calls of each answer, so an ID comes again in the next one. The outcome is the one of the
     * newest call.
     */
    @Test
    public void anIdThatComesAgain_isTheNewestCall() {
        InvocationContext run = asked(FakeLangChain4j.request("call_0", "look", "A-7"));
        library.ran(run, FakeLangChain4j.request("call_0", "look", "A-7"), null);
        library.call(run).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_0", "look", "B-1")));
        library.ran(run, FakeLangChain4j.request("call_0", "look", "B-1"), "no such order");
        library.completed(run);

        Assert.assertEquals(Arrays.asList("success null", "error no such order"), tools("status", "error"));
        Assert.assertEquals(Arrays.asList("A-7", "B-1"), FakeLangChain4j.rows(FakeLangChain4j.PARAM, "param_value"));
    }

    /**
     * When a tool has to wait until somebody approves it, its invocation ends, and the tool runs in a later one. Its call
     * was sent by then, so its outcome stays unknown and adds no second row. The same goes for a tool that ends after its
     * run.
     */
    @Test
    public void aToolWhoseCallWasSent_addsNoSecondRow() {
        InvocationContext run = asked(FakeLangChain4j.request("call_1", "pay", "A-7"), FakeLangChain4j.request("call_2", "look", "A-7"));
        library.completed(run);
        library.ran(run, FakeLangChain4j.request("call_2", "look", "A-7"), null);

        InvocationContext approved = library.started(FakeLangChain4j.invocation());
        library.ran(approved, FakeLangChain4j.request("call_1", "pay", "A-7"), null);
        library.call(approved).answered(FakeLangChain4j.answer("Paid."));
        library.completed(approved);

        Assert.assertEquals(Arrays.asList("pay call_1 unknown", "look call_2 unknown"), tools("tool_name", "call_id", "status"));
    }

    /**
     * A service can have the listener although its model has none. Then every tool has a row of its own, also when the
     * server gives the same ID to the calls of all answers.
     */
    @Test
    public void toolsOfAModelThatIsNotObserved_haveTheirOwnRows() {
        for (String order : new String[] { "A-7", "B-1" }) {
            InvocationContext run = library.started(FakeLangChain4j.invocation());
            library.ran(run, FakeLangChain4j.request("call_0", "look", order), null);
            library.completed(run);
        }

        Assert.assertEquals(Arrays.asList("look call_0 success", "look call_0 success"), tools("tool_name", "call_id", "status"));
        Assert.assertEquals(Arrays.asList("A-7", "B-1"), FakeLangChain4j.rows(FakeLangChain4j.PARAM, "param_value"));
    }

    /**
     * Only the last 10,000 IDs of the calls that were sent are remembered.
     */
    @Test
    public void theIdsThatWereSent_haveALimit() {
        List<ToolExecutionRequest> requests = new ArrayList<>();
        for (int i = 0; i <= 10_000; i++) {
            requests.add(FakeLangChain4j.request("call_" + i, "look", "A-7"));
        }
        library.completed(asked(requests.toArray(new ToolExecutionRequest[0])));
        List<String> left = tools("call_id");

        library.ran(FakeLangChain4j.invocation(), FakeLangChain4j.request("call_1", "look", "A-7"), null);
        Assert.assertEquals(left, tools("call_id"));
        library.ran(FakeLangChain4j.invocation(), FakeLangChain4j.request("call_0", "look", "A-7"), null);
        left.add("call_0");
        Assert.assertEquals(left, tools("call_id"));
    }

    /**
     * Starts a run whose model asks for tools.
     *
     * @param requests the tools
     * @return its invocation
     */
    private InvocationContext asked(ToolExecutionRequest... requests) {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer(null, requests));
        return run;
    }

    /**
     * Some fields of the recorded tool calls.
     *
     * @param names the fields
     * @return the values of each tool call
     */
    private static List<String> tools(String... names) {
        return FakeLangChain4j.rows(FakeLangChain4j.TOOL_USED, names);
    }
}
