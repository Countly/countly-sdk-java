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
import java.util.concurrent.locks.LockSupport;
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
 * that are still open when the SDK stops, its user changes, the consent for events is removed or the app drops the answer.
 */
@RunWith(JUnit4.class)
public class AiStartedCallTests {

    private static final String INTERACTION = "[CLY]_llm_interaction";
    private final AtomicInteger asked = new AtomicInteger();
    private final List<Thread> others = new CopyOnWriteArrayList<>();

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
     * A blank device ID names nobody, so the call goes to the user of its start. The provider is not asked again: the thread that
     * ends the call can serve another user by then.
     */
    @Test
    public void aBlankDeviceId_namesNobody() {
        for (String blank : new String[] { "", " " }) {
            Config config = backendConfig();
            config.ai.setObservabilityLevel(1).ai.setDeviceIdProvider(() -> "user-" + asked.incrementAndGet());
            Countly.instance().init(config);

            AiStartedCall started = AiAdapterCalls.start("openai", "9.9.9", "given-user", "given-run");
            started.recordInteraction(call("m1").setDeviceId(blank));
            started.recordToolCalls(new AiToolRun("given-run", Collections.singletonList(new AiToolCall("lookup"))).setDeviceId(blank));

            Assert.assertEquals(0, asked.get());
            Assert.assertEquals(Collections.singletonMap("given-user", Arrays.asList(INTERACTION, "[CLY]_llm_tool_used")), AiTestAccess.backendEventKeys());
            Countly.instance().halt();
        }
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
     * A device ID that brings no other user keeps a call open: the current one, none, and the first one of the app.
     */
    @Test
    public void aDeviceIdThatBringsNoOtherUser_keepsACallOpen() {
        for (Config config : new Config[] { config().setCustomDeviceId("user-1"), generatedIdConfig() }) {
            AiTestAccess.cleanState();
            Countly.instance().init(config);
            OpenCall open = new OpenCall(start(), "m1");

            Countly.instance().deviceId().setID("user-1");
            for (String id : new String[] { "user-1", "", null }) {
                Countly.instance().deviceId().changeWithoutMerge(id);
                Countly.instance().deviceId().setID(id);
            }

            Assert.assertEquals("user-1", Countly.instance().deviceId().getID());
            Assert.assertNotNull(open.end());
            Assert.assertEquals(Collections.emptyList(), open.dropped);
            Assert.assertEquals(Collections.singletonList("m1 success"), recorded());
        }
    }

    /**
     * Another thread can change the user at any moment of a record. The change comes before the record or after it, so the
     * events of the call stay together, and with the user who made it.
     */
    @Test(timeout = 30_000)
    public void aChangeOfTheUserWhileACallIsRecorded_waitsForAllOfItsEvents() throws InterruptedException {
        for (String moment : new String[] { "[ModuleAi] openai, a value of [300]", "[ModuleEvents] recordAiEvents, Recording event", "[EventQueue] Adding event" }) {
            AiTestAccess.cleanState();
            Config config = config().setCustomDeviceId("user-1");
            config.ai.setObservabilityLevel(1);
            Countly.instance().init(atTheLine(config, moment, () -> Countly.instance().deviceId().changeWithoutMerge("user-2")));
            AiStartedCall started = start();

            started.recordInteraction(call("m1").setStatus(AiStatus.ERROR).setError(String.join("", Collections.nCopies(300, "x")))
                .setTools(Arrays.asList(new AiToolCall("first"), new AiToolCall("second"))));
            waitForTheOthers();

            Assert.assertEquals(moment, Arrays.asList("user-1 m1 error", "user-1 null unknown", "user-1 null unknown"), sent());
            Assert.assertEquals(moment, Collections.emptyList(), recorded());
            Assert.assertEquals("user-2", Countly.instance().deviceId().getID());
        }
    }

    /**
     * An adapter notes that a call is over and records it in one step. A change of the user on another thread waits for the
     * step, so the call is neither lost nor recorded a second time as incomplete.
     */
    @Test(timeout = 30_000)
    public void aChangeOfTheUserWhileAnAdapterEndsACall_waitsForItsRecord() throws InterruptedException {
        Countly.instance().init(config().setCustomDeviceId("user-1"));
        OpenCall open = new OpenCall(start(), "m1");

        open.start.inOnePiece(() -> {
            onAnotherThread(() -> Countly.instance().deviceId().changeWithoutMerge("user-2"));
            open.end();
        });
        waitForTheOthers();

        Assert.assertEquals(Collections.singletonList("user-1 m1 success"), sent());
        Assert.assertEquals(Collections.emptyList(), open.dropped);
    }

    /**
     * The same for the tools that a framework runs: all of them belong to the user who was there when the record began.
     */
    @Test(timeout = 30_000)
    public void aChangeOfTheUserWhileToolCallsAreRecorded_waitsForAllOfThem() throws InterruptedException {
        Config config = config().setCustomDeviceId("user-1");
        config.ai.setObservabilityLevel(1);
        Countly.instance().init(atTheLine(config, "[ModuleEvents] recordAiEvents, Recording event", () -> Countly.instance().deviceId().changeWithoutMerge("user-2")));
        AiStartedCall started = start();

        started.recordToolCalls(new AiToolRun(started.runId(), Arrays.asList(new AiToolCall("first"), new AiToolCall("second"))));
        waitForTheOthers();

        Assert.assertEquals(Arrays.asList("user-1 null unknown", "user-1 null unknown"), sent());
        Assert.assertEquals(Collections.emptyList(), recorded());
    }

    /**
     * A change of the user can be the first to find that the app dropped an answer. The adapter is told that it did.
     */
    @Test(timeout = 30_000)
    public void aDroppedAnswerThatAChangeOfTheUserFinds_endsAsDropped() {
        Countly.instance().init(config().setCustomDeviceId("user-1"));
        Object[] answer = { new Object() };
        OpenCall open = new OpenCall(start(), "m1");
        open.start.keep(open, answer[0]);
        WeakReference<Object> readByApp = new WeakReference<>(answer[0]);
        answer[0] = null;
        while (readByApp.get() != null) {
            System.gc();
        }
        // the collector tells the SDK a moment after the object is gone
        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(300));

        Countly.instance().deviceId().changeWithoutMerge("user-2");

        Assert.assertEquals(Collections.singletonList(true), open.dropped);
        Assert.assertEquals(Collections.singletonList("user-1 m1 incomplete"), sent());
    }

