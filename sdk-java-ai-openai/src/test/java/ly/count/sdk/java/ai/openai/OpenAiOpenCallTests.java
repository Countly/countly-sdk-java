package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClient;
import com.openai.core.http.StreamResponse;
import com.openai.models.chat.completions.ChatCompletionChunk;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Whose a call is, and what becomes of one that is still open when something else happens.
 */
public class OpenAiOpenCallTests {

    private FakeOpenAi api;

    /**
     * Starts the local API server.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeOpenAi();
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
     * The providers answer for the thread that makes the call. A stream that another thread reads later, while the first
     * one serves the next user, is recorded for the user and the run of its call.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test
    public void aStreamReadOnAnotherThread_belongsToTheUserWhoStartedIt() throws Exception {
        ThreadLocal<String> user = new ThreadLocal<>();
        AtomicInteger asked = new AtomicInteger();
        AiTestSdk.start(config -> {
            config.enableBackendMode();
            config.ai.setDeviceIdProvider(() -> {
                asked.incrementAndGet();
                return user.get();
            });
            config.ai.setRunIdProvider(() -> "run-of-" + user.get());
        });
        api.stream(FakeOpenAi.chunk("Hi", null), FakeOpenAi.chunk(null, "stop"), "[DONE]");

        user.set("alice");
        StreamResponse<ChatCompletionChunk> stream = api.client().chat().completions().createStreaming(FakeOpenAi.chat());
        user.set("bob");
        List<ChatCompletionChunk> chunks = Collections.synchronizedList(new ArrayList<>());
        Thread reader = new Thread(() -> stream.stream().forEach(chunks::add));
        reader.start();
        reader.join();

        Assert.assertEquals(2, chunks.size());
        Map<String, List<Map<String, Object>>> recorded = AiTestSdk.backendEvents();
        Assert.assertEquals(Collections.singleton("alice"), recorded.keySet());
        Assert.assertEquals(1, recorded.get("alice").size());
        Assert.assertEquals("run-of-alice", recorded.get("alice").get(0).get("run_id"));
        Assert.assertEquals(1, asked.get());
    }

    /**
     * A failure while a call is recorded only loses the record. This one is in the app's own prompt callback.
     *
     * @throws Exception when the SDK or the server can't start
     */
    @Test
    public void aFailureOfTheRecord_doesNotReachTheCall() throws Exception {
        AiTestSdk.start(config -> config.ai.setPromptCallback(info -> {
            throw new NoClassDefFoundError("a class of the app");
        }));
        api.answer(FakeOpenAi.COMPLETION);
        api.stream(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk(null, "stop"));

        Assert.assertNotNull(api.client().chat().completions().create(FakeOpenAi.chat()));
        Assert.assertEquals(2, api.client().chat().completions().createStreaming(FakeOpenAi.chat()).stream().count());
    }

    /**
     * A stop has the calls recorded that are still open: a stream that the app reads and a call that waits for its answer.
     * What comes in afterwards still reaches the app and records nothing.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test
    public void stop_recordsTheCallsThatAreStillOpen() throws Exception {
        File folder = AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        CountDownLatch waits = new CountDownLatch(1);
        CountDownLatch answers = new CountDownLatch(1);
        List<Object> answered = new CopyOnWriteArrayList<>();
        OpenAIClient slow = FakeOpenAi.clientReturning(() -> {
            waits.countDown();
            awaitQuietly(answers);
            return null;
        });
        Iterator<ChatCompletionChunk> chunks = openStream("Hel", "lo");
        chunks.next();
        Thread waiting = new Thread(() -> answered.add(String.valueOf(slow.chat().completions().create(FakeOpenAi.chat()))));
        waiting.start();
        waits.await();

        Countly.instance().stop();
        answers.countDown();
        waiting.join();
        chunks.next();
        Assert.assertFalse(chunks.hasNext());

        Assert.assertEquals(Collections.singletonList("null"), answered);
        AiTestSdk.start(folder, config -> config.ai.setObservabilityLevel(2));
        Assert.assertEquals(Arrays.asList("incomplete Hel", "incomplete null"), FakeOpenAi.calls("status", "text_output_preview"));
    }

    /**
     * An open stream belongs to the user who started it, so it is recorded before the user changes, and only there.
     *
     * @throws Exception when the SDK can't start
     */
    @Test
    public void anotherUser_hasTheOpenStreamRecordedForTheOldOne() throws Exception {
        List<String> recorded = new ArrayList<>();
        AiTestSdk.start(config -> config.setCustomDeviceId("alice")
            .ai.setPromptCallback(info -> recorded.add(info.getStatus() + " " + Countly.instance().deviceId().getID())));
        Iterator<ChatCompletionChunk> chunks = openStream("Hel", "lo");
        chunks.next();

        Countly.instance().deviceId().changeWithoutMerge("bob");
        chunks.next();

        Assert.assertFalse(chunks.hasNext());
        Assert.assertEquals(Collections.singletonList("incomplete alice"), recorded);
    }

