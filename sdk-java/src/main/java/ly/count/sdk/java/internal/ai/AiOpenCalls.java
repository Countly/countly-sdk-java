package ly.count.sdk.java.internal.ai;

/**
 * Calls that an adapter observes and did not record yet. The SDK has them recorded when they can't be later, see
 * {@link AiStartedCall#keep(AiOpenCalls, Object)}.
 */
public interface AiOpenCalls {

    /**
     * Records the calls with what is known of them so far. The SDK takes no such record when the consent for events was
     * removed, but the calls end here then too: what the adapter observes later needs a new start.
     *
     * @param dropped {@code true} when the app gave up the object it reads the answer from, some time ago, {@code false}
     * when the calls are still under way, but the SDK stops, its user changes or the consent for events was removed
     */
    void finishOpen(boolean dropped);
}
