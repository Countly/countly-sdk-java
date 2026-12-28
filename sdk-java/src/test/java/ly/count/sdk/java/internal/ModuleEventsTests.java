package ly.count.sdk.java.internal;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.ai.AiEvent;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

import static ly.count.sdk.java.internal.TestUtils.eKeys;
import static ly.count.sdk.java.internal.TestUtils.validateEvent;

@RunWith(JUnit4.class)
public class ModuleEventsTests {

    private ModuleEvents moduleEvents;

    private void init(Config cc) {
        Countly.instance().init(cc);
        moduleEvents = (ModuleEvents) SDKCore.instance.module(CoreFeature.Events);
    }

    @After
    public void stop() {
        Countly.instance().halt();
    }

    /**
     * Recording an event with segmentation
     * "recordEvent" function should create an event with given key and segmentation and add it to event queue
     * recorded event should have correct key, segmentation, count, sum, duration, dow, hour and timestamp
     */
    @Test
    public void recordEvent() {
        init(TestUtils.getConfigEvents(4));

        TestUtils.validateEQSize(0, moduleEvents.eventQueue);

        //create segmentation
        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("name", "Johny");
        segmentation.put("weight", 67);
        segmentation.put("bald", true);

        //record event with key segmentation and count
        Countly.instance().events().recordEvent(eKeys[0], segmentation, 1, 45.9, 32.0);

        //check if event was recorded correctly and size of event queue is equal to size of events in queue
        TestUtils.validateEventInEQ(eKeys[0], segmentation, 1, 45.9, 32.0, 0, 1, "_CLY_", null, "", "");
    }

    /**
     * The events of an AI call are stored at once and are there after the next start.
     */
    @Test
    public void recordAiEvents_storesTheEventsOfACall() {
        init(TestUtils.getConfigEvents(1000));

        Assert.assertTrue(moduleEvents.recordAiEvents(aiCall(), 1_700_000_000_000L));
        Assert.assertEquals(Arrays.asList("[CLY]_llm_interaction", "[CLY]_llm_tool_used"), TestUtils.keysInEQ());

        Countly.instance().stop();
        init(TestUtils.getConfigEvents(1000));
        Assert.assertEquals(2, moduleEvents.eventQueue.eqSize());
    }

    /**
     * The events of an AI call go into one request, also when the first one fills the queue.
     */
    @Test
    public void recordAiEvents_sendsTheEventsOfACallTogether() {
        init(TestUtils.getConfigEvents(2));
        Countly.instance().events().recordEvent("first");

        Assert.assertTrue(moduleEvents.recordAiEvents(aiCall(), 1_700_000_000_000L));

        Assert.assertEquals(Collections.emptyList(), TestUtils.keysInEQ());
        Assert.assertEquals(1, TestUtils.getCurrentRQ().length);
        Assert.assertEquals(3, new JSONArray(TestUtils.getCurrentRQ()[0].get("events")).length());
    }

    /**
     * What another thread records at the moment the SDK stops can reach the module after that. It is ignored, and the queue that
     * the next start stored stays as it is.
     */
    @Test
    public void anEventThatComesAfterAStop_leavesTheStoredQueueAlone() {
        init(TestUtils.getConfigEvents(1000));
        ModuleEvents stopped = moduleEvents;
        Countly.instance().events().recordEvent("before");
        Countly.instance().stop();
        init(TestUtils.getConfigEvents(1000));
        Countly.instance().events().recordEvent("after");

        Assert.assertFalse(stopped.recordAiEvents(aiCall(), 1_700_000_000_000L));
        stopped.recordEventInternal("late", 1, null, null, null, null);

        Assert.assertEquals(Arrays.asList("before", "after"), TestUtils.keysInEQ());
    }

    /**
     * A model call that used a tool.
     *
     * @return its events
     */
    private static List<AiEvent> aiCall() {
        return Arrays.asList(new AiEvent("[CLY]_llm_interaction", TestUtils.map("run_id", "run-1")), new AiEvent("[CLY]_llm_tool_used", TestUtils.map("run_id", "run-1")));
    }