    /**
     * The prompt callback of the app can record a call too, which has a prompt callback of its own.
     */
    @Test(timeout = 30_000)
    public void aPromptCallbackThatRecordsACall_isCalledForThatOneToo() {
        List<String> told = new ArrayList<>();
        Config config = config();
        config.ai.setPromptCallback(info -> {
            told.add(info.getModel());
            if (told.size() < 3) {
                start().recordInteraction(call("m" + (told.size() + 1)));
            }
        });
        Countly.instance().init(config);

        start().recordInteraction(call("m1"));

        Assert.assertEquals(Arrays.asList("m1", "m2", "m3"), told);
    }

    /**
     * A step of an adapter fails after it recorded a call. The app is still told about that one.
     */
    @Test(timeout = 30_000)
    public void aStepThatFailsAfterARecord_stillRunsThePromptCallback() {
        List<String> told = new ArrayList<>();
        Config config = config();
        config.ai.setPromptCallback(info -> told.add(info.getModel()));
        Countly.instance().init(config);
        AiStartedCall started = start();

        Assert.assertThrows(IllegalStateException.class, () -> started.inOnePiece(() -> {
            started.recordInteraction(call("m1"));
            throw new IllegalStateException("the step fails");
        }));

        Assert.assertEquals(Collections.singletonList("m1"), told);
    }

    /**
     * The app drops an answer while a change of the user is on its way, and the timer finds it. The call is recorded for the
     * user who made it, by the change or by the timer.
     */
    @Test(timeout = 30_000)
    public void anAnswerDroppedDuringAChangeOfTheUser_isRecorded() throws InterruptedException {
        Countly.instance().init(config().setCustomDeviceId("user-1"));
        Object[] answer = { new Object() };
        List<OpenCall> calls = new CopyOnWriteArrayList<>();
        // the first call that the change ends
        start().keep(dropped -> {
            answer[0] = null;
            onAnotherThread(() -> {
                while (calls.get(0).dropped.isEmpty()) {
                    System.gc();
                    AiTestAccess.tick();
                }
            }, 2000);
        }, null);
        calls.add(new OpenCall(start(), "m1"));
        calls.get(0).start.keep(calls.get(0), answer[0]);

        Countly.instance().deviceId().changeWithoutMerge("user-2");
        waitForTheOthers();

        Assert.assertEquals(Collections.singletonList("user-1 m1 incomplete"), sent());
        Assert.assertEquals(Collections.emptyList(), recorded());
    }

