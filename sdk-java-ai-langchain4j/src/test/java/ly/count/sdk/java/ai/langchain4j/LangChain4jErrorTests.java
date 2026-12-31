package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.exception.UnresolvedModelServerException;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.sdk.java.internal.AiTestSdk;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What is recorded of a failure, and what the app gets of it.
 */
public class LangChain4jErrorTests {

    private final MockWebServer server = new MockWebServer();
    private CountlyLangChain4j countly;
    private FakeLangChain4j library;

    /**
     * Starts the SDK at observability level 2, and the server.
     *
     * @throws IOException when one of them can't start
     */
    @Before
    public void setUp() throws IOException {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
        countly = new CountlyLangChain4j();
        library = new FakeLangChain4j(countly);
        server.start();
    }

    /**
     * Stops the SDK and the server.
     *
     * @throws IOException when the server can't stop
     */
    @After
    public void tearDown() throws IOException {
        AiTestSdk.stop();
        server.shutdown();
    }

    /**
     * The library gives the whole body of a failed answer as the message of its exception. The text that the provider wrote
     * is what is recorded, wherever its API puts it.
     */
    @Test
    public void theTextOfTheProvider_isTheError() {
        server.enqueue(new MockResponse().setResponseCode(429).setBody("{\"error\":{\"message\":\"Rate limit reached\",\"type\":\"tokens\"}}"));
        Assert.assertThrows(RuntimeException.class, () -> model(server.url("/v1").toString(), countly).chat("Hi"));
        for (String body : new String[] { "{\"error\":\"model 'x' not found\"}", "{\"message\":\"The security token is invalid\"}",
            "{\"error\":{\"code\":7},\"message\":\"Quota\"}", "{\"detail\":\"Not Found\"}", "<html>Bad gateway</html>" }) {
            library.call(null).failed(new RuntimeException("dev.langchain4j.exception.HttpException: " + body, new HttpException(400, body)));
        }

        Assert.assertEquals(Arrays.asList("Rate limit reached", "model 'x' not found", "The security token is invalid", "Quota",
            "dev.langchain4j.exception.HttpException: {\"detail\":\"Not Found\"}", "dev.langchain4j.exception.HttpException: <html>Bad gateway</html>"),
            errors());
    }