    /**
     * An event recorded on another thread while the queued events are moved into a request is not lost: it is in that
     * request or stays queued. The two ways the queue is moved are the size and timer check and a content trigger.
     */
    @Test(timeout = 30_000)
    public void anEventRecordedWhileTheQueueIsMoved_isKept() throws InterruptedException {
        for (boolean contentTrigger : new boolean[] { false, true }) {
            Countly.instance().halt();
            AtomicBoolean armed = new AtomicBoolean(false);
            Thread late = new Thread(() -> Countly.instance().events().recordEvent("late"));
            Config config = TestUtils.getConfigEvents(1000);
            config.setLogListener((message, level) -> {
                if (message.contains("Writing EQ to json file") && armed.compareAndSet(true, false)) {
                    late.start();
                    // it either finishes here or waits for the queue to be moved
                    while (late.isAlive() && late.getState() != Thread.State.BLOCKED) {
                        Thread.yield();
                    }
                }
            });
            init(config);
            Countly.instance().events().recordEvent("early");
            armed.set(true);

            if (contentTrigger) {
                moduleEvents.moveEventsToRequestQueue(() -> {
                });
            } else {
                moduleEvents.checkEventQueueToSend(true);
            }
            late.join();

            List<String> kept = TestUtils.keysInEQ();
            for (EventImpl event : TestUtils.readEventsFromRequest()) {
                kept.add(event.key);
            }
            Assert.assertEquals(Arrays.asList("late", "early"), kept);
            Assert.assertEquals(1, moduleEvents.eventQueue.eqSize());
        }
    }

    /**
     * A number that is not finite costs only itself: a segmentation value is left out like any other value that cannot
     * be sent, a sum and a duration as if they were not given. The event keeps the rest, its IDs too, and is sent.
     */
    @Test
    public void recordEvent_leavesOutNumbersThatAreNotFinite() {
        init(TestUtils.getConfigEvents(3));

        BigDecimal large = new BigDecimal("123456789012345678901234567890");
        Map<String, Object> segmentation = TestUtils.map("nan", Double.NaN, "infinite", Float.POSITIVE_INFINITY, "huge", new BigDecimal("1e400"), "large", large, "weight", 67);
        Countly.instance().events().recordEvent(eKeys[0], segmentation, 1, Double.NaN, Double.POSITIVE_INFINITY);
        Countly.instance().events().startEvent(eKeys[1]);
        Countly.instance().events().endEvent(eKeys[1], null, 1, Double.NEGATIVE_INFINITY);
        Countly.instance().events().recordEvent(eKeys[2], null, 1, 1.5, 2.5);

        List<EventImpl> sent = TestUtils.readEventsFromRequest();
        Assert.assertEquals(3, sent.size());
        EventImpl first = sent.get(0);
        Assert.assertEquals(TestUtils.map("huge", new BigDecimal("1e400"), "large", large.toBigInteger(), "weight", 67), first.segmentation);
        Assert.assertNull(first.sum);
        Assert.assertNull(first.duration);
        Assert.assertNotNull(first.id);
        Assert.assertNull(sent.get(1).sum);
        Assert.assertEquals(first.id, sent.get(1).peid);
        Assert.assertEquals(1.5, sent.get(2).sum, 0);
        Assert.assertEquals(2.5, sent.get(2).duration, 0);
        // two segmentation values, and the two sums and the duration
        JSONObject codes = SDKCore.instance.healthCheckCounter.snapshot().optJSONObject("lc");
        Assert.assertEquals(2, codes.getInt("w206"));
        Assert.assertEquals(3, codes.getInt("w750"));
    }