    /**
     * The library sends the request after the adapter told the SDK about the call. A user change before that comes before the
     * call, which belongs to the next user then.
     */
    @Test
    public void aChangeOfTheUserBeforeTheRequest_comesBeforeTheCall() {
        Countly.instance().init(config().setCustomDeviceId("user-1"));
        AiStartedCall started = start();

        Countly.instance().deviceId().changeWithoutMerge("user-2");
        OpenCall open = new OpenCall(started, "m1");
        started.keep(open, new Object());
        Assert.assertNotNull(open.end());

        Assert.assertEquals(Collections.singletonList("m1 success"), recorded());
        Assert.assertEquals(Collections.emptyList(), sent());
    }

    /**
     * An adapter tells the SDK about a call again once the app has the object it reads the answer from. That does not bring a
     * call to the next user.
     */
    @Test
    public void aCallThatIsKeptAgainAfterAChangeOfTheUser_staysWithTheUserWhoStartedIt() {
        Countly.instance().init(config().setCustomDeviceId("user-1"));
        OpenCall open = new OpenCall(start(), "m1");

        Countly.instance().deviceId().changeWithoutMerge("user-2");
        open.start.keep(open, new Object());
        Assert.assertNull(open.start.recordInteraction(call("m2")));

        Assert.assertEquals(Collections.singletonList("user-1 m1 incomplete"), sent());
        Assert.assertEquals(Collections.emptyList(), recorded());
    }

    /**
     * What the app records itself has no start, so it is recorded for the user of that moment and never lost.
     */
    @Test(timeout = 30_000)
    public void aChangeOfTheUserWhileTheAppRecordsACall_doesNotLoseIt() throws InterruptedException {
        Countly.instance().init(atTheLine(config().setCustomDeviceId("user-1"), "[ModuleAi] recordInteraction, a value of [300]",
            () -> Countly.instance().deviceId().changeWithoutMerge("user-2")));

        Assert.assertNotNull(Countly.instance().ai().recordInteraction(call("m1").setError(String.join("", Collections.nCopies(300, "x")))));
        waitForTheOthers();

        Assert.assertEquals(Collections.singletonList("m1 unknown"), recorded());
        Assert.assertEquals("user-2", Countly.instance().deviceId().getID());
    }

    /**
     * The same while the run ID provider of the app runs: the call goes to the next user. It is not recorded when the other
     * thread takes the consent away.
     */
    @Test(timeout = 30_000)
    public void aChangeOnAnotherThreadWhileTheRunIdProviderRuns_doesNotLoseTheCall() throws InterruptedException {
        for (boolean takesTheConsent : new boolean[] { false, true }) {
            AiTestAccess.cleanState();
            Config config = config().setCustomDeviceId("user-1").setRequiresConsent(takesTheConsent);
            config.ai.setRunIdProvider(() -> {
                onAnotherThread(takesTheConsent ? () -> Countly.onConsentRemoval(Config.Feature.Events) : () -> Countly.instance().deviceId().changeWithoutMerge("user-2"), 5000);
                return "run-1";
            });
            Countly.instance().init(config);
            if (takesTheConsent) {
                Countly.onConsent(Config.Feature.Events);
            }

            AiPromptInfo info = Countly.instance().ai().recordInteraction(call("m1"));
            waitForTheOthers();

            Assert.assertEquals(takesTheConsent, info == null);
            Assert.assertEquals(takesTheConsent ? Collections.emptyList() : Collections.singletonList("m1 unknown"), recorded());
            Assert.assertEquals(Collections.emptyList(), sent());
        }
    }

