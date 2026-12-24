package ly.count.sdk.java.internal.ai;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestAccess;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * The calls that the adapters observe, from their start to their record: whose they are, and what becomes of the ones
 * that are still open when the SDK stops, its user changes or the app drops the answer.
 */
@RunWith(JUnit4.class)
public class AiStartedCallTests {

    private static final String INTERACTION = "[CLY]_llm_interaction";
    private final AtomicInteger asked = new AtomicInteger();

    /**
     * Starts each test without stored state.
     */
    @Before
    public void setUp() {
        AiTestAccess.cleanState();
    }

    /**
     * Stops the SDK and removes what it stored.
     */
    @After
    public void tearDown() {
        Countly.instance().init(AiTestAccess.baseConfig());
        Countly.instance().halt();
    }

    /**
     * In backend mode the providers are asked once, when the call starts: the user and the run of the app's thread are
     * other ones when the call ends.
     */
    @Test
    public void whoseCallItIs_isSettledWhenItStarts() {
        Config config = backendConfig();
        config.ai.setObservabilityLevel(1).ai.setDeviceIdProvider(() -> "user-" + asked.incrementAndGet()).ai.setRunIdProvider(() -> "run-" + asked.get());
        Countly.instance().init(config);

        AiStartedCall first = start();
        AiStartedCall second = start();
        AiPromptInfo info = first.recordInteraction(call("m1"));
        second.recordToolCalls(new AiToolRun(second.runId(), Collections.singletonList(new AiToolCall("lookup"))));

        Assert.assertEquals(2, asked.get());
        Assert.assertEquals("user-1", first.deviceId());
        Assert.assertEquals("run-1", first.runId());
        Assert.assertEquals("run-1", info.getRunId());
        Assert.assertEquals("user-2", second.deviceId());
        Map<String, List<String>> expected = new LinkedHashMap<>();
        expected.put("user-1", Collections.singletonList(INTERACTION));
        expected.put("user-2", Collections.singletonList("[CLY]_llm_tool_used"));
        Assert.assertEquals(expected, AiTestAccess.backendEventKeys());
    }

    /**
     * What the app gave for a call wins over the providers, and a call can name its own user and run.
     */
    @Test
    public void givenIds_winOverTheProviders() {
        Config config = backendConfig();
        config.ai.setDeviceIdProvider(() -> "user-" + asked.incrementAndGet()).ai.setRunIdProvider(() -> "run-" + asked.incrementAndGet());
        Countly.instance().init(config);

        AiStartedCall started = AiAdapterCalls.start("openai", "9.9.9", "given-user", "given-run");
        AiPromptInfo ofTheStart = started.recordInteraction(call("m1"));
        AiPromptInfo own = started.recordInteraction(call("m2").setDeviceId("own-user").setRunId("own-run"));

        Assert.assertEquals(0, asked.get());
        Assert.assertEquals("given-run", ofTheStart.getRunId());
        Assert.assertEquals("own-run", own.getRunId());
        Assert.assertEquals(new HashSet<>(Arrays.asList("given-user", "own-user")), AiTestAccess.backendEventKeys().keySet());
    }

    /**
     * Without an ID of the app every started call is a run of its own, and in client mode it has no device ID.
     */
    @Test
    public void aStartedCall_isARunOfItsOwn() {
        Countly.instance().init(config());

        AiStartedCall first = start();
        AiStartedCall second = start();

        Assert.assertNull(first.deviceId());
        Assert.assertEquals(36, first.runId().length());
        Assert.assertNotEquals(first.runId(), second.runId());
        Assert.assertEquals(first.runId(), first.recordInteraction(call("m1")).getRunId());
        Assert.assertEquals("openai", AiTestAccess.storedEvents().get(0).segmentation.get("sdk_adapter"));
        Assert.assertEquals("9.9.9", AiTestAccess.storedEvents().get(0).segmentation.get("sdk_version"));
    }

