package ly.count.sdk.java.internal.ai;

import java.util.Objects;

/**
 * The IDs of a recorded generation. Keep them with the answer to rate it later with {@link AiFeedback}.
 */
public final class AiPromptInfo {
    private final String runId;
    private final String eventId;
    private final int generationIndex;
    private final String provider;
    private final String model;
    private final String status;
    private final String threadId;

    AiPromptInfo(String runId, String eventId, int generationIndex, String provider, String model, String status, String threadId) {
        this.runId = runId;
        this.eventId = eventId;
        this.generationIndex = generationIndex;
        this.provider = provider;
        this.model = model;
        this.status = status;
        this.threadId = threadId;
    }

    /**
     * The ID of the run the generation belongs to; rate the whole run with it.
     *
     * @return the run ID
     */
    public String getRunId() {
        return runId;
    }

    /**
     * The event ID of the generation; rate this generation alone with it and the run ID.
     *
     * @return the event ID
     */
    public String getEventId() {
        return eventId;
    }

    /**
     * The position of the generation in its run, from 0.
     *
     * @return the index
     */
    public int getGenerationIndex() {
        return generationIndex;
    }

    /**
     * The provider as it was sent.
     *
     * @return the provider, "unknown" when none was known
     */
    public String getProvider() {
        return provider;
    }

    /**
     * The model as it was sent.
     *
     * @return the model, "unknown" when none was given
     */
    public String getModel() {
        return model;
    }

    /**
     * The status as it was sent: "success", "error", "incomplete" or "unknown".
     *
     * @return the status
     */
    public String getStatus() {
        return status;
    }

    /**
     * The conversation the generation belongs to.
     *
     * @return the ID of the conversation, {@code null} for none
     */
    public String getThreadId() {
        return threadId;
    }

    /**
     * Compares every ID and value.
     *
     * @param other the other object
     * @return {@code true} when both describe the same generation
     */
    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof AiPromptInfo)) {
            return false;
        }
        AiPromptInfo info = (AiPromptInfo) other;
        return generationIndex == info.generationIndex && Objects.equals(runId, info.runId) && Objects.equals(eventId, info.eventId)
            && Objects.equals(provider, info.provider) && Objects.equals(model, info.model) && Objects.equals(status, info.status)
            && Objects.equals(threadId, info.threadId);
    }

    /**
     * Hashes every ID and value.
     *
     * @return the hash
     */
    @Override
    public int hashCode() {
        return Objects.hash(runId, eventId, generationIndex, provider, model, status, threadId);
    }

    /**
     * Names every ID and value.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return "AiPromptInfo{runId=" + runId + ", eventId=" + eventId + ", generationIndex=" + generationIndex + ", provider=" + provider
            + ", model=" + model + ", status=" + status + ", threadId=" + threadId + "}";
    }
}
