package ly.count.sdk.java.internal.ai;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * The calls of the adapters that are not recorded yet, the oldest first. The object that the app reads an answer from is
 * referred to weakly, so the list knows when the app dropped it and never keeps its connection open.
 */
final class AiOpenCallList {

    private final Map<AiOpenCalls, Answer> open = new LinkedHashMap<>();
    private final ReferenceQueue<Object> dropped = new ReferenceQueue<>();

    /**
     * Adds calls, or replaces the object that the app reads their answer from.
     *
     * @param calls the calls
     * @param readByApp the object, {@code null} for none
     */
    synchronized void keep(@Nonnull AiOpenCalls calls, @Nullable Object readByApp) {
        open.put(calls, readByApp == null ? null : new Answer(readByApp, dropped, calls));
    }

    /**
     * Removes calls.
     *
     * @param calls the calls
     */
    synchronized void forget(@Nonnull AiOpenCalls calls) {
        open.remove(calls);
    }

    /**
     * Takes calls whose answer the app dropped out of the list.
     *
     * @return the calls, {@code null} when there are none
     */
    @Nullable
    synchronized AiOpenCalls takeDropped() {
        for (Reference<?> answer = dropped.poll(); answer != null; answer = dropped.poll()) {
            AiOpenCalls calls = ((Answer) answer).calls;
            if (open.get(calls) == answer) {
                open.remove(calls);
                return calls;
            }
        }
        return null;
    }

    /**
     * Takes the oldest calls out of the list.
     *
     * @return the calls, {@code null} when there are none
     */
    @Nullable
    synchronized AiOpenCalls takeOldest() {
        Iterator<AiOpenCalls> calls = open.keySet().iterator();
        if (!calls.hasNext()) {
            return null;
        }
        AiOpenCalls oldest = calls.next();
        calls.remove();
        return oldest;
    }

    /**
     * How many calls are in the list.
     *
     * @return the count
     */
    synchronized int size() {
        return open.size();
    }

    /**
     * The object that the app reads an answer from, for as long as the app has it.
     */
    private static final class Answer extends WeakReference<Object> {
        final AiOpenCalls calls;

        /**
         * Refers to the object.
         *
         * @param readByApp the object
         * @param dropped where this reference goes when the app dropped the object
         * @param calls the calls that wait for the answer
         */
        Answer(@Nonnull Object readByApp, @Nonnull ReferenceQueue<Object> dropped, @Nonnull AiOpenCalls calls) {
            super(readByApp, dropped);
            this.calls = calls;
        }
    }
}
