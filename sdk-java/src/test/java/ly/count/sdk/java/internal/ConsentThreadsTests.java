package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * What other threads do while the consent is removed: it counts as long as they have the consent, and a consent that they give
 * meanwhile counts from then on.
 */
@RunWith(JUnit4.class)
public class ConsentThreadsTests {

    private static final String INTERACTION = "[CLY]_llm_interaction";
    private final AtomicReference<AiStartedCall> call = new AtomicReference<>();

    /**
     * Starts each test without stored state.
     */
    @Before
    public void setUp() {
        TestUtils.createCleanTestState();
    }

    /**
     * Stops the SDK and removes what it stored.
     */
    @After
    public void tearDown() {
        SDKCore.testDummyModule = null;
        Countly.instance().halt();
    }

    /**
     * An event that is recorded, and a model call that ends, while the removal still erases the location have the consent, so
     * they are sent. What comes after the removal is ignored.
     */
    @Test(timeout = 60_000)
    public void whatIsRecordedBeforeTheConsentIsGone_isSent() {
        TempConsentTestBase.Interruption interruption = new TempConsentTestBase.Interruption("[ModuleLocation] eraseLocation", () -> {
            Countly.instance().events().recordEvent("meanwhile");
            call.get().recordInteraction(new AiInteraction());
        });
        start(interruption, Config.Feature.Events, Config.Feature.Location);
        startCall();

        removeTheConsent(interruption, Config.Feature.Events, Config.Feature.Location);
        Countly.instance().events().recordEvent("later");

        Assert.assertEquals(Arrays.asList("meanwhile", INTERACTION), sentEvents());
        Assert.assertEquals(Collections.emptyList(), TestUtils.keysInEQ());
    }

    /**
     * Another thread gives the consent again while the removal stops the events module. The module runs in the end, and what
     * starts with the new consent is recorded.
     */
    @Test(timeout = 60_000)
    public void aConsentGivenWhileTheEventsModuleStops_counts() {
        TempConsentTestBase.Interruption interruption = new TempConsentTestBase.Interruption("[SDKStorage] Writing EQ", this::giveTheConsentAndStartACall);
        start(interruption, Config.Feature.Events);

        removeTheConsent(interruption, Config.Feature.Events);

        checkThatTheNewConsentCounts();
    }

    /**
     * Another thread gives the consent again and starts a model call right before the removal drops the calls that are open:
     * the removal drops the ones from before it, not this one.
     */
    @Test(timeout = 60_000)
    public void aConsentGivenBeforeTheOpenCallsAreDropped_counts() {
        TempConsentTestBase.Interruption interruption = new TempConsentTestBase.Interruption("dropOpen", this::giveTheConsentAndStartACall);
        // its open calls are dropped before the ones of the AI module
        SDKCore.testDummyModule = new ModuleBase() {
            @Override
            protected void dropOpen() {
                interruption.LogHappened("dropOpen", Config.LoggingLevel.DEBUG);
            }
        };
        start(interruption, Config.Feature.Events);

        removeTheConsent(interruption, Config.Feature.Events);

        checkThatTheNewConsentCounts();
    }

    /**
     * A change of the consent waits for another thread, and the SDK stops meanwhile. There is nothing to change then, and nothing
     * is thrown into the app.
     */
    @Test(timeout = 60_000)
    public void aChangeOfTheConsentThatWaitsWhileTheSdkStops_isIgnored() throws InterruptedException {
        Runnable gives = () -> Countly.onConsent(Config.Feature.Sessions);
        Runnable removes = () -> Countly.onConsentRemoval(Config.Feature.Events);
        for (Runnable change : Arrays.asList(gives, removes)) {
            TestUtils.createCleanTestState();
            Countly.instance().init(TestUtils.getConfigEvents(1000).enableFeatures(Config.Feature.Sessions).setRequiresConsent(true));
            Countly.onConsent(Config.Feature.Events);
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            Thread other = new Thread(change);
            other.setUncaughtExceptionHandler((thread, error) -> thrown.set(error));

            synchronized (Countly.instance()) {
                other.start();
                AiTestAccess.waitUntilDoneOrStuck(other);
                Assert.assertTrue(other.isAlive());
                Countly.instance().stop();
            }
            other.join();

            Assert.assertNull(thrown.get());
            Assert.assertFalse(Countly.isInitialized());
        }
    }

    /**
     * The SDK stops on another thread in the middle of a change of the consent. The rest of the change has nothing to work with
     * then, and nothing is thrown into the app.
     */
    @Test(timeout = 60_000)
    public void aStopInTheMiddleOfAChangeOfTheConsent_throwsNothing() {
        Map<String, Runnable> changes = new LinkedHashMap<>();
        changes.put("New request ", () -> Countly.onConsent(Config.Feature.Sessions));
        changes.put("[SessionImpl] endAutomatically", () -> Countly.onConsentRemoval(Config.Feature.Sessions));
        changes.forEach((line, change) -> {
            TestUtils.createCleanTestState();
            TempConsentTestBase.Interruption stop = new TempConsentTestBase.Interruption(line, () -> Countly.instance().stop());
            Countly.instance().init(TestUtils.getConfigEvents(1000).enableFeatures(Config.Feature.Sessions).setRequiresConsent(true).setLogListener(stop));
            Countly.onConsent(Config.Feature.Events);
            if (line.startsWith("[SessionImpl]")) {
                Countly.onConsent(Config.Feature.Sessions);
            }
            stop.armed.set(true);

            change.run();
            stop.waitForItsEnd(20_000);

            Assert.assertFalse(stop.armed.get());
            Assert.assertFalse(Countly.isInitialized());
        });
    }

