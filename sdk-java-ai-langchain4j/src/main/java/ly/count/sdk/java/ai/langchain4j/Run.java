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

    final AiStartedCall start;
    final String threadId;
    final long started = System.nanoTime();
    final List<ModelCall> underWay = new ArrayList<>();
    final List<ModelCall> held = new ArrayList<>();
    final List<Tool> unmatched = new ArrayList<>();
    final Runs runs;

    /**
     * Starts a run.
     *
     * @param runs the runs it is one of
     * @param start its start, with its user and its ID
     * @param threadId its conversation, {@code null} for none
     */
    Run(Runs runs, AiStartedCall start, String threadId) {
        this.runs = runs;
        this.start = start;
        this.threadId = threadId;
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