    /**
     * An entry of a segmentation without a key costs only itself. It does not throw into the app, and it keeps neither its
     * event nor the next ones from being stored and sent.
     */
    @Test
    public void recordEvent_leavesOutAnEntryWithoutAKey() {
        init(TestUtils.getConfigEvents(3));
        Map<String, Object> given = new HashMap<>(TestUtils.map("weight", 67));
        given.put(null, "no key");
        Map<String, Object> segmentation = Collections.unmodifiableMap(given);

        Countly.instance().events().recordEvent(eKeys[0], segmentation);
        Countly.instance().events().recordEvent(FeedbackWidgetType.survey.eventKey, segmentation);
        Countly.instance().events().recordEvent(eKeys[1]);

        List<EventImpl> sent = TestUtils.readEventsFromRequest();
        Assert.assertEquals(3, sent.size());
        Assert.assertEquals(TestUtils.map("weight", 67), sent.get(0).segmentation);
        Assert.assertEquals(TestUtils.map("weight", 67), sent.get(1).segmentation);
        Assert.assertEquals(eKeys[1], sent.get(2).key);
    }

    /**
     * Recording an event and no event to recover
     * "recordEvent" function should create an event with given key
     * event queue should be empty when reached to event queue size to send
     */
    @Test
    public void recordEvent_queueSizeOver() {
        init(TestUtils.getConfigEvents(2));

        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
        Assert.assertEquals(0, TestUtils.getCurrentRQ().length);

        Countly.instance().events().recordEvent(eKeys[0], null, 1, 45.9, 32.0);
        TestUtils.validateEQSize(1, moduleEvents.eventQueue);
        Assert.assertEquals(0, TestUtils.getCurrentRQ().length);

        Countly.instance().events().recordEvent(eKeys[1], null, 1, 45.9, 32.0);
        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
        Assert.assertEquals(1, TestUtils.getCurrentRQ().length);

        List<EventImpl> eventsInRequest = TestUtils.readEventsFromRequest();

        // check first event has an empty peid and has an SDK generated id by giving "_CLY_" flag to the function
        validateEvent(eventsInRequest.get(0), eKeys[0], null, 1, 45.9, 32.0, "_CLY_", null, "", "");
        // check second event has peid of first event and has an SDK generated id by giving "_CLY_" flag to the function
        validateEvent(eventsInRequest.get(1), eKeys[1], null, 1, 45.9, 32.0, "_CLY_", null, "", eventsInRequest.get(0).id);
    }

    /**
     * Recording an event with recovered events
     * "recordEvent" function should create an event with given key and create a request with memory data
     * event queue should be empty when reached to event queue size to send
     */
    @Test
    public void recordEvent_queueSizeOverMemory() throws IOException {
        EventQueueTests.writeToEventQueue("{\"hour\":10,\"count\":5,\"dow\":4,\"key\":\"test-joinEvents-1\",\"timestamp\":1695887006647}:::{\"hour\":10,\"count\":1,\"dow\":4,\"key\":\"test-joinEvents-2\",\"timestamp\":1695887006657}", false);
        init(TestUtils.getConfigEvents(2));

        Assert.assertEquals(0, TestUtils.getCurrentRQ().length);
        TestUtils.validateEQSize(2, moduleEvents.eventQueue);
        Countly.instance().events().recordEvent(eKeys[0], null, 1, 45.9, 32.0);
        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
        Assert.assertEquals(1, TestUtils.getCurrentRQ().length);

        List<EventImpl> eventsInRequest = TestUtils.readEventsFromRequest();
        validateEvent(eventsInRequest.get(0), "test-joinEvents-1", null, 5, null, null);
        validateEvent(eventsInRequest.get(1), "test-joinEvents-2", null, 1, null, null);
        validateEvent(eventsInRequest.get(2), eKeys[0], null, 1, 45.9, 32.0, "_CLY_", null, "", "");
    }

    /**
     * Recording custom and internal events
     * the first custom event should have an empty previous event ID, every other one the ID of the custom event before it
     * internal events should have none and should not be the previous event of another one
     */
    @Test
    public void recordEvent_previousEventId() {
        init(TestUtils.getConfigEvents(10));

        Countly.instance().events().recordEvent(eKeys[0]);
        Countly.instance().events().recordEvent("[CLY]_content_interacted");
        Countly.instance().events().recordEvent("[CLY]_nps");
        Countly.instance().events().recordEvent(eKeys[1]);
        Countly.instance().events().recordEvent(eKeys[2]);

        List<EventImpl> events = TestUtils.getCurrentEQ();
        Assert.assertEquals("", events.get(0).peid);
        Assert.assertNull(events.get(1).peid);
        Assert.assertNull(events.get(2).peid);
        Assert.assertEquals(events.get(0).id, events.get(3).peid);
        Assert.assertEquals(events.get(3).id, events.get(4).peid);
    }

