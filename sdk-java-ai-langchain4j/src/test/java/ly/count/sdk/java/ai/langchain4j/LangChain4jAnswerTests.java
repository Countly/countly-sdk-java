package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * What is read from the request and the answer of a model call.
 */
public class LangChain4jAnswerTests {

    private FakeLangChain4j library;

    /**
     * Starts the SDK at observability level 2.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        AiTestSdk.start(config -> config.ai.setObservabilityLevel(2));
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
     * The vendor in the name of the model comes first: the name of the model that answers, then the one that was asked for.
     * LangChain4j's name for the provider is what is left, also for a provider that a later version adds.
     */
    @Test
    public void theVendorOfTheModel_winsOverTheProviderOfTheLibrary() {
        Assert.assertEquals("deepseek", provider(ModelProvider.OPEN_AI, "deepseek-chat", "deepseek-chat"));
        Assert.assertEquals("anthropic", provider(ModelProvider.AMAZON_BEDROCK, "my-profile", "us.anthropic.claude-sonnet-4-5-20250929-v1:0"));
        Assert.assertEquals("anthropic", provider(ModelProvider.OPEN_AI, "claude-sonnet-4-5", "my-alias"));

        Assert.assertEquals("openai", provider(ModelProvider.OPEN_AI, "my-model", "my-model"));
        Assert.assertEquals("openai", provider(ModelProvider.AZURE_OPEN_AI, "my-deployment", null));
        Assert.assertEquals("google", provider(ModelProvider.GOOGLE_GENAI, "my-model", null));
        Assert.assertEquals("anthropic", provider(ModelProvider.GOOGLE_VERTEX_AI_ANTHROPIC, "my-model", null));
        Assert.assertEquals("mistral", provider(ModelProvider.MISTRAL_AI, "my-model", null));
        Assert.assertEquals("cohere", provider(ModelProvider.COHERE, "my-model", null));
        Assert.assertEquals("ollama", provider(ModelProvider.OLLAMA, "my-model", null));
        Assert.assertEquals("amazon_bedrock", provider(ModelProvider.AMAZON_BEDROCK, "my-profile", null));

        Assert.assertEquals("unknown", provider(ModelProvider.OTHER, "my-model", null));
        Assert.assertEquals("unknown", provider(null, "my-model", null));
    }

    /**
     * The provider that a model call is recorded with.
     *
     * @param library the provider that LangChain4j names, {@code null} for none
     * @param requested the model that is asked for
     * @param answered the model that answers, {@code null} when the answer names none
     * @return the provider
     */
    private String provider(ModelProvider library, String requested, String answered) {
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("Hi")).modelName(requested).build();
        this.library.call(null, library, request).answered(ChatResponse.builder().modelName(answered).aiMessage(AiMessage.from("Hello")).build());
        List<Map<String, Object>> events = AiTestSdk.events(FakeLangChain4j.INTERACTION);
        return (String) events.get(events.size() - 1).get("provider");
    }
}
