package ly.count.sdk.java.internal.ai;

/**
 * Token counts of one model call, as the provider reported them. A count left unset was not reported and is not sent:
 * without an output count only the input is priced, without an input count the call has no cost.
 * <p>
 * The input count holds every input token, cache reads and cache writes included; the output count holds every output
 * token, reasoning included. The other counts are parts of those two.
 */
public class AiUsage {
    Number input;
    Number output;
    Number cacheRead;
    Number cacheWrite;
    Number reasoning;
    Number inputAudio;
    Number inputImage;
    Number outputAudio;
    Number outputImage;

    /**
     * Sets every input token, cache reads and cache writes included.
     *
     * @param input the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setInput(Number input) {
        this.input = input;
        return this;
    }

    /**
     * Sets every output token, reasoning included.
     *
     * @param output the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setOutput(Number output) {
        this.output = output;
        return this;
    }

    /**
     * Sets the input tokens read from the provider's prompt cache.
     *
     * @param cacheRead the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setCacheRead(Number cacheRead) {
        this.cacheRead = cacheRead;
        return this;
    }

    /**
     * Sets the input tokens written to the provider's prompt cache.
     *
     * @param cacheWrite the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setCacheWrite(Number cacheWrite) {
        this.cacheWrite = cacheWrite;
        return this;
    }

    /**
     * Sets the output tokens the model spent on reasoning.
     *
     * @param reasoning the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setReasoning(Number reasoning) {
        this.reasoning = reasoning;
        return this;
    }

    /**
     * Sets the input tokens of audio.
     *
     * @param inputAudio the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setInputAudio(Number inputAudio) {
        this.inputAudio = inputAudio;
        return this;
    }

    /**
     * Sets the input tokens of images.
     *
     * @param inputImage the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setInputImage(Number inputImage) {
        this.inputImage = inputImage;
        return this;
    }

    /**
     * Sets the output tokens of audio.
     *
     * @param outputAudio the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setOutputAudio(Number outputAudio) {
        this.outputAudio = outputAudio;
        return this;
    }

    /**
     * Sets the output tokens of images.
     *
     * @param outputImage the count, {@code null} when it was not reported
     * @return this object, for chaining
     */
    public AiUsage setOutputImage(Number outputImage) {
        this.outputImage = outputImage;
        return this;
    }
}
