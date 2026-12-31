package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClient;
import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIIoException;
import java.io.IOException;
import java.lang.reflect.UndeclaredThrowableException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Calls that end without an answer of the API: the app's thread is interrupted, or the connection fails.
 */
public class OpenAiFailureTests {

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
     * An app that interrupts its thread stops the call, so there is no error. The library throws an InterruptedException that
     * its interface does not declare: a proxy can only wrap it, so the thread keeps the interrupt for the app's code that
     * looks for it.
     */
    @Test(timeout = 20_000)
    public void anInterruptedCall_isIncomplete_andTheThreadStaysInterrupted() {
        api.server.enqueue(new MockResponse().setResponseCode(500).setHeader("retry-after", "10"));
        OpenAIClient client = api.client().withOptions(options -> options.maxRetries(1));
        Thread app = Thread.currentThread();
        new Thread(() -> {
            try {
                api.server.takeRequest();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            app.interrupt();
        }).start();

        UndeclaredThrowableException thrown = Assert.assertThrows(UndeclaredThrowableException.class, () -> client.chat().completions().create(FakeOpenAi.chat()));

        Assert.assertTrue(Thread.interrupted());
        Assert.assertTrue(thrown.getCause() instanceof InterruptedException);
        Assert.assertEquals(Collections.singletonList("incomplete null"), FakeOpenAi.calls("status", "error"));
    }

    /**
     * The library gives every failed connection the same text. The record says which failure it was.
     *
     * @throws IOException when the server can't stop
     */
    @Test
    public void aFailedConnection_isRecordedWithItsReason() throws IOException {
        api.server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        api.server.enqueue(new MockResponse().setBody(FakeOpenAi.body(FakeOpenAi.chunk("Hel", null))).setHeader("content-type", "text/event-stream")
            .setHeader("content-length", "9999"));
        List<String> expected = new ArrayList<>();
        for (Function<OpenAIClient, Object> call : Arrays.<Function<OpenAIClient, Object>>asList(
            client -> client.chat().completions().create(FakeOpenAi.chat()),
            client -> client.chat().completions().createStreaming(FakeOpenAi.chat()).stream().count(),
            client -> client.chat().completions().create(FakeOpenAi.chat()))) {
            if (expected.size() == 2) {
                api.stop();
            }
            OpenAIClient client = api.client().withOptions(options -> options.timeout(Duration.ofMillis(300)));
            OpenAIIoException failure = Assert.assertThrows(OpenAIIoException.class, () -> call.apply(client));
            expected.add("error " + failure.getMessage() + ": " + failure.getCause().getMessage());
        }

        List<String> calls = FakeOpenAi.calls("status", "error");
        Assert.assertEquals(expected, calls);
        Assert.assertNotEquals(calls.get(0), calls.get(2));
    }

    /**
     * An answer that is no JSON fails too. The reason can quote the answer, so it stays out of the record.
     */
    @Test
    public void anAnswerThatIsNoJson_isRecordedWithoutItsText() {
        api.answer("{\"id\":\"a secret\"");

        OpenAIInvalidDataException failure = Assert.assertThrows(OpenAIInvalidDataException.class, () -> api.client().chat().completions().create(FakeOpenAi.chat()));

        Assert.assertEquals(Collections.singletonList("error " + failure.getMessage()), FakeOpenAi.calls("status", "error"));
    }
}
