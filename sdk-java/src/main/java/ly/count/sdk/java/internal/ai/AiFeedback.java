package ly.count.sdk.java.internal.ai;

/**
 * A rating of an answer. The prompt ID is the run ID to rate the whole run, or the event ID of one generation together
 * with its run ID. Only a thumbs up and a thumbs down count in the satisfaction that AI Analytics shows, not a label of
 * its own.
 */
public final class AiFeedback {
    final String promptId;
    final String rating;
    String runId;
    String threadId;
    Number score;
    String category;
    String comment;
    String model;
    String provider;
    String agentName;
    String workflowName;
    String traceId;
    String deviceId;

    /**
     * Creates a thumbs up or thumbs down rating.
     *
     * @param promptId the run ID, or the event ID of one generation, required
     * @param rating the rating, required
     */
    public AiFeedback(String promptId, AiRating rating) {
        this(promptId, rating == null ? null : rating.wireValue);
    }

    /**
     * Creates a rating with a label of its own, such as the name of a scorer. "thumbs_up" and "thumbs_down" are
     * binary ratings.
     *
     * @param promptId the run ID, or the event ID of one generation, required
     * @param rating the label of the rating, required
     */
    public AiFeedback(String promptId, String rating) {
        this.promptId = promptId;
        this.rating = rating;
    }

    /**
     * Sets the run of the generation that the prompt ID names. Without it the prompt ID is read as a run ID.
     *
     * @param runId the run ID, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setRunId(String runId) {
        this.runId = runId;
        return this;
    }

    /**
     * Sets the conversation the rated answer belongs to.
     *
     * @param threadId the ID of the conversation, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setThreadId(String threadId) {
        this.threadId = threadId;
        return this;
    }

    /**
     * Sets a score, such as the result of an evaluator.
     *
     * @param score the score, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setScore(Number score) {
        this.score = score;
        return this;
    }

    /**
     * Sets the category of the rating, such as "irrelevant_answer".
     *
     * @param category the category, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setCategory(String category) {
        this.category = category;
        return this;
    }

    /**
     * Sets the comment the user wrote. It is cut to the value size limit of the server, or to 256 characters.
     *
     * @param comment the comment, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setComment(String comment) {
        this.comment = comment;
        return this;
    }

    /**
     * Sets the model that wrote the rated answer.
     *
     * @param model the model, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setModel(String model) {
        this.model = model;
        return this;
    }

    /**
     * Sets the provider of the model that wrote the rated answer.
     *
     * @param provider the provider, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setProvider(String provider) {
        this.provider = provider;
        return this;
    }

    /**
     * Sets the agent that wrote the rated answer.
     *
     * @param agentName the name of the agent, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setAgentName(String agentName) {
        this.agentName = agentName;
        return this;
    }

    /**
     * Sets the workflow the rated answer belongs to.
     *
     * @param workflowName the name of the workflow, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setWorkflowName(String workflowName) {
        this.workflowName = workflowName;
        return this;
    }

    /**
     * Sets the trace the rated answer belongs to.
     *
     * @param traceId the ID of the trace, {@code null} for none
     * @return this object, for chaining
     */
    public AiFeedback setTraceId(String traceId) {
        this.traceId = traceId;
        return this;
    }

    /**
     * Sets the device ID of the user who rated. Read only in backend mode.
     *
     * @param deviceId the device ID, {@code null} to resolve it as the configuration says
     * @return this object, for chaining
     */
    public AiFeedback setDeviceId(String deviceId) {
        this.deviceId = deviceId;
        return this;
    }

    /**
     * Names what the rating is, for the log, without the comment, which a user wrote.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return "AiFeedback{promptId=" + promptId + ", runId=" + runId + ", rating=" + rating + ", score=" + score + ", category=" + category
            + ", threadId=" + threadId + ", deviceId=" + deviceId + ", commentProvided=" + (comment != null) + "}";
    }
}
