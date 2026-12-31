package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClientAsync;
import com.openai.client.okhttp.OpenAIOkHttpClientAsync;
import com.openai.core.ObjectMappers;
import com.openai.core.http.AsyncStreamResponse;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.StructuredChatCompletionCreateParams;
import com.openai.models.responses.ResponseCreateParams;
import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * The calls of an async client: its answers come on a thread of the library, and the app can cancel them.
 */
public class OpenAiAsyncTests {

    private static final String CHAT_ROW = "success gpt-4o-mini-2024-07-18 20 2";
    private static final String RESPONSE_ROW = "success gpt-4o-2024-08-06 7 3";
    private FakeOpenAi api;
    private File folder;

    /**
     * The answer that a structured call asks for.
     */
    static final class City {
        public String name;
    }

    /**
     * Starts the local API server and the SDK at observability level 2.
     *
     * @throws IOException when the server or the SDK can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeOpenAi();
        folder = AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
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
     * Every form of an async call is recorded once, through a client of the app and through the async side of an observed
     * one.
     *
     * @throws Exception when a call fails
     */
    @Test(timeout = 60_000)
    public void everyFormOfAnAsyncCall_isRecordedOnce() throws Exception {
        OpenAIClientAsync client = CountlyOpenAI.observe(
            OpenAIOkHttpClientAsync.builder().apiKey("sk-test").baseUrl(api.server.url("/v1").toString()).maxRetries(0).build());
        ResponseCreateParams request = ResponseCreateParams.builder().model("gpt-4o").input("Hi").build();
        List<String> expected = new ArrayList<>();
        for (Callable<?> call : Arrays.<Callable<?>>asList(
            () -> client.chat().completions().create(FakeOpenAi.chat()).join(),
            () -> client.chat().completions().create(new StructuredChatCompletionCreateParams<>(City.class, FakeOpenAi.chat())).join(),
            () -> client.withRawResponse().chat().completions().create(FakeOpenAi.chat()).join().parse(),
            () -> api.client().async().chat().completions().create(FakeOpenAi.chat()).join(),
            () -> client.sync().chat().completions().create(FakeOpenAi.chat()))) {
            api.answer(FakeOpenAi.COMPLETION);
            call.call();
            expected.add(CHAT_ROW);
            awaitCalls(expected.size());
        }
        api.answer(FakeOpenAi.RESPONSE);
        client.responses().create(request).join();
        expected.add(RESPONSE_ROW);
        awaitCalls(expected.size());

        String[] events = { FakeOpenAi.chunk("Hello", null), FakeOpenAi.chunk(null, "stop"), FakeOpenAi.USAGE_CHUNK };
        api.stream(events);
        List<ChatCompletionChunk> chunks = new CopyOnWriteArrayList<>();
        client.chat().completions().createStreaming(FakeOpenAi.chat()).subscribe(chunks::add).onCompleteFuture().join();
        Assert.assertEquals(3, chunks.size());
        api.stream(events);
        Assert.assertEquals(3, client.chat().completions().withRawResponse().createStreaming(FakeOpenAi.chat()).join().parse().stream().count());
        expected.addAll(Collections.nCopies(2, CHAT_ROW));

        awaitCalls(expected.size());
        Assert.assertEquals(expected, FakeOpenAi.calls("status", "model", "usage_input", "usage_output"));
        Assert.assertEquals(Collections.nCopies(8, "local_infra"), FakeOpenAi.calls("api_host_type"));
    }

