package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import ly.count.sdk.java.internal.ai.AiStatus;
import ly.count.sdk.java.internal.ai.AiToolRun;
import ly.count.sdk.java.internal.ai.AiToolStatus;

/**
 * The AI service invocations that are under way, and what waits for the end of their runs. The library calls its listeners
 * on any of its threads, so a lock guards all of it. What starts or ends does it as one piece for the SDK, so a stop or a
 * change of the user on another thread finds it open or recorded, and never in between. The SDK takes its own lock for that, so
 * this one is not held when such a piece begins.
 */
final class Runs {

    private static final int MOST_OPEN = 10_000;
    private static final int MOST_HELD = 100;

    private final Object lock = new Object();
    final Map<String, Invocation> open = new LinkedHashMap<>();
    private final Set<String> sent = new LinkedHashSet<>();
    private final Map<String, Integer> sentWithoutId = new LinkedHashMap<>();

    /**
     * Adds an invocation. When there are too many, the oldest one ends: the library does not tell the end of everything, and
     * the app can hold on to what it never uses.
     *
     * @param id the ID object that the library passes along with the invocation. When nothing refers to it any more, the
     * invocation is over, although its end was not told: a stream that the app never starts, for example
     * @param parent the invocation that a part of called this one, {@code null} when none is known
     * @param start its start, with its user and the ID of its run
     * @param threadId its conversation, {@code null} for none
     * @param ends whether its end will be told, because its start was. Nothing waits for an end that is not
     * @return the invocation, or the one that was added for this ID before
     */
    Invocation begin(UUID id, Invocation parent, AiStartedCall start, String threadId, boolean ends) {
        Invocation[] begun = new Invocation[1];
        AiAdapterCalls.inOnePiece(() -> begun[0] = add(id, parent, start, threadId, ends));
        return begun[0];
    }

    /**
     * Does what {@link #begin(UUID, Invocation, AiStartedCall, String, boolean)} does, within a piece.
     *
     * @param id the ID object of the invocation
     * @param parent the invocation that a part of called this one, {@code null} when none is known
     * @param start its start
     * @param threadId its conversation, {@code null} for none
     * @param ends whether its end will be told
     * @return the invocation, or the one that was added for this ID before
     */
    private Invocation add(UUID id, Invocation parent, AiStartedCall start, String threadId, boolean ends) {
        Invocation known;
        Invocation added;
        Invocation oldest = null;
        synchronized (lock) {
            known = open.get(id.toString());
            if (known != null && known.covers(ends)) {
                return known;
            }
            if (parent == null && known != null && known.parent != null) {
                parent = open.getOrDefault(known.parent.id, known.parent);
            }
            // a part of a service can call a model before the service tells its start
            Run run = parent != null ? parent.run : known != null ? known.run : new Run(start.runId());
            added = new Invocation(this, id.toString(), parent, run, start, threadId, ends || known != null && known.ends());
            open.put(added.id, added);
            if (open.size() > MOST_OPEN) {
                oldest = open.remove(open.keySet().iterator().next());
            }
        }
        if (known != null) {
            known.start.forget(known);
        }
        start.keep(added, id);
        if (oldest != null) {
            finish(oldest, false);
        }
        return added;
    }

    /**
     * Adds a model call that starts, and counts it.
     *
     * @param call the call
     * @param id the ID of its invocation, {@code null} for a call on its own
     * @param attributes the attributes that the library keeps for the call until it tells its end. It tells no listener of a
     * call that the app cancels, it only drops them
     */
    void begin(ModelCall call, UUID id, Object attributes) {
        AiAdapterCalls.inOnePiece(() -> {
            call.invocation = current(call.invocation, id);
            synchronized (lock) {
                call.interaction.setGenerationIndex(call.invocation.run.nextIndex());
                call.invocation.underWay.add(call);
            }
            call.invocation.start.keep(call, attributes);
        });
    }

    /**
     * Finds an invocation that is under way. It can go on after the SDK stopped and started again, after its user changed, or
     * after the consent for events was removed and given again: the rest of it has the same run ID and conversation, and in
     * backend mode the same user.
     *
     * @param id the ID of the invocation, {@code null} for none
     * @return the invocation, {@code null} when it was not seen before, or when the rest of it can't be recorded
     */
    Invocation find(UUID id) {
        Invocation found;
        synchronized (lock) {
            found = open.get(String.valueOf(id));
            if (found == null || !found.over) {
                return found;
            }
        }
        AiStartedCall start = AiAdapterCalls.start(CountlyLangChain4j.ADAPTER, CountlyLangChain4j.VERSION, found.start.deviceId(), found.run.id);
        return start == null ? null : begin(id, null, start, found.threadId, false);
    }

