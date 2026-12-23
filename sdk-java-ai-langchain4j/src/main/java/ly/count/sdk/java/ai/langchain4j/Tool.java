package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiToolCall;
import ly.count.sdk.java.internal.ai.AiToolStatus;

/**
 * A tool call that a model asked for, or one that ran without a known request.
 */
final class Tool {

    final AiToolCall call;
    private final String id;
    private final String name;
    private boolean ended = false;

    /**
     * Reads the request of a model.
     *
     * @param request the request, which has a name
     */
    Tool(ToolExecutionRequest request) {
        this.id = request.id();
        this.name = request.name();
        this.call = new AiToolCall(name).setCallId(id).setArguments(AiAdapterCalls.jsonArguments(request.arguments()));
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
     * Whether a tool that ran can be this one, by its call ID or by its name.
     *
     * @param ran the tool that ran
     * @param byId whether to compare the call IDs
     * @return {@code true} when this one has no outcome yet and matches
     */
    boolean waitsFor(Tool ran, boolean byId) {
        return !ended && (byId ? ran.id != null && ran.id.equals(id) : ran.name.equals(name));
    }

    /**
     * Sets the outcome.
     *
     * @param status the outcome
     * @param error its error, {@code null} for none
     */
    void end(AiToolStatus status, String error) {
        call.setStatus(status).setError(error);
        ended = true;
    }
}
