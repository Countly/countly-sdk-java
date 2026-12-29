package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiToolCall;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * The events of backend mode wait in memory, a queue for each device ID, until they are moved into requests. The threads
 * of a server record and move them at the same time.
 */
@RunWith(JUnit4.class)
public class BackendModeQueueTests {

    @Before
    public void beforeTest() {
        TestUtils.createCleanTestState();
    }

    @After
    public void stop() {
        Countly.instance().halt();
    }

    /**
     * No line of the log quotes the segmentation of an event or a view.
     */
    @Test
    public void theLog_quotesNoSegmentation() {
        List<String> lines = new ArrayList<>();
        Countly.instance().init(TestUtils.getBaseConfig().enableBackendMode().setLogListener((message, level) -> lines.add(message)));
        Map<String, Object> segmentation = Collections.singletonMap("mail", "secret");

        Countly.instance().backendMode().recordEvent("user-1", "signup", 1, null, null, segmentation, null);
        Countly.instance().backendMode().recordView("user-1", "welcome", segmentation, null);

        Assert.assertTrue(lines.stream().anyMatch(line -> line.contains("signup") && line.contains("segmentation entries = 1")));
        Assert.assertTrue(lines.stream().noneMatch(line -> line.contains("secret")));
    }

    /**
     * An event recorded on another thread while the events of its device are moved into a request is not lost, whether
     * the timer moves them, a full queue or the end of a session.
     */
    @Test(timeout = 30_000)
    public void anEventRecordedWhileItsQueueIsMoved_isKept() throws InterruptedException {
        List<Runnable> moves = Arrays.asList(
            () -> SDKCore.instance.module(ModuleBackendMode.class).onTimer(),
            () -> Countly.instance().backendMode().recordEvent("user-1", "last of a full queue", 1, null, null, null, null),
            () -> Countly.instance().backendMode().sessionEnd("user-1", 5, null));
        for (int i = 0; i < moves.size(); i++) {
            Countly.instance().halt();
            Thread late = new Thread(() -> Countly.instance().backendMode().recordEvent("user-1", "late", 1, null, null, null, null));
            Config config = TestUtils.getBaseConfig().enableBackendMode().setEventQueueSizeToSend(i == 1 ? 2 : 1000);
            config.setLogListener((message, level) -> {
                if (message.contains("[BackendMode] addRequestToRequestQ") && late.getState() == Thread.State.NEW) {
                    late.start();
                    // it either finishes here or waits for the queue to be moved
                    while (late.isAlive() && late.getState() != Thread.State.BLOCKED) {
                        Thread.yield();
                    }
                }
            });
            Countly.instance().init(config);
            Countly.instance().backendMode().recordEvent("user-1", "early", 1, null, null, null, null);

            moves.get(i).run();
            late.join();
            SDKCore.instance.module(ModuleBackendMode.class).addEventsToRequestQ();

            List<String> expected = i == 1 ? Arrays.asList("early", "last of a full queue", "late") : Arrays.asList("early", "late");
            Assert.assertEquals(Collections.singletonMap("user-1", expected), keysInRequests());
            Assert.assertEquals(0, SDKCore.instance.module(ModuleBackendMode.class).eventQSize);
        }
    }

    /**
     * The events of one model call leave in one request, also when the queue is full before the last of them.
     */
    @Test
    public void theEventsOfOneModelCall_leaveTogether() {
        Config config = TestUtils.getBaseConfig().enableBackendMode().setEventQueueSizeToSend(2);
        config.ai.setObservabilityLevel(1);
        Countly.instance().init(config);

        Countly.instance().ai().recordInteraction(new AiInteraction().setDeviceId("user-1").setTools(Arrays.asList(new AiToolCall("first"), new AiToolCall("second"))));

        Assert.assertEquals(Collections.singletonMap("user-1", Arrays.asList("[CLY]_llm_interaction", "[CLY]_llm_tool_used", "[CLY]_llm_tool_used")), keysInRequests());
        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Assert.assertEquals(0, SDKCore.instance.module(ModuleBackendMode.class).eventQSize);
    }

    /**
     * The keys of the events in the queued requests.
     *
     * @return the keys by device ID, in the order of the requests
     */
    private static Map<String, List<String>> keysInRequests() {
        Map<String, List<String>> keys = new LinkedHashMap<>();
        for (Request request : SDKCore.instance.requestQueueMemory) {
            String events = request.params.get("events");
            if (events != null) {
                for (Object event : new JSONArray(events)) {
                    keys.computeIfAbsent(request.params.get("device_id"), id -> new ArrayList<>()).add(((JSONObject) event).getString("key"));
                }
            }
        }
        return keys;
    }
}
