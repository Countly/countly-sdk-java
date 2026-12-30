package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.TokenStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What becomes of runs and model calls whose end does not come: the SDK stops, its user changes, or the app cancels them.
 */
public class LangChain4jOpenCallTests {

    private File folder;
    private CountlyLangChain4j countly;
    private FakeLangChain4j library;

    /**
     * An AI service whose answer comes later.
     */
    interface AsyncAssistant {
        /**
         * Answers a message.
         *
         * @param message the message
         * @return the answer
         */
        CompletableFuture<String> chat(String message);
    }

    /**
     * An AI service that streams its answer.
     */
    interface StreamingAssistant {
        /**
         * Answers a message.
         *
         * @param message the message
         * @return the answer, once it is started
         */
        TokenStream chat(String message);
    }

    /**
     * The tools of the services.
     */
    static final class Tools {
        /**
         * Finds an order.
         *
         * @param orderId the order
         * @return its state
         */
        @Tool
        String look(String orderId) {
            return "shipped";
        }
    }

    /**
     * Starts the SDK at observability level 2.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        folder = AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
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
     * A stop has everything recorded that waits: the calls and tools that were kept for the end of a run, the call that the
     * run waits for, and a call on its own. What the library tells afterwards records nothing.
     */
    @Test
    public void stop_recordsWhatIsStillOpen() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7"),
            FakeLangChain4j.request("call_2", "look", "B-1")));
        library.ran(run, FakeLangChain4j.request("call_1", "look", "A-7"), null);
        library.ran(run, FakeLangChain4j.request("call_9", "pay", "C-3"), "declined");
        FakeLangChain4j.Call inside = library.call(run);
        FakeLangChain4j.Call alone = library.call(null);

        Countly.instance().stop();
        inside.answered(FakeLangChain4j.answer("Hello"));
        alone.failed(new IllegalStateException("too late"));
        library.completed(run);

        AiTestSdk.start(folder, config -> config.ai.setObservabilityLevel(2));
        Assert.assertEquals(Arrays.asList("success tool_calls Hi", "incomplete not_reported Hi", "incomplete not_reported Hi"),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "finish_reason", "text_input_preview"));
        Assert.assertEquals(Arrays.asList("look call_1 success", "look call_2 unknown", "pay call_9 error"),
            FakeLangChain4j.rows(FakeLangChain4j.TOOL_USED, "tool_name", "call_id", "status"));
        List<String> runIds = FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "run_id");
        Assert.assertEquals(Arrays.asList(run.invocationId().toString(), run.invocationId().toString()), runIds.subList(0, 2));
        Assert.assertNotEquals(run.invocationId().toString(), runIds.get(2));
    }

    /**
     * An invocation can go on while the SDK stops or is halted: a tool of it ends, and a model call starts. What it does after the
     * next start is recorded as the rest of the same run, also what another service does for it.
     *
     * @throws IOException when the SDK can't start
     */
    @Test(timeout = 60_000)
    public void aRunThatGoesOnWhileTheSdkStops_isRecordedAfterTheNextStart() throws IOException {
        for (Runnable stop : Arrays.<Runnable>asList(() -> Countly.instance().stop(), () -> Countly.instance().halt())) {
            List<FakeLangChain4j.Call> meanwhile = new ArrayList<>();
            InvocationContext run = FakeLangChain4j.invocation();
            AiTestSdk.start(config -> config.setCustomDeviceId("alice").setLogListener((message, level) -> {
                if (message.startsWith("[SDKCore] Stopping Countly SDK")) {
                    library.ran(run, FakeLangChain4j.request("call_9", "pay", "C-3"), null);
                    meanwhile.add(library.call(run));
                }
            }));
            library.started(run);
            library.call(run).answered(FakeLangChain4j.answer("one"));

            stop.run();
            AiTestSdk.start(config -> config.setCustomDeviceId("bob").ai.setObservabilityLevel(2));
            meanwhile.get(0).answered(FakeLangChain4j.answer("two"));
            library.call(run).answered(FakeLangChain4j.answer("three"));
            InvocationContext nested = library.started(FakeLangChain4j.nested(run));
            library.call(nested).answered(FakeLangChain4j.answer("four"));
            library.completed(nested);
            Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());
            library.completed(run);

            Assert.assertEquals(Arrays.asList("three 2 " + run.invocationId(), "four 3 " + run.invocationId()),
                FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "text_output_preview", "generation_index", "run_id"));
            Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
        }
    }

    /**
     * What is open belongs to the user who started it, so it is recorded before the user changes, and only there. What the
     * run does afterwards belongs to the new user.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void anotherUser_hasTheOpenCallsRecordedForTheOldOne() throws IOException {
        List<String> recorded = new ArrayList<>();
        AiTestSdk.start(config -> config.setCustomDeviceId("alice")
            .ai.setPromptCallback(info -> recorded.add(info.getStatus() + " " + Countly.instance().deviceId().getID())));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer("one"));
        FakeLangChain4j.Call open = library.call(run);

        Countly.instance().deviceId().changeWithoutMerge("bob");
        open.answered(FakeLangChain4j.answer("two"));
        library.call(run).answered(FakeLangChain4j.answer("three"));
        library.completed(run);

        Assert.assertEquals(Arrays.asList("success alice", "incomplete alice", "success bob"), recorded);
    }

    /**
     * Another thread can change the user at the moment a model call answers. The change waits, so the call is recorded with its
     * answer for the user who made it.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test(timeout = 60_000)
    public void aChangeOfTheUserWhileACallAnswers_doesNotLoseIt() throws Exception {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(2));
        AiMessage answer = new AiMessage("Hello") {
            @Override
            public String thinking() {
                AiTestSdk.meanwhile(() -> Countly.instance().deviceId().changeWithoutMerge("bob"));
                return super.thinking();
            }
        };

        library.call(null).answered(ChatResponse.builder().aiMessage(answer).build());
        AiTestSdk.waitForTheOthers();

        Assert.assertEquals(Collections.singletonList("success Hello"),
            FakeLangChain4j.rowsOf("alice", FakeLangChain4j.INTERACTION, "status", "text_output_preview"));
        Assert.assertEquals(Collections.emptyList(), FakeLangChain4j.rowsOf("bob", FakeLangChain4j.INTERACTION, "status"));
    }

    /**
     * The calls and tools that a run kept are recorded together at its end, before the prompt callback of the app runs. So a
     * change of the user on another thread, which the callback waits for, comes after all of them.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test(timeout = 60_000)
    public void aChangeOfTheUserWhileARunEnds_leavesItWhole() throws Exception {
        List<String> told = new CopyOnWriteArrayList<>();
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(1).ai.setPromptCallback(info -> {
            if (told.isEmpty()) {
                AiTestSdk.meanwhile(() -> Countly.instance().deviceId().changeWithoutMerge("bob"));
            }
            told.add(info.getStatus());
        }));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")));
        library.ran(run, FakeLangChain4j.request("call_1", "look", "A-7"), null);
        library.ran(run, FakeLangChain4j.request("call_9", "pay", "C-3"), null);
        library.call(run).answered(FakeLangChain4j.answer("done"));

        library.completed(run);
        AiTestSdk.waitForTheOthers();

        Assert.assertEquals("bob", Countly.instance().deviceId().getID());
        Assert.assertEquals(Arrays.asList("success", "success"), told);
        Assert.assertEquals(Arrays.asList("success 0", "success 1"),
            FakeLangChain4j.rowsOf("alice", FakeLangChain4j.INTERACTION, "status", "generation_index"));
        Assert.assertEquals(Arrays.asList("call_1 success", "call_9 success"),
            FakeLangChain4j.rowsOf("alice", FakeLangChain4j.TOOL_USED, "call_id", "status"));
    }

    /**
     * The user can change after the adapter looked for the run of a model call and before the library sends its request. The
     * call belongs to the next user then, as the rest of the run.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aChangeOfTheUserWhileACallStarts_givesItToTheNextUser() throws IOException {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice"));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer("one"));
        UserMessage question = new UserMessage("Hi") {
            @Override
            public String singleText() {
                Countly.instance().deviceId().changeWithoutMerge("bob");
                return super.singleText();
            }
        };

        FakeLangChain4j.Call call = library.call(run, ModelProvider.OPEN_AI, ChatRequest.builder().messages(question).modelName("gpt-4o-mini").build());
        call.answered(FakeLangChain4j.answer("two"));
        library.completed(run);

        Assert.assertEquals(Collections.singletonList("success 0 " + run.invocationId()),
            FakeLangChain4j.rowsOf("alice", FakeLangChain4j.INTERACTION, "status", "generation_index", "run_id"));
        Assert.assertEquals(Collections.singletonList("success 1 " + run.invocationId()),
            FakeLangChain4j.rowsOf("bob", FakeLangChain4j.INTERACTION, "status", "generation_index", "run_id"));
    }

    /**
     * LangChain4j tells only the end of a tool, so one that no model asked for belongs to the user of that moment, also when
     * the user changes while the adapter reads its outcome.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aChangeOfTheUserWhileAToolEnds_givesItToTheNextUser() throws IOException {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(1));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        ToolExecutedEvent ran = ToolExecutedEvent.builder().invocationContext(run).request(FakeLangChain4j.request("call_9", "pay", "C-3"))
            .resultText("paid").isError(false).build();

        library.ran((ToolExecutedEvent) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { ToolExecutedEvent.class }, (self, method, args) -> {
            if (method.getName().equals("isError")) {
                Countly.instance().deviceId().changeWithoutMerge("bob");
            }
            return method.invoke(ran, args);
        }));
        library.completed(run);

        Assert.assertEquals("bob", Countly.instance().deviceId().getID());
        Assert.assertEquals(Collections.emptyList(), FakeLangChain4j.rowsOf("alice", FakeLangChain4j.TOOL_USED, "call_id", "status", "run_id"));
        Assert.assertEquals(Collections.singletonList("call_9 success " + run.invocationId()),
            FakeLangChain4j.rowsOf("bob", FakeLangChain4j.TOOL_USED, "call_id", "status", "run_id"));
    }

    /**
     * A tool that runs while the user changes is recorded once, with the call that asked for it. Not every provider gives the
     * calls of a tool an ID, and the app can change the arguments before the tool runs. A tool that no model of its invocation
     * asked for is recorded on its own.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aToolThatRunsWhileTheUserChanges_isRecordedOnce() throws IOException {
        for (String id : new String[] { "call_1", null }) {
            AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(1));
            InvocationContext run = library.started(FakeLangChain4j.invocation());
            InvocationContext other = library.started(FakeLangChain4j.invocation());
            library.call(run).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request(id, "look", "A-7")));

            Countly.instance().deviceId().changeWithoutMerge("bob");
            library.ran(run, FakeLangChain4j.request(null, "pay", "A-7"), null);
            library.ran(other, FakeLangChain4j.request(null, "look", "A-7"), null);
            library.ran(run, FakeLangChain4j.request(id, "look", "A-8"), null);
            library.completed(run);
            library.completed(other);

            Assert.assertEquals(Collections.singletonList("look " + id + " unknown"),
                FakeLangChain4j.rowsOf("alice", FakeLangChain4j.TOOL_USED, "tool_name", "call_id", "status"));
            Assert.assertEquals(Arrays.asList("pay null success " + run.invocationId(), "look null success " + other.invocationId()),
                FakeLangChain4j.rowsOf("bob", FakeLangChain4j.TOOL_USED, "tool_name", "call_id", "status", "run_id"));
        }
    }

    /**
     * A model asks for the same tool twice in a run and gives no call IDs. The first request was sent when the user changed, the
     * second one is lost with the consent. The first tool belongs to its request, and the second one counts on its own.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aToolWithoutAnIdThatAModelAsksForAgain_isNotTakenForTheFirst() throws IOException {
        for (boolean hasIds : new boolean[] { true, false }) {
            ToolExecutionRequest first = FakeLangChain4j.request(hasIds ? "call_1" : null, "look", "A-7");
            ToolExecutionRequest second = FakeLangChain4j.request(hasIds ? "call_2" : null, "look", "B-8");
            AiTestSdk.start(config -> config.setCustomDeviceId("alice").setRequiresConsent(true).ai.setObservabilityLevel(1));
            Countly.onConsent(Config.Feature.Events);
            InvocationContext run = library.started(FakeLangChain4j.invocation());
            library.call(run).answered(FakeLangChain4j.answer(null, first));
            Countly.instance().deviceId().changeWithoutMerge("bob");
            Countly.onConsent(Config.Feature.Events);
            library.ran(run, first, null);
            library.call(run).answered(FakeLangChain4j.answer(null, second));
            Countly.onConsentRemoval(Config.Feature.Events);
            Countly.onConsent(Config.Feature.Events);

            library.ran(run, second, null);
            library.completed(run);

            Assert.assertEquals(Collections.singletonList("look unknown"), FakeLangChain4j.rowsOf("alice", FakeLangChain4j.TOOL_USED, "tool_name", "status"));
            Assert.assertEquals(Collections.singletonList("look success"), FakeLangChain4j.rowsOf("bob", FakeLangChain4j.TOOL_USED, "tool_name", "status"));
        }
    }

    /**
     * A tool without a call ID ended before the user changes, so its request is sent with the outcome. When the tool runs once more
     * for the next user, that is a call of its own.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aToolWithoutAnIdThatRunsAgainForTheNextUser_isRecorded() throws IOException {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(1));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        ToolExecutionRequest request = FakeLangChain4j.request(null, "look", "A-7");
        library.call(run).answered(FakeLangChain4j.answer(null, request));
        library.ran(run, request, null);
        Countly.instance().deviceId().changeWithoutMerge("bob");

        library.ran(run, request, "no such order");
        library.completed(run);

        Assert.assertEquals(Collections.singletonList("look success"), FakeLangChain4j.rowsOf("alice", FakeLangChain4j.TOOL_USED, "tool_name", "status"));
        Assert.assertEquals(Collections.singletonList("look error"), FakeLangChain4j.rowsOf("bob", FakeLangChain4j.TOOL_USED, "tool_name", "status"));
    }

    /**
     * Two requests for the same tool without call IDs are sent when the user changes. Both tools end after that and belong to
     * their requests, and a third one that no request is left for is recorded.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void toolsWithoutAnId_useUpTheRequestsThatWereSent() throws IOException {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(1));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request(null, "look", "A-7"), FakeLangChain4j.request(null, "look", "B-8")));
        Countly.instance().deviceId().changeWithoutMerge("bob");

        library.ran(run, FakeLangChain4j.request(null, "look", "A-7"), null);
        library.ran(run, FakeLangChain4j.request(null, "look", "B-8"), null);
        library.ran(run, FakeLangChain4j.request(null, "look", "C-9"), "no such order");
        library.completed(run);

        Assert.assertEquals(Arrays.asList("look unknown", "look unknown"), FakeLangChain4j.rowsOf("alice", FakeLangChain4j.TOOL_USED, "tool_name", "status"));
        Assert.assertEquals(Collections.singletonList("look error"), FakeLangChain4j.rowsOf("bob", FakeLangChain4j.TOOL_USED, "tool_name", "status"));
    }

    /**
     * Two model calls of a run go on for the next user at once, and the user changes again meanwhile. The rest of the run begins
     * as one piece, so the change does not end it before the SDK knows it, and nothing of the run is lost.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test(timeout = 60_000)
    public void aRunThatGoesOnWhileTheUserChangesAgain_isRecordedWhole() throws Exception {
        for (int round = 0; round < 10; round++) {
            AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(1));
            InvocationContext run = library.started(FakeLangChain4j.invocation());
            Countly.instance().deviceId().changeWithoutMerge("bob");
            List<FakeLangChain4j.Call> calls = new CopyOnWriteArrayList<>();

            AiAdapterCalls.inOnePiece(() -> {
                AiTestSdk.meanwhile(() -> calls.add(library.call(run)));
                AiTestSdk.meanwhile(() -> Countly.instance().deviceId().changeWithoutMerge("carol"));
                AiTestSdk.meanwhile(() -> calls.add(library.call(run)));
            });
            AiTestSdk.waitForTheOthers();
            calls.add(library.call(run));
            calls.forEach(call -> call.answered(FakeLangChain4j.answer("done")));
            library.completed(run);

            int recorded = FakeLangChain4j.rowsOf("bob", FakeLangChain4j.INTERACTION, "status").size()
                + FakeLangChain4j.rowsOf("carol", FakeLangChain4j.INTERACTION, "status").size();
            Assert.assertEquals("round " + round, 3, recorded);
        }
    }

    /**
     * A model call that starts, or a tool that ends, while another thread changes the user comes after the change with all of it.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test(timeout = 60_000)
    public void aCallAndAToolDuringAChangeOfTheUser_belongToTheNextUser() throws Exception {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(1));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        List<FakeLangChain4j.Call> calls = new CopyOnWriteArrayList<>();

        AiAdapterCalls.inOnePiece(() -> {
            AiTestSdk.meanwhile(() -> calls.add(library.call(run)));
            AiTestSdk.meanwhile(() -> library.ran(run, FakeLangChain4j.request("call_9", "pay", "C-3"), null));
            Countly.instance().deviceId().changeWithoutMerge("bob");
        });
        AiTestSdk.waitForTheOthers();
        calls.get(0).answered(FakeLangChain4j.answer("one"));
        library.completed(run);

        Assert.assertEquals(Collections.emptyList(), FakeLangChain4j.rowsOf("alice", FakeLangChain4j.INTERACTION, "status"));
        Assert.assertEquals(Collections.emptyList(), FakeLangChain4j.rowsOf("alice", FakeLangChain4j.TOOL_USED, "call_id"));
        Assert.assertEquals(Collections.singletonList("success 0 " + run.invocationId()),
            FakeLangChain4j.rowsOf("bob", FakeLangChain4j.INTERACTION, "status", "generation_index", "run_id"));
        Assert.assertEquals(Collections.singletonList("call_9 success " + run.invocationId()),
            FakeLangChain4j.rowsOf("bob", FakeLangChain4j.TOOL_USED, "call_id", "status", "run_id"));
    }

    /**
     * What is open when the consent for events is removed is not recorded, also when the consent comes back before the end: the
     * calls and tools that were kept for the end of a run, the call that the run waits for, and a call on its own. What the
     * run does after that is recorded as the rest of the same run, with a tool that ends then: its call is not recorded, and
     * LangChain4j does not tell when a tool starts.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aRemovedConsent_dropsWhatIsOpen() throws IOException {
        AiTestSdk.start(config -> config.setRequiresConsent(true).ai.setObservabilityLevel(1));
        Countly.onConsent(Config.Feature.Events);
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")));
        library.ran(run, FakeLangChain4j.request("call_9", "pay", "C-3"), null);
        FakeLangChain4j.Call inside = library.call(run);
        FakeLangChain4j.Call alone = library.call(null);

        Countly.onConsentRemoval(Config.Feature.Events);
        Countly.onConsent(Config.Feature.Events);
        library.ran(run, FakeLangChain4j.request("call_1", "look", "A-7"), null);
        inside.answered(FakeLangChain4j.answer("two"));
        alone.answered(FakeLangChain4j.answer("alone"));
        library.call(run).answered(FakeLangChain4j.answer("three"));
        library.completed(run);

        Assert.assertEquals(Collections.singletonList("success 2 " + run.invocationId()),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "generation_index", "run_id"));
        Assert.assertEquals(Collections.singletonList("look call_1 success " + run.invocationId()),
            FakeLangChain4j.rows(FakeLangChain4j.TOOL_USED, "tool_name", "call_id", "status", "run_id"));
    }

    /**
     * A run that starts without the consent for events is observed from the first model call that starts with it.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aRunThatStartsWithoutTheConsent_isRecordedFromTheConsentOn() throws IOException {
        AiTestSdk.start(config -> config.setRequiresConsent(true));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        FakeLangChain4j.Call before = library.call(run);
        Countly.onConsent(Config.Feature.Events);
        before.answered(FakeLangChain4j.answer("one"));
        library.call(run).answered(FakeLangChain4j.answer("two"));
        library.completed(run);

        Assert.assertEquals(Collections.singletonList("success 0 " + run.invocationId()),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "generation_index", "run_id"));
    }

    /**
     * The library tells no listener how the model calls of a cancelled invocation end. They end with it: the run keeps all of
     * its calls and its duration.
     */
    @Test
    public void aCancelledInvocation_keepsItsCalls() {
        CountDownLatch waits = new CountDownLatch(1);
        AsyncAssistant assistant = AiServices.builder(AsyncAssistant.class).tools(new Tools()).registerListeners(countly.aiServiceListeners())
            .chatModel(library.model(() -> FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")), () -> {
                waits.countDown();
                return null;
            })).build();

        CompletableFuture<String> answer = assistant.chat("Where is A-7?");
        Assert.assertTrue(awaitQuietly(waits));
        Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());
        Assert.assertTrue(answer.cancel(true));

        Assert.assertEquals(Arrays.asList("success tool_calls null", "incomplete not_reported null"),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "finish_reason", "error"));
        Assert.assertEquals(Collections.singletonList("call_1 success"), FakeLangChain4j.rows(FakeLangChain4j.TOOL_USED, "call_id", "status"));
        List<Map<String, Object>> calls = AiTestSdk.events(FakeLangChain4j.INTERACTION);
        Assert.assertEquals(calls.get(0).get("run_id"), calls.get(1).get("run_id"));
        Assert.assertEquals(calls.get(0).get("run_latency_total"), calls.get(1).get("run_latency_total"));
        Assert.assertTrue(number(calls.get(0), "run_latency_total") >= number(calls.get(0), "latency_total") + number(calls.get(1), "latency_total"));
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
    }

    /**
     * The app cancels invocations on several threads while the user changes over and over. Each model call is recorded once, by the
     * cancel or by the change.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test(timeout = 60_000)
    public void invocationsCancelledWhileTheUserChanges_loseNoCall() throws Exception {
        AtomicInteger recorded = new AtomicInteger();
        AiTestSdk.start(config -> config.setCustomDeviceId("user").ai.setPromptCallback(info -> recorded.incrementAndGet()));
        int rounds = 1000;
        List<Thread> apps = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            apps.add(new Thread(() -> {
                for (int round = 0; round < rounds; round++) {
                    InvocationContext run = library.started(FakeLangChain4j.invocation());
                    library.call(run);
                    library.cancelled(run);
                }
            }));
        }

        apps.forEach(Thread::start);
        for (int user = 0; apps.stream().anyMatch(Thread::isAlive); user++) {
            Countly.instance().deviceId().changeWithoutMerge("user-" + user);
        }

        Assert.assertEquals(apps.size() * rounds, recorded.get());
    }

    /**
     * The answer of a call can still come after the app cancelled its invocation. The call is recorded already then.
     */
    @Test
    public void anAnswerAfterTheCancel_recordsNothing() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        FakeLangChain4j.Call open = library.call(run);

        library.cancelled(run);
        open.answered(FakeLangChain4j.answer("late"));

        Assert.assertEquals(Collections.singletonList("incomplete null"), FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "text_output_preview"));
    }

    /**
     * No listener hears of a model call on its own that the app cancels either. The timer of the SDK records it once the
     * library dropped it. Nobody knows when that was, so it has no duration, and its time is the one of its start.
     */
    @Test(timeout = 60_000)
    public void aCancelledCallOnItsOwn_isRecordedByTheTimer() {
        ChatModel model = library.model(() -> null);
        long before = System.currentTimeMillis();
        model.chatAsync(ChatRequest.builder().messages(UserMessage.from("Hi")).build()).cancel(true);
        long after = System.currentTimeMillis();
        Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());
        while (System.currentTimeMillis() == after) {
            Thread.onSpinWait();
        }

        while (AiTestSdk.keys().isEmpty()) {
            System.gc();
            AiTestSdk.tick();
        }

        Assert.assertEquals(Collections.singletonList("incomplete not_reported null null"),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "finish_reason", "error", "latency_total"));
        long time = AiTestSdk.times(FakeLangChain4j.INTERACTION).get(0);
        Assert.assertTrue(before <= time && time <= after);
    }

    /**
     * A stream that the app never starts tells its start and nothing else. It leaves nothing behind, and calls that were
     * kept for an end that never comes are recorded.
     */
    @Test(timeout = 60_000)
    public void anInvocationThatTheLibraryDropped_isRecordedByTheTimer() {
        StreamingAssistant assistant = AiServices.builder(StreamingAssistant.class).streamingChatModel(new StreamingChatModel() {
        }).registerListeners(countly.aiServiceListeners()).build();

        assistant.chat("Hi");
        library.call(library.started(FakeLangChain4j.invocation())).answered(FakeLangChain4j.answer("kept"));
        Assert.assertEquals(2, countly.runs.open.size());
        while (!countly.runs.open.isEmpty()) {
            System.gc();
            AiTestSdk.tick();
        }

        Assert.assertEquals(Collections.singletonList("success kept"), FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "text_output_preview"));
    }

    /**
     * A call that the app stops is no error of the model: it cancelled the call, or interrupted the thread that waits. The
     * library wraps the reason, and the thread stays interrupted.
     */
    @Test
    public void aCallThatTheAppStops_isIncompleteWithoutAnError() {
        library.call(null).failed(new RuntimeException("Interrupted during action execution", new RuntimeException(new InterruptedException())));
        library.call(null).failed(new CancellationException("by the app"));
        FakeLangChain4j.Call interrupted = library.call(null);
        Thread.currentThread().interrupt();
        interrupted.failed(new RuntimeException("closed"));
        Assert.assertTrue(Thread.interrupted());

        Assert.assertEquals(Collections.nCopies(3, "incomplete not_reported null"),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "finish_reason", "error"));
    }

    /**
     * The prompt callback of the app runs while a run is recorded. Other threads can use the listener meanwhile, so no lock
     * is held there.
     *
     * @throws IOException when the SDK can't start
     */
    @Test(timeout = 60_000)
    public void whileThePromptCallbackRuns_otherCallsGoOn() throws IOException {
        List<String> recorded = new CopyOnWriteArrayList<>();
        AiTestSdk.start(config -> config.ai.setPromptCallback(info -> {
            CountDownLatch went = new CountDownLatch(1);
            new Thread(() -> {
                library.call(library.started(FakeLangChain4j.invocation()));
                went.countDown();
            }).start();
            recorded.add(info.getStatus() + " " + awaitQuietly(went));
        }));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer("one"));

        library.completed(run);
        library.call(null).answered(FakeLangChain4j.answer("two"));

        Assert.assertEquals(Arrays.asList("success true", "success true"), recorded);
    }

    /**
     * A number of a recorded event.
     *
     * @param event the segmentation
     * @param name the field
     * @return its value
     */
    private static double number(Map<String, Object> event, String name) {
        return ((Number) event.get(name)).doubleValue();
    }

    /**
     * Waits a few seconds at most.
     *
     * @param latch what to wait for
     * @return whether it came
     */
    private static boolean awaitQuietly(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            return false;
        }
    }
}
