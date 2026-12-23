package ly.count.sdk.java.ai.openai;

import com.openai.core.http.StreamResponse;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseStreamEvent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import java.util.stream.Stream;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * How a stream ended: whether its last event came decides, not who closed it or how.
 */
public class OpenAiStreamTests {

    private static final String RESPONSE = "{\"type\":\"response.%s\",\"sequence_number\":2,\"response\":{\"id\":\"resp_1\",\"object\":\"response\",\"created_at\":1,"
        + "\"status\":\"%s\",\"model\":\"gpt-4o\",\"output\":[],\"usage\":{\"input_tokens\":7,\"output_tokens\":3,\"total_tokens\":10}}}";
    private static final String TEXT = "{\"type\":\"response.output_text.delta\",\"sequence_number\":1,\"item_id\":\"msg_1\",\"output_index\":0,\"content_index\":0,"
        + "\"delta\":\"Hel\",\"logprobs\":[]}";
    private File folder;

    /**
     * Starts the SDK at observability level 2.
     *
     * @throws IOException when the SDK can't start
     */
    @Before
    public void setUp() throws IOException {
        folder = AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
    }

    /**
     * Stops the SDK.
     */
    @After
    public void tearDown() {
        AiTestSdk.stop();
    }

    /**
     * A stream that ends without a finish reason was cut, also when nothing threw.
     */
    @Test
    public void aStreamWithoutItsFinishReason_isIncomplete() {
        StreamResponse<ChatCompletionChunk> stream = open(new FakeOpenAi.Chunks(FakeOpenAi.chunk("Hel", null)));

        Assert.assertEquals(1, stream.stream().count());

        Assert.assertEquals(Collections.singletonList("incomplete not_reported Hel"), calls());
    }

    /**
     * The usage comes after the finish reason. An app that closes the stream in between has the whole answer.
     */
    @Test
    public void aStreamClosedAfterItsFinishReason_isASuccess() {
        try (StreamResponse<ChatCompletionChunk> stream = open(wholeStream())) {
            read(stream.stream().iterator(), 2);
        }

        Assert.assertEquals(Collections.singletonList("success stop Hel"), calls());
    }

    /**
     * The app can close the stream of Java's own instead of the library's: before the finish reason and after it.
     */
    @Test
    public void closingTheJavaStream_recordsTheCall() {
        try (Stream<ChatCompletionChunk> chunks = open(wholeStream()).stream()) {
            read(chunks.iterator(), 1);
        }
        try (Stream<ChatCompletionChunk> chunks = open(wholeStream()).stream()) {
            read(chunks.iterator(), 2);
        }

        Assert.assertEquals(Arrays.asList("incomplete not_reported Hel", "success stop Hel"), calls());
    }

    /**
     * Another thread closes the stream to cancel it. The library ends the stream for the reading thread then, before its
     * close method returns, which must not look like an end of its own.
     *
     * @throws InterruptedException when the test is interrupted
     */
    @Test(timeout = 60_000)
    public void aStreamClosedByAnotherThread_isIncomplete() throws InterruptedException {
        CountDownLatch closed = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        CountDownLatch firstRead = new CountDownLatch(1);
        StreamResponse<ChatCompletionChunk> stream = open(new FakeOpenAi.Chunks(FakeOpenAi.chunk("Hel", null)) {
            @Override
            public Stream<ChatCompletionChunk> stream() {
                return Stream.concat(super.stream(), Stream.generate(() -> closed).peek(latch -> await(latch)).limit(1).flatMap(latch -> Stream.empty()));
            }

            @Override
            public void close() {
                closed.countDown();
                await(ended);
            }
        });
        Thread reader = new Thread(() -> {
            stream.stream().forEach(chunk -> firstRead.countDown());
            ended.countDown();
        });
        reader.start();
        firstRead.await();

        stream.close();
        reader.join();

        Assert.assertEquals(Collections.singletonList("incomplete not_reported Hel"), calls());
    }

    /**
     * An exception of the app's own code while it handles a chunk is no error of the call.
     */
    @Test
    public void anExceptionOfTheApp_isNoError() {
        Consumer<ChatCompletionChunk> broken = chunk -> {
            throw new IllegalStateException("the app's own");
        };
        for (int before = 0; before < 2; before++) {
            Stream<ChatCompletionChunk> chunks = open(wholeStream()).stream().skip(before);
            Assert.assertThrows(IllegalStateException.class, () -> chunks.forEach(broken));
        }

        Assert.assertEquals(Arrays.asList("incomplete not_reported Hel", "success stop Hel"), calls());
    }