    /**
     * An async call belongs to the user who made it, also when the answer comes after the user changed: the call is recorded
     * before the change then, as far as it is known.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void anAsyncCallThatWaits_isRecordedForItsUser() throws IOException {
        List<String> recorded = new ArrayList<>();
        AiTestSdk.start(config -> config.setCustomDeviceId("alice")
            .ai.setPromptCallback(info -> recorded.add(info.getStatus() + " " + Countly.instance().deviceId().getID())));
        CompletableFuture<Object> answer = new CompletableFuture<>();
        CompletableFuture<ChatCompletion> given = asyncReturning(() -> answer).chat().completions().create(FakeOpenAi.chat());

        Countly.instance().deviceId().changeWithoutMerge("bob");
        answer.complete(completion());

        Assert.assertEquals(Optional.of("chatcmpl-1"), given.join().id());
        Assert.assertEquals(Collections.singletonList("incomplete alice"), recorded);
    }

    /**
     * The app can change the user in its own callback of an answer, which runs before the record of the call. The call is
     * recorded once, with its answer, for the user who made it.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aChangeOfTheUserWhenTheAnswerArrives_comesAfterTheCall() throws IOException {
        AiTestSdk.start(config -> config.setCustomDeviceId("alice").ai.setObservabilityLevel(2));
        CompletableFuture<Object> answer = new CompletableFuture<>();
        asyncReturning(() -> answer).chat().completions().create(FakeOpenAi.chat())
            .whenComplete((completion, error) -> Countly.instance().deviceId().changeWithoutMerge("bob"));

        answer.complete(completion());

        Assert.assertEquals("bob", Countly.instance().deviceId().getID());
        Assert.assertEquals(Collections.singletonList(CHAT_ROW), FakeOpenAi.callsOf("alice", "status", "model", "usage_input", "usage_output"));
        Assert.assertEquals(Collections.emptyList(), FakeOpenAi.callsOf("bob", "status"));
    }

    /**
     * A stop right after the app got the answer still knows it, also when the library's thread did not come to the record
     * yet.
     *
     * @throws Exception when the test is interrupted
     */
    @Test(timeout = 60_000)
    public void aStopRightAfterTheAnswer_recordsTheAnswer() throws Exception {
        CountDownLatch stopped = new CountDownLatch(1);
        CompletableFuture<Object> answer = new CompletableFuture<>();
        CompletableFuture<ChatCompletion> given = asyncReturning(() -> answer).chat().completions().create(FakeOpenAi.chat());
        given.whenComplete((completion, error) -> await(stopped));
        Thread library = new Thread(() -> answer.complete(completion()));
        library.start();
        while (!given.isDone()) {
            Thread.yield();
        }
        // not join(), which can run the callback above on this thread
        Assert.assertEquals(Optional.of("chatcmpl-1"), given.getNow(null).id());

        Countly.instance().stop();
        stopped.countDown();
        library.join();

        AiTestSdk.start(folder, config -> config.ai.setObservabilityLevel(2));
        Assert.assertEquals(Collections.singletonList(CHAT_ROW), FakeOpenAi.calls("status", "model", "usage_input", "usage_output"));
    }

    /**
     * An app that cancels a call makes no error, and the cancel reaches the library's own future.
     */
    @Test
    public void aCancelledAsyncCall_isIncomplete() {
        CompletableFuture<Object> answer = new CompletableFuture<>();
        asyncReturning(() -> answer).chat().completions().create(FakeOpenAi.chat()).cancel(true);
        CompletableFuture<Object> raw = new CompletableFuture<>();
        asyncReturning(() -> raw).chat().completions().withRawResponse().create(FakeOpenAi.chat()).cancel(true);

        Assert.assertTrue(answer.isCancelled());
        Assert.assertTrue(raw.isCancelled());
        Assert.assertEquals(Arrays.asList("incomplete null", "incomplete null"), FakeOpenAi.calls("status", "error"));
    }

    /**
     * A failed call is an error with the text of the cause, and the app gets the failure that the library gave.
     */
    @Test
    public void aFailedAsyncCall_isAnError() {
        IllegalStateException refused = new IllegalStateException("refused");
        CompletionException wrapped = new CompletionException(refused);
        for (Throwable failure : new Throwable[] { refused, wrapped }) {
            List<Throwable> seen = new ArrayList<>();
            CompletableFuture<Object> answer = new CompletableFuture<>();
            asyncReturning(() -> answer).chat().completions().create(FakeOpenAi.chat()).whenComplete((completion, error) -> seen.add(error));
            CompletableFuture<Object> raw = new CompletableFuture<>();
            asyncReturning(() -> raw).chat().completions().withRawResponse().create(FakeOpenAi.chat()).whenComplete((completion, error) -> seen.add(error));
            answer.completeExceptionally(failure);
            raw.completeExceptionally(failure);
            Assert.assertEquals(Arrays.asList(failure, failure), seen);
        }

        Assert.assertEquals(Collections.nCopies(4, "error refused"), FakeOpenAi.calls("status", "error"));
    }

