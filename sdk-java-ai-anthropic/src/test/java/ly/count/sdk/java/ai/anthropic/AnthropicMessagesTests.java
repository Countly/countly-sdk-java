package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.SseException;
import com.anthropic.models.messages.RawMessageStreamEvent;
import java.io.IOException;
import java.util.Arrays;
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
     * Other vendors and gateways offer the same API: the vendor in the name of the model that answered is the provider, else the
     * one in the name of the requested model, else Anthropic.
     */
    @Test
    public void theProvider_isTheVendorInTheModelName() {
        String[][] models = { { "deepseek-chat", "deepseek-chat" }, { "my-deployment", "grok-4" }, { "meta-llama/llama-3.3-70b", "served-model" },
            { "my-deployment", "served-model" } };
        for (String[] model : models) {
            api.answer(FakeAnthropic.MESSAGE.replace("claude-sonnet-4-5-20250929", model[1]));
            api.client().messages().create(FakeAnthropic.message().toBuilder().model(model[0]).build());
        }

        Assert.assertEquals(Arrays.asList("deepseek", "xai", "meta", "anthropic"), FakeAnthropic.calls("provider"));
    }

    /**
     * The output count at the start of a stream is a placeholder. A stream that is left before the real one came has no output
     * count, and a server that reports no input count gets none made up.
     */
    @Test
    public void countsThatTheAnswerDoesNotState_areLeftOut() {
        api.stream(FakeAnthropic.started("Hel"));
        read(api.client().messages().createStreaming(FakeAnthropic.message()));
        String[] whole = FakeAnthropic.whole("Hello");
        whole[0] = whole[0].replace("\"input_tokens\":20,", "");
        api.stream(whole);
        read(api.client().messages().createStreaming(FakeAnthropic.message()));
        api.answer(FakeAnthropic.message("[]", "{'cache_read_input_tokens':5,'output_tokens':2}"));
        api.client().messages().create(FakeAnthropic.message());

        Assert.assertEquals(Arrays.asList("20 null 20 priced", "null 2 2 no_usage", "null 2 2 no_usage"),
            FakeAnthropic.calls("usage_input", "usage_output", "usage_total", "cost_priced"));
    }

    /**
     * The thinking tokens are the reasoning part of the output, whole or streamed.
     */
    @Test
    public void thinkingTokens_areTheReasoningPartOfTheOutput() {
        String output = "'output_tokens':100,'output_tokens_details':{'thinking_tokens':60}}";
        api.answer(FakeAnthropic.message("[]", "{'input_tokens':20," + output));
        api.client().messages().create(FakeAnthropic.message());
        String[] whole = FakeAnthropic.whole("Hello");
        whole[4] = whole[4].replace("{\"output_tokens\":2}", FakeAnthropic.json("{" + output));
        api.stream(whole);
        read(api.client().messages().createStreaming(FakeAnthropic.message()));

        Assert.assertEquals(Collections.nCopies(2, "20 100 40 60 120"),
            FakeAnthropic.calls("usage_input", "usage_output", "usage_output_text", "usage_reasoning", "usage_total"));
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
