package ly.count.sdk.java.internal;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.Session;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * {@link Config#enableTempConsentMode()} while several threads meet: the orders in which something of one user could be left for
 * the next one, or could count twice.
 */
@RunWith(JUnit4.class)
public class TempConsentThreadsTests extends TempConsentTestBase {
    /**
     * An event that is just being queued while the user changes is not left in the events module, as a thread that had the module
     * before could still pack it into a request, which would be one of the next user.
     */
    @Test
    public void deviceIdWithoutMerge_anEventThatIsBeingQueuedIsForgotten() throws InterruptedException {
        Interruption change = startForAnInterruption(config(), "[ModuleEvents] addEventToQueue", CHANGE_THE_USER);
        ModuleEvents events = SDKCore.instance.module(ModuleEvents.class);
        change.armed.set(true);
        Countly.instance().events().recordEvent("late");
        change.waitForItsEnd(20_000);
        check("the user changed during the call", false, change.armed.get());
        events.checkEventQueueToSend(true);
        giveAll();
        checkSent("begin", "consent of all");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /**
     * An event that another thread records in the middle of the change belongs to the old user or to the next one: nothing
     * leaves under the new device ID before the next yes, and nothing under the old one after it.
     */
    @Test
    public void deviceIdWithoutMergeAfterAYes_whileAnotherThreadRecords() throws InterruptedException {
        recordDuringTheChange("[ModuleEvents] addEventsToRequestQ");
        recordDuringTheChange("[SessionImpl] endAutomatically");
        recordDuringTheChange("[SDKCore] notifyModulesDeviceIdChanged");
        recordDuringTheChange("[SessionImpl] beginAutomatically");
    }

    /** Without the option too, an event that another thread records while the consent is removed is not kept for a later consent. */
    @Test
    public void withoutTheOption_anEventDuringTheRemovalIsNotKept() throws InterruptedException {
        Interruption event = startForAnInterruption(consentConfig(), "[SDKStorage] Writing EQ", () -> Countly.instance().events().recordEvent("late"));
        giveAll();
        event.armed.set(true);
        removeAll();
        event.waitForItsEnd(20_000);
        check("the events were being deleted", false, event.armed.get());
        checkNoWord("stored", disk.stored().toString(), "late");
        giveAll();
        sendRecorded();
        checkSent("consent of none", "consent of all", "begin", "end", "location erased", "consent of none", "consent of all", "begin");
    }

    /** Without the option too, an event that another thread records while the queued events are packed into a request is not lost. */
    @Test
    public void withoutTheOption_anEventRecordedDuringThePackingIsKept() throws InterruptedException {
        Interruption event = new Interruption("[SDKStorage] Writing EQ", () -> Countly.instance().events().recordEvent("in_the_middle"));
        start(consentConfig().setLogListener(event));
        giveAll();
        Countly.instance().events().recordEvent("before_it");
        event.armed.set(true);
        Countly.instance().attemptToSendStoredRequests();
        event.waitForItsEnd(20_000);
        check("the events were being packed", false, event.armed.get());
        sendRecorded();
        checkSent("consent of none", "consent of all", "begin", "events[before_it]", "events[in_the_middle]");
    }

    /**
     * A content round asks the display of the app for its size, which can take a while. When the user changes or says no
     * meanwhile, the round asks the server for nothing.
     */
    @Test
    public void contentRound_asksNothingWhenItsUserLeftMeanwhile() throws InterruptedException {
        contentRoundDuring(CHANGE_THE_USER);
        contentRoundDuring(Countly::removeAllConsents);
    }

    /** Events that another thread is packing into a request during a yes are not stored as events too, or the next run would send them again. */
    @Test
    public void giveAll_eventsThatAreBeingPackedAreStoredOnce() throws InterruptedException {
        server.reachable.set(false);
        start(config());
        EventQueue queue = SDKCore.instance.module(ModuleEvents.class).eventQueue;
        SlowNumber number = new SlowNumber();
        Countly.instance().events().recordEvent("opened_the_shop", TestUtils.map("number", number));
        AtomicBoolean packing = new AtomicBoolean(false);
        AtomicBoolean goOn = new AtomicBoolean(false);
        number.whenWritten.set(() -> {
            packing.set(true);
            parkUntil(goOn::get);
        });
        Thread packer = new Thread(() -> Countly.instance().attemptToSendStoredRequests());
        packer.start();
        waitUntil(packing::get);
        Thread yes;
        synchronized (queue.lockEQ) {
            goOn.set(true);
            waitUntil(() -> isStoppedByALock(packer));
            yes = startUntilItWaits(new Thread(Countly::giveAllConsents));
        }
        packer.join(20_000);
        yes.join(20_000);
        settle();
        check("stored events", "", String.valueOf(disk.stored().get(EVENTS_FILE)));
        check("requests with events", 1, Collections.frequency(disk.requests(), "events[opened_the_shop]"));
    }

    /** The older call for a timed event returns nothing when its feature stops in the middle of it, as without consent. */
    @Test
    @SuppressWarnings("deprecation")
    public void removeAll_anOlderTimedEventCallDuringItDoesNotFail() throws InterruptedException {
        Interruption refusal = startForAnInterruption(config(), "[ModuleEvents] Starting event", Countly::removeAllConsents);
        refusal.armed.set(true);
        check("timed event", null, Countly.instance().timedEvent("late"));
        check("the call was interrupted", false, refusal.armed.get());
    }

    /** A direct request that is about to wait for a merge request is sent at once when that request leaves in this moment. */
    @Test
    public void deviceIdWithMerge_aRequestDoesNotWaitForOneThatLeftMeanwhile() throws InterruptedException {
        server.holdAnswersOfTheQueue("merge");
        Interruption merge = startForAnInterruption(config().disableSdkBehaviorSettingsUpdates().disableHealthCheck(), "[SDKCore] postponeDirectRequest", () -> {
            server.release();
            parkUntil(() -> disk.requestFiles().length == 0);
        });
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        giveAll();
        checkSent("merge");
        AtomicBoolean sent = new AtomicBoolean(false);
        merge.armed.set(true);
        boolean waits = SDKCore.instance.postponeDirectRequest(SDKCore.instance.module(ModuleConfiguration.class), () -> sent.set(true));
        merge.waitForItsEnd(20_000);
        settle();
        check("requests that are left", 0, disk.requestFiles().length);
        check("the request was sent, or is left to the caller", true, sent.get() || !waits);
    }

    /** A session does not disappear while another thread asks for it. */
    @Test
    public void forgetSession_waitsForAThreadThatAsksForTheSession() throws InterruptedException {
        start(config());
        Session session = Countly.session();
        ModuleSessions sessions = SDKCore.instance.module(ModuleSessions.class);
        Session meanwhile;
        Thread forgetting = new Thread(sessions::forgetSession);
        synchronized (sessions) {
            forgetting.start();
            waitUntil(() -> isStoppedByALock(forgetting) || !forgetting.isAlive());
            meanwhile = sessions.getSession();
        }
        forgetting.join(20_000);
        check("session", session, meanwhile);
        check("session after it", null, sessions.getSession());
    }

    /** Asks for content after a yes on a new device, and lets something happen while the display tells its size. */
    private void contentRoundDuring(Runnable event) throws InterruptedException {
        AtomicReference<Runnable> whileTheDisplayAnswers = new AtomicReference<>(() -> { });
        startAgainOnAnEmptyDevice(config());
        giveAll();
        Countly.instance().content().setContentDisplay(new ContentDisplay() {
            @Override
            public ContentScreen getScreen() {
                whileTheDisplayAnswers.get().run();
                return FeaturesOfTheServer.DISPLAY.getScreen();
            }

            @Override
            public void present(ContentData content, ContentCloseCallback onClosed) {
                FeaturesOfTheServer.DISPLAY.present(content, onClosed);
            }
        });
        Countly.instance().content().enterContentZone();
        ModuleContent content = SDKCore.instance.module(ModuleContent.class);
        content.onZoneTimerTick();
        settle();
        check("content rounds", 1, Collections.frequency(server.asked(), "content"));

        server.forget();
        whileTheDisplayAnswers.set(event);
        content.onZoneTimerTick();
        settle();
        checkAsked();
    }

    /** Holds the thread until something happened elsewhere, for 20 seconds at most. */
    private static void parkUntil(BooleanSupplier condition) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean() && System.nanoTime() < end) {
            LockSupport.parkNanos(1_000_000);
        }
    }

    /**
     * Changes the user after a yes on a new device, and records an event on another thread when the log line tells how far the
     * change has come. Checks the device IDs of what is sent before and after the yes of the next user.
     */
    private void recordDuringTheChange(String line) throws InterruptedException {
        Interruption event = new Interruption(line, () -> Countly.instance().events().recordEvent("in_the_middle"));
        startAgainOnAnEmptyDevice(config().setLogListener(event));
        Countly.session().begin();
        giveAll();
        server.forget();
        Countly.instance().events().recordEvent("of_the_old_user");
        event.armed.set(true);
        Countly.instance().deviceId().changeWithoutMerge("bob");
        check("the change came to " + line, false, event.armed.get());
        event.waitForItsEnd(20_000);
        sendRecorded();
        check("device IDs before the yes", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));

        server.forget();
        giveAll();
        sendRecorded();
        check("device IDs after the yes", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /** A number in the segmentation of an event that can do something once when it is written into a request. */
    private static final class SlowNumber extends BigDecimal {
        private static final long serialVersionUID = 1L;
        private final transient AtomicReference<Runnable> whenWritten = new AtomicReference<>();

        /** Creates the number 7. */
        SlowNumber() {
            super(7);
        }

        @Override
        public String toString() {
            Runnable task = whenWritten.getAndSet(null);
            if (task != null) {
                task.run();
            }
            return super.toString();
        }
    }
}
