package ly.count.sdk.java.internal;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.internal.ai.ModuleAi;
import org.json.JSONArray;

/**
 * What the AI tests in {@code ly.count.sdk.java.internal.ai} read and set inside the SDK: the stored events and
 * requests, the queues of backend mode, log codes and SDK behavior settings.
 */
public final class AiTestAccess {

    public static final String DEVICE_ID = TestUtils.DEVICE_ID;
    public static final String SDK_VERSION = TestUtils.SDK_VERSION;
    public static final String SERVER_URL = TestUtils.SERVER_URL;
    public static final String SERVER_APP_KEY = TestUtils.SERVER_APP_KEY;

    private AiTestAccess() {
    }

    /**
     * One stored event, as the tests read it.
     */
    public static final class Event {
        public final String key;
        public final Map<String, Object> segmentation;
        public final int count;
        public final Double sum;
        public final String id;
        public final String peid;
        public final long timestamp;
        public final int hour;
        public final int dow;

        /**
         * Copies a stored event.
         *
         * @param event the event
         */
        Event(EventImpl event) {
            key = event.key;
            segmentation = event.segmentation;
            count = event.count;
            sum = event.sum;
            id = event.id;
            peid = event.peid;
            timestamp = event.timestamp;
            hour = event.hour;
            dow = event.dow;
        }
    }

    /**
     * Removes the stored state of earlier tests.
     */
    public static void cleanState() {
        TestUtils.createCleanTestState();
    }

    /**
     * The base configuration of the tests.
     *
     * @return the configuration
     */
    public static Config baseConfig() {
        return TestUtils.getBaseConfig();
    }

    /**
     * The base configuration with the events feature and an event queue threshold.
     *
     * @param threshold the event queue threshold
     * @return the configuration
     */
    public static Config eventsConfig(int threshold) {
        return TestUtils.getConfigEvents(threshold);
    }

    /**
     * The storage folder of the tests, created when no test made it before.
     *
     * @return the folder
     */
    public static File storage() {
        File folder = TestUtils.getTestSDirectory();
        TestUtils.checkSdkStorageRootDirectoryExist(folder);
        return folder;
    }

    /**
     * The events of the stored event queue, in order.
     *
     * @return the events
     */
    public static List<Event> storedEvents() {
        List<Event> events = new ArrayList<>();
        for (EventImpl event : TestUtils.getCurrentEQ()) {
            events.add(new Event(event));
        }
        return events;
    }

    /**
     * The keys of the stored event queue, in order.
     *
     * @return the keys
     */
    public static List<String> storedKeys() {
        return TestUtils.keysInEQ();
    }

    /**
     * The stored requests, in order.
     *
     * @return the parameters of each request
     */
    public static Map<String, String>[] storedRequests() {
        return TestUtils.getCurrentRQ();
    }

    /**
     * Moves the queued events into a request.
     */
    public static void sendEvents() {
        SDKCore.instance.module(ModuleEvents.class).checkEventQueueToSend(true);
    }

