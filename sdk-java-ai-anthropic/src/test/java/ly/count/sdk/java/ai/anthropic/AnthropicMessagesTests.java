package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.SseException;
import com.anthropic.models.messages.RawMessageStreamEvent;
import java.io.IOException;
import java.util.Collections;
import java.util.stream.Stream;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What is read from a message, whole or streamed.
 */
public class AnthropicMessagesTests {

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
     * A stream can break with an error event, which the library throws. The record has the provider's own text.
     */
    @Test
    public void aStreamThatBreaksWithAnError_hasTheTextOfTheProvider() {
        String[] started = FakeAnthropic.started("Hel");
        api.stream(started[0], started[1], started[2], FakeAnthropic.json("{'type':'error','error':{'type':'overloaded_error','message':'Overloaded'}}"));

        Assert.assertThrows(SseException.class, () -> read(api.client().messages().createStreaming(FakeAnthropic.message())));

        Assert.assertEquals(Collections.singletonList("error Overloaded Hel"), FakeAnthropic.calls("status", "error", "text_output_preview"));
    }

    /**
     * Reads a stream to its end.
     *
     * @param stream the stream
     */
    private static void read(StreamResponse<RawMessageStreamEvent> stream) {
        try (Stream<RawMessageStreamEvent> events = stream.stream()) {
            events.forEach(event -> {
            });
        }
    }
}
