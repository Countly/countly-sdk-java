package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.TokenStream;
import java.io.File;
import java.io.IOException;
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
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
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
