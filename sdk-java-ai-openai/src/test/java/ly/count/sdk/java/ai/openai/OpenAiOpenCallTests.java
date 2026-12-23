package ly.count.sdk.java.ai.openai;

import com.openai.core.http.StreamResponse;
import com.openai.models.chat.completions.ChatCompletionChunk;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Whose a call is, and what becomes of one that is still open when something else happens.
 */
public class OpenAiOpenCallTests {

    private FakeOpenAi api;

    /**
     * Starts the local API server.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        api = new FakeOpenAi();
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
     * The providers answer for the thread that makes the call. A stream that another thread reads later, while the first
     * one serves the next user, is recorded for the user and the run of its call.
     *
     * @throws Exception when the SDK can't start or the test is interrupted
     */
    @Test
    public void aStreamReadOnAnotherThread_belongsToTheUserWhoStartedIt() throws Exception {
        ThreadLocal<String> user = new ThreadLocal<>();
        AtomicInteger asked = new AtomicInteger();
        AiTestSdk.start(config -> {
            config.enableBackendMode();
            config.ai.setDeviceIdProvider(() -> {
                asked.incrementAndGet();
                return user.get();
            });
            config.ai.setRunIdProvider(() -> "run-of-" + user.get());
        });
        api.stream(FakeOpenAi.chunk("Hi", null), FakeOpenAi.chunk(null, "stop"), "[DONE]");

        user.set("alice");
        StreamResponse<ChatCompletionChunk> stream = api.client().chat().completions().createStreaming(FakeOpenAi.chat());
        user.set("bob");
        List<ChatCompletionChunk> chunks = Collections.synchronizedList(new ArrayList<>());
        Thread reader = new Thread(() -> stream.stream().forEach(chunks::add));
        reader.start();
        reader.join();

        Assert.assertEquals(2, chunks.size());
        Map<String, List<Map<String, Object>>> recorded = AiTestSdk.backendEvents();
        Assert.assertEquals(Collections.singleton("alice"), recorded.keySet());
        Assert.assertEquals(1, recorded.get("alice").size());
        Assert.assertEquals("run-of-alice", recorded.get("alice").get(0).get("run_id"));
        Assert.assertEquals(1, asked.get());
    }
}
