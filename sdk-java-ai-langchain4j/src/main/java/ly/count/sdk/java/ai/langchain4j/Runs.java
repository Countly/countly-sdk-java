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
     * @param invocationId the ID object that the library passes along with the invocation. When nothing refers to it any
     * more, the invocation is over, although its end was not told: a stream that the app never starts, for example
     */
    void begin(Run run, Object invocationId) {
        synchronized (lock) {
            open.put(run.start.runId(), run);
        }
        run.start.keep(run, invocationId);
    }

    /**
     * Adds a model call that started.
     *
     * @param call the call
     * @param attributes the attributes that the library keeps for the call until it tells its end. It tells no listener of a
     * call that the app cancels, it only drops them
     */
    void begin(ModelCall call, Object attributes) {
        synchronized (lock) {
            call.run.underWay.add(call);
        }
        call.run.start.keep(call, attributes);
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
        if (take(call)) {
            call.end(response, status, error);
            keepOrRecord(call);
        }
    }

    /**
     * Ends a model call that gets no answer any more.
     *
     * @param call the call
     * @param dropped whether the library gave it up some time ago
     */
    void stop(ModelCall call, boolean dropped) {
        if (take(call)) {
            call.stop(dropped);
            keepOrRecord(call);
        }
    }

    /**
     * Takes a model call out of those that are under way. Only one of the threads that end it gets it, so it is recorded once.
     *
     * @param call the call
     * @return {@code false} when it ended before
     */
    private boolean take(ModelCall call) {
        synchronized (lock) {
            if (!call.run.underWay.remove(call)) {
                return false;
            }
        }
        call.run.start.forget(call);
        return true;
    }

    /**
     * Keeps a model call that ended until its run does, or records it when it has none.
     *
     * @param call the call
     */
    private void keepOrRecord(ModelCall call) {
        synchronized (lock) {
            if (isOpen(call.run)) {
                call.interaction.setGenerationIndex(call.run.held.size());
                call.run.held.add(call);
                return;
            }
        }
        call.record();
    }

    /**
     * Whether the end of a run is still to be told, with the lock held.
     *
     * @param run the run
     * @return {@code false} for a call or a tool on its own, too
     */
    private boolean isOpen(Run run) {
        return open.get(run.start.runId()) == run;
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
            if (isOpen(run)) {
                run.unmatched.add(tool);
                return;
            }
        }
        recordTools(run, Collections.singletonList(tool));
    }

    /**
     * Records what waits for the end of an invocation, because it ended. The library does not tell how the model calls of a
     * cancelled invocation end, so they end with it.
     *
     * @param invocationId the ID of the invocation
     * @param cancelled whether the app cancelled it
     */
    void end(String invocationId, boolean cancelled) {
        Run run = find(invocationId);
        if (run == null) {
            return;
        }
        if (cancelled) {
            stopCalls(run, false);
        }
        finish(run, (System.nanoTime() - run.started) / 1_000_000.0);
    }

    /**
     * Records what waits for the end of a run that is never told.
     *
     * @param run the run
     * @param dropped whether the library gave the invocation up some time ago
     */
    void stop(Run run, boolean dropped) {
        stopCalls(run, dropped);
        finish(run, null);
    }

    /**
     * Ends the model calls of a run that are under way.
     *
     * @param run the run
     * @param dropped whether the library gave them up some time ago
     */
    private void stopCalls(Run run, boolean dropped) {
        List<ModelCall> calls;
        synchronized (lock) {
            calls = new ArrayList<>(run.underWay);
        }
        for (ModelCall call : calls) {
            stop(call, dropped);
        }
    }

    /**
     * Takes a run out of the open ones, and records what waited for its end.
     *
     * @param run the run
     * @param latencyMs how long it took, {@code null} when that is not known
     */
    private void finish(Run run, Double latencyMs) {
        synchronized (lock) {
            if (!open.remove(run.start.runId(), run)) {
                return;
            }
        }
        run.start.forget(run);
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
