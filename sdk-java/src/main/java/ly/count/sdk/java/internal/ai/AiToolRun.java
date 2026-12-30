package ly.count.sdk.java.internal.ai;

import java.util.List;

/**
 * The tool calls of a run that called no model, such as a workflow step that ran tools only.
 */
public final class AiToolRun {
    final String runId;
    final List<AiToolCall> tools;
    String threadId;
    String agentName;
    String workflowName;
    String traceId;
    Long endedAt;
    String deviceId;

    /**
     * Creates the tool calls of a run.
     *
     * @param runId the ID of the run, required
     * @param tools the tool calls, at least one
     */
    public AiToolRun(String runId, List<AiToolCall> tools) {
        this.runId = runId;
        this.tools = tools;
    }

    /**
     * Sets the conversation the run belongs to.
     *
     * @param threadId the ID of the conversation, {@code null} for none
     * @return this object, for chaining
     */
    public AiToolRun setThreadId(String threadId) {
        this.threadId = threadId;
        return this;
    }

    /**
     * Sets the agent that made the run.
     *
     * @param agentName the name of the agent, {@code null} for none
     * @return this object, for chaining
     */
    public AiToolRun setAgentName(String agentName) {
        this.agentName = agentName;
        return this;
    }

    /**
     * Sets the workflow the run belongs to.
     *
     * @param workflowName the name of the workflow, {@code null} for none
     * @return this object, for chaining
     */
    public AiToolRun setWorkflowName(String workflowName) {
        this.workflowName = workflowName;
        return this;
    }

    /**
     * Sets the trace the run belongs to.
     *
     * @param traceId the ID of the trace, {@code null} for none
     * @return this object, for chaining
     */
    public AiToolRun setTraceId(String traceId) {
        this.traceId = traceId;
        return this;
    }

    /**
     * Sets when the run ended; the current time is used when unset.
     *
     * @param endedAt the time in milliseconds since the epoch, {@code null} for now
     * @return this object, for chaining
     */
    public AiToolRun setEndedAt(Long endedAt) {
        this.endedAt = endedAt;
        return this;
    }

    /**
     * Sets the device ID of the user the run served. Read only in backend mode.
     *
     * @param deviceId the device ID, {@code null} to resolve it as the configuration says
     * @return this object, for chaining
     */
    public AiToolRun setDeviceId(String deviceId) {
        this.deviceId = deviceId;
        return this;
    }

    /**
     * Names what the run is, for the log, without the arguments of its tools.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return "AiToolRun{runId=" + runId + ", threadId=" + threadId + ", deviceId=" + deviceId + ", toolCount=" + AiToolCall.countOf(tools) + "}";
    }
}
