package ly.count.sdk.java.ai.anthropic;

import com.anthropic.client.AnthropicClientAsync;
import com.anthropic.client.okhttp.AnthropicOkHttpClientAsync;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.ThreadCreateParams;
import com.anthropic.models.messages.RawMessageStreamEvent;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

/**
 * The calls of an async client: its answers come on a thread of the library, and the app can cancel them.
 */
public class AnthropicAsyncTests {

    private static final String ROW = "success claude-sonnet-4-5-20250929 20 2";
    private FakeAnthropic api;
    private AnthropicClientAsync client;

    /**
     * Starts the local API server and the SDK at observability level 2.
     *
     * @throws IOException when the server or the SDK can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeAnthropic();
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        client = CountlyAnthropic.observe(AnthropicOkHttpClientAsync.builder().apiKey("sk-test").baseUrl(api.server.url("/").toString()).maxRetries(0).build());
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
     * Every form of an async call is recorded once, with and without a stream.
     *
     * @throws Exception when a call fails
     */
    @Test(timeout = 60_000)
    public void everyFormOfAnAsyncCall_isRecordedOnce() throws Exception {
        MessageCreateParams beta = MessageCreateParams.builder().model("claude-sonnet-4-5").maxTokens(1024).addUserMessage("Hi").build();
        int count = 0;
        for (Callable<CompletableFuture<?>> call : Arrays.<Callable<CompletableFuture<?>>>asList(
            () -> client.messages().create(FakeAnthropic.message()),
            () -> client.beta().messages().create(beta),
            () -> client.messages().withRawResponse().create(FakeAnthropic.message()).thenApply(raw -> raw.parse()),
            () -> client.beta().messages().thread(ThreadCreateParams.builder().model("claude-sonnet-4-5").maxTokens(1024L).build()).send("Hi"),
            () -> api.client().async().messages().create(FakeAnthropic.message()))) {
            api.answer(FakeAnthropic.MESSAGE);
            call.call().join();
            awaitCalls(++count);
        }
        api.stream(FakeAnthropic.whole("Hello"));
        List<RawMessageStreamEvent> events = new CopyOnWriteArrayList<>();
        client.messages().createStreaming(FakeAnthropic.message()).subscribe(events::add).onCompleteFuture().join();
        Assert.assertEquals(6, events.size());

        awaitCalls(6);
        Assert.assertEquals(Collections.nCopies(6, ROW), FakeAnthropic.calls("status", "model", "usage_input", "usage_output"));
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
        FakeAnthropic.clientReturning(() -> answer).async().messages().create(FakeAnthropic.message())
            .whenComplete((message, error) -> Countly.instance().deviceId().changeWithoutMerge("bob"));

        api.answer(FakeAnthropic.MESSAGE);
        answer.complete(api.library().messages().create(FakeAnthropic.message()));

        Assert.assertEquals("bob", Countly.instance().deviceId().getID());
        Assert.assertEquals(Collections.singletonList(ROW), FakeAnthropic.callsOf("alice", "status", "model", "usage_input", "usage_output"));
        Assert.assertEquals(Collections.emptyList(), FakeAnthropic.callsOf("bob", "status"));
    }

    /**
     * An app that cancels a call makes no error.
     */
    @Test(timeout = 60_000)
    public void aCancelledAsyncCall_isIncomplete() {
        neverAnswer(2);

        client.messages().create(FakeAnthropic.message()).cancel(true);
        client.messages().withRawResponse().create(FakeAnthropic.message()).cancel(true);

        awaitCalls(2);
        Assert.assertEquals(Collections.nCopies(2, "incomplete null"), FakeAnthropic.calls("status", "error"));
    }

    /**
     * From Java 9 on, the library ends a request also when the app cancels a future that it derived from the library's one.
     * The future of an observed raw answer does the same.
     */
    @Test(timeout = 60_000)
    public void cancellingADerivedFuture_endsTheRequest() {
        Assume.assumeTrue(Arrays.stream(CompletableFuture.class.getMethods()).anyMatch(method -> "newIncompleteFuture".equals(method.getName())));
        neverAnswer(1);

        client.messages().withRawResponse().create(FakeAnthropic.message()).thenApply(raw -> raw.parse()).cancel(true);

        awaitCalls(1);
        Assert.assertEquals(Collections.singletonList("incomplete null"), FakeAnthropic.calls("status", "error"));
    }

    /**
     * Lets the server leave some requests without an answer.
     *
     * @param requests how many
     */
    private void neverAnswer(int requests) {
        for (int i = 0; i < requests; i++) {
            api.server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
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
}
