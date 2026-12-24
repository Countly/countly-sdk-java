package ly.count.sdk.java.internal;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.ai.ModuleAi;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Starts the Countly SDK for an adapter test in a storage folder of its own, and reads the AI events it queued.
 */
public final class AiTestSdk {

    private AiTestSdk() {
    }

    /**
     * Starts the SDK with the events feature, a queue that holds every event of a test, and the given AI options.
     *
     * @param options changes to the configuration
     * @return the storage folder
     * @throws IOException when the folder cannot be created
     */
    public static File start(Consumer<Config> options) throws IOException {
        File folder = Files.createTempDirectory("countly-ai-test").toFile();
        start(folder, options);
        return folder;
    }

    /**
     * Starts the SDK like {@link #start(Consumer)}, in a folder that can hold what an earlier start stored.
     *
     * @param folder the storage folder
     * @param options changes to the configuration
     */
    public static void start(File folder, Consumer<Config> options) {
        Countly.instance().halt();
        Config config = new Config("https://test.server.com", "COUNTLY_APP_KEY", folder).setCustomDeviceId("ai-test-device")
            .disableSdkBehaviorSettingsUpdates().disableHealthCheck().enableFeatures(Config.Feature.Events).setEventQueueSizeToSend(1000);
        options.accept(config);
        Countly.instance().init(config);
    }

    /**
     * Stops the SDK and removes what it stored.
     */
    public static void stop() {
        Countly.instance().halt();
    }

    /**
     * Runs what the AI module does with each tick of the SDK timer.
     */
    public static void tick() {
        ModuleBase module = SDKCore.instance.module(ModuleAi.class);
        module.onTimer();
    }

    /**
     * The keys of the queued events, in order.
     *
     * @return the keys
     */
    public static List<String> keys() {
        List<String> keys = new ArrayList<>();
        for (EventImpl event : queue()) {
            keys.add(event.key);
        }
        return keys;
    }

    /**
     * The segmentation of the queued events with a key, in order.
     *
     * @param key the event key
     * @return the segmentation of each
     */
    public static List<Map<String, Object>> events(String key) {
        List<Map<String, Object>> found = new ArrayList<>();
        for (EventImpl event : queue()) {
            if (key.equals(event.key)) {
                found.add(event.segmentation);
            }
        }
        return found;
    }

    /**
     * The time of the queued events with a key, in order.
     *
     * @param key the event key
     * @return the time of each, in milliseconds
     */
    public static List<Long> times(String key) {
        List<Long> found = new ArrayList<>();
        for (EventImpl event : queue()) {
            if (key.equals(event.key)) {
                found.add(event.timestamp);
            }
        }
        return found;
    }

    /**
     * The segmentation of the events in the queues of backend mode, by device ID.
     *
     * @return the segmentation of each event, by device ID
     */
    public static Map<String, List<Map<String, Object>>> backendEvents() {
        return backendEvents(null);
    }

    /**
     * The segmentation of the events with a key in the queues of backend mode, by device ID.
     *
     * @param key the event key, {@code null} for every event
     * @return the segmentation of each event, by device ID
     */
    public static Map<String, List<Map<String, Object>>> backendEvents(String key) {
        Map<String, List<Map<String, Object>>> found = new LinkedHashMap<>();
        for (Map.Entry<String, JSONArray> queue : SDKCore.instance.module(ModuleBackendMode.class).eventQueues.entrySet()) {
            for (int i = 0; i < queue.getValue().length(); i++) {
                JSONObject event = queue.getValue().getJSONObject(i);
                if (key == null || key.equals(event.getString("key"))) {
                    found.computeIfAbsent(queue.getKey(), device -> new ArrayList<>()).add(event.getJSONObject("segmentation").toMap());
                }
            }
        }
        return found;
    }

    /**
     * The queued events.
     *
     * @return the events, empty while the SDK does not run
     */
    private static List<EventImpl> queue() {
        SDKCore core = SDKCore.instance;
        ModuleEvents events = core == null ? null : core.module(ModuleEvents.class);
        return events == null ? Collections.emptyList() : events.eventQueue.getEQ();
    }
}
