package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.UserMessage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * AI services that a part of another AI service calls, a tool of it for example. They belong to the run of the outer one.
 */
public class LangChain4jNestedTests {

    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final List<String> recorded = new CopyOnWriteArrayList<>();
    private CountlyLangChain4j countly;
    private FakeLangChain4j library;

    /**
     * The outer service.
     */
    interface Agent {
        /**
         * Answers a message.
         *
         * @param message the message
         * @param parameters what the app says about the invocation
         * @return the answer
         */
        String chat(@UserMessage String message, InvocationParameters parameters);
    }

    /**
     * The service that a tool of the outer one calls.
     */
    interface Expert {
        /**
         * Answers a question.
         *
         * @param question the question
         * @return the answer
         */
        String ask(String question);
    }

    /**
     * The tools of the outer service.
     */
    static final class Tools {
        private final Expert expert;

        /**
         * Makes the tools.
         *
         * @param expert the service that they call
         */
        Tools(Expert expert) {
            this.expert = expert;
        }

        /**
         * Asks the expert.
         *
         * @param question the question
         * @return its answer
         */
        @Tool
        String consult(String question) {
            return expert.ask(question);
        }
    }

    /**
     * Starts the SDK in backend mode, with a provider that names another user than the app does.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        start();
        countly = new CountlyLangChain4j();
        library = new FakeLangChain4j(countly);
    }

    /**
     * Stops the SDK.
     */
    @After
    public void tearDown() {
        AiTestSdk.stop();
    }

    /**
     * The real library runs a service whose tool calls another service without a word about the user. All of it is one run,
     * of the user and in the conversation that the app named, with the duration of the whole.
     */
    @Test
    public void aServiceThatAToolCalls_joinsTheRun() {
        Expert expert = AiServices.builder(Expert.class).chatModel(library.model(() -> FakeLangChain4j.answer("It shipped.")))
            .registerListeners(countly.aiServiceListeners()).build();
        Agent agent = AiServices.builder(Agent.class).tools(new Tools(expert)).registerListeners(countly.aiServiceListeners())
            .chatModel(library.model(() -> FakeLangChain4j.answer("Wait.", FakeLangChain4j.request("call_1", "consult", "A-7")),
                () -> FakeLangChain4j.answer("Your order shipped.")))
            .build();
        InvocationParameters parameters = new InvocationParameters();
        parameters.put("countly_device_id", "ada");
        parameters.put("countly_thread_id", "chat-1");

        Assert.assertEquals("Your order shipped.", agent.chat("Where is A-7?", parameters));

        Assert.assertEquals(Arrays.asList("ada chat-1 0 Wait.", "ada chat-1 1 It shipped.", "ada chat-1 2 Your order shipped."), calls());
        Assert.assertEquals(1, values("run_id").size());
        Assert.assertEquals(1, values("run_latency_total").size());
        Assert.assertEquals(Collections.singletonList("ada consult call_1 success"), rows(FakeLangChain4j.TOOL_USED, "tool_name", "call_id", "status"));
        Assert.assertEquals(Collections.emptyList(), asked);
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
    }

    /**
     * What a nested service says about its user and its conversation holds for itself and for what it calls, not for the
     * rest of the run. All of it waits for the end of the outermost service.
     */
    @Test
    public void aNestedServiceWithAUserOfItsOwn_keepsItForItself() {
        InvocationContext outer = library.started(FakeLangChain4j.invocation("countly_device_id", "ada", "countly_thread_id", "chat-1"));
        InvocationContext nested = library.started(FakeLangChain4j.nested(outer, "countly_device_id", "bob", "countly_thread_id", "chat-2"));
        InvocationContext innermost = library.started(FakeLangChain4j.nested(nested));
        library.call(innermost).answered(FakeLangChain4j.answer("innermost"));
        library.completed(innermost);
        library.call(nested).answered(FakeLangChain4j.answer("nested"));
        library.ran(nested, FakeLangChain4j.request("call_9", "look", "A-7"), null);
        library.ran(outer, FakeLangChain4j.request("call_9", "look", "A-7"), "no such order");
        library.failed(nested);
        library.call(outer).answered(FakeLangChain4j.answer("outer"));
        Assert.assertEquals(Collections.emptyMap(), AiTestSdk.backendEvents());
        library.completed(outer);

        Assert.assertEquals(Arrays.asList("ada chat-1 2 outer", "bob chat-2 0 innermost", "bob chat-2 1 nested"), calls());
        Assert.assertEquals(Collections.singleton(outer.invocationId().toString()), values("run_id"));
        Assert.assertEquals(Arrays.asList("ada chat-1 call_9 error", "bob chat-2 call_9 success"),
            rows(FakeLangChain4j.TOOL_USED, "thread_id", "call_id", "status"));
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
    }