    /**
     * A stream that breaks is an error, with what had arrived.
     */
    @Test
    public void aStreamThatBreaks_isAnError() {
        StreamResponse<ChatCompletionChunk> stream = open(new FakeOpenAi.Chunks(FakeOpenAi.chunk("Hel", null)) {
            @Override
            public Stream<ChatCompletionChunk> stream() {
                return Stream.concat(super.stream(), Stream.generate(() -> {
                    throw new IllegalStateException("connection reset");
                }));
            }
        });

        Assert.assertThrows(IllegalStateException.class, () -> stream.stream().forEach(chunk -> {
        }));

        Assert.assertEquals(Collections.singletonList("error not_reported Hel connection reset"), FakeOpenAi.calls("status", "finish_reason", "text_output_preview", "error"));
    }

    /**
     * At a stop only the end of this stream was missing, so its call is a success.
     */
    @Test
    public void aStopAfterTheFinishReason_recordsASuccess() {
        read(open(wholeStream()).stream().iterator(), 2);

        Countly.instance().stop();

        AiTestSdk.start(folder, config -> config.ai.setObservabilityLevel(2));
        Assert.assertEquals(Collections.singletonList("success stop Hel"), calls());
    }

    /**
     * The last event of a response ends its call: at once, and with the outcome that the event states.
     *
     * @throws IOException when the server can't start
     */
    @Test
    public void theLastEventOfAResponse_endsTheCall() throws IOException {
        FakeOpenAi api = new FakeOpenAi();
        try {
            for (String end : new String[] { "completed", "incomplete", "failed" }) {
                api.stream(TEXT, String.format(RESPONSE, end, end));
                try (StreamResponse<ResponseStreamEvent> stream = api.client().responses()
                    .createStreaming(ResponseCreateParams.builder().model("gpt-4o").input("Hi").build())) {
                    Iterator<ResponseStreamEvent> events = stream.stream().iterator();
                    events.next();
                    int before = AiTestSdk.keys().size();
                    events.next();
                    Assert.assertEquals(before + 1, AiTestSdk.keys().size());
                }
            }
            api.stream(TEXT);
            Assert.assertEquals(1, api.client().responses().createStreaming(ResponseCreateParams.builder().model("gpt-4o").input("Hi").build()).stream().count());
        } finally {
            api.stop();
        }

        Assert.assertEquals(Arrays.asList("success stop 7", "incomplete not_reported 7", "error error 7", "incomplete not_reported null"),
            FakeOpenAi.calls("status", "finish_reason", "usage_input"));
    }

    /**
     * The longest preview says whether the streamed text went on after it, also when each piece is half an emoji: the preview
     * counts an emoji once.
     */
    @Test
    public void theLongestPreview_saysWhetherTheTextWasLonger() {
        AiTestSdk.start(folder, config -> config.ai.setObservabilityLevel(2).ai.setTextPreviewLength(8192));
        String letters = String.join("", Collections.nCopies(64, "a"));
        for (String[] pieces : new String[][] { { letters }, { "\\ud83d", "\\ude00" } }) {
            int characters = pieces.length == 1 ? 64 : 1;
            for (int more = 0; more < 2; more++) {
                List<String> chunks = new ArrayList<>();
                for (int i = 0; i < 8192 / characters + more; i++) {
                    for (String piece : pieces) {
                        chunks.add(FakeOpenAi.chunk(piece, null));
                    }
                }
                chunks.add(FakeOpenAi.chunk(null, "stop"));
                open(new FakeOpenAi.Chunks(chunks.toArray(new String[0]))).stream().forEach(chunk -> {
                });
            }
        }

        List<String> previews = new ArrayList<>();
        for (Map<String, Object> row : AiTestSdk.events(FakeOpenAi.INTERACTION)) {
            String preview = (String) row.get("text_output_preview");
            previews.add(preview.codePointCount(0, preview.length()) + " " + row.get("text_output_preview_state"));
        }
        Assert.assertEquals(Arrays.asList("8192 complete", "8192 truncated", "8192 complete", "8192 truncated"), previews);
    }

    /**
     * A stream of three chunks: a text, the finish reason and the usage.
     *
     * @return the stream
     */
    private static FakeOpenAi.Chunks wholeStream() {
        return new FakeOpenAi.Chunks(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk(null, "stop"), FakeOpenAi.USAGE_CHUNK);
    }

    /**
     * Opens a stream of a client without a server.
     *
     * @param stream the library's stream
     * @return the observed stream
     */
    private static StreamResponse<ChatCompletionChunk> open(StreamResponse<ChatCompletionChunk> stream) {
        return FakeOpenAi.clientReturning(() -> stream).chat().completions().createStreaming(FakeOpenAi.chat());
    }

    /**
     * Reads some chunks.
     *
     * @param chunks the chunks
     * @param count how many
     */
    private static void read(Iterator<ChatCompletionChunk> chunks, int count) {
        for (int i = 0; i < count; i++) {
            chunks.next();
        }
    }

    /**
     * Waits for a latch.
     *
     * @param latch the latch
     */
    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The outcome, the finish reason and the text of each call.
     *
     * @return the calls
     */
    private static List<String> calls() {
        return FakeOpenAi.calls("status", "finish_reason", "text_output_preview");
    }
}
