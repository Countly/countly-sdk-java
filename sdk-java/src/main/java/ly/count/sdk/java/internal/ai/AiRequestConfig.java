package ly.count.sdk.java.internal.ai;

/**
 * The settings a model call was made with. A setting left unset is not sent.
 */
public class AiRequestConfig {
    Number temperature;
    Number topP;
    Number maxTokens;
    Number frequencyPenalty;
    Number presencePenalty;
    Boolean stream;

    /**
     * Sets the sampling temperature.
     *
     * @param temperature the temperature, {@code null} for none
     * @return this object, for chaining
     */
    public AiRequestConfig setTemperature(Number temperature) {
        this.temperature = temperature;
        return this;
    }

    /**
     * Sets the nucleus sampling share.
     *
     * @param topP the share, {@code null} for none
     * @return this object, for chaining
     */
    public AiRequestConfig setTopP(Number topP) {
        this.topP = topP;
        return this;
    }

    /**
     * Sets the most output tokens the call allowed.
     *
     * @param maxTokens the limit, {@code null} for none
     * @return this object, for chaining
     */
    public AiRequestConfig setMaxTokens(Number maxTokens) {
        this.maxTokens = maxTokens;
        return this;
    }

    /**
     * Sets the frequency penalty.
     *
     * @param frequencyPenalty the penalty, {@code null} for none
     * @return this object, for chaining
     */
    public AiRequestConfig setFrequencyPenalty(Number frequencyPenalty) {
        this.frequencyPenalty = frequencyPenalty;
        return this;
    }

    /**
     * Sets the presence penalty.
     *
     * @param presencePenalty the penalty, {@code null} for none
     * @return this object, for chaining
     */
    public AiRequestConfig setPresencePenalty(Number presencePenalty) {
        this.presencePenalty = presencePenalty;
        return this;
    }

    /**
     * Sets whether the answer was streamed.
     *
     * @param stream {@code true} for a stream, {@code null} when unknown
     * @return this object, for chaining
     */
    public AiRequestConfig setStream(Boolean stream) {
        this.stream = stream;
        return this;
    }
}