    /**
     * Waits until a thread is done or can not go on without this one. A thread that the machine is slow to run is waited for.
     *
     * @param thread the thread, which was started
     */
    public static void waitUntilDoneOrStuck(Thread thread) {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long giveUpAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        ThreadInfo before = null;
        while (System.nanoTime() < giveUpAt) {
            ThreadInfo now = threads.getThreadInfo(thread.getId());
            if (now == null) {
                return;
            }
            boolean stands = now.getThreadState() == Thread.State.BLOCKED || now.getThreadState() == Thread.State.WAITING;
            if (stands && before != null && before.getThreadState() == now.getThreadState() && before.getBlockedCount() == now.getBlockedCount()
                && before.getWaitedCount() == now.getWaitedCount()) {
                return;
            }
            before = now;
            try {
                thread.join(200);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * Has the AI module do what it does when the timer of the SDK ticks.
     */
    public static void tick() {
        ModuleBase module = SDKCore.instance.module(ModuleAi.class);
        module.onTimer();
    }

    /**
     * How often a log code was recorded since the SDK started.
     *
     * @param code the log code
     * @return the count
     */
    public static int logCode(String code) {
        return SDKCore.instance.healthCheckCounter.snapshot().getJSONObject("lc").optInt(code, 0);
    }

    /**
     * Empties the request queue of backend mode.
     */
    public static void clearBackendRequests() {
        SDKCore.instance.requestQueueMemory.clear();
    }

    /**
     * The keys of the events in the queues of backend mode, by device ID.
     *
     * @return the keys in their order, by device ID
     */
    public static Map<String, List<String>> backendEventKeys() {
        Map<String, List<String>> found = new LinkedHashMap<>();
        for (Map.Entry<String, JSONArray> queue : SDKCore.instance.module(ModuleBackendMode.class).eventQueues.entrySet()) {
            List<String> keys = new ArrayList<>();
            for (int i = 0; i < queue.getValue().length(); i++) {
                keys.add(queue.getValue().getJSONObject(i).getString("key"));
            }
            found.put(queue.getKey(), keys);
        }
        return found;
    }

    /**
     * Moves the queued events of backend mode into requests and returns the first request.
     *
     * @return its "device_id", "t" and "events" parameters, empty when there is no request
     */
    public static Map<String, String> sendBackendEventsAndReadRequest() {
        SDKCore.instance.module(ModuleBackendMode.class).addEventsToRequestQ();
        Request request = SDKCore.instance.requestQueueMemory.peek();
        if (request == null) {
            return Collections.emptyMap();
        }
        Map<String, String> params = new LinkedHashMap<>();
        for (String name : new String[] { "device_id", "t", "events" }) {
            params.put(name, request.params.get(name));
        }
        return params;
    }

    /**
     * Turns the tracking switch off in the settings the running SDK reads, which backend mode never takes from a
     * server.
     */
    public static void turnTrackingOff() {
        ConfigurationProvider settings = SDKCore.instance.config.getConfigurationProvider();
        SDKCore.instance.config.configProvider = (ConfigurationProvider) Proxy.newProxyInstance(Thread.currentThread().getContextClassLoader(),
            new Class<?>[] { ConfigurationProvider.class }, (proxy, method, args) -> "getTrackingEnabled".equals(method.getName()) ? Boolean.FALSE : method.invoke(settings, args));
    }

    /**
     * SDK behavior settings with custom events off and an event filter that drops one key.
     *
     * @param droppedKey the key the filter drops
     * @return the settings
     */
    public static String customEventsOffAndFiltered(String droppedKey) {
        return new ServerConfigBuilder().customEventTracking(false).eventFilterList(ServerConfigBuilder.names(droppedKey), false).build();
    }

    /**
     * SDK behavior settings with custom events off.
     *
     * @return the settings
     */
    public static String customEventsOff() {
        return new ServerConfigBuilder().customEventTracking(false).build();
    }

    /**
     * SDK behavior settings with tracking off.
     *
     * @return the settings
     */
    public static String trackingOff() {
        return new ServerConfigBuilder().tracking(false).build();
    }

    /**
     * SDK behavior settings with the value size, segmentation entry and key length limits.
     *
     * @param valueSize the value size limit
     * @param segmentationValues the segmentation entry limit
     * @param keyLength the key length limit
     * @return the settings
     */
    public static String limits(int valueSize, int segmentationValues, int keyLength) {
        return new ServerConfigBuilder().valueSizeLimit(valueSize).segmentationValuesLimit(segmentationValues).keyLengthLimit(keyLength).build();
    }

    /**
     * The hour and day of week the SDK records for a time.
     *
     * @param timestamp the time in milliseconds
     * @return the hour and the day of week
     */
    public static int[] hourAndDow(long timestamp) {
        TimeUtils.Instant instant = TimeUtils.getCurrentInstant(timestamp);
        return new int[] { instant.hour, instant.dow };
    }
}
