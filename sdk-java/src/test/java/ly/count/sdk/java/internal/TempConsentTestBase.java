package ly.count.sdk.java.internal;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.Crash;
import ly.count.sdk.java.CrashProcessor;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;

import static org.mockito.Mockito.mock;

/**
 * What the tests of {@link Config#enableTempConsentMode()} share: the steps of a visit, checks, and a device and a server to
 * check. They look at what a server and the device get: the requests that leave the SDK, every file and every stored value, and
 * the answers of the public calls. A {@link StandInServer} on this computer takes the requests of the request queue and the
 * direct ones over real connections.
 * <p>
 * Requests are compared by short names, in the order they arrive: "begin", "events[+Shop start, opened_the_shop]" with
 * "+" for the start of a view, " start" for the first one and "-" for its end, "location erased" and so on.
 */
public class TempConsentTestBase {
    static final String APP_KEY = "the_app_key";
    static final String NEW_APP_KEY = "the_new_app_key";
    static final String DEVICE_ID = "the_first_user";
    static final String STORE = "[CLY]_countly_store.json/";
    static final String SETTINGS_KEY = STORE + "sc";
    static final String HEALTH_CHECK_KEY = STORE + "HEALTH_CHECK";
    static final String REMOTE_CONFIG_KEY = STORE + "rc";
    static final String TRIGGER_GAPS_KEY = STORE + "CONTENT_TRIGGER_GAPS";
    static final String EVENTS_FILE = "[CLY]_event_queue";
    static final String EVENT_OF_THE_EARLIER_RUN = "{\"key\":\"of_the_earlier_run\",\"count\":1,\"timestamp\":1}";

    static final Runnable CHANGE_THE_USER = () -> Countly.instance().deviceId().changeWithoutMerge("bob");

    //what an app records in a visit, one of each kind that a server gets as a request of its own
    static final List<Runnable> STEPS_OF_THE_VISIT = Arrays.asList(
        () -> Countly.session().begin(),
        () -> {
            Countly.instance().views().startView("Shop");
            Countly.instance().events().recordEvent("opened_the_shop");
        },
        () -> {
            Countly.instance().userProfile().setProperty("name", "Lovelace");
            Countly.instance().userProfile().save();
        },
        () -> Countly.instance().crashes().recordHandledException(new IllegalStateException("broken_shop")),
        () -> Countly.instance().location().setLocation("TR", "Izmir", null, null)
    );
    static final String[] THE_VISIT = { "begin", "events[+Shop start, opened_the_shop]", "user", "crash", "location" };
    static final String[] WORDS_OF_THE_VISIT = { "Shop", "opened_the_shop", "Lovelace", "broken_shop", "Izmir" };
    //what runWithConsentAndNoServer() leaves in the request queue
    static final String[] THE_EARLIER_RUN = { "begin", "crash" };
    //what doThingsWithoutConsent() brings in
    static final String[] WORDS_WITHOUT_CONSENT = { "autumn", "platinum", "Cellar", "basement" };

    final Disk disk = new Disk();
    private final AtomicInteger openDirectRequests = new AtomicInteger();
    private final List<StandInServer> servers = new ArrayList<>();
    StandInServer server;

    /**
     * Starts each test on a device without data of the SDK. The start before it takes the log codes that other tests
     * recorded while no SDK ran, which the next health check would report.
     */
    @Before
    @SuppressWarnings("PMD.AvoidAccessibilityAlteration")
    public void setUp() throws IOException, ReflectiveOperationException {
        TestUtils.createCleanTestState();
        //the metrics that a test overrides stay overridden for the next one
        Field metricOverride = Device.class.getDeclaredField("metricOverride");
        metricOverride.setAccessible(true);
        ((Map<?, ?>) metricOverride.get(Device.dev)).clear();
        Countly.instance().init(TestUtils.getBaseConfig());
        TestUtils.createCleanTestState();
        server = startServer();
    }