    /**
     * A stop has the calls recorded that are still open, in their order, and stores them for the next start.
     */
    @Test
    public void stop_recordsTheCallsThatAreStillOpen() {
        Countly.instance().init(config());
        OpenCall first = new OpenCall(start(), "m1");
        OpenCall ended = new OpenCall(start(), "m2");
        OpenCall last = new OpenCall(start(), "m3");
        ended.end();

        Countly.instance().stop();

        Assert.assertEquals(Arrays.asList("m2 success", "m1 incomplete", "m3 incomplete"), recorded());
        Assert.assertEquals(Collections.singletonList(false), first.dropped);
        Assert.assertEquals(Collections.emptyList(), ended.dropped);
        Assert.assertEquals(Collections.singletonList(false), last.dropped);
    }

    /**
     * An open call that can't be recorded keeps neither the others nor the stop back.
     */
    @Test
    public void aCallThatCantBeRecorded_keepsNoOtherBack() {
        Countly.instance().init(config());
        start().keep(dropped -> {
            throw new IllegalStateException("broken");
        }, null);
        new OpenCall(start(), "m2");

        Countly.instance().stop();

        Assert.assertEquals(Collections.singletonList("m2 incomplete"), recorded());
        Assert.assertFalse(Countly.isInitialized());
    }

    /**
     * A change to another user has the open calls recorded first, so they are sent for the user who started them.
     */
    @Test
    public void aChangeOfTheUser_recordsTheOpenCallsForTheUserWhoStartedThem() {
        Countly.instance().init(config().setCustomDeviceId("user-1"));
        OpenCall open = new OpenCall(start(), "m1");

        Countly.instance().deviceId().changeWithoutMerge("user-2");
        open.end();

        Assert.assertEquals(Collections.singletonList("user-1 m1 incomplete"), sent());
        Assert.assertEquals(Collections.emptyList(), recorded());
    }

    /**
     * A change with a merge keeps the user, so an open call goes on.
     */
    @Test
    public void aMergeOfTheUser_keepsACallOpen() {
        Countly.instance().init(config().setCustomDeviceId("user-1"));
        OpenCall open = new OpenCall(start(), "m1");

        Countly.instance().deviceId().changeWithMerge("user-2");
        Assert.assertEquals(Collections.emptyList(), recorded());
        open.end();

        Assert.assertEquals(Collections.singletonList("m1 success"), recorded());
        Assert.assertEquals(Collections.emptyList(), open.dropped);
    }

    /**
     * Backend mode has a user for each call, so a change of the SDK's own device ID ends none.
     */
    @Test
    public void backendMode_keepsCallsOpenWhenTheSdksDeviceIdChanges() {
        Countly.instance().init(backendConfig().setCustomDeviceId("server-1"));
        OpenCall open = new OpenCall(start(), "m1");

        Countly.instance().deviceId().changeWithoutMerge("server-2");

        Assert.assertEquals(Collections.emptyList(), open.dropped);
        Assert.assertEquals(Collections.emptyMap(), AiTestAccess.backendEventKeys());
    }

    /**
     * halt() clears all data: a call that was open is not recorded, also not into an SDK that starts later. The log says
     * why.
     */
    @Test
    public void halt_forgetsTheOpenCalls() {
        for (Config config : new Config[] { config(), backendConfig() }) {
            List<String> reasons = new ArrayList<>();
            config.setLogListener((message, level) -> {
                if (message.contains("the SDK was stopped before the call ended")) {
                    reasons.add(message);
                }
            });
            Countly.instance().init(config);
            OpenCall open = new OpenCall(start(), "m1");

            Countly.instance().halt();
            Assert.assertEquals(Collections.emptyList(), open.dropped);
            Countly.instance().init(config());
            Assert.assertNull(open.end());

            Assert.assertEquals(Collections.emptyList(), recorded());
            Assert.assertEquals(reasons.toString(), 1, reasons.size());
            Countly.instance().halt();
        }
    }

