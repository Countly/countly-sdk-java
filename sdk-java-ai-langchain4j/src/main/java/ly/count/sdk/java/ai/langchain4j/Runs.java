package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiStartedCall;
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

    private static final int MOST_OPEN = 10_000;
    private static final int MOST_HELD = 100;

    private final Object lock = new Object();
    final Map<String, Run> open = new LinkedHashMap<>();
    private final Set<String> sent = new LinkedHashSet<>();

    /**
     * Adds the run of an invocation. When there are too many, the oldest one ends: the library does not tell the end of
     * everything, and the app can hold on to what it never uses.
     *
     * @param run the run
     * @param invocationId the ID object that the library passes along with the invocation. When nothing refers to it any
     * more, the invocation is over, although its end was not told: a stream that the app never starts, for example
     * @return the run of the invocation, which is another one when it was added before
     */
    Run begin(Run run, UUID invocationId) {
        Run known;
        Run oldest = null;
        synchronized (lock) {
            known = open.get(run.start.runId());
            if (known != null && !known.over && (known.ends || !run.ends)) {
                return known;
            }
            // a part of a service can call a model before the service tells its start
            run.count = known == null ? 0 : known.count;
            open.put(run.start.runId(), run);
            if (open.size() > MOST_OPEN) {
                oldest = open.remove(open.keySet().iterator().next());
            }
        }
        if (known != null) {
            known.start.forget(known);
        }
        run.start.keep(run, invocationId);
        if (oldest != null) {
            finish(oldest, null);
        }
        return run;
    }

    /**
     * Adds a model call that started, and counts it.
     *
     * @param call the call
     * @param attributes the attributes that the library keeps for the call until it tells its end. It tells no listener of a
     * call that the app cancels, it only drops them
     */
    void begin(ModelCall call, Object attributes) {
        synchronized (lock) {
            call.interaction.setGenerationIndex(call.run.count++);
            call.run.underWay.add(call);
        }
        call.run.start.keep(call, attributes);
    }

    /**
     * The run of an invocation that is under way. An invocation can go on after the SDK stopped and started again, or after
     * its user changed: then the run has a second part, with the same ID and conversation, and in backend mode the same user.
     *
     * @param invocationId the ID of the invocation, {@code null} for none
     * @return the run, {@code null} when it was not seen before
     */
    Run find(UUID invocationId) {
        Run run;
        synchronized (lock) {
            run = open.get(String.valueOf(invocationId));
        }
        if (run == null || !run.over) {
            return run;
        }
        AiStartedCall start = AiAdapterCalls.start(CountlyLangChain4j.ADAPTER, CountlyLangChain4j.VERSION, run.start.deviceId(), run.start.runId());
        return start == null ? null : begin(new Run(run, start), invocationId);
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
     * Keeps a model call that ended until its run does. It is recorded now when nothing tells the end of the run, or when the
     * run ended before. So is the oldest call of a run that keeps too many.
     *
     * @param call the call
     */
    private void keepOrRecord(ModelCall call) {
        Run run = call.run;
        ModelCall ready = call;
        synchronized (lock) {
            if (isAwaited(run)) {
                run.held.add(call);
                if (run.held.size() <= MOST_HELD) {
                    return;
                }
                ready = run.held.remove(0);
            } else if (run.latencyMs != null) {
                call.endAfterRun(run.latencyMs);
            }
            addSent(ready.tools);
        }
        ready.record();
    }

    /**
     * Whether the end of a run is still to be told, with the lock held.
     *
     * @param run the run
     * @return {@code false} for a call or a tool on its own, too
     */
    private static boolean isAwaited(Run run) {
        return run.ends && !run.over;
    }

    /**
     * Adds the outcome of a tool to the call that asked for it. A tool that no model asked for is recorded under the run. One
     * whose call was sent already is not recorded again, because the server counts every event as a call: that happens when
     * the app approves a tool later, which runs it in another invocation, and to a tool that ends after its run.
     *
     * @param run the run
     * @param tool the tool that ran
     * @param status its outcome
     * @param error its error, {@code null} for none
     */
    void end(Run run, Tool tool, AiToolStatus status, String error) {
        Tool ready = tool;
        synchronized (lock) {
            Tool asked = run.over ? null : requestOf(run, tool);
            if (asked == null && tool.id != null && sent.contains(tool.id)) {
                return;
            }
            (asked != null ? asked : tool).end(status, error);
            if (asked != null) {
                return;
            }
            if (isAwaited(run)) {
                run.unmatched.add(tool);
                if (run.unmatched.size() <= MOST_HELD) {
                    return;
                }
                ready = run.unmatched.remove(0);
            }
        }
        recordTools(run, Collections.singletonList(ready));
    }

    /**
     * Remembers the IDs of the tool calls of a model that are sent now, the last ones only, with the lock held.
     *
     * @param tools the tool calls
     */
    private void addSent(List<Tool> tools) {
        for (Tool tool : tools) {
            if (tool.id != null && sent.add(tool.id) && sent.size() > MOST_OPEN) {
                sent.remove(sent.iterator().next());
            }
        }
    }

    /**
     * Records what waits for the end of an invocation, because it ended. The library does not tell how the model calls of a
     * cancelled invocation end, so they end with it.
     *
     * @param invocationId the ID of the invocation
     * @param cancelled whether the app cancelled it
     */
    void end(UUID invocationId, boolean cancelled) {
        Run run;
        synchronized (lock) {
            run = open.remove(String.valueOf(invocationId));
        }
        if (run == null) {
            return;
        }
        if (cancelled) {
            stopCalls(run, false);
        }
        finish(run, run.ends ? (System.nanoTime() - run.started) / 1_000_000.0 : null);
        run.start.forget(run);
    }

    /**
     * Records what waits for the end of a run now, because the SDK stops, its user changes, or the end is never told.
     *
     * @param run the run
     * @param dropped whether the library gave the invocation up some time ago. Otherwise it can go on
     */
    void stop(Run run, boolean dropped) {
        stopCalls(run, dropped);
        finish(run, null);
        if (dropped) {
            synchronized (lock) {
                open.remove(run.start.runId(), run);
            }
        }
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
     * Records what waited for the end of a run. Nothing waits for it any more after that.
     *
     * @param run the run
     * @param latencyMs how long it took, {@code null} when that is not known
     */
    private void finish(Run run, Double latencyMs) {
        synchronized (lock) {
            if (run.over) {
                return;
            }
            run.over = true;
            run.latencyMs = latencyMs;
            for (ModelCall call : run.held) {
                addSent(call.tools);
            }
        }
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
        List<Tool> asked = new ArrayList<>();
        for (ModelCall call : run.held) {
            asked.addAll(call.tools);
        }
        return ran.requestAmong(asked, run.unmatched);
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
