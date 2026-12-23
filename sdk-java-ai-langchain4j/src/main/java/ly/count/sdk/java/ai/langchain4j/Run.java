package ly.count.sdk.java.ai.langchain4j;

/**
 * What the invocations of a run share: its ID, the count of its model calls, and how long it takes. The lock of {@link Runs}
 * guards it.
 */
final class Run {

    final String id;
    private final long started = System.nanoTime();
    private int count = 0;
    private Double latencyMs = null;

    /**
     * Starts a run.
     *
     * @param id the ID that is sent
     */
    Run(String id) {
        this.id = id;
    }

    /**
     * Counts a model call that starts.
     *
     * @return its index
     */
    int nextIndex() {
        return count++;
    }

    /**
     * Ends the run. What a part of it still does after that belongs to it too.
     */
    void end() {
        latencyMs = latencyMs();
    }

    /**
     * Whether the run ended.
     *
     * @return {@code true} after its end
     */
    boolean isOver() {
        return latencyMs != null;
    }

    /**
     * How long the run took, or takes so far.
     *
     * @return the duration in milliseconds
     */
    double latencyMs() {
        return latencyMs != null ? latencyMs : (System.nanoTime() - started) / 1_000_000.0;
    }
}
