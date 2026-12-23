package ly.count.sdk.java.ai.openai;

import com.openai.core.http.StreamResponse;
import com.openai.errors.SseException;
import com.openai.models.chat.completions.ChatCompletionChunk;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.stream.Stream;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What is read from a chat completion, whole or streamed.
 */
public class OpenAiChatTests {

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
     * A gateway to other providers can answer with the status 200 and put the provider's error into the body, for the answer
     * or for its choice. An empty error is none.
     */
    @Test
    public void anErrorInsideAnAnswer_isAnError() {
        String error = ",'error':{'code':502,'message':'The provider is down'}";
        complete("null", error);
        complete("[{'index':0,'message':{'role':'assistant','content':'Hel'},'finish_reason':'error'" + error + "}]", "");
        complete("[{'index':0,'message':{'role':'assistant','content':'Hello'},'finish_reason':'stop'}]", ",'error':{}");
        stream("{'content':'Hel'}", null, "", "{}", "error", error);

        Assert.assertEquals(Arrays.asList("error The provider is down not_reported", "error The provider is down error", "success null stop",
            "error The provider is down error"), FakeOpenAi.calls("status", "error", "finish_reason"));
    }

    /**
     * A stream can break with an error event, which the library throws. The record has the provider's own text, also when the
     * app reads the body itself.
     *
     * @throws IOException when the body can't be read
     */
    @Test
    public void aStreamThatBreaksWithAnError_hasTheTextOfTheProvider() throws IOException {
        String[] errors = { "{'error':{'code':502,'message':'The provider is down'}}", "{'error':'The provider is down'}",
            "{'error':{'content':[{'type':'text','text':'The provider'},{'type':'image'},{'type':'text','text':'is down'}]}}", "{'error':{'code':502}}" };
        for (String error : errors) {
            api.stream(FakeOpenAi.chunk("Hel", null), FakeOpenAi.json(error));
            Assert.assertThrows(SseException.class, () -> read(api.client().chat().completions().createStreaming(FakeOpenAi.chat())));
        }
        api.stream(FakeOpenAi.chunk("Hel", null), FakeOpenAi.json(errors[0]));
        InputStream body = api.client().chat().completions().withRawResponse().createStreaming(FakeOpenAi.chat()).body();
        int read = 0;
        while (read >= 0) {
            read = body.read(new byte[4096]);
        }

        Assert.assertEquals(Arrays.asList("error The provider is down Hel", "error The provider is down Hel", "error The provider\nis down Hel",
            "error {\"code\":502} Hel", "error The provider is down Hel"), FakeOpenAi.calls("status", "error", "text_output_preview"));
    }

    /**
     * Some gateways answer with an empty model name. The call belongs to the model that was asked for then.
     */
    @Test
    public void anAnswerWithoutAModelName_belongsToTheRequestedModel() {
        String choice = "[{'index':0,'message':{'role':'assistant','content':'Hello'},'finish_reason':'stop'}]";
        complete(choice, ",'model':''");
        api.stream(FakeOpenAi.chunk("Hel", null), FakeOpenAi.chunk("lo", "stop").replace("gpt-4o-mini-2024-07-18", ""));
        read(api.client().chat().completions().createStreaming(FakeOpenAi.chat()));

        Assert.assertEquals(Arrays.asList("gpt-4o-mini null", "gpt-4o-mini-2024-07-18 gpt-4o-mini"), FakeOpenAi.calls("model", "model_requested"));
    }

    /**
     * Makes a chat call that gets an answer.
     *
     * @param choices the choices, with single quotes
     * @param more more fields of the answer
     */
    private void complete(String choices, String more) {
        api.answer(FakeOpenAi.completion(choices, more));
        api.client().chat().completions().create(FakeOpenAi.chat());
    }

    /**
     * Makes a streamed chat call and reads it to its end.
     *
     * @param chunks for each chunk its delta with single quotes, its finish reason or null, and more fields of its choice
     */
    private void stream(String... chunks) {
        String[] events = new String[chunks.length / 3];
        for (int i = 0; i < events.length; i++) {
            events[i] = FakeOpenAi.json("{'id':'chatcmpl-2','object':'chat.completion.chunk','created':1,'model':'gpt-4o-mini-2024-07-18','choices':[{'index':0,'delta':"
                + chunks[3 * i] + ",'finish_reason':" + (chunks[3 * i + 1] == null ? "null" : "'" + chunks[3 * i + 1] + "'") + chunks[3 * i + 2] + "}]}");
        }
        api.stream(events);
        read(api.client().chat().completions().createStreaming(FakeOpenAi.chat()));
    }

    /**
     * Reads a stream to its end.
     *
     * @param stream the stream
     */
    private static void read(StreamResponse<ChatCompletionChunk> stream) {
        try (Stream<ChatCompletionChunk> chunks = stream.stream()) {
            chunks.forEach(chunk -> {
            });
        }
    }
}
