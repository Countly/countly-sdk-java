package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.util.List;
import java.util.Objects;
import ly.count.sdk.java.internal.TimeUtils;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiToolCall;
import ly.count.sdk.java.internal.ai.AiToolStatus;

/**
 * A tool call that a model asked for, or one that ran without a known request.
 */
final class Tool {

    final AiToolCall call;
    final String id;
    private final String name;
    private final Object arguments;
    private Long endedAt = null;

    /**
     * Reads the request of a model.
     *
     * @param request the request, which has a name
     */
    Tool(ToolExecutionRequest request) {
        this.id = request.id();
        this.name = request.name();
        this.arguments = AiAdapterCalls.jsonArguments(request.arguments());
        this.call = new AiToolCall(name).setCallId(id).setArguments(arguments);
    }

    /**
     * Whether a request names a tool. Nothing can be recorded of one that does not.
     *
     * @param request the request, {@code null} for none
     * @return {@code true} when it does
     */
    static boolean isNamed(ToolExecutionRequest request) {
        return request != null && request.name() != null && !request.name().isEmpty();
    }

    /**
     * Finds the call that a tool ran for. Its call ID decides: the newest call that has it, because some servers number the
     * calls of each answer. Without an ID it is the first call with the same name and arguments that has no outcome, else the
     * last one that has, because the tool ran again, else the first with the same name and no outcome: the app can change the
     * arguments before the tool runs.
     *
     * @param asked the calls that models asked for, the oldest first
     * @param own the calls that no model asked for, the oldest first
     * @return the call, {@code null} when none matches
     */
    Tool requestAmong(List<Tool> asked, List<Tool> own) {
        Tool found = null;
        if (id != null) {
            for (Tool tool : asked) {
                found = id.equals(tool.id) ? tool : found;
            }
            for (Tool tool : own) {
                found = id.equals(tool.id) ? tool : found;
            }
            return found;
        }
        Tool sameName = null;
        for (Tool tool : asked) {
            boolean same = name.equals(tool.name) && Objects.equals(arguments, tool.arguments);
            if (same && tool.endedAt == null) {
                return tool;
            }
            found = same ? tool : found;
            sameName = sameName == null && tool.endedAt == null && name.equals(tool.name) ? tool : sameName;
        }
        return found != null ? found : sameName;
    }

    /**
     * Sets the outcome. The last one counts when a tool runs again.
     *
     * @param status the outcome, {@code null} when it is not known
     * @param error its error, {@code null} for none
     */
    void end(AiToolStatus status, String error) {
        call.setStatus(status).setError(error);
        endedAt = TimeUtils.uniqueTimestampMs();
    }

    /**
     * When the tool ended.
     *
     * @return the time in milliseconds, {@code null} while it has no outcome
     */
    Long endedAt() {
        return endedAt;
    }
}
