package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.JsonValue;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.models.messages.RawMessageStreamEvent;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * How a streamed message ended: whether its last event came decides, not who closed it or how.
 */
public class AnthropicStreamTests {

    private FakeAnthropic api;

    /**
     * Starts the local API server and the SDK at observability level 2.
     *
     * @throws IOException when the server or the SDK can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeAnthropic();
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
     * A stream that ends without a stop reason was cut, also when nothing threw.
     */
    @Test
    public void aStreamWithoutItsStopReason_isIncomplete() {
        api.stream(FakeAnthropic.started("Hel"));

        Assert.assertEquals(4, open().stream().count());

        Assert.assertEquals(Collections.singletonList("incomplete not_reported Hel"), calls());
    }

    /**
     * An app that closes the stream before the stop reason left the message, one that closes it after the stop reason has
     * the whole message. It can close the library's stream or the stream of Java's own.
     */
    @Test
    public void theStopReason_decidesWhenTheAppClosesTheStream() {
        for (int events : new int[] { 3, 5 }) {
            api.stream(FakeAnthropic.whole("Hel"));
            try (StreamResponse<RawMessageStreamEvent> stream = open()) {
                read(stream.stream().iterator(), events);
            }
            api.stream(FakeAnthropic.whole("Hel"));
            try (Stream<RawMessageStreamEvent> stream = open().stream()) {
                read(stream.iterator(), events);
            }
        }

        Assert.assertEquals(Arrays.asList("incomplete not_reported Hel", "incomplete not_reported Hel", "success stop Hel", "success stop Hel"), calls());
    }

    /**
     * An app can iterate the library's stream itself, in each way that Java has for it.
     */
    @Test
    public void aStreamThatTheAppIterates_isRecorded() {
        for (Consumer<StreamResponse<RawMessageStreamEvent>> way : Arrays.<Consumer<StreamResponse<RawMessageStreamEvent>>>asList(
            stream -> read(stream.iterator(), 6),
            stream -> stream.forEach(event -> { }),
            stream -> stream.spliterator().forEachRemaining(event -> { }))) {
            api.stream(FakeAnthropic.whole("Hel"));
            try (StreamResponse<RawMessageStreamEvent> stream = open()) {
                way.accept(stream);
            }
        }

        Assert.assertEquals(Collections.nCopies(3, "success stop Hel"), calls());
    }

    /**
     * The last event of a message ends its call at once.
     */
    @Test
    public void theLastEvent_endsTheCall() {
        api.stream(FakeAnthropic.whole("Hel"));
        try (StreamResponse<RawMessageStreamEvent> stream = open()) {
            Iterator<RawMessageStreamEvent> events = stream.stream().iterator();
            read(events, 5);
            Assert.assertEquals(Collections.emptyList(), calls());
            read(events, 1);
            Assert.assertEquals(Collections.singletonList("success stop Hel"), calls());
        }

        Assert.assertEquals(1, calls().size());
    }

    /**
     * The library streams every streaming call, whatever the app put into the body.
     */
    @Test
    public void aStreamingCall_isReportedAsStreamed() {
        api.stream(FakeAnthropic.whole("Hello"));

        api.client().messages().createStreaming(FakeAnthropic.message().toBuilder().putAdditionalBodyProperty("stream", JsonValue.from(false)).build())
            .stream().forEach(event -> { });

        Assert.assertEquals(Collections.singletonList("success true"), FakeAnthropic.calls("status", "config_stream"));
    }

    /**
     * The longest preview says whether the streamed text went on after it.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void theLongestPreview_saysWhetherTheTextWasLonger() throws IOException {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2).ai.setTextPreviewLength(8192));
        String longest = String.join("", Collections.nCopies(8192, "a"));
        String delta = "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"%s\"}}";
        api.stream(String.format(delta, longest));
        api.stream(String.format(delta, longest), String.format(delta, "a"));
        Assert.assertEquals(1, open().stream().count());
        Assert.assertEquals(2, open().stream().count());

        Assert.assertEquals(Arrays.asList("complete", "truncated"), FakeAnthropic.calls("text_output_preview_state"));
    }

    /**
     * Opens the next stream of the server.
     *
     * @return the observed stream
     */
    private StreamResponse<RawMessageStreamEvent> open() {
        return api.client().messages().createStreaming(FakeAnthropic.message());
    }

    /**
     * Reads some events.
     *
     * @param events the events
     * @param count how many
     */
    private static void read(Iterator<RawMessageStreamEvent> events, int count) {
        for (int i = 0; i < count; i++) {
            events.next();
        }
    }

    /**
     * The outcome, the finish reason and the text of each call.
     *
     * @return the calls
     */
    private static List<String> calls() {
        return FakeAnthropic.calls("status", "finish_reason", "text_output_preview");
    }
}
