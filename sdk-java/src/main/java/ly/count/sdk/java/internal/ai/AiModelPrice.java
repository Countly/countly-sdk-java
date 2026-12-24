package ly.count.sdk.java.internal.ai;

/**
 * Prices of a model in US dollars per 1,000,000 tokens. A rate left unset keeps the SDK's rate for a model in its
 * price table. For any other model the input and output rates are then 0, the cache rates are the input rate, and
 * reasoning costs the output rate.
 */
public class AiModelPrice {
    Double inputPerMillion;
    Double outputPerMillion;
    Double cacheReadPerMillion;
    Double cacheWritePerMillion;
    Double reasoningPerMillion;

    /**
     * A copy that a later change of this object does not reach.
     *
     * @return the copy
     */
    AiModelPrice copy() {
        AiModelPrice copy = new AiModelPrice();
        copy.inputPerMillion = inputPerMillion;
        copy.outputPerMillion = outputPerMillion;
        copy.cacheReadPerMillion = cacheReadPerMillion;
        copy.cacheWritePerMillion = cacheWritePerMillion;
        copy.reasoningPerMillion = reasoningPerMillion;
        return copy;
    }

    /**
     * Sets the price of input tokens.
     *
     * @param inputPerMillion US dollars per 1,000,000 tokens
     * @return this object, for chaining
     */
    public AiModelPrice setInputPerMillion(double inputPerMillion) {
        this.inputPerMillion = inputPerMillion;
        return this;
    }

    /**
     * Sets the price of output tokens.
     *
     * @param outputPerMillion US dollars per 1,000,000 tokens
     * @return this object, for chaining
     */
    public AiModelPrice setOutputPerMillion(double outputPerMillion) {
        this.outputPerMillion = outputPerMillion;
        return this;
    }

    /**
     * Sets the price of input tokens read from the prompt cache.
     *
     * @param cacheReadPerMillion US dollars per 1,000,000 tokens
     * @return this object, for chaining
     */
    public AiModelPrice setCacheReadPerMillion(double cacheReadPerMillion) {
        this.cacheReadPerMillion = cacheReadPerMillion;
        return this;
    }

    /**
     * Sets the price of input tokens written to the prompt cache.
     *
     * @param cacheWritePerMillion US dollars per 1,000,000 tokens
     * @return this object, for chaining
     */
    public AiModelPrice setCacheWritePerMillion(double cacheWritePerMillion) {
        this.cacheWritePerMillion = cacheWritePerMillion;
        return this;
    }

    /**
     * Sets the price of reasoning tokens, for a model that bills them apart from the other output.
     *
     * @param reasoningPerMillion US dollars per 1,000,000 tokens
     * @return this object, for chaining
     */
    public AiModelPrice setReasoningPerMillion(double reasoningPerMillion) {
        this.reasoningPerMillion = reasoningPerMillion;
        return this;
    }
}