    /**
     * The consent changes while the SDK is stopping and has let go of its modules already. The call is ignored: nothing is thrown
     * into the app, and no request is stored.
     */
    @Test(timeout = 60_000)
    public void aChangeOfTheConsentInTheMiddleOfAStop_isIgnored() {
        List<Runnable> changes = Arrays.asList(() -> Countly.onConsent(Config.Feature.Sessions), () -> Countly.onConsentRemoval(Config.Feature.Events),
            Countly::giveAllConsents, Countly::removeAllConsents);
        for (Runnable change : changes) {
            TestUtils.createCleanTestState();
            AtomicReference<Object> thrown = new AtomicReference<>("not called");
            TempConsentTestBase.Interruption interruption = new TempConsentTestBase.Interruption("[Storage] Waiting for storage tasks to complete", () -> {
                try {
                    change.run();
                    thrown.set(null);
                } catch (Throwable e) {
                    thrown.set(e);
                }
            });
            Countly.instance().init(TestUtils.getConfigEvents(1000).enableFeatures(Config.Feature.Sessions).setRequiresConsent(true).setLogListener(interruption));
            Countly.onConsent(Config.Feature.Events);
            int stored = TestUtils.getCurrentRQ().length;
            interruption.armed.set(true);

            Countly.instance().stop();
            interruption.waitForItsEnd(20_000);

            Assert.assertNull(String.valueOf(thrown.get()), thrown.get());
            Assert.assertEquals(stored, TestUtils.getTestSDirectory().listFiles((dir, name) -> name.startsWith("[CLY]_request_")).length);
        }
    }

    /**
     * What fails during a change of the consent reaches the app as long as the SDK does not stop.
     */
    @Test(timeout = 60_000)
    public void anErrorDuringAChangeOfTheConsent_reachesTheApp() {
        SDKCore.testDummyModule = new ModuleBase() {
            @Override
            protected void dropOpen() {
                throw new IllegalStateException("broken");
            }
        };
        Countly.instance().init(TestUtils.getConfigEvents(1000).setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Events);

        IllegalStateException thrown = Assert.assertThrows(IllegalStateException.class, () -> Countly.onConsentRemoval(Config.Feature.Events));

        Assert.assertEquals("broken", thrown.getMessage());
        Assert.assertTrue(Countly.isInitialized());
    }

    /**
     * Starts the SDK with the consent for features.
     *
     * @param interruption what another thread does at a line of the log
     * @param features the features
     */
    private static void start(TempConsentTestBase.Interruption interruption, Config.Feature... features) {
        Countly.instance().init(TestUtils.getConfigEvents(1000).enableFeatures(features).setRequiresConsent(true).setLogListener(interruption));
        Countly.onConsent(features);
    }

    /**
     * Removes the consent for features, and waits for what another thread does meanwhile.
     *
     * @param interruption what it does
     * @param features the features
     */
    private static void removeTheConsent(TempConsentTestBase.Interruption interruption, Config.Feature... features) {
        interruption.armed.set(true);
        Countly.onConsentRemoval(features);
        interruption.waitForItsEnd(20_000);
        Assert.assertFalse(interruption.armed.get());
    }

    /**
     * Gives the consent for events and starts a model call.
     */
    private void giveTheConsentAndStartACall() {
        Countly.onConsent(Config.Feature.Events);
        startCall();
    }

    /**
     * Starts a model call as an adapter does, which records it when the SDK ends it.
     */
    private void startCall() {
        AiStartedCall started = AiAdapterCalls.start("openai", "1.0.0", null, null);
        started.keep(dropped -> started.recordInteraction(new AiInteraction()), null);
        call.set(started);
    }

    /**
     * Checks that an event and the model call that another thread started are recorded.
     */
    private void checkThatTheNewConsentCounts() {
        Assert.assertTrue(Countly.isTracking(Config.Feature.Events));
        Countly.instance().events().recordEvent("later");
        call.get().recordInteraction(new AiInteraction());

        Assert.assertEquals(Arrays.asList("later", INTERACTION), TestUtils.keysInEQ());
    }

    /**
     * The keys of the events in the stored requests, in their order.
     *
     * @return the keys
     */
    private static List<String> sentEvents() {
        List<String> keys = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            for (Object event : new JSONArray(request.getOrDefault("events", "[]"))) {
                keys.add(((JSONObject) event).getString("key"));
            }
        }
        return keys;
    }
}
