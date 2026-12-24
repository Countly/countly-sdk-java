package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.bedrock.BedrockTokenUsage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.googleai.GoogleAiGeminiTokenUsage;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * The token counts of an answer. The package of each provider has a class of its own for them.
 */
public class LangChain4jUsageTests {

    private FakeLangChain4j library;

    /**
     * The counts of a provider whose class has a method that fails, a text in place of a number, and a part that only the
     * newer package of Google reports.
     */
    public static final class OddTokenUsage extends TokenUsage {
        /**
         * Counts 40 tokens for the input and 5 for the output.
         */
        OddTokenUsage() {
            super(40, 5);
        }

        /**
         * A count that can't be read.
         *
         * @return nothing
         */
        public Integer cacheReadInputTokens() {
            throw new UnsupportedOperationException("not reported");
        }

        /**
         * A count that is no number.
         *
         * @return a text
         */
        public String thoughtsTokenCount() {
            return "many";
        }

        /**
         * The results of the provider's own tools, on top of the input.
         *
         * @return the count
         */
        public Integer toolUsePromptTokenCount() {
            return 60;
        }
    }

    /**
     * Starts the SDK.
     *
     * @throws IOException when it can't start
     */
    @Before
    public void setUp() throws IOException {
        AiTestSdk.start(config -> {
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
     * Anthropic counts what it reads from the cache and writes to it on top of the input. The model costs 3 for a million
     * input tokens, 0.3 for reading and 3.75 for writing them, and 15 for the output.
     */
    @Test
    public void anthropic_countsTheCacheOnTopOfTheInput() {
        TokenUsage tokens = AnthropicTokenUsage.builder().inputTokenCount(100).outputTokenCount(50).cacheReadInputTokens(2000).cacheCreationInputTokens(1000)
            .build();
        Map<String, Object> event = recorded("claude-sonnet-4-5", tokens);

        Assert.assertEquals("{cache_read=2000, cache_write=1000, input=3100, input_fresh=100, output=50, total=3150}", counts(event));
        Assert.assertEquals((100 * 3 + 2000 * 0.3 + 1000 * 3.75 + 50 * 15) / 1_000_000, ((Number) event.get("cost_total")).doubleValue(), 1e-12);
    }

    /**
     * Bedrock counts the cache like Anthropic does, under a name of its own.
     */
    @Test
    public void bedrock_countsTheCacheOnTopOfTheInput() {
        TokenUsage tokens = BedrockTokenUsage.builder().inputTokenCount(100).outputTokenCount(50).cacheReadInputTokens(2000).cacheWriteInputTokens(1000)
            .build();

        Assert.assertEquals("{cache_read=2000, cache_write=1000, input=3100, input_fresh=100, output=50, total=3150}",
            counts(recorded("us.anthropic.claude-sonnet-4-5-20250929-v1:0", tokens)));
    }

    /**
     * Google counts the cached tokens within the input and the thoughts on top of the output. An answer of thoughts alone
     * has no other output.
     */
    @Test
    public void gemini_countsTheThoughtsOnTopOfTheOutput() {
        Assert.assertEquals("{cache_read=200, input=500, input_fresh=300, output=120, output_text=50, reasoning=70, total=620}",
            counts(recorded("gemini-2.5-flash",
                GoogleAiGeminiTokenUsage.builder().inputTokenCount(500).outputTokenCount(50).cachedContentTokenCount(200).thoughtsTokenCount(70).build())));
        Assert.assertEquals("{input=500, input_fresh=500, output=70, output_text=0, reasoning=70, total=570}",
            counts(recorded("gemini-2.5-flash", GoogleAiGeminiTokenUsage.builder().inputTokenCount(500).thoughtsTokenCount(70).build())));
    }

    /**
     * OpenAI counts every part within its total.
     */
    @Test
    public void openAi_countsThePartsWithinTheTotals() {
        TokenUsage tokens = OpenAiTokenUsage.builder().inputTokenCount(500).outputTokenCount(120).totalTokenCount(620)
            .inputTokensDetails(OpenAiTokenUsage.InputTokensDetails.builder().cachedTokens(200).cacheWriteTokens(100).build())
            .outputTokensDetails(OpenAiTokenUsage.OutputTokensDetails.builder().reasoningTokens(70).build()).build();

        Assert.assertEquals("{cache_read=200, cache_write=100, input=500, input_fresh=200, output=120, output_text=50, reasoning=70, total=620}",
            counts(recorded("gpt-5.4", tokens)));
    }

    /**
     * What a provider does not report is left out, and what can't be read is too. A library that fills in 0 for an answer
     * without counts reported nothing.
     */
    @Test
    public void countsThatAreNotReported_areLeftOut() {
        Assert.assertEquals("{input=30, input_fresh=30, output=5, total=35}", counts(recorded("gpt-4o-mini", new TokenUsage(30, 5))));
        Assert.assertEquals("{input=100, input_fresh=100, output=5, total=105}", counts(recorded("gemini-2.5-flash", new OddTokenUsage())));
        Assert.assertEquals("{cache_read=10, input=30, input_fresh=20, total=30}",
            counts(recorded("claude-sonnet-4-5", AnthropicTokenUsage.builder().inputTokenCount(20).cacheReadInputTokens(10).build())));
        Assert.assertEquals("{output=5, total=5}",
            counts(recorded("claude-sonnet-4-5", AnthropicTokenUsage.builder().outputTokenCount(5).cacheReadInputTokens(10).build())));

        for (TokenUsage none : new TokenUsage[] { null, new TokenUsage(), new TokenUsage(0, 0) }) {
            Map<String, Object> event = recorded("gpt-4o-mini", none);
            Assert.assertEquals("{}", counts(event));
            Assert.assertEquals("not_reported", event.get("usage_state"));
        }
    }

    /**
     * Records an answer with some counts.
     *
     * @param model the model that answers
     * @param tokens the counts
     * @return the segmentation of its event
     */
    private Map<String, Object> recorded(String model, TokenUsage tokens) {
        int before = AiTestSdk.events(FakeLangChain4j.INTERACTION).size();
        library.call(null).answered(ChatResponse.builder().modelName(model).tokenUsage(tokens).aiMessage(AiMessage.from("Hello")).build());
        return AiTestSdk.events(FakeLangChain4j.INTERACTION).get(before);
    }

    /**
     * The token counts of an event.
     *
     * @param event the segmentation
     * @return the counts by their names, sorted
     */
    private static String counts(Map<String, Object> event) {
        Map<String, Object> found = new TreeMap<>();
        for (Map.Entry<String, Object> field : event.entrySet()) {
            if (field.getKey().startsWith("usage_") && !"usage_state".equals(field.getKey())) {
                found.put(field.getKey().substring("usage_".length()), field.getValue());
            }
        }
        return found.toString();
    }
}
