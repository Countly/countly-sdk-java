package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.Mockito;

/**
 * Stopping the SDK while something fails, on an interrupted thread and while other threads use it.
 */
@RunWith(JUnit4.class)
public class CountlyStopTests {

    @Before
    public void beforeTest() {
        TestUtils.createCleanTestState();
    }

    @After
    public void stop() {
        Countly.instance().halt();
    }

    /**
     * A step that fails keeps no other step from running and throws nothing into the app: everything is shut down, what
     * was recorded is stored, and init works again.
     */
    @Test(timeout = 60_000)
    public void aStepThatFails_stopsNoOtherStep() throws InterruptedException {
        List<Consumer<SDKCore>> failures = Arrays.asList(
            core -> {
                core.networking.stop(core.config);
                core.networking = Mockito.mock(Networking.class);
                Mockito.doThrow(new IllegalStateException("networking")).when(core.networking).stop(Mockito.any());
            },
            // the storage takes no task any more
            core -> Storage.stop());
        for (Consumer<SDKCore> failure : failures) {
            Countly.instance().init(config());
            Thread storage = storageThread();
            Countly.instance().events().recordEvent("last");
            failure.accept(SDKCore.instance);

            Countly.instance().stop();

            Assert.assertFalse(Countly.isInitialized());
            Assert.assertNull(SDKCore.instance);
            assertEnds(storage);
            Countly.instance().init(config());
            Assert.assertEquals(Collections.singletonList("last"), TestUtils.keysInEQ());
            Countly.instance().halt();
        }
    }

    /**
     * An interrupted thread stops the SDK like any other and stays interrupted.
     */
    @Test(timeout = 60_000)
    public void anInterruptedThread_stopsTheSdkAndStaysInterrupted() throws InterruptedException {
        Countly.instance().init(config());
        Thread storage = storageThread();
        Countly.instance().events().recordEvent("last");

        Thread.currentThread().interrupt();
        Countly.instance().stop();

        Assert.assertTrue(Thread.interrupted());
        Assert.assertFalse(Countly.isInitialized());
        assertEnds(storage);
        Countly.instance().init(config());
        Assert.assertEquals(Collections.singletonList("last"), TestUtils.keysInEQ());
    }

    /**
     * A second thread that stops the SDK meanwhile waits for the first one, and nothing is stopped twice.
     */
    @Test(timeout = 60_000)
    public void twoThreads_stopTheSdkOnce() throws InterruptedException {
        List<String> stops = new CopyOnWriteArrayList<>();
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        Thread second = new Thread(() -> Countly.instance().stop());
        second.setUncaughtExceptionHandler((thread, failure) -> failures.add(failure));
        Config config = config();
        config.setLogListener((message, level) -> {
            if (message.contains("[SDKCore] Stopping Countly SDK")) {
                stops.add(message);
                startAndLetItRun(second);
            }
        });
        Countly.instance().init(config);

        Countly.instance().stop();
        second.join();

        Assert.assertEquals(Collections.emptyList(), failures);
        Assert.assertEquals(1, stops.size());
        Assert.assertFalse(Countly.isInitialized());
    }

    /**
     * A call for a device that is still running when the SDK stops ends without an exception.
     */
    @Test(timeout = 60_000)
    public void aBackendCallThatEndsAfterTheStop_doesNotThrow() throws InterruptedException {
        Thread stop = new Thread(() -> Countly.instance().stop());
        Config config = config().enableBackendMode();
        config.setLogListener((message, level) -> {
            if (message.contains("sessionBeginInternal")) {
                startAndLetItRun(stop);
            }
        });
        Countly.instance().init(config);

        Countly.instance().backendM().sessionBegin("user-1", null, null, null);
        stop.join();

        Assert.assertFalse(Countly.isInitialized());
    }

    /**
     * Starts a thread once and waits until it ended or waits for a lock.
     *
     * @param thread the thread
     */
    private static void startAndLetItRun(Thread thread) {
        if (thread.getState() != Thread.State.NEW) {
            return;
        }
        thread.start();
        while (thread.isAlive() && thread.getState() != Thread.State.BLOCKED) {
            Thread.yield();
        }
    }

    /**
     * The configuration of a client that keeps its events in the queue.
     *
     * @return the configuration
     */
    private static Config config() {
        return TestUtils.getConfigEvents(100);
    }

    /**
     * The thread that writes to the storage of the running SDK.
     *
     * @return the thread
     */
    private static Thread storageThread() {
        List<Thread> threads = new ArrayList<>(Thread.getAllStackTraces().keySet());
        threads.removeIf(thread -> !"storage".equals(thread.getName()));
        return threads.get(threads.size() - 1);
    }

    /**
     * Checks that a thread ends. Its executor reports the end a moment before the thread has really ended.
     *
     * @param thread the thread
     * @throws InterruptedException when the wait is interrupted
     */
    private static void assertEnds(Thread thread) throws InterruptedException {
        thread.join(10_000);
        Assert.assertFalse(thread.isAlive());
    }
}
