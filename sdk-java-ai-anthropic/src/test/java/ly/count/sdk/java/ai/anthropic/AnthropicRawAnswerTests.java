package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.http.HttpResponse;
import com.anthropic.core.http.HttpResponseFor;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.RawMessageStreamEvent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Raw answers whose body the app reads itself.
 */
public class AnthropicRawAnswerTests {

    private static final String ANSWER = FakeAnthropic.MESSAGE;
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
     * An answer that the app reads itself is recorded with its usage, a whole one and a stream.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void aBodyThatTheAppReads_isRecordedWithItsUsage() throws IOException {
        api.answer(ANSWER);
        api.stream(FakeAnthropic.whole("Hello"));

        try (HttpResponseFor<Message> raw = api.client().messages().withRawResponse().create(FakeAnthropic.message())) {
            Assert.assertEquals(ANSWER, text(raw.body()));
        }
        try (HttpResponseFor<StreamResponse<RawMessageStreamEvent>> raw = api.client().messages().withRawResponse().createStreaming(FakeAnthropic.message())) {
            Assert.assertTrue(text(raw.body()).contains("message_stop"));
        }

        Assert.assertEquals(Arrays.asList("success stop Hel}lo 20 2", "success stop Hello 20 2"), calls());
    }

    /**
     * The library can read the body for the app too: into a class that the app names, or into memory to read it twice.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void aBodyThatTheLibraryReadsForTheApp_isRecordedWithItsUsage() throws IOException {
        api.answer(ANSWER);
        api.answer(ANSWER);

        try (HttpResponseFor<Message> raw = api.client().messages().withRawResponse().create(FakeAnthropic.message())) {
            Assert.assertEquals("message", raw.json(Map.class).get("type"));
        }
        try (HttpResponse raw = api.client().messages().withRawResponse().create(FakeAnthropic.message()).buffered()) {
            Assert.assertEquals(ANSWER, text(raw.body()));
            Assert.assertEquals(ANSWER, text(raw.body()));
        }

        Assert.assertEquals(Collections.nCopies(2, "success stop Hel}lo 20 2"), calls());
    }

    /**
     * An app that closes an answer unread left it, so the answer is not read for the record.
     */
    @Test
    public void anAnswerClosedUnread_isIncomplete() {
        api.answer(ANSWER);

        api.client().messages().withRawResponse().create(FakeAnthropic.message()).close();

        Assert.assertEquals(Collections.singletonList("incomplete not_reported null null null"), calls());
    }

    /**
     * Reads a body to its end.
     *
     * @param body the body
     * @return its text
     * @throws IOException when it can't be read
     */
    private static String text(InputStream body) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[100];
        for (int count = body.read(buffer); count >= 0; count = body.read(buffer)) {
            out.write(buffer, 0, count);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * The outcome, the finish reason, the text and the usage of each call.
     *
     * @return the calls
     */
    private static List<String> calls() {
        return FakeAnthropic.calls("status", "finish_reason", "text_output_preview", "usage_input", "usage_output");
    }
}