    /**
     * An async stream is recorded when it ends, breaks or is closed. An exception of the app's own handler is no error.
     */
    @Test
    public void anAsyncStream_isRecordedWhenItEnds() {
        AsyncChunks whole = new AsyncChunks();
        List<String> seen = new ArrayList<>();
        AsyncStreamResponse<ChatCompletionChunk> stream = streaming(whole);
        Assert.assertSame(stream, stream.subscribe(handler(seen), Runnable::run));
        whole.send(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk(null, "stop"), FakeOpenAi.USAGE_CHUNK);
        whole.handler.onComplete(Optional.empty());
        AsyncChunks broken = new AsyncChunks();
        streaming(broken).subscribe(handler(seen));
        broken.send(FakeOpenAi.chunk("Hel", null));
        broken.handler.onComplete(Optional.of(new IllegalStateException("connection reset")));
        AsyncChunks closed = new AsyncChunks();
        AsyncStreamResponse<ChatCompletionChunk> left = streaming(closed).subscribe(handler(seen));
        closed.send(FakeOpenAi.chunk("Hel", null));
        left.close();
        AsyncChunks failing = new AsyncChunks();
        streaming(failing).subscribe(chunk -> {
            throw new IllegalStateException("the app's own");
        });
        IllegalStateException own = Assert.assertThrows(IllegalStateException.class, () -> failing.send(FakeOpenAi.chunk("Hel", null)));
        failing.handler.onComplete(Optional.of(own));

        Assert.assertTrue(closed.isClosed);
        Assert.assertEquals(Arrays.asList("chunk", "chunk", "chunk", "end", "chunk", "end connection reset", "chunk"), seen);
        Assert.assertEquals(Arrays.asList("success Hel null 20", "error Hel connection reset null", "incomplete Hel null null", "incomplete Hel null null"),
            FakeOpenAi.calls("status", "text_output_preview", "error", "usage_input"));
        Assert.assertTrue(AiTestSdk.events(FakeOpenAi.INTERACTION).get(0).containsKey("latency_ttft"));
    }

    /**
     * An app usually keeps only its handler. Its stream is not dropped then: it is open as long as the library has the
     * handler.
     */
    @Test(timeout = 60_000)
    public void anAsyncStreamWithAHandler_isNotDropped() {
        AsyncChunks chunks = new AsyncChunks();
        streaming(chunks).subscribe(handler(new ArrayList<>()));
        chunks.send(FakeOpenAi.chunk("Hel", null));
        WeakReference<Object> garbage = new WeakReference<>(new Object());
        while (garbage.get() != null) {
            System.gc();
        }
        AiTestSdk.tick();
        Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());

        chunks.send(FakeOpenAi.chunk("lo", "stop"));
        chunks.handler.onComplete(Optional.empty());
        streaming(new AsyncChunks());
        while (AiTestSdk.keys().size() < 2) {
            System.gc();
            AiTestSdk.tick();
        }

        Assert.assertEquals(Arrays.asList("success Hello", "incomplete null"), FakeOpenAi.calls("status", "text_output_preview"));
    }

    /**
     * An async stream that a test drives.
     */
    private static final class AsyncChunks implements AsyncStreamResponse<ChatCompletionChunk> {
        private Handler<? super ChatCompletionChunk> handler;
        private boolean isClosed = false;

        /**
         * Hands some chunks to the handler.
         *
         * @param chunks their JSON
         */
        void send(String... chunks) {
            new FakeOpenAi.Chunks(chunks).stream().forEach(chunk -> handler.onNext(chunk));
        }

        @Override
        public AsyncStreamResponse<ChatCompletionChunk> subscribe(Handler<? super ChatCompletionChunk> handler) {
            this.handler = handler;
            return this;
        }

        @Override
        public AsyncStreamResponse<ChatCompletionChunk> subscribe(Handler<? super ChatCompletionChunk> handler, Executor executor) {
            return subscribe(handler);
        }

        @Override
        public CompletableFuture<Void> onCompleteFuture() {
            return new CompletableFuture<>();
        }

        @Override
        public void close() {
            isClosed = true;
        }
    }

    /**
     * A handler of the app that writes down what it gets.
     *
     * @param seen gets a word for each chunk and for the end
     * @return the handler
     */
    private static AsyncStreamResponse.Handler<ChatCompletionChunk> handler(List<String> seen) {
        return new AsyncStreamResponse.Handler<ChatCompletionChunk>() {
            @Override
            public void onNext(ChatCompletionChunk chunk) {
                seen.add("chunk");
            }

            @Override
            public void onComplete(Optional<Throwable> error) {
                seen.add("end" + error.map(e -> " " + e.getMessage()).orElse(""));
            }
        };
    }

    /**
     * An observed async client without a server.
     *
     * @param answer makes the answer of each call
     * @return the client
     */
    private static OpenAIClientAsync asyncReturning(Supplier<Object> answer) {
        return FakeOpenAi.clientReturning(answer).async();
    }

    /**
     * Starts a streamed call without a server.
     *
     * @param chunks the library's stream
     * @return the observed one
     */
    private static AsyncStreamResponse<ChatCompletionChunk> streaming(AsyncChunks chunks) {
        return asyncReturning(() -> chunks).chat().completions().createStreaming(FakeOpenAi.chat());
    }

    /**
     * A chat completion as the library reads it.
     *
     * @return the completion
     */
    private static ChatCompletion completion() {
        try {
            return ObjectMappers.jsonMapper().readValue(FakeOpenAi.COMPLETION, ChatCompletion.class);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Waits until the library's thread recorded so many calls.
     *
     * @param count how many
     */
    private static void awaitCalls(int count) {
        while (AiTestSdk.keys().size() < count) {
            Thread.yield();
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
}
