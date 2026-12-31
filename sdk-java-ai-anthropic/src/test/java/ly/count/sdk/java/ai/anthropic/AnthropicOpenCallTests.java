package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.http.StreamResponse;
import com.anthropic.models.messages.RawMessageStreamEvent;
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
public class AnthropicOpenCallTests {

    private FakeAnthropic api;

    /**
     * Starts the local API server.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeAnthropic();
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
        api.stream(FakeAnthropic.whole("Hi"));

        user.set("alice");
        StreamResponse<RawMessageStreamEvent> stream = api.client().messages().createStreaming(FakeAnthropic.message());
        user.set("bob");
        List<RawMessageStreamEvent> events = Collections.synchronizedList(new ArrayList<>());
        Thread reader = new Thread(() -> stream.stream().forEach(events::add));
        reader.start();
        reader.join();

        Assert.assertEquals(6, events.size());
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
        api.answer(FakeAnthropic.MESSAGE);
        api.stream(FakeAnthropic.whole("Hel"));

        Assert.assertNotNull(api.client().messages().create(FakeAnthropic.message()));
        Assert.assertEquals(6, api.client().messages().createStreaming(FakeAnthropic.message()).stream().count());
    }

    /**
     * A stop has a stream recorded that the app still reads. What comes in afterwards still reaches the app and records
     * nothing.
     *
     * @throws Exception when the SDK can't start
     */
    @Test
    public void stop_recordsTheStreamThatIsStillOpen() throws Exception {
        File folder = AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        api.stream(FakeAnthropic.whole("Hel"));
        try (StreamResponse<RawMessageStreamEvent> stream = api.client().messages().createStreaming(FakeAnthropic.message())) {
            Iterator<RawMessageStreamEvent> events = stream.stream().iterator();
            for (int i = 0; i < 3; i++) {
                events.next();
            }

            Countly.instance().stop();

            for (int i = 0; i < 3; i++) {
                events.next();
            }
            Assert.assertFalse(events.hasNext());
        }

        AiTestSdk.start(folder, config -> config.ai.setObservabilityLevel(2));
        Assert.assertEquals(Collections.singletonList("incomplete Hel"), FakeAnthropic.calls("status", "text_output_preview"));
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
        api.stream(FakeAnthropic.started("Hel"));
        StreamResponse<RawMessageStreamEvent> answer = api.library().messages().createStreaming(FakeAnthropic.message());
        StreamResponse<RawMessageStreamEvent> stream = FakeAnthropic.clientReturning(() -> new StreamResponse<RawMessageStreamEvent>() {
            @Override
            public Stream<RawMessageStreamEvent> stream() {
                return answer.stream();
            }

            @Override
            public void close() {
                Countly.instance().deviceId().changeWithoutMerge("bob");
                answer.close();
            }
        }).messages().createStreaming(FakeAnthropic.message());
        Iterator<RawMessageStreamEvent> events = stream.stream().iterator();
        for (int i = 0; i < 3; i++) {
            events.next();
        }

        stream.close();

        Assert.assertEquals("bob", Countly.instance().deviceId().getID());
        Assert.assertEquals(Collections.singletonList("incomplete Hel"), FakeAnthropic.callsOf("alice", "status", "text_output_preview"));
        Assert.assertEquals(Collections.emptyList(), FakeAnthropic.callsOf("bob", "status"));
    }