    /**
     * The invocation that something starts or ends in now: the rest of it, when another thread stopped the SDK or changed its
     * user since it was found.
     *
     * @param found the invocation that was found
     * @param id its ID, {@code null} for none
     * @return the invocation, the found one when no rest of it can be recorded
     */
    private Invocation current(Invocation found, UUID id) {
        synchronized (lock) {
            if (!found.over) {
                return found;
            }
        }
        Invocation rest = find(id);
        return rest == null ? found : rest;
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
        call.invocation.start.inOnePiece(() -> {
            if (take(call)) {
                call.end(response, status, error);
                keepOrRecord(call);
            }
        });
    }

    /**
     * Ends a model call that gets no answer any more.
     *
     * @param call the call
     * @param dropped whether the library gave it up some time ago
     */
    void stop(ModelCall call, boolean dropped) {
        call.invocation.start.inOnePiece(() -> {
            if (take(call)) {
                call.stop(dropped);
                keepOrRecord(call);
            }
        });
    }

    /**
     * Takes a model call out of those that are under way. Only one of the threads that end it gets it, so it is recorded once.
     *
     * @param call the call
     * @return {@code false} when it ended before
     */
    private boolean take(ModelCall call) {
        synchronized (lock) {
            if (!call.invocation.underWay.remove(call)) {
                return false;
            }
        }
        call.invocation.start.forget(call);
        return true;
    }

    /**
     * Keeps a model call that ended until its run does. It is recorded now when no end will be told. So is the oldest call of
     * a run that keeps too many.
     *
     * @param call the call
     */
    private void keepOrRecord(ModelCall call) {
        ModelCall ready = call;
        synchronized (lock) {
            Invocation awaited = call.invocation.awaited();
            if (awaited != null) {
                awaited.held.add(call);
                if (awaited.held.size() <= MOST_HELD) {
                    return;
                }
                ready = awaited.held.remove(0);
            } else if (call.invocation.run.isOver()) {
                call.setRunLatency(call.invocation.run.latencyMs());
            }
        }
        record(ready);
    }

    /**
     * Adds the outcome of a tool to the call that asked for it. A tool that no model asked for is recorded under the run. One
     * whose call was sent already is not recorded again, because the server counts every event as a call: that happens when
     * the app approves a tool later, which runs it in another invocation, to a tool that ends after its run, and to one that runs
     * while the user changes.
     *
     * @param found the invocation that the tool ran in
     * @param id the ID of the invocation
     * @param request what was asked for, with the name of the tool
     * @param status the outcome, {@code null} when it is not known
     * @param error its error, {@code null} for none
     */
    void end(Invocation found, UUID id, ToolExecutionRequest request, AiToolStatus status, String error) {
        AiAdapterCalls.inOnePiece(() -> {
            Tool tool = new Tool(current(found, id), request);
            Tool ready = tool;
            synchronized (lock) {
                Invocation awaited = tool.invocation.awaited();
                Tool asked = awaited == null ? null : tool.requestAmong(toolsOf(awaited.held), awaited.unmatched);
                if (asked == null && wasSent(tool)) {
                    return;
                }
                (asked != null ? asked : tool).end(status, error);
                if (asked != null) {
                    return;
                }
                if (awaited != null) {
                    awaited.unmatched.add(tool);
                    if (awaited.unmatched.size() <= MOST_HELD) {
                        return;
                    }
                    ready = awaited.unmatched.remove(0);
                }
            }
            recordTool(ready);
        });
    }

    /**
     * Records a model call with its tools, and remembers these, the last ones only. The tools of a call that is not recorded,
     * because the consent for events was removed, count on their own: LangChain4j tells only their end, and one that ends when the
     * consent is back is recorded.
     *
     * @param call the call
     */
    private void record(ModelCall call) {
        if (!call.record()) {
            return;
        }
        synchronized (lock) {
            for (Tool tool : call.tools) {
                if (tool.id != null) {
                    sent.add(tool.key());
                } else if (tool.endedAt() == null) {
                    sentWithoutId.merge(tool.key(), 1, Integer::sum);
                }
            }
            forgetOldest(sent);
            forgetOldest(sentWithoutId.keySet());
        }
    }