    /**
     * The chat memory of a nested service names the conversation only when neither the service nor the run has one.
     */
    @Test
    public void theMemoryOfANestedService_isTheLastChoice() {
        for (String[] parameters : new String[][] { { "countly_device_id", "ada" }, { "countly_device_id", "bob", "countly_thread_id", "chat-1" } }) {
            InvocationContext outer = library.started(FakeLangChain4j.invocation(parameters));
            InvocationContext nested = library.started(FakeLangChain4j.nested(outer).toBuilder().chatMemoryId("memory-1").build());
            library.call(nested).answered(FakeLangChain4j.answer("nested"));
            library.completed(nested);
            library.call(outer).answered(FakeLangChain4j.answer("outer"));
            library.completed(outer);
        }

        Assert.assertEquals(Arrays.asList("ada memory-1 0 nested", "ada null 1 outer", "bob chat-1 0 nested", "bob chat-1 1 outer"), calls());
    }

    /**
     * The app cancels the nested service alone. Its call ends with it, and the run goes on.
     */
    @Test
    public void aCancelledNestedService_endsNothingElse() {
        InvocationContext outer = library.started(FakeLangChain4j.invocation("countly_device_id", "ada"));
        FakeLangChain4j.Call outside = library.call(outer);
        InvocationContext nested = library.started(FakeLangChain4j.nested(outer));
        library.call(nested).answered(FakeLangChain4j.answer("nested"));
        library.call(nested);
        library.cancelled(nested);
        Assert.assertEquals(Collections.emptyMap(), AiTestSdk.backendEvents());

        outside.answered(FakeLangChain4j.answer("outer"));
        library.completed(outer);

        Assert.assertEquals(Arrays.asList("ada 0 outer success", "ada 1 nested success", "ada 2 null incomplete"),
            rows(FakeLangChain4j.INTERACTION, "generation_index", "text_output_preview", "status"));
        Assert.assertEquals(1, values("run_id").size());
        Assert.assertEquals(1, values("run_latency_total").size());
    }

    /**
     * A tool does not have to wait for the service that it calls. What the nested service still does after the end of the run
     * waits for its own end, for the same user and under the same run.
     */
    @Test
    public void aNestedServiceThatOutlivesTheRun_isRecordedToo() {
        InvocationContext outer = library.started(FakeLangChain4j.invocation("countly_device_id", "ada", "countly_thread_id", "chat-1"));
        InvocationContext nested = library.started(FakeLangChain4j.nested(outer));
        FakeLangChain4j.Call late = library.call(nested);
        library.call(outer).answered(FakeLangChain4j.answer("outer"));
        library.completed(outer);
        Assert.assertEquals(Collections.singletonList("ada chat-1 1 outer"), calls());

        late.answered(FakeLangChain4j.answer("late", FakeLangChain4j.request("call_1", "look", "A-7")));
        library.ran(nested, FakeLangChain4j.request("call_1", "look", "A-7"), "no such order");
        library.call(nested).answered(FakeLangChain4j.answer("later"));
        library.completed(nested);

        Assert.assertEquals(Arrays.asList("ada chat-1 0 late", "ada chat-1 1 outer", "ada chat-1 2 later"), calls());
        Assert.assertEquals(Collections.singletonList("ada call_1 error"), rows(FakeLangChain4j.TOOL_USED, "call_id", "status"));
        Assert.assertEquals(Collections.singleton(outer.invocationId().toString()), values("run_id"));
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);