    /**
     * An event with a count below 1 happened too, so it is recorded with the default count of 1
     */
    @Test
    public void recordEvent_countBelowOne() {
        init(TestUtils.getConfigEvents(4));

        Countly.instance().events().recordEvent("negative", -1);
        Countly.instance().events().recordEvent("zero", null, 0, 2.5, null);

        List<EventImpl> events = TestUtils.getCurrentEQ();
        Assert.assertEquals(2, events.size());
        Assert.assertEquals(1, events.get(0).count);
        Assert.assertEquals(1, events.get(1).count);
        Assert.assertEquals(Double.valueOf(2.5), events.get(1).sum);
    }

    /**
     * An event cannot last less than no time, so a negative duration is left out. The sum can be negative, for example for a
     * refund.
     */
    @Test
    public void recordEvent_negativeDuration() {
        init(TestUtils.getConfigEvents(4));

        Countly.instance().events().recordEvent("refund", null, 1, -9.99, -3.0);

        EventImpl event = TestUtils.getCurrentEQ().get(0);
        Assert.assertNull(event.duration);
        Assert.assertEquals(Double.valueOf(-9.99), event.sum);
    }

    /**
     * Recording an event with null key
     * "recordEvent" function should not create an event with given key null key
     * in memory and cache queue should be empty
     */
    @Test
    public void recordEvent_nullKey() {
        init(TestUtils.getConfigEvents(4));

        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
        Countly.instance().events().recordEvent(null);
        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
    }

    /**
     * Recording an event with empty key
     * "recordEvent" function should not create an event with given key empty key
     * in memory and cache queue should be empty
     */
    @Test
    public void recordEvent_emptyKey() {
        init(TestUtils.getConfigEvents(4));

        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
        Countly.instance().events().recordEvent("");
        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
    }

    /**
     * Recording an event with invalid segment data
     * "recordEvent" function should create an event with given segment
     * in memory and cache queue should contain it and invalid segment should not exist
     */
    @Test
    public void recordEvent_invalidSegment() {
        init(TestUtils.getConfigEvents(4));

        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
        //create segmentation
        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("exam_name", "CENG 101");
        segmentation.put("score", 67);
        segmentation.put("cheated", false);
        segmentation.put("invalid", new ConcurrentHashMap<>());

        Map<String, Object> expectedSegmentation = new ConcurrentHashMap<>();
        expectedSegmentation.put("exam_name", "CENG 101");
        expectedSegmentation.put("score", 67);
        expectedSegmentation.put("cheated", false);

        //record event with key segmentation
        Countly.instance().events().recordEvent(eKeys[0], segmentation);

        TestUtils.validateEventInEQ(eKeys[0], expectedSegmentation, 1, null, null, 0, 1, "_CLY_", null, "", "");
    }