    /**
     * What the user allows begins with the yes, also for a call that the app records itself: one that it tells before that is
     * not recorded, although the consent is there when its events are ready.
     */
    @Test(timeout = 30_000)
    public void aConsentGivenWhileTheAppRecordsACall_comesTooLateForIt() throws InterruptedException {
        Countly.instance().init(atTheLine(config().setRequiresConsent(true), "[ModuleAi] recordInteraction, a value of [300]", () -> Countly.onConsent(Config.Feature.Events)));

        Assert.assertNull(Countly.instance().ai().recordInteraction(call("m1").setError(String.join("", Collections.nCopies(300, "x")))));
        waitForTheOthers();
        Assert.assertNotNull(Countly.instance().ai().recordInteraction(call("m2")));

        Assert.assertEquals(Collections.singletonList("m2 unknown"), recorded());
    }

    /**
     * The prompt callback of a call that a user change ends can wait for another thread that makes a call.
     */
    @Test(timeout = 30_000)
    public void aCallOnAnotherThreadWhileThePromptCallbackRuns_doesNotHang() throws InterruptedException {
        List<Boolean> recordedInTime = new CopyOnWriteArrayList<>();
        Config config = config().setCustomDeviceId("user-1");
        config.ai.setPromptCallback(info -> {
            if (info.getModel().equals("m1")) {
                Thread other = onAnotherThread(() -> new OpenCall(start(), "m2").end(), 5000);
                recordedInTime.add(!other.isAlive());
            }
        });
        Countly.instance().init(config);
        new OpenCall(start(), "m1");

        Countly.instance().deviceId().changeWithoutMerge("user-2");
        waitForTheOthers();

        Assert.assertEquals(Collections.singletonList(true), recordedInTime);
        Assert.assertEquals(Arrays.asList("user-1 m1 incomplete", "user-1 m2 success"), sent());
        Assert.assertEquals("user-2", Countly.instance().deviceId().getID());
    }

    /**
     * A change of the user and a stop run the prompt callback for the calls that they end. It still finds the user whose call it
     * is, and it can wait for another thread that uses the SDK or stops it too.
     */
    @Test(timeout = 60_000)
    public void aThreadThatUsesTheSdkWhileThePromptCallbackRuns_doesNotHang() throws InterruptedException {
        Runnable stop = () -> Countly.instance().stop();
        List<Runnable> endings = Arrays.asList(
            () -> Countly.instance().deviceId().changeWithoutMerge("user-2"),
            () -> Countly.instance().logout(),
            stop);
        for (Runnable ending : endings) {
            AiTestAccess.cleanState();
            List<String> seen = new CopyOnWriteArrayList<>();
            // without a device ID of the app, so that a logout brings another user
            Config config = generatedIdConfig();
            config.ai.setPromptCallback(info -> {
                String user = Countly.instance().deviceId().getID();
                Thread other = onAnotherThread(ending == stop ? stop : () -> Countly.instance().deviceId().getID(), 5000);
                seen.add(user + (other.isAlive() ? " waits" : " is done"));
            });
            Countly.instance().init(config);
            String user = Countly.instance().deviceId().getID();
            new OpenCall(start(), "m1");

            ending.run();
            waitForTheOthers();

            Assert.assertEquals(Collections.singletonList(user + " is done"), seen);
            if (ending == stop) {
                Assert.assertEquals(Collections.singletonList("m1 incomplete"), recorded());
            } else {
                Assert.assertEquals(Collections.singletonList(user + " m1 incomplete"), sent());
            }
        }
    }

    /**
     * A call that the prompt callback of a user change starts belongs to the user whom the SDK still has then. The change ends
     * it too, and its own callback runs after the change.
     */
    @Test
    public void aCallThatStartsInThePromptCallbackOfAUserChange_belongsToTheUserWhoIsStillThere() {
        List<Runnable> changes = Arrays.asList(
            () -> Countly.instance().deviceId().changeWithoutMerge("user-2"),
            () -> Countly.instance().deviceId().setID("user-2"));
        for (Runnable change : changes) {
            AiTestAccess.cleanState();
            List<String> told = new ArrayList<>();
            Config config = config().setCustomDeviceId("user-1");
            config.ai.setPromptCallback(info -> {
                told.add(Countly.instance().deviceId().getID() + " " + info.getModel());
                if (info.getModel().equals("m1")) {
                    new OpenCall(start(), "m2");
                }
            });
            Countly.instance().init(config);
            new OpenCall(start(), "m1");

            change.run();

            Assert.assertEquals(Arrays.asList("user-1 m1", "user-2 m2"), told);
            Assert.assertEquals(Arrays.asList("user-1 m1 incomplete", "user-1 m2 incomplete"), sent());
            Assert.assertEquals(Collections.emptyList(), recorded());
        }
    }

