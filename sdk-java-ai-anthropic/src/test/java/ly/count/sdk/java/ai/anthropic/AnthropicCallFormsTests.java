package ly.count.sdk.java.ai.anthropic;

import com.anthropic.backends.Backend;
import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.RequestOptions;
import com.anthropic.core.http.HttpResponseFor;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicException;
import com.anthropic.helpers.BetaMessageThread;
import com.anthropic.helpers.BetaRunnableTool;
import com.anthropic.helpers.BetaToolRunner;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaMessageParam;
import com.anthropic.models.beta.messages.BetaTool;
import com.anthropic.models.beta.messages.BetaToolResultBlockParam;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;
import com.anthropic.models.beta.messages.ThreadCreateParams;
import com.anthropic.models.beta.messages.ToolRunnerCreateParams;
import com.anthropic.services.blocking.MessageService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Every form of a message call is recorded once, also the forms that the library builds on another one.
 */
public class AnthropicCallFormsTests {

    private static final String ROW = "success claude-sonnet-4-5-20250929 20 2";
    private static final String TOOL_ANSWER = "{\"id\":\"msg_3\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-sonnet-4-5-20250929\","
        + "\"content\":[{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"find_city\",\"input\":{\"name\":\"Oslo\"}}],\"stop_reason\":\"tool_use\","
        + "\"stop_sequence\":null,\"usage\":{\"input_tokens\":20,\"output_tokens\":2}}";
    private FakeAnthropic api;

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
     * A message with options, with a class for the answer, of the beta service and through the raw service.
     *
     * @throws Exception when a call fails
     */
    @Test
    public void everyFormOfAMessage_isRecordedOnce() throws Exception {
        AnthropicClient client = api.client();
        MessageService service = client.messages();
        com.anthropic.models.messages.StructuredMessageCreateParams<City> structured =
            new com.anthropic.models.messages.StructuredMessageCreateParams<>(City.class, FakeAnthropic.message());
        StructuredMessageCreateParams<City> beta = new StructuredMessageCreateParams<>(City.class, betaMessage());
        for (Callable<?> call : Arrays.<Callable<?>>asList(
            () -> service.create(FakeAnthropic.message()),
            () -> service.create(FakeAnthropic.message(), RequestOptions.none()),
            () -> service.create(structured),
            () -> service.create(structured, RequestOptions.none()),
            () -> client.beta().messages().create(betaMessage()),
            () -> client.beta().messages().create(beta),
            () -> read(service.withRawResponse().create(FakeAnthropic.message())),
            () -> read(client.withRawResponse().beta().messages().create(betaMessage())))) {
            api.answer(FakeAnthropic.MESSAGE);
            call.call();
        }
        Assert.assertEquals(Collections.nCopies(8, ROW), calls());

        for (Callable<StreamResponse<?>> call : Arrays.<Callable<StreamResponse<?>>>asList(
            () -> service.createStreaming(FakeAnthropic.message()),
            () -> service.createStreaming(structured),
            () -> client.beta().messages().createStreaming(betaMessage()),
            () -> client.beta().messages().createStreaming(beta),
            () -> client.beta().messages().withRawResponse().createStreaming(betaMessage()).parse())) {
            api.stream(FakeAnthropic.whole("Hello"));
            Assert.assertEquals(6, call.call().stream().count());
        }
        Assert.assertEquals(Collections.nCopies(13, ROW), calls());
    }

    /**
     * The library's tool runner makes a call for each turn, and streams them when the app asks for it.
     */
    @Test
    public void everyTurnOfTheToolRunner_isRecorded() {
        List<BetaMessage> turns = new ArrayList<>();
        api.answer(TOOL_ANSWER);
        api.answer(FakeAnthropic.MESSAGE);
        api.client().beta().messages().toolRunner(withTool()).forEach(turns::add);
        Assert.assertEquals(2, turns.size());

        api.stream(FakeAnthropic.whole("Hello"));
        BetaToolRunner streaming = api.client().beta().messages().toolRunner(ToolRunnerCreateParams.builder().initialMessageParams(withTool()).build());
        streaming.streaming().forEach(turn -> Assert.assertEquals(6, turn.stream().count()));

        Assert.assertEquals(Arrays.asList("success tool_calls", "success stop", "success stop"), FakeAnthropic.calls("status", "finish_reason"));
    }

    /**
     * A message thread makes a call for each message that the app sends, and has a tool runner of its own.
     */
    @Test
    public void everyTurnOfAMessageThread_isRecorded() {
        BetaMessageThread thread = api.client().beta().messages()
            .thread(ThreadCreateParams.builder().model("claude-sonnet-4-5").maxTokens(1024L).build());
        api.answer(FakeAnthropic.MESSAGE);
        thread.send("Hi");
        api.stream(FakeAnthropic.whole("Hello"));
        Assert.assertEquals(6, thread.sendStreaming("And?").stream().count());
        api.answer(FakeAnthropic.MESSAGE);
        thread.append(BetaMessageParam.ofUser("Go on"));
        thread.toolRunner().forEach(turn -> Assert.assertEquals("msg_1", turn.id()));

        Assert.assertEquals(Collections.nCopies(3, ROW), calls());
    }

    /**
     * Not every API has message threads. The library says so when the app asks for one, not when the first message fails.
     */
    @Test
    public void anApiWithoutMessageThreads_stillRefusesThem() {
        AnthropicClient client = CountlyAnthropic.observe(AnthropicOkHttpClient.builder().backend(new Backend() {
            @Override
            public String baseUrl() {
                return api.server.url("/").toString();
            }

            @Override
            public boolean supportsMessageThreads() {
                return false;
            }

            @Override
            public void close() {
            }
        }).build());

        Assert.assertThrows(AnthropicException.class, () -> client.beta().messages()
            .thread(ThreadCreateParams.builder().model("claude-sonnet-4-5").maxTokens(1024L).build()));
    }

    /**
     * The library hands out the same service each time, so the observed ones are equal too.
     */
    @Test
    public void theServicesOfAClient_areEqual() {
        AnthropicClient client = api.client();

        Assert.assertEquals(client.messages(), client.messages());
        Assert.assertNotEquals(client.messages(), api.client().messages());
    }

    /**
     * The request of a beta message.
     *
     * @return the request
     */
    private static MessageCreateParams betaMessage() {
        return MessageCreateParams.builder().model("claude-sonnet-4-5").maxTokens(1024).addUserMessage("Hi").build();
    }

    /**
     * The request of a beta message with a tool that the library runs.
     *
     * @return the request
     */
    private static MessageCreateParams withTool() {
        BetaTool tool = BetaTool.builder().name("find_city").inputSchema(BetaTool.InputSchema.builder().build()).build();
        return betaMessage().toBuilder().addTool(BetaRunnableTool.of(tool, input -> BetaToolResultBlockParam.Content.ofString("found"))).build();
    }

    /**
     * Parses a raw answer and closes it.
     *
     * @param raw the raw answer
     * @return the answer
     */
    private static Object read(HttpResponseFor<?> raw) {
        try (HttpResponseFor<?> answer = raw) {
            return answer.parse();
        }
    }

    /**
     * The outcome, the model and the usage of each call.
     *
     * @return the calls
     */
    private static List<String> calls() {
        return FakeAnthropic.calls("status", "model", "usage_input", "usage_output");
    }
}