    /** Ends the run of the test and clears the device. */
    @After
    public void tearDown() {
        CountlyTimer.TIMER_DELAY_MS = 0;
        SDKCore.testDummyModule = null;
        servers.forEach(StandInServer::release);
        TestUtils.createCleanTestState();
        servers.forEach(StandInServer::stop);
    }

    /** What an app may go on doing after a no, one of each kind that the SDK could keep for later. */
    static void doThingsWithoutConsent() {
        Countly.session().addParam("campaign", "autumn");
        Countly.session().begin();
        Countly.instance().userProfile().setProperty("plan", "platinum");
        Countly.instance().userProfile().save();
        Countly.instance().user().edit().setUsername("platinum");
        Countly.instance().views().startAutoStoppedView("Cellar");
        Countly.instance().events().startEvent("basement");
        Countly.instance().crashes().addCrashBreadcrumb("basement");
        Countly.instance().location().setLocation("TR", "basement", null, null);
        Countly.session().addParam("campaign", "autumn");
    }

    /** Checks one value. */
    static void check(String what, Object expected, Object actual) {
        Assert.assertEquals(what, expected, actual);
    }

    /** Checks the requests of the request queue that arrived since the server last forgot them, in their order. */
    void checkSent(String... expected) {
        check("requests of the queue", Arrays.asList(expected), server.sent());
    }

    /** Checks the direct requests that arrived since the server last forgot them, in any order. */
    void checkAsked(String... expected) {
        List<String> sorted = new ArrayList<>(Arrays.asList(expected));
        List<String> asked = server.asked();
        Collections.sort(sorted);
        Collections.sort(asked);
        check("direct requests", sorted, asked);
    }

    /** Checks that no request arrived since the server last forgot them. */
    void checkNothingLeft() {
        checkSent();
        checkAsked();
    }

    /** Checks every file and every value the SDK has stored. */
    void checkStored(Map<String, Object> allowed) {
        Map<String, Object> stored = disk.stored();
        TreeSet<String> names = new TreeSet<>(stored.keySet());
        names.addAll(allowed.keySet());
        for (String name : names) {
            check("stored " + name, allowed.get(name), stored.get(name));
        }
    }

    /** Checks what an app is told about the consent of each feature. */
    static void checkTracking(boolean given) {
        for (Config.Feature feature : Config.Feature.values()) {
            check(feature + " is tracked", given, Countly.isTracking(feature));
        }
    }

    /** Checks that a text has none of the words. */
    static void checkNoWord(String where, String text, String... words) {
        for (String word : words) {
            check(where + " has \"" + word + "\"", false, text.contains(word));
        }
    }

    /** Checks that the first events and views the server got name no view and no event of before. */
    void checkFirstEventsNameNoOthers() {
        JSONObject event = StandInServer.eventsIn(server.first("events")).get(0);
        JSONObject view = StandInServer.eventsIn(server.first("events")).get(1);
        check("event before the first one", "", event.optString("peid"));
        check("view of the first event", "", event.optString("cvid"));
        check("view before the first one", "", view.optString("pvid"));
    }

    /** A config that enables every feature and requires consent, without the option. */
    Config consentConfig() {
        return new Config(server.url(), APP_KEY, TestUtils.getTestSDirectory())
            .setCustomDeviceId(DEVICE_ID)
            .setApplicationVersion("1.0")
            .enableFeatures(Config.Feature.values())
            .setNetworkRequestCooldown(0)
            .setNetworkImportantRequestCooldown(0)
            .setRequiresConsent(true);
    }

    /** A config that enables every feature and requires consent, with the option. */
    Config config() {
        return consentConfig().enableTempConsentMode();
    }

    /** Starts a server that runs until the end of the test. */
    StandInServer startServer() throws IOException {
        StandInServer started = new StandInServer();
        servers.add(started);
        return started;
    }

    /** Starts the SDK and waits until it has done what it does at init. The direct requests are counted on their way. */
    void start(Config config) throws InterruptedException {
        InternalConfig internalConfig = new InternalConfig(config);
        internalConfig.immediateRequestGenerator = () -> (data, endpoint, transport, delayed, networkingEnabled, callback, log) -> {
            openDirectRequests.incrementAndGet();
            new ImmediateRequestMaker().doWork(data, endpoint, transport, delayed, networkingEnabled, answer -> {
                try {
                    callback.callback(answer);
                } finally {
                    openDirectRequests.decrementAndGet();
                }
            }, log);
        };
        Countly.instance().init(internalConfig);
        settle();
    }

