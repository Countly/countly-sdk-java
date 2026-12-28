package ly.count.sdk.java.internal.ai;

import java.util.List;
import java.util.Map;

/**
 * One generation: one call to a model. Everything is optional; a value left unset was not measured and is not sent.
 */
public final class AiInteraction {
    String model;
    String modelRequested;
    String provider;
    String apiBaseUrl;
    String apiHostType;
    AiStatus status;
    String finishReason;
    String error;
    AiUsage usage;
    Number latencyMs;
    Number timeToFirstTokenMs;
    Number runLatencyMs;
    Long endedAt;
    String runId;
    Integer generationIndex;
    String threadId;
    String parentRunId;
    String agentName;
    String workflowName;
    Number stepCount;
    String traceId;
    String spanId;
    String parentSpanId;
    String responseId;
    String responseModel;
    AiRequestConfig requestConfig;
    List<AiToolCall> tools;
    String textInput;
    String textOutput;
    String textReasoning;
    Map<String, ?> providerMetadata;
    String deviceId;

    /**
     * Sets the model that answered.
     *
     * @param model the model, {@code null} when unknown
     * @return this object, for chaining
     */
    public AiInteraction setModel(String model) {
        this.model = model;
        return this;
    }

    /**
     * Sets the model the call asked for, when it differs from the one that answered.
     *
     * @param modelRequested the model, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setModelRequested(String modelRequested) {
        this.modelRequested = modelRequested;
        return this;
    }

    /**
     * Sets the provider, such as "openai". Without it the provider is read from the model name.
     *
     * @param provider the provider, {@code null} when unknown
     * @return this object, for chaining
     */
    public AiInteraction setProvider(String provider) {
        this.provider = provider;
        return this;
    }

    /**
     * Sets the base URL the client called; its host and endpoint class are sent, never its path, query or credentials.
     *
     * @param apiBaseUrl the base URL, {@code null} when unknown
     * @return this object, for chaining
     */
    public AiInteraction setApiBaseUrl(String apiBaseUrl) {
        this.apiBaseUrl = apiBaseUrl;
        return this;
    }

    /**
     * Overrides the endpoint class read from the base URL: "vendor_direct", "azure_openai", "gateway", "local_infra"
     * or "unknown", for example "local_infra" for a model that runs inside the process.
     *
     * @param apiHostType the endpoint class, {@code null} to read it from the base URL
     * @return this object, for chaining
     */
    public AiInteraction setApiHostType(String apiHostType) {
        this.apiHostType = apiHostType;
        return this;
    }

    /**
     * Sets the outcome of the call.
     *
     * @param status the outcome, {@code null} when unknown
     * @return this object, for chaining
     */
    public AiInteraction setStatus(AiStatus status) {
        this.status = status;
        return this;
    }

    /**
     * Sets the provider's reason for ending the answer, such as "stop" or "end_turn".
     *
     * @param finishReason the reason, {@code null} when not reported
     * @return this object, for chaining
     */
    public AiInteraction setFinishReason(String finishReason) {
        this.finishReason = finishReason;
        return this;
    }

    /**
     * Sets the error of a failed call. It is cut to the value size limit of the server, or to 256 characters.
     *
     * @param error the error message, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setError(String error) {
        this.error = error;
        return this;
    }

    /**
     * Sets the token counts the provider reported.
     *
     * @param usage the counts, {@code null} when none were reported
     * @return this object, for chaining
     */
    public AiInteraction setUsage(AiUsage usage) {
        this.usage = usage;
        return this;
    }

    /**
     * Sets how long the call took.
     *
     * @param latencyMs the duration in milliseconds, {@code null} when not measured
     * @return this object, for chaining
     */
    public AiInteraction setLatencyMs(Number latencyMs) {
        this.latencyMs = latencyMs;
        return this;
    }

    /**
     * Sets how long the first token of a streamed answer took. A token of the reasoning counts too.
     *
     * @param timeToFirstTokenMs the duration in milliseconds, {@code null} when not measured
     * @return this object, for chaining
     */
    public AiInteraction setTimeToFirstTokenMs(Number timeToFirstTokenMs) {
        this.timeToFirstTokenMs = timeToFirstTokenMs;
        return this;
    }

    /**
     * Sets how long the whole run took; the call's own duration is used when unset.
     *
     * @param runLatencyMs the duration in milliseconds, {@code null} when not measured
     * @return this object, for chaining
     */
    public AiInteraction setRunLatencyMs(Number runLatencyMs) {
        this.runLatencyMs = runLatencyMs;
        return this;
    }

    /**
     * Sets when the call ended; the current time is used when unset. Every event of the call gets this time.
     *
     * @param endedAt the time in milliseconds since the epoch, {@code null} for now
     * @return this object, for chaining
     */
    public AiInteraction setEndedAt(Long endedAt) {
        this.endedAt = endedAt;
        return this;
    }

