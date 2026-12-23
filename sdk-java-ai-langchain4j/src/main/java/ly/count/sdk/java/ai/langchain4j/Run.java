package ly.count.sdk.java.ai.langchain4j;

import java.util.ArrayList;
import java.util.List;
import ly.count.sdk.java.internal.ai.AiOpenCalls;
import ly.count.sdk.java.internal.ai.AiStartedCall;

/**
 * One AI service invocation, or a model call or a tool on its own: whose it is, and what waits for its end. The user and
 * the run ID are settled when it starts, on the thread of the app.
 */
final class Run implements AiOpenCalls {

    final Runs runs;
    final AiStartedCall start;
    final String threadId;
    final boolean ends;
    final long started;
    final List<ModelCall> underWay = new ArrayList<>();
    final List<ModelCall> held = new ArrayList<>();
    final List<Tool> unmatched = new ArrayList<>();
    int count = 0;
    boolean over = false;
    Double latencyMs = null;

    /**
     * Starts a run.
     *
     * @param runs the runs it is one of
     * @param start its start, with its user and its ID
     * @param threadId its conversation, {@code null} for none
     * @param ends whether its end will be told, because its start was. Nothing waits for an end that is not
     */
    Run(Runs runs, AiStartedCall start, String threadId, boolean ends) {
        this(runs, start, threadId, ends, System.nanoTime());
    }

    /**
     * Goes on with a run whose first part is recorded, because the SDK stopped or its user changed.
     *
     * @param first the first part
     * @param start the start of the second part
     */
    Run(Run first, AiStartedCall start) {
        this(first.runs, start, first.threadId, first.ends, first.started);
    }

    /**
     * Sets what does not change.
     *
     * @param runs the runs it is one of
     * @param start its start
     * @param threadId its conversation, {@code null} for none
     * @param ends whether its end will be told
     * @param started when it started, in nanoseconds
     */
    private Run(Runs runs, AiStartedCall start, String threadId, boolean ends, long started) {
        this.runs = runs;
        this.start = start;
        this.threadId = threadId;
        this.ends = ends;
        this.started = started;
    }

    /**
     * Records what waits for the end of the run, and its model calls that are under way.
     *
     * @param dropped whether nothing refers to the invocation any more, so that its end is never told
     */
    @Override
    public void finishOpen(boolean dropped) {
        runs.stop(this, dropped);
    }
}
