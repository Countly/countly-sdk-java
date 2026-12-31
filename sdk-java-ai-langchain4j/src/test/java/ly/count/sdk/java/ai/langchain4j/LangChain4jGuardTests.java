package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What goes wrong while something is recorded never reaches the app, and the rest is recorded all the same.
 */
public class LangChain4jGuardTests {

    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private final AtomicBoolean callbackFails = new AtomicBoolean();
    private FakeLangChain4j library;

    /**
     * Starts the SDK at observability level 2, with a prompt callback that can fail.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        AiTestSdk.start(config -> {
            config.setLogListener((message, level) -> {
                if (message.contains("a part of a call is not recorded") || message.contains("the prompt callback threw")) {
                    warnings.add(message);
                }
            });
            config.ai.setObservabilityLevel(2);
            config.ai.setPromptCallback(info -> {
                if (callbackFails.getAndSet(false)) {
                    throw new StackOverflowError("by the callback");
                }
            });
        });
        library = new FakeLangChain4j(new CountlyLangChain4j());
    }

    /**
     * Stops the SDK.
     */
    @After
    public void tearDown() {
        AiTestSdk.stop();
    }

    /**
     * The library catches exceptions of a listener, but no errors. The text of an ID that the app made can be one.
     */
    @Test
    public void anErrorInAListener_doesNotReachTheApp() {
        InvocationContext run = FakeLangChain4j.invocation().toBuilder().chatMemoryId(new Object() {
            @Override
            public String toString() {
                throw new StackOverflowError("by the app");
            }
        }).build();

        library.started(run);
        library.call(run).answered(FakeLangChain4j.answer("Hello"));
        library.completed(run);

        Assert.assertEquals(Collections.singletonList("Hello " + run.invocationId()), calls("text_output_preview", "run_id"));
        Assert.assertEquals(1, warnings.size());
        Assert.assertTrue(warnings.get(0), warnings.get(0).contains("java.lang.StackOverflowError: by the app"));
    }

    /**
     * The app can have a class of its own for the settings of a request, and an answer can miss a method that a later
     * version of the library has. Such a call is recorded without what can't be read.
     */
    @Test
    public void whatCanNotBeRead_isLeftOut() {
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("Hi")).parameters(new DefaultChatRequestParameters(
            DefaultChatRequestParameters.builder().modelName("gpt-4o-mini")) {
            @Override
            public Double temperature() {
                throw new UnsupportedOperationException("temperature");
            }
        }).build();
        library.call(null, ModelProvider.OPEN_AI, request).answered(FakeLangChain4j.answer("Hello"));
        library.call(null).answered(ChatResponse.builder().modelName("gpt-4o").aiMessage(new AiMessage("Hello") {
            @Override
            public String thinking() {
                throw new NoSuchMethodError("thinking");
            }
        }).build());

        Assert.assertEquals(Arrays.asList("success gpt-4o-mini-2024-07-18 Hi Hello", "success gpt-4o Hi Hello"),
            calls("status", "model", "text_input_preview", "text_output_preview"));
        Assert.assertEquals(2, warnings.size());
    }

    /**
     * A prompt callback that fails for one call of a run keeps none of the others back.
     */
    @Test
    public void aPromptCallbackThatFails_keepsNoOtherCallBack() {
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer("one"));
        library.call(run).answered(FakeLangChain4j.answer("two"));
        library.ran(run, FakeLangChain4j.request("call_9", "look", "A-7"), null);
        callbackFails.set(true);
        library.completed(run);

        Assert.assertEquals(Arrays.asList("one", "two"), calls("text_output_preview"));
        Assert.assertEquals(Collections.singletonList("call_9"), FakeLangChain4j.rows(FakeLangChain4j.TOOL_USED, "call_id"));
        Assert.assertEquals(1, warnings.size());
    }

    /**
     * Some fields of the recorded model calls.
     *
     * @param names the fields
     * @return the values of each call
     */
    private static List<String> calls(String... names) {
        return FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, names);
    }
}
