package ly.count.sdk.java.ai.openai;

import com.openai.core.ObjectMappers;
import com.openai.core.http.Headers;
import com.openai.core.http.HttpResponseFor;
import com.openai.core.http.StreamResponse;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionChunk;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Raw answers whose body the app reads itself.
 */
public class OpenAiRawAnswerTests {

    private static final String ANSWER = FakeOpenAi.COMPLETION;
    private static final String WHOLE_STREAM = FakeOpenAi.body(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk("lo", null), FakeOpenAi.chunk(null, "stop"),
        FakeOpenAi.USAGE_CHUNK, "[DONE]");
    private FakeOpenAi api;

    /**
     * Starts the local API server and the SDK at observability level 2.
     *
     * @throws IOException when the server or the SDK can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeOpenAi();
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
     * An answer that the app reads itself is recorded with its usage, also when a JSON parser stops at the end of the JSON
     * and not at the end of the body.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void aBodyThatTheAppReads_isRecordedWithItsUsage() throws IOException {
        api.answer(ANSWER);
        api.answer(ANSWER);

        try (HttpResponseFor<ChatCompletion> raw = answer()) {
            Assert.assertEquals(ANSWER, text(raw.body()));
        }
        try (HttpResponseFor<ChatCompletion> raw = answer()) {
            byte[] bytes = new byte[ANSWER.length()];
            int read = 0;
            while (read < bytes.length) {
                read += raw.body().read(bytes, read, bytes.length - read);
            }
            Assert.assertEquals(ANSWER, new String(bytes, StandardCharsets.UTF_8));
        }

        Assert.assertEquals(Arrays.asList("success stop Hello 20 2", "success stop Hello 20 2"), calls());
    }

    /**
     * An app that closes the body or the answer before the end of the JSON left the answer.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void aBodyThatIsNotReadToItsEnd_isIncomplete() throws IOException {
        api.answer(ANSWER);
        api.answer(ANSWER);

        try (HttpResponseFor<ChatCompletion> raw = answer()) {
            Assert.assertEquals('{', raw.body().read());
        }
        try (InputStream body = answer().body()) {
            Assert.assertEquals('{', body.read());
        }

        Assert.assertEquals(Arrays.asList("incomplete not_reported null null null", "incomplete not_reported null null null"), calls());
    }

    /**
     * A body that is no JSON states no outcome.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void aBodyThatIsNoJson_isUnknown() throws IOException {
        api.answer("<html>gateway</html>");

        try (HttpResponseFor<ChatCompletion> raw = answer()) {
            Assert.assertEquals("<html>gateway</html>", text(raw.body()));
        }

        Assert.assertEquals(Collections.singletonList("unknown not_reported null null null"), calls());
    }

    /**
     * The events of a stream are read along, in every form that server-sent events can have.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void theEventsOfABody_areReadAlong() throws IOException {
        String comments = ": ping\n\nevent: message\nid: 1\n" + WHOLE_STREAM;
        String twoLines = WHOLE_STREAM.replace(",\"choices\"", ",\ndata: \"choices\"");
        for (String body : new String[] { WHOLE_STREAM, WHOLE_STREAM.replace("\n", "\r\n"), WHOLE_STREAM.replace("\n", "\r"), WHOLE_STREAM.replace("data: ", "data:"),
            comments, twoLines }) {
            api.server.enqueue(new MockResponse().setHeader("content-type", "text/event-stream").setBody(body));
            try (HttpResponseFor<StreamResponse<ChatCompletionChunk>> raw = stream()) {
                Assert.assertEquals(body, text(raw.body()));
            }
        }
        api.server.enqueue(new MockResponse().setHeader("content-type", "text/event-stream").setBody(WHOLE_STREAM.replace("\n", "\r\n")));
        try (InputStream body = stream().body()) {
            for (int next = body.read(); next >= 0; next = body.read()) {
                Assert.assertTrue(next > 0);
            }
        }

        Assert.assertEquals(Collections.nCopies(7, "success stop Hello 20 2"), calls());
    }

    /**
     * The app can leave the body of a stream like the stream itself: the finish reason decides.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void theFinishReason_decidesWhenTheAppClosesTheBody() throws IOException {
        for (String last : new String[] { "Hel", "\"stop\"}]}\n\n" }) {
            api.server.enqueue(new MockResponse().setHeader("content-type", "text/event-stream").setBody(WHOLE_STREAM));
            try (HttpResponseFor<StreamResponse<ChatCompletionChunk>> raw = stream()) {
                ByteArrayOutputStream read = new ByteArrayOutputStream();
                while (!new String(read.toByteArray(), StandardCharsets.UTF_8).endsWith(last)) {
                    read.write(raw.body().read());
                }
            }
        }

        Assert.assertEquals(Arrays.asList("incomplete not_reported null null null", "success stop Hello null null"), calls());
    }

    /**
     * A connection that breaks while the app reads is an error of the call, with what had arrived.
     *
     * @throws IOException when the server can't answer
     */
    @Test
    public void aBodyThatBreaks_isAnError() throws IOException {
        StringBuilder cut = new StringBuilder(FakeOpenAi.body(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk("lo", null)));
        while (cut.length() < 1_000_000) {
            cut.append(": more\n");
        }
        api.server.enqueue(new MockResponse().setHeader("content-type", "text/event-stream").setBody(cut.toString())
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY));