    /**
     * Recording an event with lists and arrays in its segmentation
     * their strings, numbers and booleans should be kept, in the queue, after a restart and in the request
     * items of other types should be removed, and so should a list that has nothing else
     */
    @Test
    public void recordEvent_listsInSegmentation() {
        init(TestUtils.getConfigEvents(4));

        List<Object> sizes = new ArrayList<>(Arrays.asList("S", "M"));
        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("sizes", sizes);
        segmentation.put("scores", new int[] { 1, 2 });
        segmentation.put("mixed", new Object[] { "a", 2, 3.3, true, null, Double.NaN, new Object(), Arrays.asList("b") });
        segmentation.put("objects", Collections.singletonList(TestUtils.map("a", 1)));
        segmentation.put("empty", new ArrayList<>());

        Countly.instance().events().recordEvent(eKeys[0], segmentation);
        //the list belongs to the app, a later change of it is not part of the event
        sizes.add("L");

        Map<String, Object> expected = new ConcurrentHashMap<>();
        expected.put("sizes", Arrays.asList("S", "M"));
        expected.put("scores", Arrays.asList(1, 2));
        //read back from the stored JSON, where a decimal number is a BigDecimal
        expected.put("mixed", Arrays.asList("a", 2, BigDecimal.valueOf(3.3), true));
        TestUtils.validateEQSize(1);
        Assert.assertEquals(expected, TestUtils.getCurrentEQ().get(0).segmentation);

        Countly.instance().stop();
        init(TestUtils.getConfigEvents(4));
        moduleEvents.onTimer();
        Assert.assertEquals("[\"S\",\"M\"]", segmentationInRequest("sizes"));
        Assert.assertEquals("[1,2]", segmentationInRequest("scores"));
        Assert.assertEquals("[\"a\",2,3.3,true]", segmentationInRequest("mixed"));
    }

    private String segmentationInRequest(String key) {
        JSONObject event = new JSONArray(TestUtils.getCurrentRQ()[0].get("events")).getJSONObject(0);
        return event.getJSONObject("segmentation").getJSONArray(key).toString();
    }

