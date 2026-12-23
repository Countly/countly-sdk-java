package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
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
     * The settings of a request. OpenAI has a second limit for the output, the only one that its reasoning models take.
     */
    @Test
    public void theSettingsOfARequest_areRecorded() {
        ChatRequestParameters common = ChatRequestParameters.builder().modelName("gpt-4o").maxOutputTokens(100).temperature(0.5).topP(0.9)
            .frequencyPenalty(0.1).presencePenalty(0.2).build();
        for (ChatRequestParameters parameters : new ChatRequestParameters[] { common,
            OpenAiChatRequestParameters.builder().modelName("o3").maxCompletionTokens(200).build(), ChatRequestParameters.builder().modelName("o3").build() }) {
            library.call(null, ModelProvider.OPEN_AI, ChatRequest.builder().messages(UserMessage.from("Hi")).parameters(parameters).build())
                .answered(FakeLangChain4j.answer("Hello"));
        }

        Assert.assertEquals(Arrays.asList("100 0.5 0.9 0.1 0.2", "200 null null null null", "null null null null null"),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "config_max_tokens", "config_temperature", "config_top_p", "config_frequency_penalty", "config_presence_penalty"));
    }

    /**
     * The thinking text of an answer is its reasoning. It is no part of the answer text.
     */
    @Test
    public void theThinkingOfAModel_isItsReasoning() {
        AiMessage[] messages = { AiMessage.builder().text("It ships today.").thinking("Look it up.").build(), AiMessage.from("It ships today.") };
        for (AiMessage message : messages) {
            library.call(null).answered(ChatResponse.builder().aiMessage(message).build());
        }

        Assert.assertEquals(Arrays.asList("It ships today. Look it up.", "It ships today. null"),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "text_output_preview", "text_reasoning_preview"));
    }

    /**
     * A model can send arguments that are no JSON, or none. Its tool call counts all the same, with the text it sent. Only a
     * call without a name is left out, because nothing can be recorded of it.
     */
    @Test
    public void aToolCallWithBrokenArguments_countsToo() {
        library.call(null).answered(FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7"),
            ToolExecutionRequest.builder().id("call_2").name("pay").arguments("{\"amount\": 3").build(),
            ToolExecutionRequest.builder().id("call_3").name("pay").build(), ToolExecutionRequest.builder().id("call_4").arguments("{").build()));

        Assert.assertEquals(Collections.singletonList("look,pay 3"),
            FakeLangChain4j.rows(FakeLangChain4j.INTERACTION, "tools_requested", "tool_request_count"));
        Assert.assertEquals(Arrays.asList("call_1 unknown", "call_2 unknown", "call_3 unknown"),
            FakeLangChain4j.rows(FakeLangChain4j.TOOL_USED, "call_id", "status"));
        Assert.assertEquals(Arrays.asList("order_id A-7", "input {\"amount\": 3"),
            FakeLangChain4j.rows(FakeLangChain4j.PARAM, "param_name", "param_value"));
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
