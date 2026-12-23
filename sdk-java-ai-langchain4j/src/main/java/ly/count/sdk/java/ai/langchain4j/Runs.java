package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.internal.ai.AiStatus;
import ly.count.sdk.java.internal.ai.AiToolCall;
import ly.count.sdk.java.internal.ai.AiToolRun;
import ly.count.sdk.java.internal.ai.AiToolStatus;

/**
 * The AI service invocations that are under way, and what waits for their end. The library calls its listeners on any of its
 * threads, so a lock guards all of it. The lock is never held while something is recorded: the prompt callback of the app
 * runs then.
 */
final class Runs {

    private final Object lock = new Object();
    final Map<String, Run> open = new HashMap<>();

    /**
     * Adds an invocation that started.
     *
     * @param run its run
     */
    void begin(Run run) {
        synchronized (lock) {
            open.put(run.start.runId(), run);
        }
    }

    /**
     * The run of an invocation that is under way.
     *
     * @param invocationId the ID of the invocation, {@code null} for none
     * @return the run, {@code null} when its start was not seen
     */
    Run find(String invocationId) {
        synchronized (lock) {
            return open.get(invocationId);
        }
    }

    /**
     * Ends a model call: keeps it until its run ends, or records it when it has none.
     *
     * @param call the call
     * @param response the answer, {@code null} for a failed call
     * @param status the outcome
     * @param error the error message, {@code null} for none
     */
    void end(ModelCall call, ChatResponse response, AiStatus status, String error) {
        call.end(response, status, error);
        synchronized (lock) {
            if (open.get(call.run.start.runId()) == call.run) {
                call.interaction.setGenerationIndex(call.run.held.size());
                call.run.held.add(call);
                return;
            }
        }
        call.record();
    }

    /**
     * Adds the outcome of a tool to the model call that asked for it: by its call ID, else the first call of its name
     * without an outcome. A tool that no model asked for is recorded under the run.
     *
     * @param run the run
     * @param tool the tool that ran
     * @param status its outcome
     * @param error its error, {@code null} for none
     */
    void end(Run run, Tool tool, AiToolStatus status, String error) {
        synchronized (lock) {
            Tool asked = requestOf(run, tool);
            (asked != null ? asked : tool).end(status, error);
            if (asked != null) {
                return;
            }
            if (open.get(run.start.runId()) == run) {
                run.unmatched.add(tool);
                return;
            }
        }
        recordTools(run, Collections.singletonList(tool));
    }

    /**
     * Records what waits for the end of an invocation, because it ended.
     *
     * @param invocationId the ID of the invocation
     */
    void end(String invocationId) {
        Run run;
        synchronized (lock) {
            run = open.remove(invocationId);
        }
        if (run == null) {
            return;
        }
        double latencyMs = (System.nanoTime() - run.started) / 1_000_000.0;
        for (ModelCall call : run.held) {
            call.interaction.setRunLatencyMs(latencyMs);
            call.record();
        }
        if (!run.unmatched.isEmpty()) {
            recordTools(run, run.unmatched);
        }
    }

    /**
     * Finds the tool call of a model that a tool ran for, with the lock held.
     *
     * @param run the run
     * @param ran the tool that ran
     * @return the call, {@code null} when no kept one matches
     */
    private static Tool requestOf(Run run, Tool ran) {
        for (boolean byId : new boolean[] { true, false }) {
            for (ModelCall call : run.held) {
                for (Tool tool : call.tools) {
                    if (tool.waitsFor(ran, byId)) {
                        return tool;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Records tools that no model asked for under their run.
     *
     * @param run the run
     * @param tools the tools
     */
    private static void recordTools(Run run, List<Tool> tools) {
        List<AiToolCall> calls = new ArrayList<>();
        for (Tool tool : tools) {
            calls.add(tool.call);
        }
        run.start.recordToolCalls(new AiToolRun(run.start.runId(), calls).setThreadId(run.threadId).setTraceId(run.start.runId()));
    }
}