    /**
     * Many errors of a connection have no message, or one that only says that a request failed. The cause says why.
     */
    @Test
    public void anErrorThatSaysNothing_isExplainedByItsCause() {
        library.call(null).failed(new InternalServerException(new HttpException(502, "")));
        library.call(null).failed(new UnresolvedModelServerException(new UnresolvedAddressException()));
        library.call(null).failed(new IllegalStateException("Request failed", new IOException(new ConnectException("Connection refused"))));
        library.call(null).failed(new IllegalStateException("Request failed", new IOException(null, new ConnectException("Connection refused"))));
        library.call(null).failed(new RuntimeException(new ConnectException()));
        library.call(null).failed(new IllegalStateException());
        library.call(null).failed(new IllegalStateException("closed") {
            @Override
            public String getMessage() {
                throw new UnsupportedOperationException();
            }
        });

        Assert.assertEquals(Arrays.asList("InternalServerException: HTTP 502", "UnresolvedModelServerException: UnresolvedAddressException",
            "Request failed: java.net.ConnectException: Connection refused", "Request failed: Connection refused", "java.net.ConnectException",
            "IllegalStateException", LangChain4jErrorTests.class.getName() + "$1"), errors());
        Assert.assertEquals(Collections.nCopies(7, "error"), FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status"));
    }

    /**
     * The app gets the same exception as without the listener, with the same causes, and an interrupted thread stays
     * interrupted. The real library makes these calls.
     *
     * @throws Exception when a thread does not end
     */
    @Test(timeout = 60_000)
    public void whatTheAppGets_isTheSameWithAndWithoutTheListener() throws Exception {
        String refused = "http://localhost:1/v1";
        String silent = server.url("/v1").toString();
        for (int i = 0; i < 4; i++) {
            server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        }

        Assert.assertEquals(outcome(model(refused), false), outcome(model(refused, countly), false));
        Assert.assertEquals(outcome(model(silent), false), outcome(model(silent, countly), false));
        String interrupted = outcome(model(silent), true);
        Assert.assertTrue(interrupted, interrupted.contains("InterruptedException") && interrupted.endsWith("interrupted: true"));
        Assert.assertEquals(interrupted, outcome(model(silent, countly), true));

        // the exception has a message since Java 27
        ConnectException reason = Assert.assertThrows(ConnectException.class,
            () -> HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(refused)).build(), HttpResponse.BodyHandlers.discarding()));
        Assert.assertEquals(Arrays.asList("error " + reason, "error request timed out", "incomplete null"),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "status", "error"));
    }

    /**
     * A framework that runs its own AI services does not have to say whether a tool failed. Then the outcome is unknown, and
     * a tool that no model asked for is recorded all the same.
     */
    @Test
    public void anOutcomeThatIsNotReported_isUnknown() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")));
        for (String id : new String[] { "call_1", "call_9" }) {
            library.ran(ToolExecutedEvent.builder().invocationContext(run).request(FakeLangChain4j.request(id, "look", "A-7")).resultText("shipped").build());
        }
        library.completed(run);

        Assert.assertEquals(Arrays.asList("call_1 unknown null", "call_9 unknown null"),
            FakeLangChain4j.rows(FakeLangChain4j.TOOL_USED, "call_id", "status", "error"));
    }

    /**
     * The result of a failed tool can have several parts, or none that is a text. The texts are its error.
     */
    @Test
    public void theTextsOfAFailedTool_areItsError() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        ToolExecutionRequest first = FakeLangChain4j.request("call_1", "look", "A-7");
        ToolExecutionRequest second = FakeLangChain4j.request("call_2", "look", "B-1");
        ImageContent image = ImageContent.from("http://localhost/a.png");
        library.call(run).answered(FakeLangChain4j.answer(null, first, second));
        library.ran(ToolExecutedEvent.builder().invocationContext(run).request(first).isError(true)
            .resultContents(Arrays.asList(TextContent.from("no such order"), image, TextContent.from("try C-3"))).build());
        library.ran(ToolExecutedEvent.builder().invocationContext(run).request(second).isError(true).resultContents(Collections.singletonList(image)).build());
        library.completed(run);

        Assert.assertEquals(Arrays.asList("call_1 error no such order\ntry C-3", "call_2 error null"),
            FakeLangChain4j.rows(FakeLangChain4j.TOOL_USED, "call_id", "status", "error"));
    }

    /**
     * A model of the real library.
     *
     * @param url where it calls
     * @param listeners its listeners
     * @return the model
     */
    private static ChatModel model(String url, ChatModelListener... listeners) {
        return OpenAiChatModel.builder().apiKey("test-key").modelName("gpt-4o-mini").baseUrl(url).maxRetries(0).timeout(Duration.ofMillis(300))
            .listeners(Arrays.asList(listeners)).build();
    }

    /**
     * What an app gets of a call that fails.
     *
     * @param model the model
     * @param interrupt whether the thread is interrupted while it waits
     * @return the exceptions, their messages, and whether the thread is interrupted afterwards
     * @throws InterruptedException when the test itself is stopped
     */
    private static String outcome(ChatModel model, boolean interrupt) throws InterruptedException {
        AtomicReference<String> outcome = new AtomicReference<>();
        Thread app = new Thread(() -> {
            if (interrupt) {
                Thread.currentThread().interrupt();
            }
            StringBuilder text = new StringBuilder();
            try {
                model.chat("Hi");
            } catch (RuntimeException e) {
                for (Throwable level = e; level != null; level = level.getCause()) {
                    text.append(level).append(" <- ");
                }
            }
            outcome.set(text + "interrupted: " + Thread.currentThread().isInterrupted());
        });
        app.start();
        app.join();
        return outcome.get();
    }

    /**
     * The errors of the recorded calls.
     *
     * @return the texts
     */
    private static List<String> errors() {
        return FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "error");
    }
}
