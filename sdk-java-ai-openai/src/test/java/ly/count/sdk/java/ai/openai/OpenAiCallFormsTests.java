package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClient;
import com.openai.core.JsonValue;
import com.openai.core.RequestOptions;
import com.openai.core.http.HttpResponseFor;
import com.openai.core.http.StreamResponse;
import com.openai.helpers.ChatCompletionToolRunner;
import com.openai.models.beta.responses.BetaResponse;
import com.openai.models.chat.completions.StructuredChatCompletionCreateParams;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.StructuredResponseCreateParams;
import com.openai.services.blocking.ResponseService;
import com.openai.services.blocking.chat.ChatCompletionService;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Every form of a model call is recorded once, also the forms that the library builds on another one.
 */
public class OpenAiCallFormsTests {

    private static final String CHAT_ROW = "success gpt-4o-mini-2024-07-18 20 2";
    private static final String RESPONSE_ROW = "success gpt-4o-2024-08-06 7 3";
    private static final String COMPLETED = "{\"type\":\"response.completed\",\"sequence_number\":1,\"response\":" + FakeOpenAi.RESPONSE + "}";
    private FakeOpenAi api;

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
     * A chat completion with options, with a class for the answer and through the raw service.
     *
     * @throws Exception when a call fails
     */
    @Test
    public void everyFormOfAChatCompletion_isRecordedOnce() throws Exception {
        ChatCompletionService service = api.client().chat().completions();
        StructuredChatCompletionCreateParams<City> structured = new StructuredChatCompletionCreateParams<>(City.class, FakeOpenAi.chat());
        for (Callable<?> call : Arrays.<Callable<?>>asList(
            () -> service.create(FakeOpenAi.chat()),
            () -> service.create(FakeOpenAi.chat(), RequestOptions.none()),
            () -> service.create(structured),
            () -> service.create(structured, RequestOptions.none()),
            () -> read(service.withRawResponse().create(FakeOpenAi.chat())),
            () -> read(service.withRawResponse().create(FakeOpenAi.chat(), RequestOptions.none())))) {
            api.answer(FakeOpenAi.COMPLETION);
            call.call();
        }
        Assert.assertEquals(Collections.nCopies(6, CHAT_ROW), calls());

        for (Callable<StreamResponse<?>> call : Arrays.<Callable<StreamResponse<?>>>asList(
            () -> service.createStreaming(FakeOpenAi.chat()),
            () -> service.createStreaming(FakeOpenAi.chat(), RequestOptions.none()),
            () -> service.createStreaming(structured),
            () -> service.createStreaming(structured, RequestOptions.none()),
            () -> service.withRawResponse().createStreaming(FakeOpenAi.chat()).parse())) {
            api.stream(FakeOpenAi.chunk("Hello", null), FakeOpenAi.chunk(null, "stop"), FakeOpenAi.USAGE_CHUNK);
            Assert.assertEquals(3, call.call().stream().count());
        }
        Assert.assertEquals(Collections.nCopies(11, CHAT_ROW), calls());
    }

    /**
     * A response without a request, with options, with a class for the answer, of the beta service and through the raw
     * service.
     *
     * @throws Exception when a call fails
     */
    @Test
    public void everyFormOfAResponse_isRecordedOnce() throws Exception {
        OpenAIClient client = api.client();
        ResponseService service = client.responses();
        ResponseCreateParams request = ResponseCreateParams.builder().model("gpt-4o").input("Hi").build();
        com.openai.models.beta.responses.ResponseCreateParams beta =
            com.openai.models.beta.responses.ResponseCreateParams.builder().model("gpt-4o").input("Hi").build();
        StructuredResponseCreateParams<City> structured = new StructuredResponseCreateParams<>(City.class, request);
        for (Callable<?> call : Arrays.<Callable<?>>asList(
            () -> service.create(),
            () -> service.create(RequestOptions.none()),
            () -> service.create(request),
            () -> service.create(request, RequestOptions.none()),
            () -> service.create(structured),
            () -> service.create(structured, RequestOptions.none()),
            () -> client.beta().responses().create(beta),
            () -> read(service.withRawResponse().create(request)),
            () -> read(client.withRawResponse().beta().responses().create(beta)))) {
            api.answer(FakeOpenAi.RESPONSE);
            call.call();
        }
        Assert.assertEquals(Collections.nCopies(9, RESPONSE_ROW), calls());

        for (Callable<StreamResponse<?>> call : Arrays.<Callable<StreamResponse<?>>>asList(
            () -> service.createStreaming(),
            () -> service.createStreaming(request),
            () -> service.createStreaming(structured),
            () -> client.beta().responses().createStreaming(beta),
            () -> client.beta().responses().withRawResponse().createStreaming(beta).parse())) {
            api.stream(COMPLETED);
            Assert.assertEquals(1, call.call().stream().count());
        }
        Assert.assertEquals(Collections.nCopies(14, RESPONSE_ROW), calls());
    }

    /**
     * The library's tool runner makes its calls through the client it is given: every turn is a call.
     */
    @Test
    public void everyTurnOfTheToolRunner_isRecorded() {
        api.answer(FakeOpenAi.COMPLETION.replace("\"content\":\"Hello\"",
            "\"content\":null,\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"City\",\"arguments\":\"{\\\"name\\\":\\\"Oslo\\\"}\"}}]")
            .replace("\"finish_reason\":\"stop\"", "\"finish_reason\":\"tool_calls\""));
        api.answer(FakeOpenAi.COMPLETION);

        ChatCompletionToolRunner.builder().client(api.client()).addTool(City.class, city -> "found").build().run(FakeOpenAi.chat());

        Assert.assertEquals(Arrays.asList("success tool_calls", "success stop"), FakeOpenAi.calls("status", "finish_reason"));
    }

    /**
     * What makes no model call is only passed on.
     */
    @Test
    public void otherCalls_arePassedOnAndNotRecorded() {
        api.answer(FakeOpenAi.RESPONSE);
        api.answer(FakeOpenAi.COMPLETION);

        BetaResponse response = api.client().beta().responses().retrieve("resp_1");
        Assert.assertEquals(Optional.of("resp_1"), response.id());
        Assert.assertEquals(Optional.of("chatcmpl-1"), api.client().chat().completions().retrieve("chatcmpl-1").id());

        Assert.assertEquals(Collections.emptyList(), AiTestSdk.keys());
    }

    /**
     * The library streams every streaming call, whatever the app put into the body.
     */
    @Test
    public void aStreamingCall_isReportedAsStreamed() {
        api.stream(FakeOpenAi.chunk("Hello", "stop"), "[DONE]");

        api.client().chat().completions().createStreaming(FakeOpenAi.chat().toBuilder().putAdditionalBodyProperty("stream", JsonValue.from(false)).build())
            .stream().forEach(chunk -> { });

        Assert.assertEquals(Collections.singletonList("success true"), FakeOpenAi.calls("status", "config_stream"));
    }

    /**
     * The library hands out the same service each time, so the observed ones are equal too.
     */
    @Test
    public void theServicesOfAClient_areEqual() {
        OpenAIClient client = api.client();

        Assert.assertEquals(client.chat(), client.chat());
        Assert.assertEquals(client.chat().completions().hashCode(), client.chat().completions().hashCode());
        Assert.assertNotEquals(client.chat(), api.client().chat());
        Assert.assertNotEquals(client.chat(), "chat");
        Assert.assertNotEquals(client.chat(), null);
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
        return FakeOpenAi.calls("status", "model", "usage_input", "usage_output");
    }
}