    /** Ends the run of before, erases the device and starts the SDK. */
    void startAgainOnAnEmptyDevice(Config config) throws InterruptedException {
        TestUtils.createCleanTestState();
        server.forget();
        start(config);
    }

    /** Starts on an empty device. Something happens on another thread there once an armed call logs a line. */
    Interruption startForAnInterruption(Config config, String line, Runnable event) throws InterruptedException {
        Interruption interruption = new Interruption(line, event);
        startAgainOnAnEmptyDevice(config.setLogListener(interruption));
        return interruption;
    }

    /** Ends the process of the run: its memory is gone, and the next run finds what the device has stored. */
    void endProcess() throws InterruptedException {
        SortedMap<String, String> files = disk.files();
        TestUtils.createCleanTestState();
        files.forEach(disk::write);
        //many IDs in a short time run ahead of the clock, and the next run does not end a session with an ID of the future
        long newestId = TimeUtils.uniqueStorageId();
        waitUntil(() -> System.currentTimeMillis() > newestId);
    }

    /** A run with consent that never reaches the server: the device keeps a session, an error and an event of it. */
    void runWithConsentAndNoServer() throws InterruptedException {
        server.reachable.set(false);
        start(consentConfig());
        Countly.onConsent(Config.Feature.values());
        Countly.instance().crashes().recordHandledException(new IllegalStateException("of the earlier run"));
        Countly.instance().events().recordEvent("of_the_earlier_run");
        settle();
        endProcess();
        server.reachable.set(true);
    }

    /** Lets the SDK reach the server again, once no request is on its way that the server refused. */
    void reachTheServerAgain() throws InterruptedException {
        settle();
        server.reachable.set(true);
    }

    /** Records the visit. */
    static void visit() {
        for (Runnable step : STEPS_OF_THE_VISIT) {
            step.run();
        }
    }

    /** Some requests and the ones that follow. */
    static String[] and(String[] first, String... more) {
        List<String> requests = new ArrayList<>(Arrays.asList(first));
        requests.addAll(Arrays.asList(more));
        return requests.toArray(new String[0]);
    }

    /** Records events that have a number at the end of their name. */
    static void recordEvents(String name, int first, int last) {
        for (int number = first; number <= last; number++) {
            Countly.instance().events().recordEvent(name + number);
        }
    }

    /** Gives the consent for all features and waits until the SDK has done what follows. */
    void giveAll() throws InterruptedException {
        Countly.giveAllConsents();
        settle();
    }

    /** Removes the consent for all features and waits until the SDK has done what follows. */
    void removeAll() throws InterruptedException {
        Countly.removeAllConsents();
        settle();
    }

    /** Packs the recorded events and sends the request queue, as the update timer does, and waits for the end of it. */
    void sendRecorded() throws InterruptedException {
        Countly.instance().attemptToSendStoredRequests();
        settle();
    }

    /** The time, once it is later than every timestamp the SDK has given so far. */
    static long clock() {
        TestUtils.letTheClockCatchUp();
        return System.currentTimeMillis();
    }

