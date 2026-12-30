package ly.count.sdk.java.internal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiPromptInfo;
import ly.count.sdk.java.internal.ai.AiStartedCall;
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
 * Stopping the SDK in backend mode, whose queues are only in memory: a stop sends what they hold, and nothing holds it up
 * for longer than one request timeout.
 */
@RunWith(JUnit4.class)
public class BackendModeStopTests {

    private static final String ANSWER = "{\"result\":\"Success\"}";
    private final List<String> received = new CopyOnWriteArrayList<>();
    private final AtomicInteger answersToFail = new AtomicInteger();
    private final CountDownLatch goOn = new CountDownLatch(1);
    private final CountDownLatch arrived = new CountDownLatch(1);
    private volatile boolean holding = false;
    private volatile boolean endless = false;
    private final ExecutorService serverThreads = Executors.newCachedThreadPool();
    private HttpServer server;

    @Before
    public void startServer() throws IOException {
        TestUtils.createCleanTestState();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::answer);
        server.setExecutor(serverThreads);
        server.start();
    }

    @After
    public void stopServer() {
        goOn.countDown();
        Countly.instance().halt();
        server.stop(0);
        serverThreads.shutdownNow();
    }

    /**
     * What was recorded for the devices, AI calls included, is sent before the SDK stops, although the timer did not
     * tick and no queue was full.
     */
    @Test(timeout = 60_000)
    public void stop_sendsEverythingRecordedForTheDevices() {
        Countly.instance().init(config());
        ModuleBackendMode.BackendMode backendMode = Countly.instance().backendM();
        backendMode.recordEvent("user-1", "purchase", 1, null, null, null, null);
        backendMode.recordEvent("user-1", "login", 1, null, null, null, null);
        backendMode.recordEvent("user-2", "search", 1, null, null, null, null);
        backendMode.sessionBegin("user-3", null, null, null);
        backendMode.sessionEnd("user-3", 5, null);

        Countly.instance().stop();

        List<String> sorted = new ArrayList<>(received);
        Collections.sort(sorted);
        Assert.assertEquals(Arrays.asList("user-1 purchase,login", "user-2 search", "user-3 begin_session", "user-3 end_session"), sorted);
        Assert.assertFalse(Countly.isInitialized());
    }

    /**
     * A model call that is still open is recorded and sent for the user who started it.
     */
    @Test(timeout = 60_000)
    public void stop_sendsTheModelCallsThatAreStillOpen() {
        AtomicInteger users = new AtomicInteger();
        Config config = config();
        config.ai.setDeviceIdProvider(() -> "user-" + users.incrementAndGet());
        Countly.instance().init(config);
        for (int i = 0; i < 2; i++) {
            AiStartedCall started = AiAdapterCalls.start("openai", "1.0.0", null, null);
            started.keep(dropped -> started.recordInteraction(new AiInteraction().setModel("gpt-4o")), null);
        }

        Countly.instance().stop();

        Assert.assertEquals(Arrays.asList("user-1 [CLY]_llm_interaction", "user-2 [CLY]_llm_interaction"), received);
    }

    /**
     * Another thread stops the SDK while the app records a model call with two tools. The server gets all three events or none,
     * and the app gets the IDs of the call only when they were sent.
     */
    @Test(timeout = 60_000)
    public void stop_sendsAModelCallThatIsBeingRecordedWholeOrNotAtAll() throws InterruptedException {
        for (int event = 1; event <= 3; event++) {
            received.clear();
            AtomicInteger eventsLeft = new AtomicInteger(event);
            Thread stop = new Thread(() -> Countly.instance().stop());
            Config config = config().setLogListener((message, level) -> {
                if (message.startsWith("[BackendMode] recordAiEvent") && eventsLeft.decrementAndGet() == 0) {
                    stop.start();
                    try {
                        stop.join(5000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            config.ai.setObservabilityLevel(1);
            Countly.instance().init(config);

            AiPromptInfo info = Countly.instance().ai().recordInteraction(new AiInteraction().setDeviceId("user-1")
                .setTools(Arrays.asList(new AiToolCall("first"), new AiToolCall("second"))));
            stop.join();

            List<String> whole = Collections.singletonList("user-1 [CLY]_llm_interaction,[CLY]_llm_tool_used,[CLY]_llm_tool_used");
            Assert.assertEquals("event " + event, info == null ? Collections.emptyList() : whole, received);
            Assert.assertFalse(Countly.isInitialized());
        }
    }

    /**
     * The queue is only in memory, so a stop tries again after an earlier failure.
     */
    @Test(timeout = 60_000)
    public void stop_sendsEverythingAlthoughARequestJustFailed() throws Exception {
        answersToFail.set(1);
        Countly.instance().init(config());
        Countly.instance().backendM().sessionBegin("user-1", null, null, null);
        awaitIdleNetwork();
        Countly.instance().backendM().recordEvent("user-2", "purchase", 1, null, null, null, null);
        Assert.assertEquals(Collections.singletonList("user-1 begin_session"), received);

        Countly.instance().stop();

        Assert.assertEquals(Arrays.asList("user-1 begin_session", "user-1 begin_session", "user-2 purchase"), received);
    }

    /**
     * While the server fails, a stop makes one more try and ends.
     */
    @Test(timeout = 60_000)
    public void stop_triesOnceWhileTheServerFails() throws Exception {
        answersToFail.set(100);
        Countly.instance().init(config());
        Countly.instance().backendM().sessionBegin("user-1", null, null, null);
        awaitIdleNetwork();
        for (int i = 2; i < 5; i++) {
            Countly.instance().backendM().recordEvent("user-" + i, "purchase", 1, null, null, null, null);
        }

        Countly.instance().stop();

        Assert.assertEquals(Arrays.asList("user-1 begin_session", "user-1 begin_session"), received);
        Assert.assertFalse(Countly.isInitialized());
    }

    /**
     * The last requests follow one another at once: the cool-down between two requests would use the time up.
     */
    @Test(timeout = 20_000)
    public void stop_skipsTheCoolDownBetweenRequests() {
        Countly.instance().init(config().setNetworkRequestCooldown(15_000));
        for (int i = 1; i < 4; i++) {
            Countly.instance().backendM().recordEvent("user-" + i, "purchase", 1, null, null, null, null);
        }

        Countly.instance().stop();

        Assert.assertEquals(3, received.size());
    }

    /**
     * An answer that never ends holds a stop up for one request timeout, also when the request was sent before the stop.
     */
    @Test(timeout = 60_000)
    public void stop_endsAfterOneRequestTimeout() throws Exception {
        endless = true;
        Countly.instance().init(config().setNetworkConnectTimeout(1).setNetworkReadTimeout(1));
        // the timeout of the request begins before the stop does
        long sentNs = System.nanoTime();
        Countly.instance().backendM().sessionBegin("user-1", null, null, null);
        Assert.assertTrue(arrived.await(10, TimeUnit.SECONDS));

        long startNs = System.nanoTime();
        Countly.instance().stop();
        long endNs = System.nanoTime();
        long waitedMs = TimeUnit.NANOSECONDS.toMillis(endNs - sentNs);
        long tookMs = TimeUnit.NANOSECONDS.toMillis(endNs - startNs);

        Assert.assertTrue("the request had " + waitedMs + " ms", waitedMs >= 1000);
        Assert.assertTrue("the stop took " + tookMs + " ms", tookMs < 5000);
        Assert.assertFalse(Countly.isInitialized());
        Assert.assertEquals(1, goOn.getCount());
    }

    /**
     * A thread that is interrupted already sends everything too, and stays interrupted.
     */
    @Test(timeout = 60_000)
    public void stop_onAnInterruptedThread_sendsEverything() {
        Countly.instance().init(config());
        Countly.instance().backendM().recordEvent("user-1", "purchase", 1, null, null, null, null);

        Thread.currentThread().interrupt();
        Countly.instance().stop();

        Assert.assertTrue(Thread.interrupted());
        Assert.assertEquals(Collections.singletonList("user-1 purchase"), received);
    }

    /**
     * An interrupt ends the wait for the server. Everything is shut down then, no thread is left once the request ended,
     * and init works again.
     */
    @Test(timeout = 60_000)
    public void stop_thatIsInterrupted_shutsDownAndInitWorksAgain() throws Exception {
        holding = true;
        Countly.instance().init(config());
        Countly.instance().backendM().recordEvent("user-1", "purchase", 1, null, null, null, null);
        Thread network = networkThread();
        Thread stopping = Thread.currentThread();
        serverThreads.submit(() -> {
            arrived.await();
            stopping.interrupt();
            return null;
        });

        Countly.instance().stop();

        Assert.assertTrue(Thread.interrupted());
        Assert.assertFalse(Countly.isInitialized());
        Assert.assertNull(SDKCore.instance);
        goOn.countDown();
        network.join();

        holding = false;
        Countly.instance().init(config());
        Countly.instance().backendM().recordEvent("user-2", "login", 1, null, null, null, null);
        Countly.instance().stop();
        Assert.assertEquals(Arrays.asList("user-1 purchase", "user-2 login"), received);
    }

    /**
     * Two threads can stop the SDK at once: the second one waits for the first.
     */
    @Test(timeout = 60_000)
    public void stop_onTwoThreads_stopsOnce() throws Exception {
        holding = true;
        Countly.instance().init(config());
        Countly.instance().backendM().recordEvent("user-1", "purchase", 1, null, null, null, null);
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        List<Thread> stops = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Thread stop = new Thread(() -> Countly.instance().stop());
            stop.setUncaughtExceptionHandler((thread, failure) -> failures.add(failure));
            stops.add(stop);
        }

        stops.get(0).start();
        arrived.await();
        stops.get(1).start();
        while (stops.get(1).getState() != Thread.State.BLOCKED && stops.get(1).isAlive()) {
            Thread.yield();
        }
        Assert.assertTrue(Countly.isInitialized());
        goOn.countDown();
        for (Thread stop : stops) {
            stop.join();
        }

        Assert.assertEquals(Collections.emptyList(), failures);
        Assert.assertEquals(Collections.singletonList("user-1 purchase"), received);
        Assert.assertFalse(Countly.isInitialized());
    }

    /**
     * An app that keeps the interface can ask for the queue size at any time: nothing waits once the SDK has stopped.
     */
    @Test(timeout = 60_000)
    public void getQueueSize_isZeroOnceTheSdkHasStopped() {
        for (Runnable end : new Runnable[] { () -> Countly.instance().stop(), () -> Countly.instance().halt() }) {
            Countly.instance().init(config());
            ModuleBackendMode.BackendMode backendMode = Countly.instance().backendM();
            backendMode.recordEvent("user-1", "login", 1, null, null, null, null);
            Assert.assertEquals(1, backendMode.getQueueSize());

            end.run();

            Assert.assertEquals(0, backendMode.getQueueSize());
        }
    }

    /**
     * Halting clears the data and sends nothing.
     */
    @Test(timeout = 60_000)
    public void halt_sendsNothing() {
        Countly.instance().init(config());
        Countly.instance().backendM().recordEvent("user-1", "purchase", 1, null, null, null, null);

        Countly.instance().halt();

        Assert.assertEquals(Collections.emptyList(), received);
    }

    /**
     * Without backend mode the queue is on disk, so a stop sends nothing and the next start does.
     */
    @Test(timeout = 60_000)
    public void stopOfAClient_keepsTheQueueForTheNextStart() throws Exception {
        answersToFail.set(1);
        Config client = clientConfig().enableFeatures(Config.Feature.Events).setEventQueueSizeToSend(1);
        Countly.instance().init(client);
        Countly.instance().events().recordEvent("purchase");
        arrived.await();
        awaitIdleNetwork();

        Countly.instance().stop();
        Assert.assertEquals(Collections.singletonList("server purchase"), received);

        Countly.instance().init(client);
        Assert.assertTrue(TestUtils.waitFor(15_000, () -> received.size() > 1));
        Assert.assertEquals(Arrays.asList("server purchase", "server purchase"), received);
    }

    /**
     * The thread of the running SDK that sends requests.
     *
     * @return the thread
     */
    private static Thread networkThread() throws Exception {
        Thread[] thread = new Thread[1];
        ((DefaultNetworking) SDKCore.instance.networking).tasks.run(new Tasks.Task<Boolean>(Tasks.ID_STRICT) {
            @Override
            public Boolean call() {
                thread[0] = Thread.currentThread();
                return true;
            }
        }).get();
        return thread[0];
    }

    /**
     * The configuration of a backend that sends to a server on this machine.
     *
     * @return the configuration
     */
    private Config config() {
        return clientConfig().enableBackendMode().setEventQueueSizeToSend(1000);
    }

    /**
     * The configuration of a client that sends to a server on this machine.
     *
     * @return the configuration
     */
    private Config clientConfig() {
        TestUtils.checkSdkStorageRootDirectoryExist(TestUtils.getTestSDirectory());
        Config config = new Config("http://127.0.0.1:" + server.getAddress().getPort(), TestUtils.SERVER_APP_KEY, TestUtils.getTestSDirectory());
        return config.disableSdkBehaviorSettingsUpdates().disableHealthCheck().setCustomDeviceId("server").setUsePOST(true);
    }

    /**
     * Waits until the network thread has nothing left to do.
     */
    private static void awaitIdleNetwork() throws Exception {
        DefaultNetworking networking = (DefaultNetworking) SDKCore.instance.networking;
        do {
            networking.tasks.await();
        } while (networking.isSending());
        networking.tasks.await();
    }

    /**
     * Notes a request as its device ID and what it holds, and answers it: at once, after {@link #goOn} while it is
     * {@link #holding}, or byte by byte until then when it is {@link #endless}.
     *
     * @param exchange the request
     */
    private void answer(HttpExchange exchange) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (InputStream in = exchange.getRequestBody()) {
            for (int read = in.read(); read != -1; read = in.read()) {
                body.write(read);
            }
        }
        Map<String, String> params = TestUtils.parseQueryParams(new String(body.toByteArray(), StandardCharsets.UTF_8));
        List<String> content = new ArrayList<>();
        if (params.containsKey("events")) {
            for (Object event : new JSONArray(Utils.urldecode(params.get("events")))) {
                content.add(((JSONObject) event).getString("key"));
            }
        } else {
            content.add(params.containsKey("begin_session") ? "begin_session" : params.containsKey("end_session") ? "end_session" : params.keySet().toString());
        }
        received.add(params.get("device_id") + " " + String.join(",", content));
        arrived.countDown();
        try {
            if (endless) {
                exchange.sendResponseHeaders(200, 0);
                do {
                    exchange.getResponseBody().write(' ');
                    exchange.getResponseBody().flush();
                } while (!goOn.await(100, TimeUnit.MILLISECONDS));
            } else {
                if (holding) {
                    goOn.await();
                }
                exchange.sendResponseHeaders(answersToFail.getAndUpdate(left -> Math.max(0, left - 1)) > 0 ? 500 : 200, 0);
            }
            exchange.getResponseBody().write(ANSWER.getBytes(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            exchange.close();
        }
    }
}