        InputStream body = stream().body();
        IOException broken = Assert.assertThrows(IOException.class, () -> text(body));

        Assert.assertEquals(Collections.singletonList("error not_reported Hello " + broken.getMessage()),
            FakeOpenAi.calls("status", "finish_reason", "text_output_preview", "error"));
    }

    /**
     * An app can keep only the body, or only the parsed stream. It did not drop the answer then.
     *
     * @throws IOException when the body can't be read
     */
    @Test(timeout = 60_000)
    public void theBodyOrTheStreamAlone_keepsTheCallOpen() throws IOException {
        api.server.enqueue(new MockResponse().setHeader("content-type", "text/event-stream").setBody(WHOLE_STREAM));
        api.server.enqueue(new MockResponse().setHeader("content-type", "text/event-stream").setBody(WHOLE_STREAM));

        InputStream body = stream().body();
        Iterator<ChatCompletionChunk> chunks = stream().parse().stream().iterator();
        Assert.assertEquals('d', body.read());
        chunks.next();
        WeakReference<Object> garbage = new WeakReference<>(new Object());
        while (garbage.get() != null) {
            System.gc();
        }
        AiTestSdk.tick();
        Assert.assertEquals(Collections.emptyList(), calls());

        Assert.assertEquals(WHOLE_STREAM.length() - 1, text(body).length());
        while (chunks.hasNext()) {
            chunks.next();
        }
        Assert.assertEquals(Collections.nCopies(2, "success stop Hello 20 2"), calls());
    }

    /**
     * A thread that closes the answer to cancel another one's reading must not start to read itself.
     *
     * @throws InterruptedException when the test is interrupted
     */
    @Test(timeout = 20_000)
    public void aRawAnswerClosedWhileItIsParsed_isIncomplete() throws InterruptedException {
        CountDownLatch parsing = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        HttpResponseFor<ChatCompletion> raw = observed(new Raw() {
            @Override
            public ChatCompletion parse() {
                parsing.countDown();
                try {
                    closed.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException("closed");
            }

            @Override
            public void close() {
                closed.countDown();
            }
        });
        Thread reader = new Thread(() -> Assert.assertThrows(IllegalStateException.class, raw::parse));
        reader.start();
        parsing.await();

        raw.close();
        reader.join();

        Assert.assertEquals(Collections.singletonList("incomplete not_reported null null null"), calls());
    }

    /**
     * An app that closes an answer unread left it. The answer is not read for the record: its server can still be writing it,
     * and closing would wait for that.
     */
    @Test
    public void anAnswerClosedUnread_isIncompleteAndStaysUnread() {
        List<String> reads = new ArrayList<>();
        observed(new Raw() {
            @Override
            public ChatCompletion parse() {
                reads.add("parse");
                return super.parse();
            }

            @Override
            public InputStream body() {
                reads.add("body");
                return super.body();
            }
        }).close();

        Assert.assertEquals(Collections.emptyList(), reads);
        Assert.assertEquals(Collections.singletonList("incomplete not_reported null null null"), calls());
    }

    /**
     * A raw answer that a test made.
     */
    private static class Raw implements HttpResponseFor<ChatCompletion> {
        @Override
        public ChatCompletion parse() {
            try {
                return ObjectMappers.jsonMapper().readValue(ANSWER, ChatCompletion.class);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public int statusCode() {
            return 200;
        }

        @Override
        public Headers headers() {
            return Headers.builder().build();
        }

        @Override
        public InputStream body() {
            return new ByteArrayInputStream(ANSWER.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void close() {
        }
    }

    /**
     * An observed raw answer without a server.
     *
     * @param raw the library's raw answer
     * @return the observed one
     */
    private static HttpResponseFor<ChatCompletion> observed(HttpResponseFor<ChatCompletion> raw) {
        return FakeOpenAi.clientReturning(() -> raw).withRawResponse().chat().completions().create(FakeOpenAi.chat());
    }

    /**
     * The raw answer of the next chat completion.
     *
     * @return the answer
     */
    private HttpResponseFor<ChatCompletion> answer() {
        return api.client().chat().completions().withRawResponse().create(FakeOpenAi.chat());
    }

    /**
     * The raw answer of the next streamed chat completion.
     *
     * @return the answer
     */
    private HttpResponseFor<StreamResponse<ChatCompletionChunk>> stream() {
        return api.client().chat().completions().withRawResponse().createStreaming(FakeOpenAi.chat());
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
        return FakeOpenAi.calls("status", "finish_reason", "text_output_preview", "usage_input", "usage_output");
    }
}