    /**
     * An answer that the app dropped without closing it is recorded when the SDK's timer ticks. The next call does not
     * record it: the prompt callback would run in the middle of it, for another user.
     */
    @Test(timeout = 30_000)
    public void aDroppedAnswer_isRecordedByTheTimer() {
        Countly.instance().init(config());
        List<Object> readByApp = new ArrayList<>(Arrays.asList(new Object(), new Object()));
        OpenCall first = new OpenCall(start(), "m1");
        OpenCall second = new OpenCall(start(), "m2");
        first.start.keep(first, readByApp.get(0));
        second.start.keep(second, readByApp.get(1));
        AiTestAccess.tick();
        Assert.assertEquals(Collections.emptyList(), recorded());

        readByApp.set(0, null);
        while (first.dropped.isEmpty()) {
            System.gc();
            AiTestAccess.tick();
        }
        Assert.assertEquals(Collections.singletonList("m1 incomplete"), recorded());
        WeakReference<Object> last = new WeakReference<>(readByApp.set(1, null));
        while (last.get() != null) {
            System.gc();
        }
        start().keep(dropped -> {
        }, null);
        Assert.assertEquals(Collections.singletonList("m1 incomplete"), recorded());
        while (second.dropped.isEmpty()) {
            AiTestAccess.tick();
        }

        Assert.assertEquals(Arrays.asList("m1 incomplete", "m2 incomplete"), recorded());
        Assert.assertEquals(Collections.singletonList(true), first.dropped);
        Assert.assertEquals(Collections.singletonList(true), second.dropped);
    }

    /**
     * A call that ended is not kept: a process that makes calls for days would keep them all.
     */
    @Test(timeout = 30_000)
    public void aCallThatEnded_isNotKept() {
        Countly.instance().init(config());
        OpenCall ended = new OpenCall(start(), "m1");
        ended.end();
        WeakReference<OpenCall> kept = new WeakReference<>(ended);
        ended = null;

        while (kept.get() != null) {
            System.gc();
        }

        Assert.assertEquals(Collections.singletonList("m1 success"), recorded());
    }

    /**
     * The app can stop the SDK in its prompt callback, also while a stop records the open calls.
     */
    @Test(timeout = 30_000)
    public void aStopFromThePromptCallback_works() {
        for (boolean clear : new boolean[] { false, true }) {
            Config config = config();
            config.ai.setPromptCallback(info -> Countly.stop(clear));
            Countly.instance().init(config);
            OpenCall first = new OpenCall(start(), "m1");
            OpenCall second = new OpenCall(start(), "m2");

            Countly.instance().stop();

            Assert.assertFalse(Countly.isInitialized());
            Assert.assertEquals(Collections.singletonList(false), first.dropped);
            Assert.assertEquals(Collections.singletonList(false), second.dropped);
            Assert.assertEquals(clear ? Collections.emptyList() : Arrays.asList("m1 incomplete", "m2 incomplete"), recorded());
            Countly.instance().init(config());
            Countly.instance().halt();
        }
    }

    /**
     * The app can change the user in its prompt callback, also while a change records the open calls: the last change
     * decides.
     */
    @Test(timeout = 30_000)
    public void aChangeOfTheUserFromThePromptCallback_works() {
        Config config = config().setCustomDeviceId("user-1");
        config.ai.setPromptCallback(info -> Countly.instance().deviceId().changeWithoutMerge("user-2"));
        Countly.instance().init(config);
        new OpenCall(start(), "m1");

        Countly.instance().deviceId().changeWithoutMerge("user-3");

        Assert.assertEquals(Collections.singletonList("user-1 m1 incomplete"), sent());
        Assert.assertEquals("user-3", Countly.instance().deviceId().getID());
    }

