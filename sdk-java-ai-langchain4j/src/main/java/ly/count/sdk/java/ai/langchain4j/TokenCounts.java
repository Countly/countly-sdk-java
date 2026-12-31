package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.model.output.TokenUsage;
import ly.count.sdk.java.internal.ai.AiUsage;

/**
 * Reads token counts, mostly those of an answer. LangChain4j has a total for the input and one for the output. The package of a
 * provider can add their parts, in a class of its own and under the names of that provider, so they are read by name: this
 * adapter does not depend on the package of any provider. Some providers count a part on top of the total, for the SDK it is
 * always within.
 */
final class TokenCounts {

    private TokenCounts() {
    }

    /**
     * The counts of an answer.
     *
     * @param tokens LangChain4j's counts, {@code null} for none
     * @return the counts, {@code null} when none were reported
     */
    static AiUsage of(TokenUsage tokens) {
        if (tokens == null) {
            return null;
        }
        Long input = number(tokens.inputTokenCount());
        Long output = number(tokens.outputTokenCount());
        if (input != null && input == 0 && output != null && output == 0) {
            // what the library fills in when the provider reported nothing: no answer has an input of 0
            return null;
        }
        // Anthropic and Bedrock count what went through the cache on top of the input, Google and OpenAI within it
        Long read = count(tokens, "cacheReadInputTokens");
        Long written = first(count(tokens, "cacheCreationInputTokens"), count(tokens, "cacheWriteInputTokens"));
        input = plus(plus(input, read), written);
        // Google counts the results of its own tools on top of the input, and the thoughts on top of the output
        input = plus(input, count(tokens, "toolUsePromptTokenCount"));
        Long thoughts = count(tokens, "thoughtsTokenCount");
        output = output == null ? thoughts : plus(output, thoughts);
        Object inputParts = part(tokens, "inputTokensDetails");
        Object outputParts = part(tokens, "outputTokensDetails");
        return new AiUsage().setInput(input).setOutput(output)
            .setCacheRead(first(first(read, count(tokens, "cachedContentTokenCount")), count(inputParts, "cachedTokens")))
            .setCacheWrite(first(written, count(inputParts, "cacheWriteTokens"))).setReasoning(first(thoughts, count(outputParts, "reasoningTokens")));
    }

    /**
     * Adds a part to a total.
     *
     * @param total the total, {@code null} when it was not reported
     * @param part the part, {@code null} when it was not reported
     * @return the sum, {@code null} without a total
     */
    private static Long plus(Long total, Long part) {
        return total == null || part == null ? total : Long.valueOf(total + part);
    }

    /**
     * The first of two counts that was reported.
     *
     * @param one a count
     * @param other another count
     * @return the count, {@code null} when neither was
     */
    private static Long first(Long one, Long other) {
        return one != null ? one : other;
    }

    /**
     * Reads a count by its name.
     *
     * @param holder the object that has it, {@code null} for none
     * @param name the name of the method that returns it
     * @return the count, {@code null} when this provider does not report it
     */
    static Long count(Object holder, String name) {
        return number(part(holder, name));
    }

    /**
     * Reads a value by its name.
     *
     * @param holder the object that has it, {@code null} for none
     * @param name the name of the method that returns it
     * @return the value, {@code null} when this provider does not report it
     */
    private static Object part(Object holder, String name) {
        if (holder == null) {
            return null;
        }
        try {
            return holder.getClass().getMethod(name).invoke(holder);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * A count as a number that the sum of two counts fits in.
     *
     * @param value the value
     * @return the number, {@code null} when it is none
     */
    private static Long number(Object value) {
        return value instanceof Number ? Long.valueOf(((Number) value).longValue()) : null;
    }
}
