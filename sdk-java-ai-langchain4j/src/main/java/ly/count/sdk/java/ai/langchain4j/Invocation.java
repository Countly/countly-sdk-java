package ly.count.sdk.java.ai.langchain4j;

import java.util.ArrayList;
import java.util.List;
import ly.count.sdk.java.internal.ai.AiOpenCalls;
import ly.count.sdk.java.internal.ai.AiStartedCall;

/**
 * An AI service invocation, or a model call on its own. An AI service that a part of another one calls, like a tool of it,
 * belongs to the run of that one. The user is settled when it starts, on the thread of the app. The lock of {@link Runs}
 * guards the rest.
 */
final class Invocation implements AiOpenCalls {

    final Runs runs;
    final String id;
    final Invocation parent;
    final Run run;
    final AiStartedCall start;
    final String threadId;
    final List<ModelCall> underWay = new ArrayList<>();
    final List<ModelCall> held = new ArrayList<>();
    final List<Tool> unmatched = new ArrayList<>();
    private final boolean ends;
    boolean over = false;

    /**
     * Starts an invocation.
     *
     * @param runs the invocations it is one of
     * @param id its ID, {@code null} for a model call on its own
     * @param parent the invocation that a part of called it, {@code null} for the outermost one
     * @param run its run
     * @param start its start, with its user
     * @param threadId its conversation, {@code null} for none
     * @param ends whether its end will be told, because its start was
     */
    Invocation(Runs runs, String id, Invocation parent, Run run, AiStartedCall start, String threadId, boolean ends) {
        this.runs = runs;
        this.id = id;
        this.parent = parent;
        this.run = run;
        this.start = start;
        this.threadId = threadId;
        this.ends = ends;
    }

    /**
     * Whether another start of the invocation says nothing new.
     *
     * @param ends whether its end will be told after that start
     * @return {@code false} when what was open of it has been ended before, as when the SDK stopped, or when its end is told
     * only now
     */
    boolean covers(boolean ends) {
        return !over && (this.ends || !ends);
    }

    /**
     * Whether the end of the invocation will be told.
     *
     * @return {@code true} when its start was told
     */
    boolean ends() {
        return ends;
    }

    /**
     * Finds the invocation whose end the calls and tools of this one wait for: the outermost one that is under way.
     *
     * @return the invocation, {@code null} when no end will be told
     */
    Invocation awaited() {
        Invocation found = null;
        for (Invocation next = this; next != null; next = next.parent) {
            found = next.ends && !next.over ? next : found;
        }
        return found;
    }

    /**
     * Ends what is open of the invocation: the SDK stops, its user changes, the consent for events is removed, or its end is
     * never told. It is recorded, unless the consent was removed.
     *
     * @param dropped whether nothing refers to the invocation any more, so that its end is never told
     */
    @Override
    public void finishOpen(boolean dropped) {
        runs.stop(this, dropped);
    }
}