    /**
     * An error in the prompt callback of the app stops neither the change of the user nor the record of the other calls.
     */
    @Test
    public void anErrorInThePromptCallback_doesNotStopTheChangeOfTheUser() {
        List<String> told = new ArrayList<>();
        Config config = config().setCustomDeviceId("user-1");
        config.ai.setPromptCallback(info -> {
            told.add(info.getModel());
            throw new StackOverflowError();
        });
        Countly.instance().init(config);
        new OpenCall(start(), "m1");
        new OpenCall(start(), "m2");

        Countly.instance().deviceId().changeWithoutMerge("user-2");

        Assert.assertEquals(Arrays.asList("m1", "m2"), told);
        Assert.assertEquals(Arrays.asList("user-1 m1 incomplete", "user-1 m2 incomplete"), sent());
        Assert.assertEquals("user-2", Countly.instance().deviceId().getID());
    }

    /**
     * A consent that comes back on another thread while the open calls are dropped brings none of them back.
     */
    @Test(timeout = 30_000)
    public void aConsentGivenWhileTheOpenCallsAreDropped_bringsNoneBack() throws InterruptedException {
        Countly.instance().init(config().setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Events);
        start().keep(dropped -> onAnotherThread(() -> Countly.onConsent(Config.Feature.Events)), null);
        OpenCall open = new OpenCall(start(), "m1");

        Countly.onConsentRemoval(Config.Feature.Events);
        waitForTheOthers();

        Assert.assertEquals(Collections.singletonList(false), open.dropped);
        Assert.assertEquals(Collections.emptyList(), recorded());
        Assert.assertEquals(Collections.emptyList(), sent());
    }

    /**
     * A call that no adapter told about when the user changed is not recorded for the next one.
     */
    @Test
    public void aCallThatIsNotKept_isNotRecordedForTheNextUser() {
        Countly.instance().init(config().setCustomDeviceId("user-1"));
        AiStartedCall notKept = start();

        Countly.instance().deviceId().changeWithoutMerge("user-2");

        Assert.assertNull(notKept.recordInteraction(call("m1")));
        Assert.assertNotNull(start().recordInteraction(call("m2").setStatus(AiStatus.SUCCESS)));
        Assert.assertEquals(Collections.singletonList("m2 success"), recorded());
        Assert.assertEquals(Collections.emptyList(), sent());
    }

    /**
     * An open call is not recorded once the consent for events was removed, also when it is given again before the call
     * ends. The adapter is told, so that what it observes later gets a new start, and the next call is recorded.
     */
    @Test
    public void aRemovedEventsConsent_dropsTheOpenCalls() {
        List<String> reasons = new ArrayList<>();
        Config config = config().setRequiresConsent(true).setLogListener((message, level) -> {
            if (message.contains("the consent for events was not given for the whole call")) {
                reasons.add(message);
            }
        });
        config.ai.setObservabilityLevel(1);
        Countly.instance().init(config);
        Countly.onConsent(Config.Feature.Events);
        OpenCall open = new OpenCall(start(), "open");
        AiStartedCall notKept = start();

        Countly.onConsentRemoval(Config.Feature.Events);
        Assert.assertEquals(Collections.singletonList(false), open.dropped);
        Countly.onConsent(Config.Feature.Events);

        Assert.assertNull(open.end());
        Assert.assertNull(notKept.recordInteraction(call("late")));
        notKept.recordToolCalls(new AiToolRun(notKept.runId(), Collections.singletonList(new AiToolCall("late"))));
        Assert.assertEquals(reasons.toString(), 2, reasons.size());
        Assert.assertNotNull(new OpenCall(start(), "next").end());
        Assert.assertEquals(Collections.singletonList("next success"), recorded());
        Assert.assertEquals(Collections.emptyList(), sent());
    }

