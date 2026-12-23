package ly.count.sdk.java.ai.anthropic;

import com.anthropic.client.AnthropicClient;
import java.io.IOException;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.Collections;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Calls that end without an answer of the API: the app's thread is interrupted, or the connection fails.
 */
public class AnthropicFailureTests {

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
     * An app that interrupts its thread stops the call, so there is no error. The library throws an InterruptedException that
     * its interface does not declare: a proxy can only wrap it, so the thread keeps the interrupt for the app's code that
     * looks for it.
     */
    @Test(timeout = 20_000)
    public void anInterruptedCall_isIncomplete_andTheThreadStaysInterrupted() {
        api.server.enqueue(new MockResponse().setResponseCode(500).setHeader("retry-after", "10"));
        AnthropicClient client = api.client().withOptions(options -> options.maxRetries(1));
        Thread app = Thread.currentThread();
        new Thread(() -> {
            try {
                api.server.takeRequest();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            app.interrupt();
        }).start();

        UndeclaredThrowableException thrown = Assert.assertThrows(UndeclaredThrowableException.class, () -> client.messages().create(FakeAnthropic.message()));

        Assert.assertTrue(Thread.interrupted());
        Assert.assertTrue(thrown.getCause() instanceof InterruptedException);
        Assert.assertEquals(Collections.singletonList("incomplete null"), FakeAnthropic.calls("status", "error"));
    }
}
