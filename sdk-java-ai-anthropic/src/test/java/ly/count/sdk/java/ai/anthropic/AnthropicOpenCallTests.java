package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.http.StreamResponse;
import com.anthropic.models.messages.RawMessageStreamEvent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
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
     * Reads the start of a stream in a frame of its own, so nothing on the stack of the test holds the stream.
     */
    private void readThreeEventsAndDrop() {
        Iterator<RawMessageStreamEvent> events = api.client().messages().createStreaming(FakeAnthropic.message()).stream().iterator();
        for (int i = 0; i < 3; i++) {
            events.next();
        }
    }
}