    /**
     * What the user allows begins with the yes: a call that starts before it is not observed.
     */
    @Test
    public void withoutTheEventsConsent_noCallStarts() {
        Countly.instance().init(config().enableFeatures(Config.Feature.Views).setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Views);
        Assert.assertNull(start());

        Countly.onConsent(Config.Feature.Events);

        Assert.assertNotNull(new OpenCall(start(), "m1").end());
        Assert.assertEquals(Collections.singletonList("m1 success"), recorded());
    }

    /**
     * The consent of another feature and a yes that was given already keep a call open.
     */
    @Test
    public void otherConsentChanges_keepACallOpen() {
        Countly.instance().init(config().enableFeatures(Config.Feature.Views).setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Events, Config.Feature.Views);
        OpenCall open = new OpenCall(start(), "m1");

        Countly.onConsentRemoval(Config.Feature.Views);
        Countly.onConsent(Config.Feature.Events);

        Assert.assertNotNull(open.end());
        Assert.assertEquals(Collections.emptyList(), open.dropped);
        Assert.assertEquals(Collections.singletonList("m1 success"), recorded());
    }

    /**
     * While the user has not decided about the consent yet, a call is observed like any event: a yes keeps it open and a no
     * drops it.
     */
    @Test
    public void theDecisionOfTheUser_keepsOrDropsTheOpenCalls() {
        for (boolean yes : new boolean[] { true, false }) {
            Countly.instance().init(config().setRequiresConsent(true).enableTempConsentMode());
            OpenCall open = new OpenCall(start(), "m1");

            if (yes) {
                Countly.giveAllConsents();
            } else {
                Countly.removeAllConsents();
            }

            Assert.assertEquals(yes ? Collections.emptyList() : Collections.singletonList(false), open.dropped);
            Assert.assertEquals(yes, open.end() != null);
            Assert.assertEquals(yes ? Collections.singletonList("m1 success") : Collections.emptyList(), recorded());
            Assert.assertEquals(yes, start() != null);
            Countly.instance().halt();
        }
    }

