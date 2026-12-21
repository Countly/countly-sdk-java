package ly.count.sdk.java.internal;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;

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
        Countly.instance().halt();
        File folder = Files.createTempDirectory("countly-ai-test").toFile();
        Config config = new Config("https://test.server.com", "COUNTLY_APP_KEY", folder).setCustomDeviceId("ai-test-device")
            .disableSdkBehaviorSettingsUpdates().disableHealthCheck().enableFeatures(Config.Feature.Events).setEventQueueSizeToSend(1000);
        options.accept(config);
        Countly.instance().init(config);
        return folder;
    }

    /**
     * Stops the SDK and removes what it stored.
     */
    public static void stop() {
        Countly.instance().halt();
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
     * The segmentation of the events in the queues of backend mode, by device ID.
     *
     * @return the segmentation of each event, by device ID
     */
    public static Map<String, List<Map<String, Object>>> backendEvents() {
        Map<String, List<Map<String, Object>>> found = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, org.json.JSONArray> queue : SDKCore.instance.module(ModuleBackendMode.class).eventQueues.entrySet()) {
            List<Map<String, Object>> events = new ArrayList<>();
            for (int i = 0; i < queue.getValue().length(); i++) {
                events.add(queue.getValue().getJSONObject(i).getJSONObject("segmentation").toMap());
            }
            found.put(queue.getKey(), events);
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
