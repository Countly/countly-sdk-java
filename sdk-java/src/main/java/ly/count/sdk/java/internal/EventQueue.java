package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import javax.annotation.Nonnull;

public class EventQueue {

    static final String DELIMITER = ":::";
    Log L;
    List<EventImpl> eventQueueMemoryCache;

    protected final Object lockEQ = new Object();

    protected EventQueue() {
    }

    protected EventQueue(@Nonnull Log logger, int eventThreshold) {
        L = logger;
        eventQueueMemoryCache = new ArrayList<>(eventThreshold);
    }

    /**
     * Returns the number of events currently stored in the queue.
     */
    protected int eqSize() {
        synchronized (lockEQ) {
            return eventQueueMemoryCache.size();
        }
    }

    protected List<EventImpl> getEQ() {
        synchronized (lockEQ) {
            return new ArrayList<>(eventQueueMemoryCache);
        }
    }

    void addEvent(@Nonnull final EventImpl event) {
        if (event == null) {
            L.w("[EventQueue] Event is null, skipping");
            return;
        }
        synchronized (lockEQ) {
            addUnstored(event);
            writeEventQueueToStorage();
        }
    }

    /**
     * Adds an event that {@link #store()} writes to the storage later, for a caller that adds several at once.
     *
     * @param event the event
     */
    void addUnstored(@Nonnull final EventImpl event) {
        L.d("[EventQueue] Adding event: " + event.key);
        synchronized (lockEQ) {
            eventQueueMemoryCache.add(event);
        }
    }

    /**
     * Writes the queued events to the storage.
     */
    void store() {
        synchronized (lockEQ) {
            writeEventQueueToStorage();
        }
    }

    /**
     * set the new value in event data storage
     */
    void writeEventQueueToStorage() {
        if (eventQueueMemoryCache.isEmpty()) {
            L.d("[EventQueue] No events to write to disk");
            return;
        }

        final String eventQueue = joinEvents(eventQueueMemoryCache);

        L.d("[EventQueue] Setting event data: " + eventQueue);
        SDKCore.instance.sdkStorage.storeEventQueue(eventQueue);
    }

    /**
     * Restores events from disk
     */
    void restoreFromDisk() {
        synchronized (lockEQ) {
            L.d("[EventQueue] Restoring events from disk");
            eventQueueMemoryCache.clear();

            for (String s : getEvents()) {

                final EventImpl event = EventImpl.fromJSON(s, (ev) -> {
                }, L);
                if (event != null) {
                    eventQueueMemoryCache.add(event);
                }
            }
            // order the events from least to most recent
            eventQueueMemoryCache.sort((e1, e2) -> Long.compare(e1.timestamp, e2.timestamp));
        }
    }

    @Nonnull String joinEvents(@Nonnull final Collection<EventImpl> collection) {
        final List<String> strings = new ArrayList<>();
        for (EventImpl e : collection) {
            strings.add(e.toJSON(L));
        }
        return Utils.join(strings, EventQueue.DELIMITER);
    }

    /**
     * Returns an unsorted list of the current stored event JSON strings.
     */
    private synchronized @Nonnull List<String> getEvents() {
        L.d("[EventQueue] Getting events from disk");
        return splitEvents(SDKCore.instance.sdkStorage.readEventQueue());
    }

    /**
     * Splits stored events at the delimiters between them. A delimiter inside a JSON string is a part of that text.
     *
     * @param joinedEvents the stored events, as {@link #joinEvents} writes them
     * @return the JSON of each event, empty when none is stored
     */
    static @Nonnull List<String> splitEvents(@Nonnull final String joinedEvents) {
        final List<String> events = new ArrayList<>();
        boolean insideString = false;
        int start = 0;
        int i = 0;
        while (i < joinedEvents.length()) {
            char c = joinedEvents.charAt(i);
            if (c == '"') {
                insideString = !insideString;
            } else if (insideString && c == '\\') {
                // the character after a backslash never ends the string
                i++;
            } else if (!insideString && joinedEvents.startsWith(DELIMITER, i)) {
                events.add(joinedEvents.substring(start, i));
                i += DELIMITER.length();
                start = i;
                continue;
            }
            i++;
        }
        if (start < joinedEvents.length()) {
            events.add(joinedEvents.substring(start));
        }
        return events;
    }

    /**
     * Takes every event out of the queue, in one step with emptying it, so an event that another thread adds
     * meanwhile is either among them or stays queued.
     *
     * @return the events, empty when none was queued
     */
    @Nonnull List<EventImpl> takeAll() {
        synchronized (lockEQ) {
            List<EventImpl> events = getEQ();
            if (!events.isEmpty()) {
                clear();
            }
            return events;
        }
    }

    public void clear() {
        synchronized (lockEQ) {
            SDKCore.instance.sdkStorage.storeEventQueue("");
            eventQueueMemoryCache.clear();
        }
    }
}