    /**
     * Backend mode leaves the consent of its users to the app, so a change of the SDK's own consent ends no call.
     */
    @Test
    public void backendMode_keepsCallsOpenWhenTheSdksConsentChanges() {
        Countly.instance().init(backendConfig().setCustomDeviceId("server-1").setRequiresConsent(true));
        OpenCall open = new OpenCall(start(), "m1");

        Countly.onConsent(Config.Feature.Events);
        Countly.onConsentRemoval(Config.Feature.Events);

        Assert.assertEquals(Collections.emptyList(), open.dropped);
        Assert.assertNotNull(open.end());
        Assert.assertEquals(Collections.singletonMap("server-1", Collections.singletonList(INTERACTION)), AiTestAccess.backendEventKeys());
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
     * halt() clears all data: a call that was open ends without a record, also in an SDK that starts later. The log says why.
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
            Assert.assertEquals(Collections.singletonList(false), open.dropped);
            Countly.instance().init(config());
            Assert.assertNull(open.end());

            Assert.assertEquals(Collections.emptyList(), recorded());
            Assert.assertEquals(reasons.toString(), 1, reasons.size());
            Countly.instance().halt();
        }
    }

    /**
     * A call that starts while the SDK stops, or that is kept only after it stopped, ends without a record. Nothing would end it
     * later, and an adapter that holds it could not go on with the next SDK.
     */
    @Test
    public void aCallThatStartsWhileTheSdkStops_ends() {
        for (Config config : new Config[] { config(), backendConfig() }) {
            List<OpenCall> calls = new ArrayList<>();
            List<AiPromptInfo> told = new ArrayList<>();
            config.setLogListener((message, level) -> {
                if (message.startsWith("[SDKCore] Stopping Countly SDK")) {
                    calls.add(new OpenCall(start(), "m1"));
                }
            });
            config.ai.setPromptCallback(told::add);
            Countly.instance().init(config);
            AiStartedCall late = start();

            Countly.instance().stop();
            calls.add(new OpenCall(late, "m2"));
            Countly.instance().init(config());
            calls.add(new OpenCall(late, "m3"));

            Assert.assertEquals(3, calls.size());
            for (OpenCall call : calls) {
                Assert.assertEquals(call.model, Collections.singletonList(false), call.dropped);
            }
            Assert.assertEquals(Collections.emptyList(), told);
            Assert.assertEquals(Collections.emptyList(), recorded());
            Countly.instance().halt();
        }
    }

    /**
     * An adapter can hold calls of an SDK that stopped beside the ones of the running one, and two threads can end them in either
     * order. A prompt callback runs after all of it.
     */
    @Test(timeout = 60_000)
    public void callsOfTwoSdks_neverWaitForEachOther() throws InterruptedException {
        Countly.instance().init(config());
        AiStartedCall before = start();
        Countly.instance().stop();
        List<Boolean> hangs = new CopyOnWriteArrayList<>();
        Config config = config();
        config.ai.setPromptCallback(info -> hangs.add(onAnotherThread(() -> before.inOnePiece(() -> {
        }), 5000).isAlive()));
        Countly.instance().init(config);
        AiStartedCall after = start();

        before.inOnePiece(() -> {
            onAnotherThread(() -> after.inOnePiece(() -> before.inOnePiece(() -> {
            })));
            after.recordInteraction(call("m1"));
        });
        waitForTheOthers();

        Assert.assertEquals(Collections.singletonList(false), hangs);
        Assert.assertEquals(Collections.singletonList("m1 unknown"), recorded());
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
     * The app can stop the SDK in the prompt callback of a user change. There is no user to change then.
     */
    @Test(timeout = 30_000)
    public void aStopFromThePromptCallbackOfAUserChange_works() {
        for (boolean clear : new boolean[] { false, true }) {
            Config config = config().setCustomDeviceId("user-1");
            config.ai.setPromptCallback(info -> Countly.stop(clear));
            Countly.instance().init(config);
            new OpenCall(start(), "m1");

            Countly.instance().deviceId().changeWithoutMerge("user-2");

            Assert.assertFalse(Countly.isInitialized());
            Assert.assertEquals(clear ? Collections.emptyList() : Collections.singletonList("m1 incomplete"), recorded());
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
     * Has another thread do something at the moment a line is logged, once.
     *
     * @param config the configuration of the SDK
     * @param line the start of the line
     * @param work what the other thread does
     * @return the configuration
     */
    private Config atTheLine(Config config, String line, Runnable work) {
        AtomicBoolean waits = new AtomicBoolean(true);
        return config.setLogListener((message, level) -> {
            if (message.startsWith(line) && waits.compareAndSet(true, false)) {
                onAnotherThread(work);
            }
        });
    }

    /**
     * Has another thread do something, and goes on when it is done or has to wait.
     *
     * @param work what the other thread does
     */
    private void onAnotherThread(Runnable work) {
        Thread other = new Thread(work);
        others.add(other);
        other.start();
        AiTestAccess.waitUntilDoneOrStuck(other);
    }

    /**
     * Has another thread do something, and goes on when it is done or after some time.
     *
     * @param work what the other thread does
     * @param millis the time
     * @return the thread
     */
    private Thread onAnotherThread(Runnable work, long millis) {
        Thread other = new Thread(work);
        others.add(other);
        other.start();
        try {
            other.join(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return other;
    }

    /**
     * Waits until the other threads are done.
     *
     * @throws InterruptedException when the test is interrupted
     */
    private void waitForTheOthers() throws InterruptedException {
        Assert.assertFalse(others.isEmpty());
        for (Thread other : others) {
            other.join();
        }
        others.clear();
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
     * The configuration of an app that gives no device ID.
     *
     * @return the configuration
     */
    private static Config generatedIdConfig() {
        return new Config(AiTestAccess.SERVER_URL, AiTestAccess.SERVER_APP_KEY, AiTestAccess.storage()).disableHealthCheck().disableSdkBehaviorSettingsUpdates()
            .enableFeatures(Config.Feature.Events).setEventQueueSizeToSend(1000);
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
                found.add(request.get("device_id") + " " + segmentation.optString("model", null) + " " + segmentation.get("status"));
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
