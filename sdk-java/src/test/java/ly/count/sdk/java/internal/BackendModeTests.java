package ly.count.sdk.java.internal;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class BackendModeTests {
    private ModuleBackendMode moduleBackendMode;

    @BeforeClass
    public static void init() {
        Config cc = new Config("https://try.count.ly", "COUNTLY_APP_KEY");

        cc.setEventQueueSizeToSend(4).enableBackendMode();

        // System specific folder structure
        File sdkStorageRootDirectory = TestUtils.getTestSDirectory();
        TestUtils.checkSdkStorageRootDirectoryExist(sdkStorageRootDirectory);

        Countly.init(sdkStorageRootDirectory, cc);
    }

    @AfterClass
    public static void stop() throws Exception {
        Countly.stop(false);
    }

    @Before
    public void start() {
        moduleBackendMode = (ModuleBackendMode) Countly.instance().backendM().getModule();
    }

    @After
    public void end() {
        moduleBackendMode.eventQSize = 0;
        SDKCore.instance.requestQueueMemory.clear();
        moduleBackendMode.eventQueues.clear();
    }

    /**
     * It validates the SDK name and 'enableBackendMode' in configuration.
     */
    @Test
    public void testConfigurationValues() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Assert.assertTrue(moduleBackendMode.internalConfig.isBackendModeEnabled());
        Assert.assertEquals(4, moduleBackendMode.internalConfig.getEventsBufferSize());
        Assert.assertEquals("java-native-backend", moduleBackendMode.internalConfig.getSDKNameInternal());
        Assert.assertEquals(1000, moduleBackendMode.internalConfig.getRequestQueueMaxSize());
    }

    /**
     * It validates the functionality of 'recordView' method.
     */
    @Test
    public void testMethodRecordView() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("visit", "1");
        segmentation.put("segment", "Windows");
        segmentation.put("start", "1");

        Assert.assertEquals(0L, moduleBackendMode.eventQSize);
        backendMode.recordView("device-id-1", TestUtils.keysValues[0], segmentation, 1_646_640_780_130L);

        JSONArray events = moduleBackendMode.eventQueues.get("device-id-1");
        Assert.assertEquals(1L, events.length());
        Assert.assertEquals(1L, moduleBackendMode.eventQSize);
        Assert.assertEquals(1, backendMode.getQueueSize());

        JSONObject event = events.getJSONObject(0);

        long expectedTimestamp = 1646640780130L;
        int expectedHour = getHourFromTimeStamp(expectedTimestamp);

        validateEventFields("[CLY]_view", 1, null, null, 1, expectedHour, expectedTimestamp, event);

        JSONObject segments = event.getJSONObject("segmentation");
        Assert.assertEquals(TestUtils.keysValues[0], segments.get("name"));
        Assert.assertEquals("1", segments.get("visit"));
        Assert.assertEquals("Windows", segments.get("segment"));
        Assert.assertEquals("1", segments.get("start"));

        backendMode.recordView("device-id-2", TestUtils.keysValues[1], null, 1_646_640_780_130L);

        events = moduleBackendMode.eventQueues.get("device-id-2");
        Assert.assertEquals(1L, events.length());
        Assert.assertEquals(2L, moduleBackendMode.eventQSize);
        Assert.assertEquals(2, backendMode.getQueueSize());

        event = events.getJSONObject(0);
        validateEventFields("[CLY]_view", 1, null, null, 1, expectedHour, expectedTimestamp, event);

        segments = event.getJSONObject("segmentation");
        Assert.assertEquals(TestUtils.keysValues[1], segments.get("name"));
    }

    /**
     * The segmentation of a view stays the app's own: it is not changed, so one that cannot be changed works too.
     */
    @Test
    public void recordView_leavesTheSegmentationOfTheAppAsItIs() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, Object> given = new HashMap<>();
        given.put("plan", "pro");

        backendMode.recordView("u1", "home", given, 1_646_640_780_130L);
        backendMode.recordView("u1", "home", Collections.unmodifiableMap(given), 1_646_640_780_130L);

        Assert.assertEquals(Collections.singletonMap("plan", "pro"), given);
        JSONArray events = moduleBackendMode.eventQueues.get("u1");
        Assert.assertEquals(2, events.length());
        for (Object event : events) {
            Assert.assertEquals(TestUtils.map("plan", "pro", "name", "home"), ((JSONObject) event).getJSONObject("segmentation").toMap());
        }
    }

    /**
     * A time in nanoseconds names no date. Such a record gets the current time, as one without a time does, and the
     * last millisecond of the year 9999 is still a date.
     */
    @Test
    public void aTimeThatIsNoDate_isReplacedByTheCurrentTime() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, String> direct = Collections.singletonMap("key", "value");
        Map<String, Object> properties = TestUtils.map("name", "A");
        long lastDate = 253_402_300_799_999L;
        for (long given : new long[] { 1_767_225_600_000_000_000L, Long.MAX_VALUE, lastDate + 1, 0, -5, lastDate }) {
            end();
            long earliest = System.currentTimeMillis();
            backendMode.recordEvent("u1", "login", 1, null, null, null, given);
            backendMode.recordView("u1", "home", null, given);
            backendMode.sessionBegin("u1", Collections.emptyMap(), null, given);
            backendMode.sessionUpdate("u1", 1, given);
            backendMode.recordException("u1", "message", "stack", null, null, given);
            backendMode.recordUserProperties("u1", new HashMap<>(properties), given);
            backendMode.recordDirectRequest("u1", direct, given);
            List<Long> times = new ArrayList<>();
            for (Object event : moduleBackendMode.eventQueues.get("u1")) {
                times.add(((JSONObject) event).getLong("timestamp"));
            }
            moduleBackendMode.eventQueues.clear();
            backendMode.sessionEnd("u1", 1, given);
            for (Request request : SDKCore.instance.requestQueueMemory) {
                times.add(Long.parseLong(request.params.get("timestamp")));
            }

            Assert.assertEquals(8, times.size());
            for (long time : times) {
                if (given == lastDate) {
                    Assert.assertEquals(lastDate, time);
                } else {
                    Assert.assertTrue(given + " became " + time, time >= earliest && time <= System.currentTimeMillis() + 1000);
                }
            }
        }
    }

    /**
     * A number that is not finite costs only itself: every record keeps the rest, nothing is thrown into the app and
     * the maps the app gave stay as they are.
     */
    @Test
    public void aNumberThatIsNotFinite_costsOnlyItself() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, Object> given = Collections.unmodifiableMap(TestUtils.map("nan", Double.NaN, "infinite", Float.POSITIVE_INFINITY, "level", 5));

        backendMode.recordEvent("u1", "login", 1, Double.NaN, Double.POSITIVE_INFINITY, given, 1_646_640_780_130L);
        backendMode.recordEvent("u1", "logout", 1, 1.5, 2.5, null, 1_646_640_780_130L);
        JSONArray events = moduleBackendMode.eventQueues.get("u1");
        Assert.assertEquals(2, events.length());
        Assert.assertEquals("{\"level\":5}", events.getJSONObject(0).getJSONObject("segmentation").toString());
        Assert.assertFalse(events.getJSONObject(0).has("sum"));
        Assert.assertFalse(events.getJSONObject(0).has("dur"));
        Assert.assertEquals(1.5, events.getJSONObject(1).getDouble("sum"), 0);
        Assert.assertEquals(2.5, events.getJSONObject(1).getDouble("dur"), 0);

        moduleBackendMode.eventQueues.clear();
        backendMode.recordException("u1", "message", "stack", given, null, 1_646_640_780_130L);
        backendMode.recordUserProperties("u1", given, 1_646_640_780_130L);
        backendMode.sessionUpdate("u1", Double.NaN, 1_646_640_780_130L);
        backendMode.sessionEnd("u1", Double.POSITIVE_INFINITY, 1_646_640_780_130L);
        List<Params> sent = new ArrayList<>();
        for (Request request : SDKCore.instance.requestQueueMemory) {
            sent.add(request.params);
        }
        Assert.assertEquals(4, sent.size());
        Assert.assertEquals("{\"level\":5}", new JSONObject(sent.get(0).get("crash")).getJSONObject("_custom").toString());
        Assert.assertEquals("{\"custom\":{\"level\":5}}", sent.get(1).get("user_details"));
        Assert.assertEquals("0.0", sent.get(2).get("session_duration"));
        Assert.assertEquals("0.0", sent.get(3).get("session_duration"));
    }

    /**
     * An entry without a key costs only itself: every record keeps the rest, and nothing is thrown into the app.
     */
    @Test
    public void anEntryWithoutAKey_costsOnlyItself() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, Object> given = new HashMap<>(TestUtils.map("level", 5));
        given.put(null, "no key");
        Map<String, String> texts = new HashMap<>(Collections.singletonMap("_os", "linux"));
        texts.put(null, "no key");

        backendMode.recordEvent("u1", "login", 1, 1.0, 1.0, given, 1_646_640_780_130L);
        backendMode.recordView("u1", "home", given, 1_646_640_780_130L);
        JSONArray events = moduleBackendMode.eventQueues.get("u1");
        Assert.assertEquals("{\"level\":5}", events.getJSONObject(0).getJSONObject("segmentation").toString());
        Assert.assertEquals(5, events.getJSONObject(1).getJSONObject("segmentation").getInt("level"));

        moduleBackendMode.eventQueues.clear();
        backendMode.recordException("u1", "message", "stack", given, texts, 1_646_640_780_130L);
        backendMode.recordUserProperties("u1", given, 1_646_640_780_130L);
        backendMode.sessionBegin("u1", texts, null, 1_646_640_780_130L);
        List<Params> sent = new ArrayList<>();
        for (Request request : SDKCore.instance.requestQueueMemory) {
            sent.add(request.params);
        }
        Assert.assertEquals(3, sent.size());
        JSONObject crash = new JSONObject(sent.get(0).get("crash"));
        Assert.assertEquals("{\"level\":5}", crash.getJSONObject("_custom").toString());
        Assert.assertEquals("linux", crash.getString("_os"));
        Assert.assertEquals("{\"custom\":{\"level\":5}}", sent.get(1).get("user_details"));
        Assert.assertEquals("{\"_os\":\"linux\"}", sent.get(2).get("metrics"));
    }

    /**
     * It validates the functionality of 'recordView' method against invalid data.
     */
    @Test
    public void testMethodRecordViewWithInvalidData() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("name", TestUtils.keysValues[0]);
        segmentation.put("visit", "1");
        segmentation.put("segment", "Windows");
        segmentation.put("start", "1");

        /* Invalid Device ID */
        Assert.assertEquals(0L, moduleBackendMode.eventQSize);
        backendMode.recordView("", TestUtils.keysValues[0], segmentation, 1_646_640_780_130L);
        backendMode.recordView(null, TestUtils.keysValues[1], segmentation, 1_646_640_780_130L);

        Assert.assertTrue(moduleBackendMode.eventQueues.isEmpty());
        Assert.assertEquals(0L, moduleBackendMode.eventQSize);

        /* Invalid view name */
        Assert.assertEquals(0L, moduleBackendMode.eventQSize);
        backendMode.recordView("device-id-1", "", segmentation, 1_646_640_780_130L);
        backendMode.recordView("device-id-2", null, segmentation, 1_646_640_780_130L);

        Assert.assertTrue(moduleBackendMode.eventQueues.isEmpty());
        Assert.assertEquals(0L, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, backendMode.getQueueSize());
    }

    /**
     * It validates the functionality of 'recordEvent' method and event queue size by using single device ID.
     */
    @Test
    public void testMethodRecordEventWithSingleDeviceID() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("key1", "value1");
        segmentation.put("key2", "value2");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        backendMode.recordEvent("device-id-1", "key-1", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);

        JSONArray events = moduleBackendMode.eventQueues.get("device-id-1");
        Assert.assertEquals(1, events.length());
        Assert.assertEquals(1, moduleBackendMode.eventQSize);
        Assert.assertEquals(1, backendMode.getQueueSize());

        JSONObject event = events.getJSONObject(0);

        long expectedTimestamp = 1646640780130L;
        int expectedHour = getHourFromTimeStamp(expectedTimestamp);

        validateEventFields("key-1", 1, 0.1, 10.0, 1, expectedHour, expectedTimestamp, event);

        JSONObject segments = event.getJSONObject("segmentation");
        Assert.assertEquals("value1", segments.get("key1"));
        Assert.assertEquals("value2", segments.get("key2"));
    }

    /**
     * It validates the functionality of 'recordEvent' method against invalid data.
     */
    @Test
    public void testMethodRecordEventWithInvalidData() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("key1", "value1");
        segmentation.put("key2", "value2");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);

        /* Invalid Device ID */
        backendMode.recordEvent("", "key-1", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        backendMode.recordEvent(null, "key-2", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);

        Assert.assertTrue(moduleBackendMode.eventQueues.isEmpty());
        Assert.assertEquals(0L, moduleBackendMode.eventQSize);

        /* Invalid view name */
        backendMode.recordEvent("device-id-1", "", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        backendMode.recordEvent("device-id-1", null, 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);

        Assert.assertTrue(moduleBackendMode.eventQueues.isEmpty());
        Assert.assertEquals(0L, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, backendMode.getQueueSize());

        //TODO: validate segmentation data type.
    }

    /**
     * It validates the functionality of 'recordEvent' method and event queue size by using multiple device IDs.
     */
    @Test
    public void testMethodRecordEventWithMultipleDeviceID() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("key1", "value1");
        segmentation.put("key2", "value2");

        Map<String, Object> segmentation1 = new ConcurrentHashMap<>();
        segmentation1.put("key3", "value3");
        segmentation1.put("key4", "value4");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        backendMode.recordEvent("device-id-1", "key-1", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);

        Assert.assertEquals(1, moduleBackendMode.eventQSize);
        Assert.assertEquals(1, backendMode.getQueueSize());
        backendMode.recordEvent("device-id-2", "key-2", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        backendMode.recordEvent("device-id-2", "key-3", 2, 0.2, 20.0, segmentation1, 1_646_644_457_826L);

        Assert.assertEquals(3, moduleBackendMode.eventQSize);
        Assert.assertEquals(2, backendMode.getQueueSize());

        //Events with Device ID = 'device-id-1'
        JSONArray events = moduleBackendMode.eventQueues.get("device-id-2");
        Assert.assertEquals(2, events.length());

        JSONObject event = events.getJSONObject(0);

        long expectedTimestamp = 1_646_640_780_130L;
        int expectedHour = getHourFromTimeStamp(expectedTimestamp);

        validateEventFields("key-2", 1, 0.1, 10.0, 1, expectedHour, expectedTimestamp, event);

        JSONObject segments = event.getJSONObject("segmentation");
        Assert.assertEquals("value1", segments.get("key1"));
        Assert.assertEquals("value2", segments.get("key2"));

        //Events with Device ID = 'device-id-2'
        events = moduleBackendMode.eventQueues.get("device-id-2");
        Assert.assertEquals(2, events.length());

        event = events.getJSONObject(0);
        Assert.assertEquals("key-2", event.get("key"));
        validateEventFields("key-2", 1, 0.1, 10.0, 1, expectedHour, expectedTimestamp, event);

        segments = event.getJSONObject("segmentation");
        Assert.assertEquals("value1", segments.get("key1"));
        Assert.assertEquals("value2", segments.get("key2"));

        event = events.getJSONObject(1);
        Assert.assertEquals("key-3", event.get("key"));

        expectedTimestamp = 1_646_644_457_826L;
        expectedHour = getHourFromTimeStamp(expectedTimestamp);

        validateEventFields("key-3", 2, 0.2, 20.0, 1, expectedHour, expectedTimestamp, event);

        segments = event.getJSONObject("segmentation");
        Assert.assertEquals("value3", segments.get("key3"));
        Assert.assertEquals("value4", segments.get("key4"));
    }

    /**
     * It validates the event thresh hold against single and multiple device IDs.
     */
    @Test
    public void TestEventThreshHoldWithSingleAndMultiple() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("key1", "value1");
        segmentation.put("key2", "value2");

        Map<String, Object> segmentation1 = new ConcurrentHashMap<>();
        segmentation1.put("key3", "value3");
        segmentation1.put("key4", "value4");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);

        backendMode.recordEvent("device-id-1", "key-1", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(1, moduleBackendMode.eventQSize);
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(1, backendMode.getQueueSize());

        backendMode.recordEvent("device-id-1", "key-2", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(2, moduleBackendMode.eventQSize);
        Assert.assertEquals(2, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(1, backendMode.getQueueSize());

        backendMode.recordEvent("device-id-1", "key-3", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(3, moduleBackendMode.eventQSize);
        Assert.assertEquals(1, backendMode.getQueueSize());

        backendMode.recordEvent("device-id-1", "key-3", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        Assert.assertNull(moduleBackendMode.eventQueues.get("device-id-1"));
        Assert.assertEquals(1, backendMode.getQueueSize());

        backendMode.recordEvent("device-id-1", "key-1", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(1, moduleBackendMode.eventQSize);
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(2, backendMode.getQueueSize());

        backendMode.recordEvent("device-id-2", "key-2", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(2, moduleBackendMode.eventQSize);
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-2").length());
        Assert.assertEquals(3, backendMode.getQueueSize());

        backendMode.recordEvent("device-id-2", "key-3", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(3, moduleBackendMode.eventQSize);
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(2, moduleBackendMode.eventQueues.get("device-id-2").length());
        Assert.assertEquals(3, backendMode.getQueueSize());

        backendMode.recordEvent("device-id-2", "key-4", 2, 0.2, 20.0, segmentation1, 1_646_644_457_826L);
        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        Assert.assertEquals(3, backendMode.getQueueSize());
        Assert.assertNull(moduleBackendMode.eventQueues.get("device-id-1"));
        Assert.assertNull(moduleBackendMode.eventQueues.get("device-id-2"));
    }

    /**
     * It validates the functionality of adding events into request queue on session update.
     */
    @Test
    public void testFunctionalityAddEventsIntoRequestQueueOnSessionUpdate() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("key1", "value1");
        segmentation.put("key2", "value2");

        Map<String, Object> segmentation1 = new ConcurrentHashMap<>();
        segmentation1.put("key3", "value3");
        segmentation1.put("key4", "value4");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());

        backendMode.recordEvent("device-id-1", "key-1", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(1, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());

        backendMode.recordEvent("device-id-2", "key-3", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(2, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-2").length());

        backendMode.recordEvent("device-id-2", "key-4", 2, 0.2, 20.0, segmentation1, 1_646_644_457_826L);
        Assert.assertEquals(3, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(2, moduleBackendMode.eventQueues.get("device-id-2").length());
    }

    /**
     * It validates the functionality of adding events into request queue on session end.
     */
    @Test
    public void testFunctionalityAddEventsIntoRequestQueueOnSessionEnd() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("key1", "value1");
        segmentation.put("key2", "value2");

        Map<String, Object> segmentation1 = new ConcurrentHashMap<>();
        segmentation1.put("key3", "value3");
        segmentation1.put("key4", "value4");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());

        backendMode.recordEvent("device-id-1", "key-1", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(1, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());

        backendMode.recordEvent("device-id-2", "key-3", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);
        Assert.assertEquals(2, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-2").length());

        backendMode.recordEvent("device-id-2", "key-4", 2, 0.2, 20.0, segmentation1, 1_646_644_457_826L);
        Assert.assertEquals(3, moduleBackendMode.eventQSize);
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
        Assert.assertEquals(2, moduleBackendMode.eventQueues.get("device-id-2").length());

        backendMode.sessionEnd("device-id-2", 60, 1646644457826L);
        Assert.assertEquals(1, moduleBackendMode.eventQSize);
        Assert.assertEquals(2, SDKCore.instance.requestQueueMemory.size());
        Assert.assertNull(moduleBackendMode.eventQueues.get("device-id-2"));
        Assert.assertEquals(1, moduleBackendMode.eventQueues.get("device-id-1").length());
    }

    /**
     * It validates the request and functionality of 'sessionBegin' method.
     */
    @Test
    public void testMethodSessionBegin() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, String> metrics = new ConcurrentHashMap<>();
        metrics.put("os", "windows");
        metrics.put("app-version", "0.1");

        Map<String, String> location = new ConcurrentHashMap<>();
        location.put("ip_address", "IP_ADDR");
        location.put("city", "Lahore");
        location.put("country_code", "PK");
        location.put("location", "31.5204,74.3587");

        backendMode.sessionBegin("device-id-1", metrics, location, 1_646_640_780_130L);

        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Request request = SDKCore.instance.requestQueueMemory.remove();

        String session = request.params.get("metrics");
        JSONObject sessionJson = new JSONObject(session);

        Assert.assertEquals("Lahore", request.params.get("city"));
        Assert.assertEquals("PK", request.params.get("country_code"));
        Assert.assertEquals("IP_ADDR", request.params.get("ip_address"));
        Assert.assertEquals("31.5204,74.3587", request.params.get("location"));

        Assert.assertEquals("windows", sessionJson.get("os"));
        Assert.assertEquals("0.1", sessionJson.get("app-version"));
        Assert.assertEquals("1", request.params.get("begin_session"));
        validateRequestTimeFields("device-id-1", 1_646_640_780_130L, request);
    }

    /**
     * It validates functionality of 'sessionBegin' method against invalid data.
     */
    @Test
    public void testMethodSessionBeginWithInvalidData() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, String> metrics = new ConcurrentHashMap<>();
        metrics.put("os", "windows");
        metrics.put("app-version", "0.1");

        backendMode.sessionBegin("", metrics, null, 1_646_640_780_130L);
        backendMode.sessionBegin(null, metrics, null, 1_646_640_780_130L);

        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());
    }

    /**
     * It validates the request and functionality of 'sessionUpdate' method.
     */
    @Test
    public void testMethodSessionUpdate() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        backendMode.sessionUpdate("device-id-1", 10.5, 1_646_640_780_130L);

        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Request request = SDKCore.instance.requestQueueMemory.remove();

        Assert.assertEquals("10.5", request.params.get("session_duration"));
        validateRequestTimeFields("device-id-1", 1646640780130L, request);
    }

    /**
     * It validates functionality of 'sessionUpdate' method against invalid data.
     */
    @Test
    public void testMethodSessionUpdateWithInvalidData() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        backendMode.sessionUpdate("", 10.5, 1_646_640_780_130L);
        backendMode.sessionUpdate(null, 10.5, 1_646_640_780_130L);

        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());
    }

    /**
     * It validates the request and functionality of 'sessionEnd' method.
     */
    @Test
    public void testSessionEnd() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        backendMode.sessionEnd("device-id-1", 10.5, 1_646_640_780_130L);

        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Request request = SDKCore.instance.requestQueueMemory.remove();

        Assert.assertEquals("1", request.params.get("end_session"));
        Assert.assertEquals("10.5", request.params.get("session_duration"));
        validateRequestTimeFields("device-id-1", 1_646_640_780_130L, request);
    }

    /**
     * It validates functionality of 'sessionEnd' method against invalid data.
     */
    @Test
    public void testMethodSessionEndWithInvalidData() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        backendMode.sessionEnd("", 10.5, 1_646_640_780_130L);
        backendMode.sessionEnd(null, 20.5, 1_646_640_780_130L);

        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());
    }

    /**
     * It validates the request and functionality of 'recordException' method.
     */
    @Test
    public void testMethodRecordException() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("key1", "value1");

        Map<String, String> crashDetails = new ConcurrentHashMap<>();
        crashDetails.put("_error", "Custom Error");
        crashDetails.put("_logs", "Logs");
        crashDetails.put("_os", "Operating System");
        try {
            int a = 10 / 0;
        } catch (Exception e) {
            backendMode.recordException("device-id-1", e, segmentation, crashDetails, 1_646_640_780_130L);
            backendMode.recordException("device-id-2", "Divided By Zero", "stack traces", null, null, 1_646_640_780_130L);

            Assert.assertEquals(2, SDKCore.instance.requestQueueMemory.size());
            Request request = SDKCore.instance.requestQueueMemory.remove();

            String crash = request.params.get("crash");
            JSONObject crashJson = new JSONObject(crash);

            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            e.printStackTrace(pw);

            Assert.assertEquals(e.getMessage(), crashJson.get("_name"));
            Assert.assertEquals("Custom Error", crashJson.get("_error"));
            Assert.assertEquals("Logs", crashJson.get("_logs"));
            Assert.assertEquals("Operating System", crashJson.get("_os"));
            validateRequestTimeFields("device-id-1", 1_646_640_780_130L, request);

            JSONObject segments = crashJson.getJSONObject("_custom");
            Assert.assertEquals("value1", segments.get("key1"));

            Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
            request = SDKCore.instance.requestQueueMemory.remove();

            crash = request.params.get("crash");
            crashJson = new JSONObject(crash);

            Assert.assertEquals("Divided By Zero", crashJson.get("_name"));
            Assert.assertEquals("stack traces", crashJson.get("_error"));

            validateRequestTimeFields("device-id-2", 1_646_640_780_130L, request);

            segments = crashJson.getJSONObject("_custom");
            Assert.assertTrue(segments.isEmpty());
        }
    }

    /**
     * It validates functionality of 'recordException' method against invalid data.
     */
    @Test
    public void testMethodRecordExceptionWithInvalidData() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("key1", "value1");

        backendMode.recordException("", null, segmentation, null, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        backendMode.recordException(null, null, segmentation, null, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        backendMode.recordException("device-id-1", null, segmentation, null, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        backendMode.recordException("device-id-2", "", "stack traces", null, null, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        backendMode.recordException("device-id-2", "device-id", "", null, null, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        backendMode.recordException("device-id-2", null, "stack traces", null, null, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        backendMode.recordException("device-id-2", "device-id", null, null, null, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());
    }

    /**
     * It validates the user detail, user custom detail and operations on custom properties.
     */
    @Test
    public void testUserDetailCustomDetailAndOperations() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        // User detail
        Map<String, Object> userDetail = populateUserProperties(true, true, false);

        backendMode.recordUserProperties("device-id-1", userDetail, 1_646_640_780_130L);

        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Request request = SDKCore.instance.requestQueueMemory.remove();
        validateRequestTimeFields("device-id-1", 1_646_640_780_130L, request);

        String userDetails = request.params.get("user_details");
        validateUserProperties(userDetails, true, true, false);
    }

    /**
     * It validates the structure of user detail , custom user detail and operations.
     * Case 1: When custom detail and are provided, along with user detail.
     */
    @Test
    public void testUserDetailStructureAllDataAtSameLevel() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        // User detail
        Map<String, Object> userDetail = populateUserProperties(true, true, true);
        backendMode.recordUserProperties("device-id-1", userDetail, 1_646_640_780_130L);

        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Request request = SDKCore.instance.requestQueueMemory.remove();
        validateRequestTimeFields("device-id-1", 1_646_640_780_130L, request);

        String userDetails = request.params.get("user_details");
        validateUserProperties(userDetails, true, true, true);
    }

    /**
     * It validates the structure of user detail , custom user detail and operations.
     * Case 2: When only user custom detail is provided.
     */
    @Test
    public void testUserDetailStructureWithOnlyCustomDetail() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> userDetail = populateUserProperties(false, true, false);

        backendMode.recordUserProperties("device-id-1", userDetail, 1_646_640_780_130L);

        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Request request = SDKCore.instance.requestQueueMemory.remove();
        validateRequestTimeFields("device-id-1", 1_646_640_780_130L, request);

        String userDetails = request.params.get("user_details");
        validateUserProperties(userDetails, false, true, false);
    }

    /**
     * It validates the structure of user detail , custom user detail and operations.
     * Case 3: When only operation data is provided.
     */
    @Test
    public void testUserDetailStructureWithOnlyOperationData() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> userDetail = populateUserProperties(false, false, true);

        backendMode.recordUserProperties("device-id-1", userDetail, 1_646_640_780_130L);

        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Request request = SDKCore.instance.requestQueueMemory.remove();
        validateRequestTimeFields("device-id-1", 1_646_640_780_130L, request);

        String userDetails = request.params.get("user_details");
        validateUserProperties(userDetails, false, false, true);
    }

    /**
     * It validates functionality of 'recordUserProperties' method against invalid data.
     */
    @Test
    public void testMethodRecordUserPropertiesWithInvalidData() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, Object> userDetail = populateUserProperties(true, false, false);

        backendMode.recordUserProperties("", userDetail, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        backendMode.recordUserProperties(null, userDetail, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        backendMode.recordUserProperties("device-id", null, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());

        userDetail.clear();
        backendMode.recordUserProperties("device-id", userDetail, 1_646_640_780_130L);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());
    }

    /*
     * It validates the data type of Event's segment items.
     */
    @Test
    public void testEventSegmentDataType() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("key1", null); //invalid
        segmentation.put("key2", "value");
        segmentation.put("key3", 1);
        segmentation.put("key4", 20.5);
        segmentation.put("key5", true);
        segmentation.put("key6", backendMode); //invalid
        segmentation.put("key7", 10L);

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        backendMode.recordEvent("device-id-1", "key-1", 1, 0.1, 10.0, segmentation, 1_646_640_780_130L);

        JSONArray events = moduleBackendMode.eventQueues.get("device-id-1");
        Assert.assertEquals(1, events.length());
        Assert.assertEquals(1, moduleBackendMode.eventQSize);

        JSONObject event = events.getJSONObject(0);

        long expectedTimestamp = 1_646_640_780_130L;
        int expectedHour = getHourFromTimeStamp(expectedTimestamp);

        validateEventFields("key-1", 1, 0.1, 10.0, 1, expectedHour, expectedTimestamp, event);

        JSONObject segments = event.getJSONObject("segmentation");
        Assert.assertEquals(5, segments.length());
        Assert.assertEquals("value", segments.get("key2"));
        Assert.assertEquals(1, segments.get("key3"));
        Assert.assertEquals(20.5, segments.get("key4"));
        Assert.assertEquals(10L, segments.get("key7"));
        Assert.assertEquals(true, segments.get("key5"));

        Assert.assertFalse(segments.has("key1"));
        Assert.assertFalse(segments.has("key6"));
    }

    /*
     * It validates the data type of View's segment items.
     */
    @Test
    public void testViewSegmentDataType() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("key1", null); //invalid
        segmentation.put("key2", "value");
        segmentation.put("key3", 1);
        segmentation.put("key4", 20.5);
        segmentation.put("key5", true);
        segmentation.put("key6", backendMode); //invalid
        segmentation.put("key7", 10L);

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        backendMode.recordView("device-id-1", "view-1", segmentation, 1_646_640_780_130L);

        JSONArray events = moduleBackendMode.eventQueues.get("device-id-1");
        Assert.assertEquals(1, events.length());
        Assert.assertEquals(1, moduleBackendMode.eventQSize);

        JSONObject event = events.getJSONObject(0);
        JSONObject segments = event.getJSONObject("segmentation");
        Assert.assertEquals(6, segments.length());
        Assert.assertEquals("value", segments.get("key2"));
        Assert.assertEquals(1, segments.get("key3"));
        Assert.assertEquals(20.5, segments.get("key4"));
        Assert.assertEquals(10L, segments.get("key7"));
        Assert.assertEquals(true, segments.get("key5"));
        Assert.assertEquals("view-1", segments.get("name"));

        Assert.assertFalse(segments.has("key1"));
        Assert.assertFalse(segments.has("key6"));
    }

    /*
     * It validates the data type of Crash's segment items.
     */
    @Test
    public void testCrashSegmentDataType() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("key1", null); //invalid
        segmentation.put("key2", "value");
        segmentation.put("key3", 1);
        segmentation.put("key4", 20.5);
        segmentation.put("key5", true);
        segmentation.put("key6", backendMode); //invalid
        segmentation.put("key7", 10L);

        Map<String, String> crashDetails = new HashMap<>();
        crashDetails.put("K1", null); //invalid
        crashDetails.put("K2", "V2");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        backendMode.recordException("device-id-1", "key-1", "stacktrace", segmentation, crashDetails, 1_646_640_780_130L);

        Request request = SDKCore.instance.requestQueueMemory.remove();
        String crash = request.params.get("crash");

        JSONObject crashJson = new JSONObject(crash);
        JSONObject segments = crashJson.getJSONObject("_custom");
        Assert.assertEquals(5, segments.length());
        Assert.assertEquals("value", segments.get("key2"));
        Assert.assertEquals(1, segments.get("key3"));
        Assert.assertEquals(BigDecimal.valueOf(20.5), segments.get("key4"));
        Assert.assertEquals(true, segments.get("key5"));
        Assert.assertEquals(10, segments.get("key7"));
        Assert.assertEquals(10, segments.get("key7"));

        Assert.assertFalse(crashJson.has("K1"));
        Assert.assertEquals("V2", crashJson.get("K2"));

        Assert.assertFalse(segments.has("key1"));
        Assert.assertFalse(segments.has("key6"));
    }

    /**
     * It validates the request and functionality of 'recordDirectRequest' method.
     */
    @Test
    public void testRecordDirectRequest() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();

        // Values in the map replace the base request's values
        Map<String, String> requestData = new ConcurrentHashMap<>();
        requestData.put("data1", "value1");
        requestData.put("device_id", "device-id-1");
        requestData.put("timestamp", "1647938191782");
        requestData.put("tz", "100");
        requestData.put("dow", "0");
        requestData.put("hour", "9");
        requestData.put("data3", "value3");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());
        backendMode.recordDirectRequest("device-id-2", requestData, 1_647_938_191_782L);
        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());

        Request request = SDKCore.instance.requestQueueMemory.remove();
        Assert.assertEquals("value1", request.params.get("data1"));
        Assert.assertEquals("value3", request.params.get("data3"));
        Assert.assertEquals("1", request.params.get("dr"));
        Assert.assertEquals("device-id-1", request.params.get("device_id"));
        Assert.assertEquals("1647938191782", request.params.get("timestamp"));
        Assert.assertEquals("100", request.params.get("tz"));
        Assert.assertEquals("0", request.params.get("dow"));
        Assert.assertEquals("9", request.params.get("hour"));
        for (String key : new String[] { "device_id", "timestamp", "tz", "dow", "hour" }) {
            Assert.assertEquals(key + " is sent more than once: " + request.params, 1, countParam(request.params, key));
        }

        // Direct request without timestamp and device id
        requestData = new ConcurrentHashMap<>();
        requestData.put("data2", "value2");
        requestData.put("data4", "value4");

        Assert.assertEquals(0, moduleBackendMode.eventQSize);
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());
        backendMode.recordDirectRequest("device-id-2", requestData, 987_654_321L);
        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());

        request = SDKCore.instance.requestQueueMemory.remove();
        Assert.assertEquals("value2", request.params.get("data2"));
        Assert.assertEquals("value4", request.params.get("data4"));
        Assert.assertEquals("1", request.params.get("dr"));

        validateRequestTimeFields("device-id-2", 987_654_321L, request);
    }

    /**
     * Every backend mode request carries the device ID type "developer supplied" (t=0),
     * so the server counts the users recorded in backend mode as identified.
     */
    @Test
    public void testEveryRequestCarriesDeveloperSuppliedDeviceIdType() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, Object> userProperties = new HashMap<>();
        userProperties.put("name", "Full Name");
        Map<String, String> requestData = new HashMap<>();
        requestData.put("custom_key", "custom_value");

        backendMode.sessionBegin("device-id-1", new HashMap<>(), null, 1_646_640_780_130L);
        backendMode.sessionUpdate("device-id-1", 10, 1_646_640_780_130L);
        backendMode.recordEvent("device-id-1", "key-1", 1, null, null, null, 1_646_640_780_130L);
        backendMode.sessionEnd("device-id-1", 20, 1_646_640_780_130L);
        backendMode.recordException("device-id-1", "message", "stacktrace", null, null, 1_646_640_780_130L);
        backendMode.recordUserProperties("device-id-1", userProperties, 1_646_640_780_130L);
        backendMode.recordDirectRequest("device-id-1", requestData, 1_646_640_780_130L);

        Assert.assertEquals(7, SDKCore.instance.requestQueueMemory.size());
        for (Request request : SDKCore.instance.requestQueueMemory) {
            Assert.assertEquals(request.params.toString(), "0", request.params.get("t"));
        }
    }

    /**
     * In a direct request, a value given in the map replaces the SDK's value, so each key is sent once.
     * sdk_name, sdk_version, checksum and checksum256 stay the SDK's.
     */
    @Test
    public void testRecordDirectRequestMapValuesReplaceBaseValues() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, String> requestData = new HashMap<>();
        requestData.put("app_key", "other-app-key");
        requestData.put("old_device_id", "old-device-id");
        requestData.put("t", "1");
        requestData.put("sdk_name", "other-sdk");
        requestData.put("sdk_version", "0.0.0");
        requestData.put("checksum", "given");
        requestData.put("checksum256", "given");

        backendMode.recordDirectRequest("device-id-1", requestData, 1_646_640_780_130L);

        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Request request = SDKCore.instance.requestQueueMemory.remove();
        Assert.assertEquals("other-app-key", request.params.get("app_key"));
        Assert.assertEquals("old-device-id", request.params.get("old_device_id"));
        Assert.assertEquals("1", request.params.get("t"));
        Assert.assertEquals("java-native-backend", request.params.get("sdk_name"));
        Assert.assertNotEquals("0.0.0", request.params.get("sdk_version"));
        Assert.assertFalse(request.params.has("checksum"));
        Assert.assertFalse(request.params.has("checksum256"));
        for (String key : new String[] { "app_key", "old_device_id", "t", "sdk_name", "sdk_version", "device_id", "timestamp" }) {
            Assert.assertEquals(key + " is sent more than once: " + request.params, 1, countParam(request.params, key));
        }
    }

    /**
     * Recording a direct request leaves the given map unchanged, so an unmodifiable map works too.
     */
    @Test
    public void testRecordDirectRequestKeepsGivenMapUnchanged() {
        ModuleBackendMode.BackendMode backendMode = moduleBackendMode.new BackendMode();
        Map<String, String> data = new HashMap<>();
        data.put("custom_key", "custom_value");
        data.put("checksum", "given");
        Map<String, String> requestData = Collections.unmodifiableMap(data);

        backendMode.recordDirectRequest("device-id-1", requestData, 1_646_640_780_130L);

        Assert.assertEquals(2, requestData.size());
        Assert.assertEquals(1, SDKCore.instance.requestQueueMemory.size());
        Assert.assertEquals("custom_value", SDKCore.instance.requestQueueMemory.remove().params.get("custom_key"));
    }

    private int countParam(Params params, String key) {
        int count = 0;
        for (String pair : params.toString().split("&")) {
            if (pair.split("=")[0].equals(key)) {
                count++;
            }
        }
        return count;
    }

    private Map<String, Object> populateUserProperties(boolean addUserDetail, boolean addCustomDetail, boolean addOperation) {
        Map<String, Object> userDetail = new ConcurrentHashMap<>();
        if (addUserDetail) {
            userDetail.put("name", "Full Name");
            userDetail.put("username", "username1");
            userDetail.put("email", "user@gmail.com");
            userDetail.put("organization", "Countly");
            userDetail.put("phone", "000-111-000");
            userDetail.put("gender", "M");
            userDetail.put("byear", "1991");
        }

        if (addCustomDetail) {
            userDetail.put("hair", "black");
            userDetail.put("height", 5.9);
        }

        if (addOperation) {
            userDetail.put("weight", "{\"$inc\": 1}");
        }

        return userDetail;
    }

    private void validateEventFields(String key, int count, Double sum, Double dur, int dow, int hour, long timestamp, JSONObject event) {
        Assert.assertEquals(key, event.get("key"));
        Assert.assertEquals(sum, event.opt("sum"));
        Assert.assertEquals(count, event.get("count"));
        Assert.assertEquals(dur, event.opt("dur"));

        Assert.assertEquals(dow, event.get("dow"));
        Assert.assertEquals(hour, event.get("hour"));
        Assert.assertEquals(timestamp, event.get("timestamp"));
    }

    private void validateRequestTimeFields(String deviceID, long timestamp, Request request) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(timestamp);

        final int hour = calendar.get(Calendar.HOUR_OF_DAY);
        final int dow = calendar.get(Calendar.DAY_OF_WEEK) - 1;

        Assert.assertEquals(Device.dev.getTimezoneOffset() + "", request.params.get("tz"));
        Assert.assertEquals(dow + "", request.params.get("dow"));
        Assert.assertEquals(hour + "", request.params.get("hour"));
        Assert.assertEquals(deviceID, request.params.get("device_id"));
        Assert.assertEquals(timestamp + "", request.params.get("timestamp"));
    }

    private void validateUserProperties(String userDetails, boolean validateUserDetail, boolean validateCustomDetail, boolean validateOperation) {
        JSONObject userDetailsJson = new JSONObject(userDetails);

        if (validateUserDetail) {
            Assert.assertEquals("Full Name", userDetailsJson.get("name"));
            Assert.assertEquals("username1", userDetailsJson.get("username"));
            Assert.assertEquals("user@gmail.com", userDetailsJson.get("email"));
            Assert.assertEquals("Countly", userDetailsJson.get("organization"));
            Assert.assertEquals("000-111-000", userDetailsJson.get("phone"));
            Assert.assertEquals("M", userDetailsJson.get("gender"));
            Assert.assertEquals("1991", userDetailsJson.get("byear"));
        }

        if (validateCustomDetail) {
            //Custom properties
            JSONObject customPropertiesJson = userDetailsJson.getJSONObject("custom");
            Assert.assertEquals("black", customPropertiesJson.get("hair"));
            Assert.assertEquals(BigDecimal.valueOf(5.9), customPropertiesJson.get("height"));
        }

        if (validateOperation) {
            JSONObject customPropertiesJson = userDetailsJson.getJSONObject("custom");
            JSONObject operationsJson = customPropertiesJson.getJSONObject("weight");
            Assert.assertEquals(1, operationsJson.get("$inc"));
        }
    }

    private int getHourFromTimeStamp(long timeStamp) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(timeStamp);

        return calendar.get(Calendar.HOUR_OF_DAY);
    }
}