    /**
     * Closing a stream breaks it for a thread that still reads it. The app left the call then, so it is incomplete and no error.
     *
     * @throws Exception when the SDK can't start
     */
    @Test
    public void aStreamThatIsClosedWhileItIsRead_isNoError() throws Exception {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        api.stream(FakeAnthropic.started("Hel"));
        StreamResponse<RawMessageStreamEvent> answer = api.library().messages().createStreaming(FakeAnthropic.message());
        List<Iterator<RawMessageStreamEvent>> reader = new ArrayList<>();
        StreamResponse<RawMessageStreamEvent> stream = FakeAnthropic.clientReturning(() -> new StreamResponse<RawMessageStreamEvent>() {
            private boolean closed = false;

            @Override
            public Stream<RawMessageStreamEvent> stream() {
                return answer.stream().peek(event -> {
                    if (closed) {
                        throw new IllegalStateException("stream closed");
                    }
                });
            }

            @Override
            public void close() {
                closed = true;
                Assert.assertThrows(IllegalStateException.class, () -> reader.get(0).next());
                answer.close();
            }
        }).messages().createStreaming(FakeAnthropic.message());
        reader.add(stream.stream().iterator());
        for (int i = 0; i < 3; i++) {
            reader.get(0).next();
        }

        stream.close();

        Assert.assertEquals(Collections.singletonList("incomplete Hel null"), FakeAnthropic.calls("status", "text_output_preview", "error"));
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
        List<Iterator<RawMessageStreamEvent>> open = new ArrayList<>();
        AiTestSdk.whenTheOpenCallsEnd(() -> open.get(0).forEachRemaining(event -> {
        }));
        open.add(openStream("Hello"));

        Countly.instance().deviceId().changeWithoutMerge("bob");
        AiTestSdk.waitForTheOthers();

        Assert.assertEquals(Collections.singletonList("success Hello"), FakeAnthropic.callsOf("alice", "status", "text_output_preview"));
        Assert.assertEquals(Collections.emptyList(), FakeAnthropic.callsOf("bob", "status"));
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
        Iterator<RawMessageStreamEvent> before = openStream("before");
        Countly.onConsent(Config.Feature.Events);
        Iterator<RawMessageStreamEvent> during = openStream("during");
        Countly.onConsentRemoval(Config.Feature.Events);
        Countly.onConsent(Config.Feature.Events);
        for (Iterator<RawMessageStreamEvent> events : Arrays.asList(before, during, openStream("after"))) {
            events.next();
            events.forEachRemaining(event -> {
            });
        }

        Assert.assertEquals(Collections.singletonList("success after"), FakeAnthropic.calls("status", "text_output_preview"));
    }

    /**
     * A stream that the app drops without closing it is recorded by the SDK's timer.
     *
     * @throws Exception when the SDK can't start
     */
    @Test(timeout = 60_000)
    public void aDroppedStream_isRecordedByTheTimer() throws Exception {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        api.stream(FakeAnthropic.whole("Hel"));
        readThreeEventsAndDrop();

        while (AiTestSdk.keys().isEmpty()) {
            System.gc();
            AiTestSdk.tick();
        }

        Assert.assertEquals(Collections.singletonList("incomplete Hel"), FakeAnthropic.calls("status", "text_output_preview"));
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

            Assert.assertEquals(Collections.singletonList("incomplete"), FakeAnthropic.calls("status"));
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
        Assert.assertTrue(((Number) AiTestSdk.events(FakeAnthropic.INTERACTION).get(0).get("latency_total")).doubleValue() <= latency);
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

        Assert.assertEquals(Collections.singletonList("incomplete null"), FakeAnthropic.calls("status", "error"));
    }

    /**
     * Opens a stream and reads its first event.
     *
     * @param text the text of the answer
     * @return the rest of its events
     */
    private Iterator<RawMessageStreamEvent> openStream(String text) {
        api.stream(FakeAnthropic.whole(text));
        Iterator<RawMessageStreamEvent> events = api.client().messages().createStreaming(FakeAnthropic.message()).stream().iterator();
        events.next();
        return events;
    }

    /**
     * Starts a streamed call that no request belongs to.
     *
     * @return the call
     */
    private static ObservedCall startedCall() {
        return new MessagesCall(AiAdapterCalls.start(CountlyAnthropic.ADAPTER, "9.9.9", null, null), null, null, true);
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
     * Reads the start of a stream in a frame of its own, so nothing on the stack of the test holds the stream.
     */
    private void readThreeEventsAndDrop() {
        Iterator<RawMessageStreamEvent> events = api.client().messages().createStreaming(FakeAnthropic.message()).stream().iterator();
        for (int i = 0; i < 3; i++) {
            events.next();
        }
    }
}