    /**
     * The outcome of a stream that the app closes is known before the library closes it. When the user changes in between, the
     * call is recorded with that outcome for the user who made it.
     *
     * @throws Exception when the SDK can't start
     */
    @Test
    public void aChangeOfTheUserWhileAStreamCloses_doesNotLoseTheCall() throws Exception {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(2));
        StreamResponse<ChatCompletionChunk> stream = FakeOpenAi.clientReturning(() -> new FakeOpenAi.Chunks(FakeOpenAi.chunk("Hel", null)) {
            @Override
            public void close() {
                Countly.instance().deviceId().changeWithoutMerge("bob");
            }
        }).chat().completions().createStreaming(FakeOpenAi.chat());
        stream.stream().iterator().next();

        stream.close();

        Assert.assertEquals("bob", Countly.instance().deviceId().getID());
        Assert.assertEquals(Collections.singletonList("incomplete Hel"), FakeOpenAi.callsOf("alice", "status", "text_output_preview"));
        Assert.assertEquals(Collections.emptyList(), FakeOpenAi.callsOf("bob", "status"));
    }

    /**
     * Closing a stream breaks it for a thread that still reads it. The app left the call then, so it is incomplete and no error.
     *
     * @throws Exception when the SDK can't start
     */
    @Test
    public void aStreamThatIsClosedWhileItIsRead_isNoError() throws Exception {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        List<Iterator<ChatCompletionChunk>> reader = new ArrayList<>();
        StreamResponse<ChatCompletionChunk> stream = FakeOpenAi.clientReturning(() -> new FakeOpenAi.Chunks(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk("lo", null)) {
            private boolean closed = false;

            @Override
            public Stream<ChatCompletionChunk> stream() {
                return super.stream().peek(chunk -> {
                    if (closed) {
                        throw new IllegalStateException("stream closed");
                    }
                });
            }

            @Override
            public void close() {
                closed = true;
                Assert.assertThrows(IllegalStateException.class, () -> reader.get(0).next());
            }
        }).chat().completions().createStreaming(FakeOpenAi.chat());
        reader.add(stream.stream().iterator());
        reader.get(0).next();

        stream.close();

        Assert.assertEquals(Collections.singletonList("incomplete Hel null"), FakeOpenAi.calls("status", "text_output_preview", "error"));
    }

    /**
     * A stream can end on one thread while another one changes the user. The call is recorded then with the end of its stream,
     * for the user who made it.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test(timeout = 60_000)
    public void aStreamThatEndsWhileTheUserChanges_isRecordedForTheUserBefore() throws Exception {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(2));
        List<Iterator<ChatCompletionChunk>> open = new ArrayList<>();
        AiTestSdk.whenTheOpenCallsEnd(() -> open.get(0).forEachRemaining(chunk -> {
        }));
        open.add(FakeOpenAi.clientReturning(() -> new FakeOpenAi.Chunks(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk("lo", "stop")))
            .chat().completions().createStreaming(FakeOpenAi.chat()).stream().iterator());
        open.get(0).next();

        Countly.instance().deviceId().changeWithoutMerge("bob");
        AiTestSdk.waitForTheOthers();

        Assert.assertEquals(Collections.singletonList("success Hello"), FakeOpenAi.callsOf("alice", "status", "text_output_preview"));
        Assert.assertEquals(Collections.emptyList(), FakeOpenAi.callsOf("bob", "status"));
    }

    /**
     * A call is recorded only when the consent for events holds from its start to its end. One that starts without it is not,
     * and neither is one during which it is removed, also when it comes back before the end. The app reads every answer.
     *
     * @throws Exception when the SDK can't start
     */
    @Test
    public void theConsentChangesDuringAStream_dropsTheCall() throws Exception {
        AiTestSdk.start(config -> config.setRequiresConsent(true).ai.setObservabilityLevel(2));
        Iterator<ChatCompletionChunk> before = openStream("be", "fore");
        before.next();
        Countly.onConsent(Config.Feature.Events);
        Iterator<ChatCompletionChunk> during = openStream("dur", "ing");
        during.next();
        Countly.onConsentRemoval(Config.Feature.Events);
        Countly.onConsent(Config.Feature.Events);
        for (Iterator<ChatCompletionChunk> chunks : Arrays.asList(before, during, openStream("af", "ter"))) {
            chunks.next();
            chunks.forEachRemaining(chunk -> {
            });
        }

        Assert.assertEquals(Collections.singletonList("after"), FakeOpenAi.calls("text_output_preview"));
    }

    /**
     * A stream that the app drops without closing it is recorded by the SDK's timer, with the time until its last chunk.
     *
     * @throws Exception when the SDK can't start
     */
    @Test(timeout = 60_000)
    public void aDroppedStream_isRecordedByTheTimer() throws Exception {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        long before = System.nanoTime();
        WeakReference<Object> dropped = readOneChunkAndDrop();
        double untilTheChunk = (System.nanoTime() - before) / 1_000_000.0;

        while (dropped.get() != null) {
            System.gc();
        }
        while (AiTestSdk.keys().isEmpty()) {
            System.gc();
            AiTestSdk.tick();
        }

        Assert.assertEquals(Collections.singletonList("incomplete Hel"), FakeOpenAi.calls("status", "text_output_preview"));
        Object latency = AiTestSdk.events(FakeOpenAi.INTERACTION).get(0).get("latency_total");
        Assert.assertTrue(latency + " of " + untilTheChunk, ((Number) latency).doubleValue() <= untilTheChunk);
    }

    /**
     * The SDK lets go of a call that is over, whether the call ends before the app has the object it reads the answer from or
     * after that. A process that makes calls for days would keep them all.
     *
     * @throws Exception when the SDK can't start
     */
    @Test(timeout = 30_000)
    public void aCallThatIsOver_isNotKept() throws Exception {
        for (boolean keepsFirst : new boolean[] { false, true }) {
            AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
            Object readByApp = new Object();
            WeakReference<Object> call = endAndKeep(readByApp, keepsFirst);

            while (call.get() != null) {
                System.gc();
            }

            Assert.assertEquals(Collections.singletonList("incomplete"), FakeOpenAi.calls("status"));
            Assert.assertNotNull(readByApp);
        }
    }

    /**
     * The timer finds a dropped stream some time after the app read its last item. The call ended with that item.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test(timeout = 30_000)
    public void aDroppedStream_endsWithTheLastItemThatWasRead() throws Exception {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        long before = System.nanoTime();
        WeakReference<Object> stream = readOneItemAndDrop();
        long read = System.currentTimeMillis();
        double latency = (System.nanoTime() - before) / 1_000_000.0;
        TimeUnit.MILLISECONDS.sleep(500);

        while (stream.get() != null || AiTestSdk.keys().isEmpty()) {
            System.gc();
            AiTestSdk.tick();
        }

        Assert.assertTrue(AiTestSdk.timestamps().get(0) <= read);
        Assert.assertTrue(((Number) AiTestSdk.events(FakeOpenAi.INTERACTION).get(0).get("latency_total")).doubleValue() <= latency);
    }

    /**
     * The app closes the body of an answer while another thread reads it. The error that this thread gets is not one of the call.
     *
     * @throws Exception when the SDK can't start
     */
    @Test
    public void aBodyThatIsClosedWhileItIsRead_isNoError() throws Exception {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        ReadAlong[] read = new ReadAlong[1];
        InputStream body = new InputStream() {
            private boolean closed = false;

            @Override
            public int read() throws IOException {
                if (closed) {
                    throw new IOException("closed");
                }
                return ' ';
            }

            @Override
            public void close() {
                closed = true;
                Assert.assertThrows(IOException.class, () -> read[0].read());
            }
        };
        read[0] = new ReadAlong(body, this, startedCall());

        read[0].read();
        read[0].close();

        Assert.assertEquals(Collections.singletonList("incomplete null"), FakeOpenAi.calls("status", "error"));
    }

    /**
     * The prompt callback of the app runs on the thread that ends the call. Another thread can change the user meanwhile,
     * so the adapter holds no lock there, and the call is recorded once.
     *
     * @throws Exception when the SDK can't start
     */
    @Test(timeout = 60_000)
    public void aChangeOfTheUserWhileThePromptCallbackRuns_doesNotHang() throws Exception {
        List<String> recorded = new CopyOnWriteArrayList<>();
        AiTestSdk.start(config -> config.ai.setPromptCallback(info -> {
            CountDownLatch changed = new CountDownLatch(1);
            new Thread(() -> {
                Countly.instance().deviceId().changeWithoutMerge("bob");
                changed.countDown();
            }).start();
            recorded.add(info.getStatus() + " " + awaitQuietly(changed));
        }));
        Iterator<ChatCompletionChunk> chunks = openStream("Hel", "lo");
        chunks.next();
        chunks.next();

        Assert.assertFalse(chunks.hasNext());
        Assert.assertEquals(1, recorded.size());
        Assert.assertTrue(recorded.get(0), recorded.get(0).endsWith(" true"));
        Assert.assertEquals("bob", Countly.instance().deviceId().getID());
    }

    /**
     * Opens a stream of a client without a server.
     *
     * @param texts the text of each chunk
     * @return its chunks
     */
    private static Iterator<ChatCompletionChunk> openStream(String... texts) {
        String[] chunks = new String[texts.length];
        for (int i = 0; i < texts.length; i++) {
            chunks[i] = FakeOpenAi.chunk(texts[i], null);
        }
        return FakeOpenAi.clientReturning(() -> new FakeOpenAi.Chunks(chunks)).chat().completions().createStreaming(FakeOpenAi.chat()).stream().iterator();
    }

    /**
     * Starts a streamed call that no request belongs to.
     *
     * @return the call
     */
    private static ObservedCall startedCall() {
        return new ChatCall(AiAdapterCalls.start(CountlyOpenAI.ADAPTER, "9.9.9", null, null), null, null, true);
    }

    /**
     * Ends a call and has the SDK keep it, in a frame of its own, so nothing on the stack of the test holds it.
     *
     * @param readByApp the object the app reads the answer from
     * @param keepsFirst whether the SDK keeps the call before it ends
     * @return the call, for as long as something else holds it
     */
    private static WeakReference<Object> endAndKeep(Object readByApp, boolean keepsFirst) {
        ObservedCall call = startedCall();
        if (keepsFirst) {
            call.keep(readByApp);
        }
        call.end(null);
        if (!keepsFirst) {
            call.keep(readByApp);
        }
        return new WeakReference<>(call);
    }

    /**
     * Reads one item of a stream in a frame of its own, so nothing on the stack of the test holds the stream.
     *
     * @return the stream, for as long as something else holds it
     */
    private static WeakReference<Object> readOneItemAndDrop() {
        Object readByApp = new Object();
        ObservedCall call = startedCall();
        call.keep(readByApp);
        call.onItem(Collections.singletonMap("no", "text"));
        return new WeakReference<>(readByApp);
    }

    /**
     * Reads one chunk of a stream in a frame of its own, so nothing on the stack of the test holds the stream.
     *
     * @return the stream, for as long as something else holds it
     */
    private static WeakReference<Object> readOneChunkAndDrop() {
        Iterator<ChatCompletionChunk> chunks = openStream("Hel", "lo");
        chunks.next();
        return new WeakReference<>(chunks);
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
