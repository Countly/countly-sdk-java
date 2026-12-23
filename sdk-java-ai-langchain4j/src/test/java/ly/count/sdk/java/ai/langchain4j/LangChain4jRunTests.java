package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
import ly.count.sdk.java.internal.TimeUtils;
import ly.count.sdk.java.internal.ai.AiInteraction;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What belongs to a run, and how much is kept of it.
 */
public class LangChain4jRunTests {

    private File folder;
    private CountlyLangChain4j countly;
    private FakeLangChain4j library;

    /**
     * An AI service with one method.
     */
    interface Assistant {
        /**
         * Answers a message.
         *
         * @param message the message
         * @return the answer
         */
        String chat(String message);
    }

    /**
     * The tools of the service.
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
     * The index of a call says when it was made in its run, also when several run at the same time and a later one answers
     * first.
     */
    @Test
    public void aCall_isCountedWhenItStarts() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        FakeLangChain4j.Call first = library.call(run);
        FakeLangChain4j.Call second = library.call(run);
        second.answered(FakeLangChain4j.answer("second"));
        first.answered(FakeLangChain4j.answer("first"));
        library.completed(run);

        Assert.assertEquals(Arrays.asList("1 second", "0 first"), calls("generation_index", "text_output_preview"));
    }

    /**
     * The start of a run is not seen when a part of the service, like the provider of its system message, calls a model
     * before it. Such a call is recorded when it answers, because it can't be known whether an end comes. All calls of the
     * run are counted all the same, and nothing of it is left behind.
     */
    @Test
    public void aRunWhoseStartWasNotSeenYet_countsItsCalls() {
        InvocationContext run = FakeLangChain4j.invocation();
        library.call(run).answered(FakeLangChain4j.answer("one"));
        library.call(run).answered(FakeLangChain4j.answer("two"));
        String id = run.invocationId().toString();
        Assert.assertEquals(Arrays.asList("0 one " + id, "1 two " + id), calls("generation_index", "text_output_preview", "run_id"));

        library.started(run);
        library.call(run).answered(FakeLangChain4j.answer("three"));
        Assert.assertEquals(2, calls("run_id").size());
        library.completed(run);

        Assert.assertEquals(Arrays.asList("0 one " + id, "1 two " + id, "2 three " + id), calls("generation_index", "text_output_preview", "run_id"));
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
    }

    /**
     * A call can go on after its run ended, when the app does not wait for it. It is recorded when it answers, with the
     * duration of the run, which took at least as long as the call did.
     */
    @Test
    public void aCallThatEndsAfterItsRun_hasTheDurationOfTheRun() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        FakeLangChain4j.Call before = library.call(run);
        spin(5);
        FakeLangChain4j.Call late = library.call(run);
        library.completed(run);
        Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());

        late.answered(FakeLangChain4j.answer("late"));
        spin(20);
        before.answered(FakeLangChain4j.answer("later"));

        Assert.assertEquals(Arrays.asList("1 late success", "0 later success"), calls("generation_index", "text_output_preview", "status"));
        List<Map<String, Object>> events = AiTestSdk.events(FakeLangChain4j.INTERACTION);
        Assert.assertTrue(number(events.get(0), "run_latency_total") >= 5);
        Assert.assertTrue(number(events.get(1), "run_latency_total") >= 25);
        Assert.assertEquals(number(events.get(1), "latency_total"), number(events.get(1), "run_latency_total"), 0);
    }

    /**
     * The calls and tools of a run are recorded when it ends, but each has the time it ended at itself. The clock of the SDK
     * gives every time once, so the times that the test takes in between tell their order.
     */
    @Test
    public void whatWaitsForTheEndOfARun_keepsItsOwnTime() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        List<Long> between = new ArrayList<>();
        between.add(TimeUtils.uniqueTimestampMs());
        library.call(run).answered(FakeLangChain4j.answer("one"));
        between.add(TimeUtils.uniqueTimestampMs());
        library.ran(run, FakeLangChain4j.request("call_8", "look", "A-7"), null);
        between.add(TimeUtils.uniqueTimestampMs());
        library.call(run).failed(new IllegalStateException("two"));
        between.add(TimeUtils.uniqueTimestampMs());
        library.ran(run, FakeLangChain4j.request("call_9", "look", "B-1"), null);
        between.add(TimeUtils.uniqueTimestampMs());
        library.completed(run);

        List<Long> calls = AiTestSdk.times(FakeLangChain4j.INTERACTION);
        List<Long> tools = AiTestSdk.times(FakeLangChain4j.TOOL_USED);
        List<Long> all = new ArrayList<>(between);
        all.addAll(calls);
        all.addAll(tools);
        Collections.sort(all);
        Assert.assertEquals(Arrays.asList(between.get(0), calls.get(0), between.get(1), tools.get(0), between.get(2), calls.get(1), between.get(3),
            tools.get(1), between.get(4)), all);
    }

    /**
     * A run keeps its last 100 calls and its last 100 tools that no model asked for. The older ones are recorded before it
     * ends, without its duration.
     */
    @Test
    public void aRunThatKeepsTooMuch_recordsTheOldestEarly() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());
            library.call(run).answered(FakeLangChain4j.answer("answer " + i));
            all.add(String.valueOf(i));
        }
        Assert.assertEquals(Collections.singletonList("0"), calls("generation_index"));
        for (int i = 0; i < 101; i++) {
            Assert.assertEquals(Collections.emptyList(), tools("call_id"));
            library.ran(run, FakeLangChain4j.request("call_" + i, "look", "A-7"), null);
        }
        Assert.assertEquals(Collections.singletonList("call_0"), tools("call_id"));
        spin(5);
        library.completed(run);

        Assert.assertEquals(all, calls("generation_index"));
        Assert.assertEquals(101, tools("call_id").size());
        Assert.assertEquals("call_100", tools("call_id").get(100));
        List<Map<String, Object>> events = AiTestSdk.events(FakeLangChain4j.INTERACTION);
        Assert.assertEquals(events.get(0).get("latency_total"), events.get(0).get("run_latency_total"));
        Assert.assertTrue(number(events.get(1), "run_latency_total") >= 5);
    }

    /**
     * The library does not tell the end of every run, and the app can hold on to a stream that it never starts. With too
     * many open runs the oldest one ends, and what it kept is recorded.
     */
    @Test
    public void tooManyRuns_endTheOldest() {
        List<InvocationContext> runs = new ArrayList<>();
        runs.add(library.started(FakeLangChain4j.invocation()));
        WeakReference<Invocation> oldest = new WeakReference<>(countly.runs.open.get(runs.get(0).invocationId().toString()));
        library.call(runs.get(0)).answered(FakeLangChain4j.answer("kept"));
        FakeLangChain4j.Call open = library.call(runs.get(0));
        for (int i = 1; i < 10_000; i++) {
            runs.add(library.started(FakeLangChain4j.invocation()));
        }
        Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());

        runs.add(library.started(FakeLangChain4j.invocation()));
        Assert.assertEquals(Collections.singletonList("0 kept"), calls("generation_index", "text_output_preview"));
        Assert.assertEquals(10_000, countly.runs.open.size());

        open.answered(FakeLangChain4j.answer("late"));
        Assert.assertEquals(Arrays.asList("0 kept", "1 late"), calls("generation_index", "text_output_preview"));
        for (int i = 0; i < 50 && oldest.get() != null; i++) {
            System.gc();
        }
        Assert.assertNull(oldest.get());
        for (InvocationContext run : runs) {
            library.completed(run);
        }
        Assert.assertEquals(2, calls("run_id").size());
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
    }

    /**
     * A run can go on after the SDK stopped and started again. The rest of it is recorded for the user and the conversation
     * that the app named when the run started, and its calls are counted on.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aRun_goesOnAfterTheSdkStoppedAndStarted() throws IOException {
        AiTestSdk.start(config -> config.enableBackendMode().ai.setObservabilityLevel(2));
        InvocationContext run = library.started(FakeLangChain4j.invocation("countly_device_id", "ada", "countly_thread_id", "chat-1"));
        library.call(run).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")));

        Countly.instance().stop();
        library.call(run).answered(FakeLangChain4j.answer("while the SDK was off"));
        AiTestSdk.start(config -> config.enableBackendMode().ai.setObservabilityLevel(2));
        library.call(run).answered(FakeLangChain4j.answer("one"));
        library.call(run).answered(FakeLangChain4j.answer("two"));
        Assert.assertEquals(Collections.emptyMap(), AiTestSdk.backendEvents());
        library.completed(run);

        Map<String, List<Map<String, Object>>> events = AiTestSdk.backendEvents();
        Assert.assertEquals(Collections.singleton("ada"), events.keySet());
        List<String> rows = new ArrayList<>();
        for (Map<String, Object> event : events.get("ada")) {
            rows.add(FakeLangChain4j.row(event, "generation_index", "text_output_preview", "thread_id", "run_id"));
        }
        String id = run.invocationId().toString();
        Assert.assertEquals(Arrays.asList("1 one chat-1 " + id, "2 two chat-1 " + id), rows);
        Assert.assertEquals(Collections.emptyMap(), countly.runs.open);
    }

    /**
     * An app can give the listener to its model and to its service twice. Every call is recorded once all the same, and
     * none is left open.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aListenerThatIsThereTwice_recordsOnce() throws IOException {
        library.listeners.add(countly);
        ChatModel model = library.model(() -> FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")),
            () -> FakeLangChain4j.answer("It shipped."));
        Assistant assistant = AiServices.builder(Assistant.class).chatModel(model).tools(new Tools()).registerListeners(countly.aiServiceListeners())
            .registerListeners(countly.aiServiceListeners()).build();

        Assert.assertEquals("It shipped.", assistant.chat("Where is A-7?"));
        Countly.instance().stop();

        AiTestSdk.start(folder, config -> config.ai.setObservabilityLevel(2));
        Assert.assertEquals(Arrays.asList("0 success tool_calls", "1 success stop"), calls("generation_index", "status", "finish_reason"));
        Assert.assertEquals(Collections.singletonList("call_1 success"), tools("call_id", "status"));
    }

    /**
     * Every call of a run holds the whole conversation, so a run keeps no more of each prompt than the longest preview can
     * show.
     *
     * @throws ReflectiveOperationException when the text can't be read
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aLongPrompt_isKeptAsLongAsAPreview() throws ReflectiveOperationException, IOException {
        AiTestSdk.start(config -> {
            config.ai.setObservabilityLevel(2);
            config.ai.setTextPreviewLength(8192);
        });
        String prompt = String.join("", Collections.nCopies(100_000, "ab"));
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run, prompt).answered(FakeLangChain4j.answer("Hello"));

        Field text = AiInteraction.class.getDeclaredField("textInput");
        text.setAccessible(true);
        Invocation kept = countly.runs.open.get(run.invocationId().toString());
        Assert.assertEquals(prompt.substring(0, 2 * 8192 + 1), text.get(kept.held.get(0).interaction));
        library.completed(run);
        Assert.assertEquals(Collections.singletonList(prompt.substring(0, 8191) + "\u2026"), calls("text_input_preview"));
    }

    /**
     * Some fields of the recorded model calls.
     *
     * @param names the fields
     * @return the values of each call
     */
    private static List<String> calls(String... names) {
        return FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, names);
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
     * Has some time go by.
     *
     * @param milliseconds how much at least
     */
    private static void spin(long milliseconds) {
        long started = System.nanoTime();
        while (System.nanoTime() - started < milliseconds * 1_000_000) {
            Thread.onSpinWait();
        }
    }
}
