package ly.count.sdk.java.ai.langchain4j;

import java.util.ArrayList;
import java.util.List;
import ly.count.sdk.java.internal.ai.AiStartedCall;

/**
 * One AI service invocation, or a model call or a tool on its own: whose it is, and what waits for its end. The user and
 * the run ID are settled when it starts, on the thread of the app.
 */
final class Run {

    final AiStartedCall start;
    final String threadId;
    final long started = System.nanoTime();
    final List<ModelCall> held = new ArrayList<>();
    final List<Tool> unmatched = new ArrayList<>();

    /**
     * Starts a run.
     *
     * @param start its start, with its user and its ID
     * @param threadId its conversation, {@code null} for none
     */
    Run(AiStartedCall start, String threadId) {
        this.start = start;
        this.threadId = threadId;
    }
}