    /**
     * Start an event
     * "startEvent" function should create a timed event
     * in memory and cache queue should contain it
     */
    @Test
    public void startEvent() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);

        startEvent(eKeys[0]);
        validateTimedEventSize(0, 1);

        EventImpl timedEvent = moduleEvents.timedEvents.get(eKeys[0]);
        validateEvent(timedEvent, eKeys[0], null, 1, null, null);

        endEvent(eKeys[0], null, 1, null);

        Assert.assertEquals(0, moduleEvents.timedEvents.size());
        TestUtils.validateEventInEQ(eKeys[0], null, 1, null, 0.0, 0, 1, "_CLY_", null, "", "");
    }

    /**
     * Start an event
     * "startEvent" function should not create a timed event with empty key
     * in memory , timed events and cache queue should not contain it
     */
    @Test
    public void startEvent_emptyKey() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);
        Assert.assertFalse(Countly.instance().events().startEvent(""));
        validateTimedEventSize(0, 0);
    }

    /**
     * Start an event
     * "startEvent" function should not create a timed event with null key
     * in memory , timed events and cache queue should not contain it
     */
    @Test
    public void startEvent_nullKey() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);
        Assert.assertFalse(Countly.instance().events().startEvent(null));
        validateTimedEventSize(0, 0);
    }

    /**
     * Start an event with already started key
     * "startEvent" function should not create a timed event with same key as already started
     * in memory , timed events and cache queue not contain it
     */
    @Test
    public void startEvent_alreadyStarted() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);

        startEvent(eKeys[0]);

        validateTimedEventSize(0, 1);

        EventImpl timedEvent = moduleEvents.timedEvents.get(eKeys[0]);
        validateEvent(timedEvent, eKeys[0], null, 1, null, null);

        boolean result = Countly.instance().events().startEvent(eKeys[0]);
        Assert.assertFalse(result);

        validateTimedEventSize(0, 1);

        endEvent(eKeys[0], null, 1, null);

        Assert.assertEquals(0, moduleEvents.timedEvents.size());
        TestUtils.validateEventInEQ(eKeys[0], null, 1, null, 0.0, 0, 1, "_CLY_", null, "", "");
    }

    /**
     * End an event with empty key
     * "endEvent" function should not work with empty key
     * in memory , timed events and cache queue not contain it
     */
    @Test
    public void endEvent_emptyKey() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);
        Assert.assertFalse(Countly.instance().events().endEvent(""));
        validateTimedEventSize(0, 0);
    }

    /**
     * End an event with null key
     * "endEvent" function should not work with null key
     * in memory , timed events and cache queue not contain it
     */
    @Test
    public void endEvent_nullKey() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);
        Assert.assertFalse(Countly.instance().events().endEvent(null));
        validateTimedEventSize(0, 0);
    }

    /**
     * End a not existing event
     * "endEvent" function should not work with not existing event key
     * in memory , timed events and cache queue not contain it
     */
    @Test
    public void endEvent_notExist() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);
        Assert.assertFalse(Countly.instance().events().endEvent("endEvent_notExist"));
        validateTimedEventSize(0, 0);
    }

    /**
     * End an event with segmentation
     * "endEvent" function should end an event with segmentation
     * in memory , timed events and cache queue should contain it
     */
    @Test
    public void endEvent_withSegmentation() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);

        startEvent(eKeys[0]); // start event to end it
        validateTimedEventSize(0, 1);

        EventImpl timedEvent = moduleEvents.timedEvents.get(eKeys[0]);
        validateEvent(timedEvent, eKeys[0], null, 1, null, null);

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("hair_color", "red");
        segmentation.put("hair_length", "short");
        segmentation.put("chauffeur", "g3chauffeur");

        endEvent(eKeys[0], segmentation, 1, 5.0);

        Assert.assertEquals(0, moduleEvents.timedEvents.size());
        // check event has desired segmentation, an empty peid and a sdk generated id by giving "_CLY_" flag to the function
        TestUtils.validateEventInEQ(eKeys[0], segmentation, 1, 5.0, 0.0, 0, 1, "_CLY_", null, "", "");
    }

    /**
     * End an event with segmentation and negative count
     * "endEvent" function should not end an event with negative count
     * in memory and cache queue should not contain it, timed events should
     * and data should not be set
     */
    @Test
    public void endEvent_withSegmentation_negativeCount() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);

        startEvent(eKeys[0]); // start event to end it
        validateTimedEventSize(0, 1);
        EventImpl timedEvent = moduleEvents.timedEvents.get(eKeys[0]);
        validateEvent(timedEvent, eKeys[0], null, 1, null, null);

        Map<String, Object> segmentation = new ConcurrentHashMap<>();
        segmentation.put("horse_name", "Alice");
        segmentation.put("bet_amount", 300);
        segmentation.put("currency", "Dollar"); //

        endEvent(eKeys[0], segmentation, -7, 67.0);
        validateTimedEventSize(1, 0);
        Assert.assertNull(moduleEvents.timedEvents.get(eKeys[0]));
    }

    /**
     * Cancel an event with empty key
     * "cancelEvent" function should not work with empty key
     * in memory, timed events and cache queue not contain it
     */
    @Test
    public void cancelEvent_emptyKey() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);
        Assert.assertFalse(Countly.instance().events().cancelEvent(""));
        validateTimedEventSize(0, 0);
    }

    /**
     * Cancel an event with null key
     * "cancelEvent" function should not work with null key
     * in memory, timed events and cache queue not contain it
     */
    @Test
    public void cancelEvent_nullKey() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);
        Assert.assertFalse(Countly.instance().events().cancelEvent(null));
        validateTimedEventSize(0, 0);
    }

    /**
     * Cancel a not existing event
     * "cancelEvent" function should not work with not existing event key
     * in memory, timed events and cache queue not contain it
     */
    @Test
    public void cancelEvent_notExist() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);
        Assert.assertFalse(Countly.instance().events().cancelEvent("cancelEvent_notExist"));
        validateTimedEventSize(0, 0);
    }

    /**
     * Cancel an event
     * "cancelEvent" function should cancel an event
     * in memory, timed events and cache queue should contain it
     */
    @Test
    public void cancelEvent() {
        init(TestUtils.getConfigEvents(4));

        validateTimedEventSize(0, 0);

        startEvent(eKeys[0]); // start event to end it
        validateTimedEventSize(0, 1);

        EventImpl timedEvent = moduleEvents.timedEvents.get(eKeys[0]);
        validateEvent(timedEvent, eKeys[0], null, 1, null, null);

        Assert.assertTrue(Countly.instance().events().cancelEvent(eKeys[0]));
        Assert.assertEquals(0, moduleEvents.timedEvents.size());
        TestUtils.validateEQSize(0, moduleEvents.eventQueue);
    }

    @Test
    public void timedEventFlow() throws InterruptedException {
        InternalConfig config = new InternalConfig(TestUtils.getConfigEvents(4));
        config.eventIdGenerator = TestUtils.idGenerator();
        init(config);
        validateTimedEventSize(0, 0);

        startEvent(eKeys[0]); // start event to end it
        validateTimedEventSize(0, 1);

        Thread.sleep(1000);
        startEvent(eKeys[1]); // start event to end it
        validateTimedEventSize(0, 2);

        Thread.sleep(1000);
        endEvent(eKeys[1], null, 3, 15.0);

        Assert.assertEquals(1, moduleEvents.timedEvents.size());
        TestUtils.validateEventInEQ(eKeys[1], null, 3, 15.0, 1.0, 0, 1, TestUtils.keysValues[0], null, "", "");

        endEvent(eKeys[0], null, 2, 4.0);

        Assert.assertEquals(0, moduleEvents.timedEvents.size());
        TestUtils.validateEventInEQ(eKeys[0], null, 2, 4.0, 2.0, 1, 2, TestUtils.keysValues[1], null, "", TestUtils.keysValues[0]);
    }

    /**
     * Recording events with user properties and with flushing events
     * Validating that if a user property set before a recordEvent call it is sent before adding the event to EQ
     * And also user properties packed after flushing events.
     *
     * @throws InterruptedException when sleep is interrupted
     */
    @Test
    public void eventsUserProps() throws InterruptedException {
        init(TestUtils.getConfigEvents(4).setUpdateSessionTimerDelay(2));

        Countly.instance().userProfile().setProperty("before_event", "value1");
        Countly.instance().events().recordEvent(eKeys[0]);

        Map<String, String>[] RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(1, RQ.length);
        Assert.assertEquals(TestUtils.json("custom", TestUtils.map("before_event", "value1")), RQ[0].get("user_details"));
        TestUtils.validateEventInEQ(eKeys[0], null, 1, null, null, 0, 1, "_CLY_", null, "", "");

        Countly.instance().userProfile().setProperty("after_event", "value2");
        Thread.sleep(2500); // wait for the tick
        RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(3, RQ.length);
        Assert.assertTrue(RQ[1].containsKey("events"));
        Assert.assertEquals(TestUtils.json("custom", TestUtils.map("after_event", "value2")), RQ[2].get("user_details"));
    }

    /**
     * Recording events with user properties and with flushing events will not work because reversed
     *
     * @throws InterruptedException when sleep is interrupted
     */
    @Test
    public void eventsUserProps_reversed() throws InterruptedException {
        init(TestUtils.getConfigEvents(4).setUpdateSessionTimerDelay(2).disableAutoSendUserProperties());

        Countly.instance().userProfile().setProperty("before_event", "value1");
        Countly.instance().events().recordEvent(eKeys[0]);

        Map<String, String>[] RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(0, RQ.length);
        TestUtils.validateEventInEQ(eKeys[0], null, 1, null, null, 0, 1, "_CLY_", null, "", "");

        Countly.instance().userProfile().setProperty("after_event", "value2");
        Thread.sleep(2500); // wait for the tick
        RQ = TestUtils.getCurrentRQ();

        Assert.assertEquals(1, RQ.length);
        Assert.assertTrue(RQ[0].containsKey("events"));
    }

    /**
     * Recording events with user properties and with flushing events
     * Validating that if a user property save called, it flushes EQ before saving user properties
     */
    @Test
    public void eventsUserProps_propsSave() {
        init(TestUtils.getConfigEvents(4));

        Countly.instance().events().recordEvent(eKeys[0]);

        Map<String, String>[] RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(0, RQ.length);
        TestUtils.validateEventInEQ(eKeys[0], null, 1, null, null, 0, 1, "_CLY_", null, "", "");

        Countly.instance().userProfile().setProperty("after_event", "value2");
        Countly.instance().userProfile().save();

        RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(2, RQ.length);
        Assert.assertTrue(RQ[0].containsKey("events"));
        Assert.assertEquals(TestUtils.json("custom", TestUtils.map("after_event", "value2")), RQ[1].get("user_details"));
    }

    /**
     * Recording events with user properties and with flushing events
     * Validating that if a user property save called, it does not flush EQ before saving user properties
     */
    @Test
    public void eventsUserProps_propsSave_reversed() {
        init(TestUtils.getConfigEvents(4).disableAutoSendUserProperties());

        Countly.instance().events().recordEvent(eKeys[0]);

        Map<String, String>[] RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(0, RQ.length);
        TestUtils.validateEventInEQ(eKeys[0], null, 1, null, null, 0, 1, "_CLY_", null, "", "");

        Countly.instance().userProfile().setProperty("after_event", "value2");
        Countly.instance().userProfile().save();

        RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(1, RQ.length);
        Assert.assertEquals(TestUtils.json("custom", TestUtils.map("after_event", "value2")), RQ[0].get("user_details"));
    }

    /**
     * Validate that user properties are sent with timer tick if no events are recorded
     */
    @Test
    public void eventsUserProps_timer() throws InterruptedException {
        init(TestUtils.getConfigEvents(4).setUpdateSessionTimerDelay(2));

        Countly.instance().userProfile().setProperty("before_timer", "value1");

        Map<String, String>[] RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(0, RQ.length);

        Thread.sleep(2500); // wait for the tick
        RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(1, RQ.length);
        Assert.assertEquals(TestUtils.json("custom", TestUtils.map("before_timer", "value1")), RQ[0].get("user_details"));
    }

    /**
     * Validate that user properties does not send with timer tick if no events are recorded
     */
    @Test
    public void eventsUserProps_timer_reversed() throws InterruptedException {
        init(TestUtils.getConfigEvents(4).setUpdateSessionTimerDelay(2).disableAutoSendUserProperties());

        Countly.instance().userProfile().setProperty("before_timer", "value1");

        Map<String, String>[] RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(0, RQ.length);

        Thread.sleep(2500); // wait for the tick
        RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(0, RQ.length);
    }

    /**
     * JSON has no NaN and no infinity. Such a number is left out of an event, whose other values are sent, and the later
     * events are sent too.
     */
    @Test
    public void recordEvent_numbersThatAreNotFinite() {
        init(TestUtils.getConfigEvents(4));
        Countly.instance().events().recordEvent("with_them", TestUtils.map("nan", Double.NaN, "infinite", Float.NEGATIVE_INFINITY, "price", 1.5,
            "huge", new BigDecimal("1e400"), "list", Arrays.asList(1, Double.POSITIVE_INFINITY)), 1, Double.NaN, Double.POSITIVE_INFINITY);
        Countly.instance().events().recordEvent("later");
        moduleEvents.addEventsToRequestQ(null);

        JSONArray sent = new JSONArray(TestUtils.getCurrentRQ()[0].get("events"));
        Assert.assertEquals(2, sent.length());
        JSONObject withThem = sent.getJSONObject(0);
        Assert.assertFalse(withThem.has("sum") || withThem.has("dur"));
        JSONObject sentSegmentation = withThem.getJSONObject("segmentation");
        Assert.assertEquals(TestUtils.map("price", 1.5, "huge", 1, "list", 1).keySet(), sentSegmentation.keySet());
        Assert.assertEquals("[1]", sentSegmentation.getJSONArray("list").toString());
        Assert.assertEquals("later", sent.getJSONObject(1).getString("key"));
    }

    private void validateTimedEventSize(int expectedQueueSize, int expectedTimedEventSize) {
        TestUtils.validateEQSize(expectedQueueSize, TestUtils.getCurrentEQ(), moduleEvents.eventQueue);
        Assert.assertEquals(expectedTimedEventSize, moduleEvents.timedEvents.size());
    }

    private void endEvent(String key, Map<String, Object> segmentation, int count, Double sum) {
        boolean result = Countly.instance().events().endEvent(key, segmentation, count, sum);
        Assert.assertTrue(result);
    }

    private void startEvent(String key) {
        boolean result = Countly.instance().events().startEvent(key);
        Assert.assertTrue(result);
    }
}