    /**
     * Whether the call that asked for a tool was sent already. Without a call ID each request that was sent without an outcome
     * stands for one tool that ends later: the model can ask for the same tool again. The caller holds the lock.
     *
     * @param tool the tool, which ended
     * @return {@code true} when it was
     */
    private boolean wasSent(Tool tool) {
        if (tool.id != null) {
            return sent.contains(tool.key());
        }
        Integer left = sentWithoutId.remove(tool.key());
        if (left != null && left > 1) {
            sentWithoutId.put(tool.key(), left - 1);
        }
        return left != null;
    }

    /**
     * Removes the oldest keys when there are too many. The caller holds the lock.
     *
     * @param keys the keys, the oldest first
     */
    private static void forgetOldest(Set<String> keys) {
        Iterator<String> oldest = keys.iterator();
        for (int over = keys.size() - MOST_OPEN; over > 0; over--) {
            oldest.next();
            oldest.remove();
        }
    }

    /**
     * Ends an invocation, and with the outermost one its run: what waited for that is recorded. The library does not tell how
     * the model calls of a cancelled invocation end, so they end with it.
     *
     * @param id the ID of the invocation
     * @param cancelled whether the app cancelled it
     */
    void end(UUID id, boolean cancelled) {
        Invocation ended;
        synchronized (lock) {
            ended = open.remove(String.valueOf(id));
        }
        if (ended == null) {
            return;
        }
        if (cancelled) {
            stopCalls(ended, false);
        }
        finish(ended, true);
    }

    /**
     * Ends what is open of an invocation now, because the SDK stops, its user changes, the consent for events is removed, or
     * its end is never told. It is recorded, unless the consent was removed.
     *
     * @param invocation the invocation
     * @param dropped whether the library gave it up some time ago. Otherwise it can go on
     */
    void stop(Invocation invocation, boolean dropped) {
        stopCalls(invocation, dropped);
        if (dropped) {
            synchronized (lock) {
                open.remove(invocation.id, invocation);
            }
        }
        finish(invocation, false);
    }

    /**
     * Ends the model calls of an invocation that are under way.
     *
     * @param invocation the invocation
     * @param dropped whether the library gave them up some time ago
     */
    private void stopCalls(Invocation invocation, boolean dropped) {
        List<ModelCall> calls;
        synchronized (lock) {
            calls = new ArrayList<>(invocation.underWay);
        }
        for (ModelCall call : calls) {
            stop(call, dropped);
        }
    }

    /**
     * Records what waited for the end of an invocation. Nothing waits for it any more after that.
     *
     * @param invocation the invocation
     * @param told whether the library told its end, so that the duration of its run is known, or how long the run takes so far
     */
    private void finish(Invocation invocation, boolean told) {
        invocation.start.inOnePiece(() -> {
            invocation.start.forget(invocation);
            List<ModelCall> calls;
            List<Tool> tools;
            synchronized (lock) {
                invocation.over = true;
                if (told && invocation.parent == null) {
                    invocation.run.end();
                }
                calls = new ArrayList<>(invocation.held);
                tools = new ArrayList<>(invocation.unmatched);
                invocation.held.clear();
                invocation.unmatched.clear();
                if (told) {
                    calls.forEach(call -> call.setRunLatency(invocation.run.latencyMs()));
                }
            }
            calls.forEach(this::record);
            tools.forEach(Runs::recordTool);
        });
    }

    /**
     * The tool calls that models asked for.
     *
     * @param calls the calls of the models
     * @return the tool calls, in the same order
     */
    private static List<Tool> toolsOf(List<ModelCall> calls) {
        List<Tool> tools = new ArrayList<>();
        for (ModelCall call : calls) {
            tools.addAll(call.tools);
        }
        return tools;
    }

    /**
     * Records a tool that no model asked for under its run.
     *
     * @param tool the tool, which ended
     */
    private static void recordTool(Tool tool) {
        Invocation invocation = tool.invocation;
        CountlyLangChain4j.guard(() -> invocation.start.recordToolCalls(new AiToolRun(invocation.run.id, Collections.singletonList(tool.call))
            .setThreadId(invocation.threadId).setTraceId(invocation.run.id).setEndedAt(tool.endedAt())));
    }
}