    /**
     * Another thread can change the user while the prompt callback of the app runs. The callback runs on the thread that
     * ended the call, so nothing may hold a lock there that the change needs, or the two threads wait for each other.
     */
    @Test(timeout = 30_000)
    public void aChangeOfTheUserWhileThePromptCallbackRuns_doesNotHang() {
        List<Boolean> changedInTime = new CopyOnWriteArrayList<>();
        CountDownLatch changed = new CountDownLatch(1);
        Config config = config().setCustomDeviceId("user-1");
        config.ai.setPromptCallback(info -> {
            new Thread(() -> {
                Countly.instance().deviceId().changeWithoutMerge("user-2");
                changed.countDown();
            }).start();
            try {
                changedInTime.add(changed.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                changedInTime.add(false);
            }
        });
        Countly.instance().init(config);
        OpenCall open = new OpenCall(start(), "m1");

        open.end();

        Assert.assertEquals(Collections.singletonList(true), changedInTime);
        Assert.assertEquals(Collections.singletonList("user-1 m1 success"), sent());
        Assert.assertEquals("user-2", Countly.instance().deviceId().getID());
    }

    /**
     * Without a running SDK nothing is observed.
     */
    @Test
    public void whileTheSdkDoesNotRun_noCallStarts() {
        Assert.assertNull(start());
    }

    /**
     * An adapter says in the SDK's log what it can't observe, and says nothing while no SDK runs.
     */
    @Test
    public void aWarningOfAnAdapter_goesToTheLog() {
        List<String> warnings = new ArrayList<>();
        AiAdapterCalls.warn("openai", "nobody hears this");
        Countly.instance().init(config().setLogListener((message, level) -> {
            if (level == Config.LoggingLevel.WARN && message.contains("openai")) {
                warnings.add(message);
            }
        }));

        AiAdapterCalls.warn("openai", "the client can't be observed");

        Assert.assertEquals(Collections.singletonList("[ModuleAi] openai, the client can't be observed"), warnings);
    }

    /**
     * Starts a call of an adapter that gives no IDs.
     *
     * @return the started call, {@code null} while the SDK does not run
     */
    private static AiStartedCall start() {
        return AiAdapterCalls.start("openai", "9.9.9", null, null);
    }

    /**
     * A model call without an outcome.
     *
     * @param model the model, to tell the calls apart
     * @return the call
     */
    private static AiInteraction call(String model) {
        return new AiInteraction().setModel(model);
    }

    /**
     * The configuration of an AI test: events enabled, a queue that holds every event of a test.
     *
     * @return the configuration
     */
    private static Config config() {
        return AiTestAccess.eventsConfig(1000);
    }

    /**
     * The configuration of a backend mode test.
     *
     * @return the configuration
     */
    private static Config backendConfig() {
        return new Config(AiTestAccess.SERVER_URL, AiTestAccess.SERVER_APP_KEY, AiTestAccess.storage()).enableBackendMode().disableHealthCheck()
            .disableSdkBehaviorSettingsUpdates().enableFeatures(Config.Feature.Events).setEventQueueSizeToSend(1000);
    }

    /**
     * The model calls in the stored event queue, in order.
     *
     * @return the model and the status of each
     */
    private static List<String> recorded() {
        List<String> found = new ArrayList<>();
        for (AiTestAccess.Event event : AiTestAccess.storedEvents()) {
            found.add(event.segmentation.get("model") + " " + event.segmentation.get("status"));
        }
        return found;
    }

    /**
     * The model calls in the stored requests, in order.
     *
     * @return the device ID of the request, the model and the status of each
     */
    private static List<String> sent() {
        List<String> found = new ArrayList<>();
        for (Map<String, String> request : AiTestAccess.storedRequests()) {
            JSONArray events = new JSONArray(request.getOrDefault("events", "[]"));
            for (int i = 0; i < events.length(); i++) {
                JSONObject segmentation = events.getJSONObject(i).getJSONObject("segmentation");
                found.add(request.get("device_id") + " " + segmentation.get("model") + " " + segmentation.get("status"));
            }
        }
        return found;
    }

    /**
     * A call as an adapter observes it: recorded once, by its own end or by the SDK.
     */
    private static final class OpenCall implements AiOpenCalls {
        final AiStartedCall start;
        final String model;
        final List<Boolean> dropped = new ArrayList<>();
        private final AtomicBoolean done = new AtomicBoolean();

        /**
         * Starts to observe a call.
         *
         * @param start the start of the call
         * @param model the model, to tell the calls apart
         */
        OpenCall(AiStartedCall start, String model) {
            this.start = start;
            this.model = model;
            start.keep(this, null);
        }

        /**
         * Ends the call with a success.
         *
         * @return the IDs of the record, {@code null} when nothing was recorded
         */
        AiPromptInfo end() {
            return finish(AiStatus.SUCCESS);
        }

        /**
         * Records the call as incomplete.
         *
         * @param dropped whether the app dropped the answer
         */
        @Override
        public void finishOpen(boolean dropped) {
            this.dropped.add(dropped);
            finish(AiStatus.INCOMPLETE);
        }

        /**
         * Records the call once.
         *
         * @param status the outcome
         * @return the IDs of the record, {@code null} when nothing was recorded
         */
        private AiPromptInfo finish(AiStatus status) {
            if (!done.compareAndSet(false, true)) {
                return null;
            }
            start.forget(this);
            return start.recordInteraction(call(model).setStatus(status));
        }
    }
}