    /** Waits for something that happens on another thread. */
    static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        check("it happened in time", true, TestUtils.waitFor(60_000, condition));
    }

    /** Waits until the SDK has stored and sent what it can, and has handled every answer. */
    void settle() throws InterruptedException {
        waitUntil(this::isAtRest);
    }

    /**
     * Whether nothing is left to do: no answer that is on its way, no storage task, no request that could be sent. What can still
     * queue a request is looked at before the queue.
     */
    private boolean isAtRest() {
        int attempts = server.attempts.get();
        boolean nothingComes = openDirectRequests.get() == server.waitingDirect.get();
        boolean queueIsAtRest = !Countly.isInitialized() || isQueueAtRest(SDKCore.instance);
        return nothingComes && queueIsAtRest && openDirectRequests.get() == server.waitingDirect.get() && attempts == server.attempts.get();
    }

    /** Whether the running SDK has queued and sent what it can. */
    private boolean isQueueAtRest(SDKCore core) {
        if (core.module(ModuleConnectionTest.class).batteryRunning.get()) {
            return false;
        }
        for (int round = 0; round < 3; round++) {
            Storage.await(null);
            if (!server.holdsTheQueue.get()) {
                ((DefaultNetworking) core.networking).tasks.await();
            }
        }
        boolean nothingToSend = disk.requestFiles().length == 0 && core.requestQueueMemory.isEmpty();
        return nothingToSend || !server.reachable.get() || !core.config.getNetworkingEnabled() || server.waitingInTheQueue.get() > 0;
    }

    /** A parameter that holds JSON, an empty object for a request without it. */
    static JSONObject json(Map<String, String> request, String param) {
        return new JSONObject(request.containsKey(param) ? request.get(param) : "{}");
    }

    /**
     * Makes calls that find their feature running and then wait for the lock of the SDK, each on a thread of its own, while
     * something happens. Checks that none of them fails.
     */
    static void whileCallsWait(Runnable event, List<Runnable> calls) throws InterruptedException {
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        List<Thread> threads = new ArrayList<>();
        synchronized (Countly.instance()) {
            calls.forEach(call -> threads.add(new Thread(call)));
            for (Thread thread : threads) {
                thread.setUncaughtExceptionHandler((failed, failure) -> failures.add(failure));
                startUntilItWaits(thread);
            }
            event.run();
        }
        for (Thread thread : threads) {
            thread.join(20_000);
        }
        check("failures of the calls", Collections.emptyList(), failures);
    }

    /** Starts a thread, and returns it once it waits for a lock that somebody holds for longer. */
    static Thread startUntilItWaits(Thread thread) throws InterruptedException {
        thread.start();
        waitUntil(() -> isStoppedByALock(thread));
        return thread;
    }

    /** Whether a thread waits for the same lock for some milliseconds already, as it does only shortly for the ones inside the SDK. */
    static boolean isStoppedByALock(Thread thread) {
        ThreadInfo before = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
        LockSupport.parkNanos(10_000_000);
        ThreadInfo now = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
        return before != null && now != null && now.getThreadState() == Thread.State.BLOCKED && now.getBlockedCount() == before.getBlockedCount();
    }

    /** Runs something once on another thread in the middle of a call: when the SDK logs a line that begins with a text. */
    static final class Interruption implements LogCallback {
        final AtomicBoolean armed = new AtomicBoolean(false);
        private final String line;
        private final Thread thread;

        /** Runs the task when the line comes after {@link #armed} was set. */
        Interruption(String line, Runnable task) {
            this.line = line;
            this.thread = new Thread(task);
        }

        @Override
        public void LogHappened(String message, Config.LoggingLevel level) {
            if (message.startsWith(line) && armed.compareAndSet(true, false)) {
                thread.start();
                waitForItsEnd(500);
            }
        }

        /** Waits for the end of the task, for some time at most: it can need a lock that the interrupted call holds. */
        void waitForItsEnd(long milliseconds) {
            try {
                thread.join(milliseconds);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Marks every crash with the season. */
    public static class SeasonProcessor implements CrashProcessor {
        @Override
        public Crash process(Crash crash) {
            return crash.setSegments(Collections.singletonMap("season", "spring"));
        }
    }

    /** The features that need answers of the server, as an app uses them that asks for their interfaces once. */
    static final class FeaturesOfTheServer {
        static final ContentDisplay DISPLAY = new ContentDisplay() {
            @Override
            public ContentScreen getScreen() {
                return new ContentScreen(800, 600);
            }

            @Override
            public void present(ContentData content, ContentCloseCallback onClosed) {
                throw new IllegalStateException("the server never has a content");
            }
        };

        private final ModuleRemoteConfig.RemoteConfig remoteConfig = Countly.instance().remoteConfig();
        private final ModuleFeedback.Feedback feedback = Countly.instance().feedback();
        private final ModuleContent.Content content = Countly.instance().content();

        /** Calls each feature once, and returns those that told the app at once that they refuse. */
        List<String> use() {
            List<String> refused = new CopyOnWriteArrayList<>();
            remoteConfig.downloadAllKeys((result, error, fullUpdate, values) -> {
                if (result == RequestResult.Error) {
                    refused.add("remote config");
                }
            });
            feedback.getAvailableFeedbackWidgets((widgets, error) -> {
                if (error != null) {
                    refused.add("feedback");
                }
            });
            remoteConfig.enrollIntoABTestsForKeys(new String[] { "color" });
            content.setContentDisplay(DISPLAY);
            content.previewContent("content_id");
            return refused;
        }
    }

    /** The folder in which the SDK stores. Its files are read as single bytes, as some hold more than text. */
    static final class Disk {
        private static final String STORE_FILE = "[CLY]_countly_store.json";
        private static final String REQUEST_FILE = "[CLY]_request_";

        private final File folder = TestUtils.getTestSDirectory();

        /** The content of every file, by its name. */
        SortedMap<String, String> files() {
            SortedMap<String, String> files = new TreeMap<>();
            for (File file : folder.listFiles()) {
                files.put(file.getName(), read(file));
            }
            return files;
        }

        /** The content of a file. */
        private static String read(File file) {
            try {
                return new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
            } catch (IOException e) {
                throw new IllegalStateException("could not read " + file, e);
            }
        }

        /** Writes a file. */
        void write(String name, String content) {
            try {
                Files.write(new File(folder, name).toPath(), content.getBytes(StandardCharsets.ISO_8859_1));
            } catch (IOException e) {
                throw new IllegalStateException("could not write " + name, e);
            }
        }

        /**
         * Everything the SDK has stored: the content of each file under its name, and of its store each value under its key. The
         * store is written to a second file and moved then, which Windows refuses at times: that file holds the values then.
         */
        SortedMap<String, Object> stored() {
            SortedMap<String, Object> stored = new TreeMap<>(files());
            Object moved = stored.remove(STORE_FILE);
            Object values = stored.getOrDefault(STORE_FILE + ".tmp", moved);
            stored.remove(STORE_FILE + ".tmp");
            if (values != null && !values.toString().isEmpty()) {
                JSONObject store = new JSONObject(values.toString());
                for (String key : store.keySet()) {
                    stored.put(STORE + key, store.get(key));
                }
            }
            return stored;
        }

        /** The files of the stored requests, oldest first. */
        File[] requestFiles() {
            File[] files = folder.listFiles((parent, name) -> name.startsWith(REQUEST_FILE));
            Arrays.sort(files);
            return files;
        }

        /** The short names of the stored requests, oldest first. */
        List<String> requests() {
            List<String> requests = new ArrayList<>();
            for (File file : requestFiles()) {
                requests.add(StandInServer.describe(StandInServer.decode(read(file).split("\n")[0])));
            }
            return requests;
        }

        /** What may be stored while the user is undecided: the device ID with its type and the version of the storage. */
        SortedMap<String, Object> deviceIdOnly(String deviceId, DeviceIdType type) {
            SortedMap<String, Object> allowed = new TreeMap<>();
            allowed.put(STORE + "did", deviceId);
            allowed.put(STORE + "did_t", type.name());
            allowed.put(STORE + "dv", new MigrationHelper(mock(Log.class)).latestMigrationVersion);
            return allowed;
        }

        /** What may be stored of a run without consent: also the settings of the server and the counters of the health check. */
        SortedMap<String, Object> deviceIdAndSettings(String deviceId, DeviceIdType type) {
            SortedMap<String, Object> allowed = deviceIdOnly(deviceId, type);
            allowed.put(SETTINGS_KEY, stored().get(SETTINGS_KEY));
            allowed.put(HEALTH_CHECK_KEY, stored().get(HEALTH_CHECK_KEY));
            return allowed;
        }
    }
}
