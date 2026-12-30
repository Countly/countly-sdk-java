package ly.count.sdk.java.internal.ai;

import java.util.List;

/**
 * One tool call: one the model asked for, or one a run made.
 */
public class AiToolCall {
    final String name;
    AiToolType type = AiToolType.FUNCTION_CALL;
    Object arguments;
    AiToolStatus status;
    String error;
    Number latencyMs;
    String callId;

    /**
     * Creates a function call of the named tool.
     *
     * @param name the name of the tool, required
     */
    public AiToolCall(String name) {
        this.name = name;
    }

    /**
     * Sets the kind of the tool call, {@link AiToolType#FUNCTION_CALL} by default.
     *
     * @param type the kind
     * @return this object, for chaining
     */
    public AiToolCall setType(AiToolType type) {
        this.type = type;
        return this;
    }

    /**
     * Sets the arguments of the call: a map of named arguments, or a single value. They are sent at observability
     * level 2 only, each value as JSON text, and at most 100 of one call.
     *
     * @param arguments the arguments, {@code null} for none
     * @return this object, for chaining
     */
    public AiToolCall setArguments(Object arguments) {
        this.arguments = arguments;
        return this;
    }

    /**
     * Sets the outcome of the tool, only when it was seen.
     *
     * @param status the outcome, {@code null} when unknown
     * @return this object, for chaining
     */
    public AiToolCall setStatus(AiToolStatus status) {
        this.status = status;
        return this;
    }

    /**
     * Sets the error of a failed tool. It can quote the arguments, so it is sent at observability level 2 only.
     *
     * @param error the error message, {@code null} for none
     * @return this object, for chaining
     */
    public AiToolCall setError(String error) {
        this.error = error;
        return this;
    }

    /**
     * Sets how long the tool ran.
     *
     * @param latencyMs the duration in milliseconds, {@code null} when not measured
     * @return this object, for chaining
     */
    public AiToolCall setLatencyMs(Number latencyMs) {
        this.latencyMs = latencyMs;
        return this;
    }

    /**
     * Sets the provider's ID of the call.
     *
     * @param callId the ID, {@code null} for none
     * @return this object, for chaining
     */
    public AiToolCall setCallId(String callId) {
        this.callId = callId;
        return this;
    }

    /**
     * Counts tool calls for a log line.
     *
     * @param tools the tool calls of the app, {@code null} for none
     * @return how many there are, 0 also when the app's list throws while it is read
     */
    static int countOf(List<AiToolCall> tools) {
        try {
            return tools == null ? 0 : tools.size();
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