        InvocationContext after = library.started(FakeLangChain4j.nested(outer, "countly_device_id", "bob"));
        library.call(after).answered(FakeLangChain4j.answer("a run of its own"));
        library.completed(after);
        Assert.assertEquals("bob null 0 a run of its own", calls().get(3));
        Assert.assertEquals(new HashSet<>(Arrays.asList(outer.invocationId().toString(), after.invocationId().toString())), values("run_id"));
    }

    /**
     * The SDK stops twice while a nested service is under way. All that was open is recorded before each stop, also when only
     * the nested service did something since the last one, and the rest goes on in the same run.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aStopInBetween_losesNothingAndKeepsTheRunWhole() throws IOException {
        InvocationContext outer = library.started(FakeLangChain4j.invocation("countly_device_id", "ada", "countly_thread_id", "chat-1"));
        library.call(outer).answered(FakeLangChain4j.answer("outer"));
        InvocationContext nested = library.started(FakeLangChain4j.nested(outer));
        library.call(nested).answered(FakeLangChain4j.answer("nested"));
        FakeLangChain4j.Call open = library.call(nested);

        Countly.instance().stop();
        String run = outer.invocationId().toString();
        Collections.sort(recorded);
        Assert.assertEquals(Arrays.asList("incomplete 2 " + run, "success 0 " + run, "success 1 " + run), recorded);
        open.answered(FakeLangChain4j.answer("too late"));

        start();
        library.call(nested).answered(FakeLangChain4j.answer("nested again"));
        Countly.instance().stop();
        Assert.assertEquals(Collections.singletonList("success 3 " + run), recorded);

        start();
        library.call(outer).answered(FakeLangChain4j.answer("outer again"));
        library.call(nested).answered(FakeLangChain4j.answer("nested at last"));
        library.completed(nested);
        Assert.assertEquals(Collections.emptyMap(), AiTestSdk.backendEvents());
        library.completed(outer);

        Assert.assertEquals(Arrays.asList("ada chat-1 4 outer again", "ada chat-1 5 nested at last"), calls());
        Assert.assertEquals(Collections.singleton(run), values("run_id"));
        Assert.assertEquals(1, values("run_latency_total").size());
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
    }

    /**
     * The outer service ends while the SDK is off. The nested one goes on after the next start, for the same user and under the
     * same run.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aRunThatEndsWhileTheSdkIsOff_leavesNothingWaiting() throws IOException {
        InvocationContext outer = library.started(FakeLangChain4j.invocation("countly_device_id", "ada"));
        InvocationContext nested = library.started(FakeLangChain4j.nested(outer));
        library.call(nested);
        Countly.instance().stop();
        library.completed(outer);

        start();
        library.call(nested).answered(FakeLangChain4j.answer("after the end"));
        library.completed(nested);

        Assert.assertEquals(Collections.singletonList("ada null 1 after the end"), calls());
        Assert.assertEquals(Collections.singleton(outer.invocationId().toString()), values("run_id"));
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
    }

    /**
     * Only the model of the outer service has the listener, so nobody tells when the run ends. The nested service still waits
     * for its own end, because the outcomes of its tools come before that.
     */
    @Test
    public void whenTheEndOfTheOuterServiceIsNotTold_theNestedOneWaitsForItsOwn() {
        InvocationContext outer = FakeLangChain4j.invocation();
        library.call(outer).answered(FakeLangChain4j.answer("outer"));
        InvocationContext nested = library.started(FakeLangChain4j.nested(outer));
        library.call(nested).answered(FakeLangChain4j.answer("nested", FakeLangChain4j.request("call_1", "look", "A-7")));
        library.ran(nested, FakeLangChain4j.request("call_1", "look", "A-7"), "no such order");
        library.completed(nested);
        library.call(outer).answered(FakeLangChain4j.answer("outer again"));

        Assert.assertEquals(Arrays.asList("default null 0 outer", "default null 1 nested", "default null 2 outer again"), calls());
        Assert.assertEquals(Collections.singletonList("default call_1 error"), rows(FakeLangChain4j.TOOL_USED, "call_id", "status"));
        Assert.assertEquals(Collections.singleton(outer.invocationId().toString()), values("run_id"));
    }

    /**
     * Not every provider gives its tool calls an ID. The outcome of a tool then goes to a call of the service that ran it,
     * also when the outer one asked for the same.
     */
    @Test
    public void withoutAnId_theOutcomeStaysInTheServiceThatRanTheTool() {
        InvocationContext outer = library.started(FakeLangChain4j.invocation());
        library.call(outer).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request(null, "look", "A-7")));
        InvocationContext nested = library.started(FakeLangChain4j.nested(outer));
        library.call(nested).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request(null, "look", "A-7")));
        library.ran(nested, FakeLangChain4j.request(null, "look", "A-7"), "no such order");
        library.completed(nested);
        library.ran(outer, FakeLangChain4j.request(null, "look", "A-7"), null);
        library.completed(outer);

        List<Map<String, Object>> tools = AiTestSdk.backendEvents(FakeLangChain4j.TOOL_USED).get("default");
        Assert.assertEquals(2, tools.size());
        Assert.assertEquals("success null", FakeLangChain4j.row(tools.get(0), "status", "error"));
        Assert.assertEquals("error no such order", FakeLangChain4j.row(tools.get(1), "status", "error"));
    }

    /**
     * The library can tell the outcome of a tool after the end of its service: the app cancelled the service while the tool
     * ran, or it approved the tool later, which runs it in another service. The outcome still goes to the call that asked for
     * it, because the server counts every event as a tool call.
     */
    @Test
    public void aToolThatEndsAfterItsService_isCountedOnce() {
        InvocationContext outer = library.started(FakeLangChain4j.invocation());
        InvocationContext cancelled = library.started(FakeLangChain4j.nested(outer));
        library.call(cancelled).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")));
        library.cancelled(cancelled);
        library.ran(cancelled, FakeLangChain4j.request("call_1", "look", "A-7"), "stopped");

        InvocationContext waiting = library.started(FakeLangChain4j.nested(outer));
        library.call(waiting).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_2", "pay", "A-7")));
        library.completed(waiting);
        InvocationContext resumed = library.started(FakeLangChain4j.nested(outer));
        library.ran(resumed, FakeLangChain4j.request("call_2", "pay", "A-7"), null);
        library.completed(resumed);
        library.completed(outer);

        Assert.assertEquals(Arrays.asList("default call_1 error", "default call_2 success"), rows(FakeLangChain4j.TOOL_USED, "call_id", "status"));
    }

    /**
     * Some servers number the tool calls of each answer. A call ID can then come twice in a run, and the outcome goes to the
     * call of the service that ran the tool, whichever asked last.
     */
    @Test
    public void theSameCallIdInTwoServices_isTwoCalls() {
        InvocationContext outer = library.started(FakeLangChain4j.invocation("countly_device_id", "ada"));
        library.call(outer).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "consult", "A-7")));
        InvocationContext nested = library.started(FakeLangChain4j.nested(outer, "countly_device_id", "bob"));
        library.call(nested).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")));
        library.ran(nested, FakeLangChain4j.request("call_1", "look", "A-7"), "no such order");
        library.completed(nested);
        library.ran(outer, FakeLangChain4j.request("call_1", "consult", "A-7"), null);
        library.completed(outer);

        Assert.assertEquals(Arrays.asList("ada consult success", "bob look error"), rows(FakeLangChain4j.TOOL_USED, "tool_name", "status"));
    }

    /**
     * Starts the SDK in backend mode.
     *
     * @throws IOException when it can't start
     */
    private void start() throws IOException {
        recorded.clear();
        AiTestSdk.start(config -> {
            config.enableBackendMode();
            config.ai.setObservabilityLevel(2);
            config.ai.setPromptCallback(info -> recorded.add(info.getStatus() + " " + info.getGenerationIndex() + " " + info.getRunId()));
            config.ai.setDeviceIdProvider(() -> {
                asked.add("asked");
                return "default";
            });
        });
    }

    /**
     * The recorded model calls.
     *
     * @return the user, the conversation, the index and the answer of each, sorted
     */
    private static List<String> calls() {
        return rows(FakeLangChain4j.INTERACTION, "thread_id", "generation_index", "text_output_preview");
    }

    /**
     * Some fields of the recorded events of one kind.
     *
     * @param key the event key
     * @param names the fields
     * @return the user and the values of each event, sorted: every user has a queue of its own
     */
    private static List<String> rows(String key, String... names) {
        List<String> found = new ArrayList<>();
        AiTestSdk.backendEvents(key).forEach((device, events) -> {
            for (Map<String, Object> event : events) {
                found.add(device + " " + FakeLangChain4j.row(event, names));
            }
        });
        Collections.sort(found);
        return found;
    }

    /**
     * The different values of a field of the recorded model calls.
     *
     * @param name the field
     * @return the values
     */
    private static Set<Object> values(String name) {
        Set<Object> found = new HashSet<>();
        for (List<Map<String, Object>> events : AiTestSdk.backendEvents(FakeLangChain4j.INTERACTION).values()) {
            for (Map<String, Object> event : events) {
                found.add(event.get(name));
            }
        }
        return found;
    }
}