    /**
     * Sets the run the call belongs to. Without it the run ID provider of the configuration is asked, then a new ID is
     * generated.
     *
     * @param runId the run ID, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setRunId(String runId) {
        this.runId = runId;
        return this;
    }

    /**
     * Sets the position of the call in its run, from 0.
     *
     * @param generationIndex the index, {@code null} for 0
     * @return this object, for chaining
     */
    public AiInteraction setGenerationIndex(Integer generationIndex) {
        this.generationIndex = generationIndex;
        return this;
    }

    /**
     * Sets the conversation the call belongs to.
     *
     * @param threadId the ID of the conversation, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setThreadId(String threadId) {
        this.threadId = threadId;
        return this;
    }

    /**
     * Sets the run that started this one.
     *
     * @param parentRunId the run ID, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setParentRunId(String parentRunId) {
        this.parentRunId = parentRunId;
        return this;
    }

    /**
     * Sets the agent that made the call.
     *
     * @param agentName the name of the agent, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setAgentName(String agentName) {
        this.agentName = agentName;
        return this;
    }

    /**
     * Sets the workflow the call belongs to.
     *
     * @param workflowName the name of the workflow, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setWorkflowName(String workflowName) {
        this.workflowName = workflowName;
        return this;
    }

    /**
     * Sets how many steps the run took.
     *
     * @param stepCount the count, {@code null} when unknown
     * @return this object, for chaining
     */
    public AiInteraction setStepCount(Number stepCount) {
        this.stepCount = stepCount;
        return this;
    }

    /**
     * Sets the trace the call belongs to.
     *
     * @param traceId the ID of the trace, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setTraceId(String traceId) {
        this.traceId = traceId;
        return this;
    }

    /**
     * Sets the span of the call in its trace.
     *
     * @param spanId the ID of the span, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setSpanId(String spanId) {
        this.spanId = spanId;
        return this;
    }

    /**
     * Sets the span that started the call's span.
     *
     * @param parentSpanId the ID of the span, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setParentSpanId(String parentSpanId) {
        this.parentSpanId = parentSpanId;
        return this;
    }

    /**
     * Sets the provider's ID of the answer.
     *
     * @param responseId the ID, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setResponseId(String responseId) {
        this.responseId = responseId;
        return this;
    }

    /**
     * Sets the exact model version the provider named in its answer.
     *
     * @param responseModel the model, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setResponseModel(String responseModel) {
        this.responseModel = responseModel;
        return this;
    }

    /**
     * Sets the settings the call was made with.
     *
     * @param requestConfig the settings, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setRequestConfig(AiRequestConfig requestConfig) {
        this.requestConfig = requestConfig;
        return this;
    }

    /**
     * Sets the tools the model asked for, each with its outcome when the app saw it. Their names are always sent,
     * observability level 1 sends one event for each, level 2 also their arguments and error texts. Do not record them with
     * {@link ModuleAi.Ai#recordToolCalls(AiToolRun)} too, or they count twice.
     *
     * @param tools the tool calls, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setTools(List<AiToolCall> tools) {
        this.tools = tools;
        return this;
    }

    /**
     * Sets the prompt. Observability level 2 sends its start as a preview.
     *
     * @param textInput the prompt, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setTextInput(String textInput) {
        this.textInput = textInput;
        return this;
    }

    /**
     * Sets the answer. Observability level 2 sends its start as a preview.
     *
     * @param textOutput the answer, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setTextOutput(String textOutput) {
        this.textOutput = textOutput;
        return this;
    }

    /**
     * Sets the reasoning the model showed. Observability level 2 sends its start as a preview.
     *
     * @param textReasoning the reasoning, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setTextReasoning(String textReasoning) {
        this.textReasoning = textReasoning;
        return this;
    }

    /**
     * Sets other values the provider returned, sent as one JSON object. A value that JSON cannot hold is left out.
     * <p>
     * They are sent at every observability level, so leave out what your users write. They have the limits of a segmentation,
     * nested values included. While neither the configuration nor the server sets others, names are cut to 128 characters and
     * texts to 256, and 100 values fit, in the order of their names. The values after that are left out, and a list that does
     * not fit as a whole is left out too.
     *
     * @param providerMetadata the values, {@code null} for none
     * @return this object, for chaining
     */
    public AiInteraction setProviderMetadata(Map<String, ?> providerMetadata) {
        this.providerMetadata = providerMetadata;
        return this;
    }

    /**
     * Sets the device ID of the user the call served. Read only in backend mode.
     *
     * @param deviceId the device ID, {@code null} to resolve it as the configuration says
     * @return this object, for chaining
     */
    public AiInteraction setDeviceId(String deviceId) {
        this.deviceId = deviceId;
        return this;
    }

    /**
     * Names what the call is, for the log, without its texts, which can quote a user, and without the arguments of its tools.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return "AiInteraction{model=" + model + ", provider=" + provider + ", status=" + status + ", runId=" + runId + ", threadId=" + threadId
            + ", deviceId=" + deviceId + ", latencyMs=" + latencyMs + ", usageProvided=" + (usage != null) + ", toolCount=" + AiToolCall.countOf(tools) + "}";
    }
}
