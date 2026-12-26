package ly.count.sdk.java.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.Event;
import ly.count.sdk.java.Session;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * {@link Config#enableTempConsentMode()} within one run and for one user: what waits until the user decides about the consent,
 * and what a yes and a no do with it.
 */
@RunWith(JUnit4.class)
public class TempConsentDecisionTests extends TempConsentTestBase {
    /**
     * Without the option, a run that requires consent does what it always did: init sends the settings request, the health
     * check and the consent state, calls before the consent are ignored, and a consent is told to the server, begins the session
     * and lets later calls through.
     */
    @Test
    public void withoutTheOption_callsBeforeTheConsentAreIgnored() throws InterruptedException {
        start(consentConfig());
        Countly.session().begin();
        Countly.instance().views().startView("Shop");
        Countly.instance().events().recordEvent("opened_the_shop");
        Countly.instance().crashes().recordHandledException(new IllegalStateException("broken_shop"));
        Countly.instance().location().setLocation("TR", "Izmir", null, null);
        sendRecorded();
        checkSent("consent of none");
        checkAsked("settings", "health check");
        checkNoWord("stored", disk.stored().toString(), WORDS_OF_THE_VISIT);

        server.forget();
        Countly.onConsent(Config.Feature.values());
        Countly.instance().events().recordEvent("with_consent");
        sendRecorded();
        checkSent("consent of all", "begin", "events[with_consent]");
        checkAsked();
    }

    /**
     * Without the option, the two calls change the consent of every feature, as the calls that name features do. The user profile
     * runs without its feature from the init on, and a removal stops it too.
     */
    @Test
    public void withoutTheOption_theNewCallsChangeTheConsentOfEveryFeature() throws InterruptedException {
        start(consentConfig());
        giveAll();
        Countly.instance().events().recordEvent("with_consent");
        sendRecorded();
        checkSent("consent of none", "consent of all", "begin", "events[with_consent]");
        checkTracking(true);

        server.forget();
        removeAll();
        Countly.instance().events().recordEvent("without_consent");
        sendRecorded();
        checkSent("end", "location erased", "consent of none");
        check("events are tracked", false, Countly.isTracking(Config.Feature.Events));

        startAgainOnAnEmptyDevice(consentConfig().setFeatures(Config.Feature.Events));
        giveAll();
        removeAll();
        Countly.instance().userProfile().setProperty("name", "Lovelace");
        Countly.instance().userProfile().save();
        sendRecorded();
        checkSent("consent of none", "consent of events", "consent of none");
    }

    /** The user properties of the configuration and recorded metrics wait for the decision like everything else. */
    @Test
    public void userPropertiesOfTheConfigAndMetrics_waitForTheDecision() throws InterruptedException {
        start(config().setUserProperties(Collections.singletonMap("name", "Lovelace")));
        Countly.instance().recordMetrics(Collections.singletonMap("_store", "Izmir"));
        settle();
        checkNothingLeft();
        checkNoWord("stored", disk.stored().toString(), "Lovelace", "Izmir");

        giveAll();
        sendRecorded();
        check("sent requests", true, server.sent().contains("user"));
        check("sent words", true, String.valueOf(server.queued).contains("Lovelace") && String.valueOf(server.queued).contains("Izmir"));

        startAgainOnAnEmptyDevice(config().setUserProperties(Collections.singletonMap("name", "Lovelace")));
        Countly.instance().recordMetrics(Collections.singletonMap("_store", "Izmir"));
        removeAll();
        sendRecorded();
        checkSent("location erased", "consent of none");
        checkNoWord("stored", disk.stored().toString(), "Lovelace", "Izmir");
    }

    /** While consent is not required, the option changes neither a request nor what is stored, also when the user changes. */
    @Test
    public void withoutRequiredConsent_theOptionChangesNothing() throws InterruptedException {
        List<String> without = outcomeOf(consentConfig().setRequiresConsent(false));
        List<String> with = outcomeOf(config().setRequiresConsent(false));

        check("run with the option", without, with);
        check("the visit arrives", true, String.valueOf(with).contains("opened_the_shop"));
        check("the event of the next user arrives", true, String.valueOf(with).contains("of_the_next_user"));
        Countly.onConsent(Config.Feature.Events);
        check("ignored calls", 0, countedLogCode("w402"));
    }

    /** While consent is not required, giving and removing it does nothing. */
    @Test
    public void withoutRequiredConsent_theNewCallsAreIgnored() throws InterruptedException {
        start(config().setRequiresConsent(false));
        removeAll();
        visit();
        settle();
        checkSent(THE_VISIT);

        giveAll();
        checkSent(THE_VISIT);
        checkTracking(true);
    }

    /** In backend mode the option has no effect, not on consent calls either, and a warning says so. */
    @Test
    public void backendMode_theOptionHasNoEffect() throws InterruptedException {
        List<String> without = outcomeInBackendMode(consentConfig());
        List<String> warnings = new CopyOnWriteArrayList<>();
        List<String> with = outcomeInBackendMode(config().setLogListener((message, level) -> {
            if (level == Config.LoggingLevel.WARN && message.contains("enableTempConsentMode")) {
                warnings.add(message);
            }
        }));

        check("run with the option", without, with);
        check("the event arrives", true, with.contains("events[opened_the_shop]"));
        check("warnings about the option", 1, warnings.size());
    }

    /** Before init the two calls do nothing, and the next health check reports them. */
    @Test
    public void beforeInit_theNewCallsAreIgnored() throws InterruptedException {
        Countly.giveAllConsents();
        Countly.removeAllConsents();
        start(config());
        giveAll();
        check("calls before init", 2, server.healthCheck().getJSONObject("lc").optInt("w101"));
    }

    /**
     * Until the user decides no request leaves: not the recorded ones, no settings request and no health check, also when
     * the app asks to send. An app that asks is told that no feature is tracked.
     */
    @Test
    public void undecided_noRequestLeaves() throws InterruptedException {
        start(config());
        visit();
        sendRecorded();
        checkNothingLeft();
        checkTracking(false);
    }

    /** Until the user decides, the device stores its ID and nothing of what was recorded. */
    @Test
    public void undecided_onlyTheDeviceIdIsStored() throws InterruptedException {
        start(config());
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        Countly.instance().userProfile().setProperty("plan", "gold");
        settle();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
    }

    /** A device ID the SDK generates is created and stored as usual while the user is undecided. */
    @Test
    public void undecided_aGeneratedDeviceIdIsStored() throws InterruptedException {
        start(config().setCustomDeviceId(null));
        visit();
        settle();
        String generated = Countly.instance().deviceId().getID();
        checkStored(disk.deviceIdOnly(generated, DeviceIdType.SDK_GENERATED));

        giveAll();
        check("device IDs of the requests", Collections.singletonList(generated), server.valuesOf("device_id"));
    }

    /**
     * The update timer finds the state too, on its own thread: it packs events, saves profile changes, updates the session
     * and saves the health check counters, but nothing of it is sent or stored. All of it is there after a yes.
     */
    @Test
    public void undecided_theTimerSendsAndStoresNothing() throws InterruptedException {
        AtomicInteger ticks = new AtomicInteger();
        SDKCore.testDummyModule = new ModuleBase() {
            @Override
            protected void onTimer() {
                ticks.incrementAndGet();
            }
        };
        start(config().setUpdateSessionTimerDelay(1));
        waitUntil(() -> ticks.get() > 0);
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        Countly.instance().userProfile().setProperty("plan", "gold");
        int before = ticks.get();
        waitUntil(() -> ticks.get() > before + 1);
        SDKCore.instance.countlyTimer.stopTimer();
        settle();
        checkNothingLeft();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        check("the last update has a duration", true, server.last("update").containsKey("session_duration"));
        List<String> sent = server.sent();
        sent.removeAll(Collections.singleton("update"));
        check("requests besides the updates", Arrays.asList(and(THE_VISIT, "events[not_packed_yet]", "user", "consent of all")), sent);
    }

    /** The older calls of the session record while the user is undecided as well. */
    @Test
    @SuppressWarnings("deprecation")
    public void undecided_olderCallsAreRecordedToo() throws InterruptedException {
        start(config());
        Countly.session().begin();
        Countly.instance().view("Shop");
        Countly.instance().event("opened_the_shop").record();
        Event checkout = Countly.instance().timedEvent("checkout");
        check("the timed event was started", true, checkout != null);
        checkout.endAndRecord();
        Countly.instance().user().edit().setName("Lovelace").commit();
        Countly.instance().addCrashReport(new IllegalStateException("broken_shop"), false);
        Countly.instance().addLocation(38.4, 27.1);
        Countly.instance().addParam("campaign", "winter");
        Countly.session().update();
        settle();
        checkNothingLeft();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        checkSent("begin", "events[+Shop start, opened_the_shop, checkout]", "user", "crash", "location", "update", "consent of all");
        check("parameter of the app", "winter", server.first("update").get("campaign"));
    }

    /**
     * A yes sends the whole visit in the order and with the times of the recording, as one session. The consent state follows
     * it, and the settings request and the health check that waited go out once each. An event that was not packed yet follows
     * with the next packing, with its own time too.
     */
    @Test
    public void giveAll_sendsTheVisitInOrderWithItsTimes() throws InterruptedException {
        start(config());
        List<Long> times = new ArrayList<>();
        for (Runnable step : STEPS_OF_THE_VISIT) {
            times.add(clock());
            step.run();
        }
        times.add(clock());
        Countly.instance().events().recordEvent("not_packed_yet");
        settle();
        checkNothingLeft();
        times.add(clock());
        giveAll();

        checkSent(and(THE_VISIT, "consent of all"));
        checkAsked("settings", "health check");
        checkTracking(true);
        checkTime("time of the begin", times, 0, server.first("begin").get("timestamp"));
        for (JSONObject event : StandInServer.eventsIn(server.first("events"))) {
            checkTime("time of " + event.getString("key"), times, 1, event.get("timestamp"));
        }
        checkTime("time of the events request", times, 2, server.first("events").get("timestamp"));
        checkTime("time of the user", times, 2, server.first("user").get("timestamp"));
        checkTime("time of the crash", times, 3, server.first("crash").get("timestamp"));
        checkTime("time of the location", times, 4, server.first("location").get("timestamp"));

        sendRecorded();
        checkSent(and(THE_VISIT, "consent of all", "events[not_packed_yet]"));
        checkTime("time of the event that follows", times, 5, StandInServer.eventsIn(server.last("events")).get(0).get("timestamp"));
    }

    /** What a yes sends has the values of the recording: the same as with consent from the start. */
    @Test
    public void giveAll_sendsTheValuesOfTheRecording() throws InterruptedException {
        start(config());
        Countly.session().begin();
        Countly.instance().views().startView("Shop", TestUtils.map("floor", 2));
        Countly.instance().events().recordEvent("opened_the_shop", TestUtils.map("door", "north"), 3, 4.5, 6.5);
        Countly.instance().userProfile().setProperties(TestUtils.map("name", "Lovelace", "plan", "gold"));
        Countly.instance().userProfile().incrementBy("visits", 2);
        Countly.instance().userProfile().save();
        Countly.instance().crashes().recordHandledException(new IllegalStateException("broken_shop"), TestUtils.map("door", "south"));
        Countly.instance().location().setLocation("TR", "Izmir", "38.4,27.1", null);
        settle();
        checkNothingLeft();
        giveAll();
        checkSent(and(THE_VISIT, "consent of all"));

        check("app keys", Collections.singletonList(APP_KEY), server.valuesOf("app_key"));
        check("device IDs", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));
        check("app version of the session", "1.0", json(server.first("begin"), "metrics").optString("_app_version"));
        check("location of the session, which is not hidden", null, server.first("begin").get("location"));
        List<JSONObject> events = StandInServer.eventsIn(server.first("events"));
        check("floor of the view", 2, events.get(0).getJSONObject("segmentation").optInt("floor"));
        check("door of the event", "north", events.get(1).getJSONObject("segmentation").optString("door"));
        check("count, sum and duration of the event", "3 4.5 6.5", events.get(1).get("count") + " " + events.get(1).get("sum") + " " + events.get(1).get("dur"));
        check("view of the event", events.get(0).getString("id"), events.get(1).optString("cvid"));
        JSONObject user = json(server.first("user"), "user_details");
        check("name of the user", "Lovelace", user.optString("name"));
        check("plan of the user", "gold", user.getJSONObject("custom").optString("plan"));
        check("visits of the user", "{\"$inc\":2}", String.valueOf(user.getJSONObject("custom").opt("visits")));
        JSONObject crash = json(server.first("crash"), "crash");
        check("message of the crash", true, crash.optString("_error").contains("broken_shop"));
        check("segmentation of the crash", "{\"door\":\"south\"}", String.valueOf(crash.opt("_custom")));
        check("the crash was not fatal", true, crash.optBoolean("_nonfatal"));
        check("place", "TR Izmir 38.4,27.1", server.first("location").get("country_code") + " " + server.first("location").get("city") + " " + server.first("location").get("location"));
    }

    /**
     * A yes does not interrupt what runs: the session, the view, the timed event, the breadcrumb and the unsaved profile
     * change of the time before it end up in the requests after it. The server gets exactly one begin and one end.
     */
    @Test
    public void giveAll_whatRunsGoesOn() throws InterruptedException {
        start(config());
        Session session = Countly.session();
        session.begin();
        String view = Countly.instance().views().startView("Shop");
        Countly.instance().events().startEvent("checkout");
        Countly.instance().crashes().addCrashBreadcrumb("looked at the basket");
        Countly.instance().userProfile().setProperty("name", "Lovelace");
        settle();
        long decidedAt = clock();
        giveAll();

        double sinceTheDecision = (clock() - decidedAt) / 1000.0;
        check("the timed event was running", true, Countly.instance().events().endEvent("checkout"));
        Countly.instance().views().stopViewWithID(view);
        Countly.instance().crashes().recordHandledException(new IllegalStateException("late"));
        session.end();
        sendRecorded();
        checkSent("begin", "consent of all", "events[+Shop start]", "user", "crash", "events[checkout, -Shop]", "end");
        check("session of the end", server.first("begin").get("session_id"), server.first("end").get("session_id"));
        check("breadcrumb", "looked at the basket", json(server.first("crash"), "crash").optString("_logs"));
        check("name of the user", "Lovelace", json(server.first("user"), "user_details").optString("name"));
        List<JSONObject> events = StandInServer.eventsIn(server.last("events"));
        check("view that ended", view, events.get(1).getString("id"));
        check("the timed event started before the yes", true, events.get(0).getDouble("dur") >= sinceTheDecision);
    }

    /** What another thread records in the middle of a yes is neither lost nor sent twice, and stays in its order. */
    @Test
    public void giveAll_whileAnotherThreadRecords() throws InterruptedException {
        start(config().setEventQueueSizeToSend(1));
        Countly.session().begin();
        List<String> expected = new CopyOnWriteArrayList<>(Collections.singletonList("begin"));
        AtomicBoolean recording = new AtomicBoolean(true);
        Thread recorder = new Thread(() -> {
            while (recording.get()) {
                recordEvents("event_", expected.size(), expected.size());
                expected.add("events[event_" + expected.size() + "]");
                TestUtils.letTheClockCatchUp();
            }
        });
        recorder.start();
        waitUntil(() -> expected.size() > 50);
        Countly.giveAllConsents();
        int before = expected.size();
        waitUntil(() -> expected.size() > before + 50);
        recording.set(false);
        recorder.join();
        sendRecorded();
        List<String> sent = server.sent();
        check("the server was told", true, sent.remove("consent of all"));
        check("other requests of the queue", expected, sent);
    }

    /** A request that another thread was about to queue during a yes is not lost. */
    @Test
    public void giveAll_aRequestOnItsWayToTheQueueIsSent() throws InterruptedException {
        Interruption yes = new Interruption("New request ", Countly::giveAllConsents);
        start(config().setLogListener(yes));
        Countly.session().begin();
        Countly.instance().events().recordEvent("opened_the_shop");
        yes.armed.set(true);
        Countly.instance().attemptToSendStoredRequests();
        yes.waitForItsEnd(20_000);
        settle();
        check("a request was on its way", false, yes.armed.get());
        checkSent("begin", "events[opened_the_shop]", "consent of all");
    }

    /**
     * A yes begins a session when none runs, as every consent for sessions does, unless the app does not enable sessions. The
     * server is told about the consent before it.
     */
    @Test
    public void giveAll_beginsASessionWhenNoneRuns() throws InterruptedException {
        start(config());
        Countly.instance().events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("consent of all", "begin", "events[opened_the_shop]");
        check("the session runs", true, Countly.session().isActive());

        startAgainOnAnEmptyDevice(config().setFeatures(Config.Feature.Events));
        giveAll();
        checkSent("consent of events");
        check("the session runs", false, Countly.session().isActive());
    }

    /**
     * Remote config, content and feedback need the server: until a yes their calls behave as without consent, and with it
     * they start, also for an app that keeps the interfaces of before. The automatic download of remote config runs once.
     */
    @Test
    public void giveAll_startsTheFeaturesThatWaited() throws InterruptedException {
        start(config().enableRemoteConfigAutomaticTriggers());
        FeaturesOfTheServer features = new FeaturesOfTheServer();
        Countly.session().begin();
        check("refused calls", Arrays.asList("remote config", "feedback"), features.use());
        settle();
        checkNothingLeft();

        giveAll();
        checkSent("begin", "consent of all");
        checkAsked("remote config", "settings", "health check");

        server.forget();
        check("refused calls", Collections.emptyList(), features.use());
        settle();
        checkSent("enrollment");
        checkAsked("remote config", "content", "feedback widgets");
    }

    /** Settings ask for the content zone: it is entered with the yes, not before. */
    @Test
    public void giveAll_entersTheContentZoneTheSettingsAskFor() throws InterruptedException {
        String settings = new ServerConfigBuilder().contentZone(true).build();
        server.settings.set(settings);
        start(config().setSdkBehaviorSettings(settings));
        Countly.instance().content().setContentDisplay(FeaturesOfTheServer.DISPLAY);
        Countly.session().begin();
        settle();
        checkNothingLeft();
        SortedMap<String, Object> allowed = disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED);
        allowed.put(SETTINGS_KEY, disk.stored().get(SETTINGS_KEY));
        checkStored(allowed);

        CountlyTimer.TIMER_DELAY_MS = 20;
        Countly.giveAllConsents();
        waitUntil(() -> server.asked().contains("content"));
    }

    /**
     * What the config brings for a feature counts from the start: the location goes with the session, the global segmentation
     * with the view and the crash processor sees the crash.
     */
    @Test
    public void giveAll_valuesOfTheConfigCountFromTheStart() throws InterruptedException {
        Config config = config().setLocation("TR", "Izmir", null, null).setCrashProcessorClass(SeasonProcessor.class);
        config.views.setGlobalViewSegmentation(TestUtils.map("season", "spring"));
        start(config);
        Countly.session().begin();
        Countly.instance().views().startView("Shop");
        Countly.instance().crashes().recordHandledException(new IllegalStateException("broken_shop"));
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();

        checkSent("location", "begin", "crash", "consent of all", "events[+Shop start]");
        check("city of the session", "Izmir", server.first("begin").get("city"));
        check("season of the view", "spring", StandInServer.eventsIn(server.first("events")).get(0).getJSONObject("segmentation").optString("season"));
        check("season of the crash", "{\"season\":\"spring\"}", String.valueOf(json(server.first("crash"), "crash").opt("_custom")));
    }

    /**
     * The server gathers the log lines of the SDK. Those of before the yes wait too, and arrive after it. A timed event that
     * is cancelled is quoted only by such lines.
     */
    @Test
    public void giveAll_releasesTheGatheredLogLines() throws InterruptedException {
        server.settings.set(new ServerConfigBuilder().logGatheringOn("gather", "ewidv", 10).build());
        start(config());
        Countly.instance().events().startEvent("checkout");
        Countly.instance().events().cancelEvent("checkout");
        settle();
        checkNothingLeft();
        check("lines with consent", 0, SDKCore.instance.L.heldLogLineCount());

        giveAll();
        waitForLogLine("checkout");
    }

    /** With the settings requests and the health check turned off in the config, a decision sends neither of them. */
    @Test
    public void giveAll_sendsNoSettingsRequestAndNoHealthCheckThatAreTurnedOff() throws InterruptedException {
        start(config().disableSdkBehaviorSettingsUpdates().disableHealthCheck());
        Countly.session().begin();
        settle();
        checkNothingLeft();
        giveAll();
        checkSent("begin", "consent of all");
        checkAsked();
    }

    /**
     * A yes stores what was recorded, so it is not lost when the server can not be reached and the process ends: the next run
     * sends all of it, the event that was not packed yet and the end of the session included. The counters of the health check
     * are stored too.
     */
    @Test
    public void giveAll_storesWhatWasRecorded() throws InterruptedException {
        server.reachable.set(false);
        start(config());
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        Countly.onConsent(Config.Feature.Events);
        giveAll();
        check("stored requests", Arrays.asList(and(THE_VISIT, "consent of all")), disk.requests());
        check("the event is stored", true, String.valueOf(disk.stored().get(EVENTS_FILE)).contains("not_packed_yet"));
        Countly.instance().events().recordEvent("after_the_yes");
        endProcess();

        reachTheServerAgain();
        start(config());
        checkSent(and(THE_VISIT, "consent of all", "events[not_packed_yet, after_the_yes]", "end"));
        checkAsked();
        giveAll();
        check("ignored calls of the run before", 1, server.healthCheck().getJSONObject("lc").optInt("w402"));
    }

    /**
     * The same decision again changes nothing: no second settings request, no second location erase, no second consent state, and
     * no new session, also when the app ended the running one.
     */
    @Test
    public void theSameDecisionAgain_changesNothing() throws InterruptedException {
        start(config());
        Countly.session().begin();
        giveAll();
        Countly.session().end();
        giveAll();
        checkSent("begin", "consent of all", "end");
        checkAsked("settings", "health check");

        removeAll();
        removeAll();
        checkSent("begin", "consent of all", "end", "location erased", "consent of none");
        checkAsked("settings", "health check");
    }

    /**
     * A no sends only what a run without consent sends, each once: the settings request, the health check, the location erase and
     * the consent state. Nothing of the visit is left on the device, and what the app records later is ignored.
     */
    @Test
    public void removeAll_deletesTheVisitAndSendsOnlyTheRefusal() throws InterruptedException {
        start(config());
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        Countly.instance().userProfile().setProperty("plan", "gold");
        settle();
        checkNothingLeft();

        removeAll();
        Countly.instance().events().recordEvent("after_the_no");
        Countly.session().end();
        sendRecorded();
        checkSent("location erased", "consent of none");
        checkAsked("settings", "health check");
        checkTracking(false);
        checkNoWord("stored", disk.stored().toString(), WORDS_OF_THE_VISIT);
        checkNoWord("stored", disk.stored().toString(), "not_packed_yet", "gold", "after_the_no");
        checkStored(disk.deviceIdAndSettings(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
        check("stored calls", "{}", String.valueOf(new JSONObject(String.valueOf(disk.stored().get(HEALTH_CHECK_KEY))).get("MU")));
    }

    /**
     * After a no the features have forgotten the session, the view, the timed event, the breadcrumb, the location and the
     * unsaved profile change. A later yes is a normal consent change: it begins a session, and nothing of before the no
     * turns up in it.
     */
    @Test
    public void removeAll_theFeaturesForgetWhatTheyHold() throws InterruptedException {
        start(config());
        Countly.session().begin();
        Countly.session().addParam("campaign", "winter");
        Countly.instance().views().startView("Shop");
        Countly.instance().events().startEvent("checkout");
        Countly.instance().crashes().addCrashBreadcrumb("looked at the basket");
        Countly.instance().location().setLocation("TR", "Izmir", null, null);
        Countly.instance().userProfile().setProperty("name", "Lovelace");
        settle();
        checkNothingLeft();
        removeAll();

        server.forget();
        giveAll();
        check("the timed event was forgotten", false, Countly.instance().events().endEvent("checkout"));
        Countly.instance().views().stopViewWithName("Shop");
        Countly.instance().crashes().recordHandledException(new IllegalStateException("late"));
        Countly.session().end();
        sendRecorded();
        checkSent("consent of all", "begin", "crash", "end");
        checkAsked();
        checkNoWord("requests", server.queued.toString(), WORDS_OF_THE_VISIT);
        checkNoWord("requests", server.queued.toString(), "winter", "looked at the basket");
    }

    /** A parameter that waits for a session to begin is forgotten at once too, so the session of a later yes does not bring it. */
    @Test
    public void removeAll_forgetsASessionThatHasNotBegun() throws InterruptedException {
        start(config());
        Session waiting = Countly.session();
        waiting.addParam("campaign", "winter");
        settle();
        checkNothingLeft();
        removeAll();
        check("the session is another one", true, waiting != Countly.session());
        giveAll();
        checkSent("location erased", "consent of none", "consent of all", "begin");
        checkNoWord("requests", server.queued.toString(), "winter");
    }

    /** The first events after a no and a later yes do not name the view and the event that the no deleted. */
    @Test
    public void removeAll_laterEventsDoNotNameTheDeletedOnes() throws InterruptedException {
        start(config());
        Countly.instance().views().startView("Shop");
        Countly.instance().events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        removeAll();
        giveAll();

        server.forget();
        Countly.instance().events().recordEvent("at_the_door");
        Countly.instance().views().startView("Home");
        sendRecorded();
        checkSent("events[at_the_door, +Home start]");
        checkFirstEventsNameNoOthers();
    }

    /**
     * What a user does after a no is not stored, and not sent with a later yes either: the session of the time without consent
     * is over then, also for an app that kept it.
     */
    @Test
    public void removeAll_laterCallsAreNotSentWithALaterYes() throws InterruptedException {
        start(config());
        removeAll();
        checkSent("location erased", "consent of none");
        server.forget();
        doThingsWithoutConsent();
        Session withoutConsent = Countly.session();
        sendRecorded();
        checkNothingLeft();
        checkStored(disk.deviceIdAndSettings(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        withoutConsent.end();
        Countly.instance().views().startAutoStoppedView("Home");
        Countly.instance().crashes().recordHandledException(new IllegalStateException("late"));
        sendRecorded();
        checkSent("consent of all", "begin", "crash", "events[+Home start]");
        checkNoWord("requests", server.queued.toString(), WORDS_WITHOUT_CONSENT);
    }

    /** Log lines quote what the app does, so a no deletes those of before it, and a later yes does not bring those of after it. */
    @Test
    public void removeAll_deletesTheGatheredLogLines() throws InterruptedException {
        server.settings.set(new ServerConfigBuilder().logGatheringOn("gather", "ewidv", 10).build());
        start(config());
        Countly.instance().events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        removeAll();
        doThingsWithoutConsent();
        giveAll();

        Countly.instance().events().recordEvent("after_the_yes");
        waitForLogLine("after_the_yes");
        checkNoWord("log lines", server.logLines(), "opened_the_shop");
        checkNoWord("log lines", server.logLines(), WORDS_WITHOUT_CONSENT);
    }

    /**
     * A no on another thread, when a call has just passed its consent check: whatever the call records, nothing of it is
     * stored or sent.
     */
    @Test
    public void removeAll_whileAnotherThreadRecords() throws InterruptedException {
        refuseDuring("[SessionImpl] begin", () -> Countly.session().begin());
        refuseDuring("[ModuleEvents] recordEventInternal, Recording event", () -> Countly.instance().events().recordEvent("late_word"));
        refuseDuring("[ModuleViews] Recording view", () -> Countly.instance().views().startView("late_word"));
        refuseDuring("[ModuleCrash] onCrash", () -> Countly.instance().crashes().recordHandledException(new IllegalStateException("late_word")));
        refuseDuring("[ModuleLocation] setLocationInternal", () -> Countly.instance().location().setLocation("TR", "late_word", null, null));
        refuseDuring("[ModuleUserProfile] saveInternal, generated", () -> {
            Countly.instance().userProfile().setProperty("plan", "late_word");
            Countly.instance().userProfile().save();
        });
    }

    /** A request that another thread was about to queue during a no is not sent with a later yes either. */
    @Test
    public void removeAll_aRequestOnItsWayToTheQueueIsNotSentWithALaterYes() throws InterruptedException {
        Interruption decisions = new Interruption("New request ", () -> {
            Countly.removeAllConsents();
            Countly.giveAllConsents();
        });
        start(config().setLogListener(decisions));
        Countly.instance().events().recordEvent("late_word");
        decisions.armed.set(true);
        Countly.instance().attemptToSendStoredRequests();
        decisions.waitForItsEnd(20_000);
        check("a request was on its way", false, decisions.armed.get());
        sendRecorded();
        checkSent("location erased", "consent of none", "consent of all", "begin");
    }

    /**
     * A feature can finish something on another thread while the consent is missing: the storage takes nothing of it, also when
     * the feature does not know that it stopped.
     */
    @Test
    public void removeAll_theStorageTakesNothingLate() throws InterruptedException {
        start(config());
        ModuleLocation location = new ModuleLocation();
        location.init(SDKCore.instance.config);
        storeLate();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
        removeAll();
        storeLate();
        location.setLocationInternal("TR", "late", null, null);
        settle();
        checkSent("location erased", "consent of none");
        checkStored(disk.deviceIdAndSettings(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
    }

    /** Events that another thread is writing to the disk during a no are deleted with it. */
    @Test
    public void removeAll_eventsOnTheirWayToTheDiskAreDeleted() throws InterruptedException {
        Interruption refusal = new Interruption("[SDKStorage] Writing EQ to json file", Countly::removeAllConsents);
        start(config().setLogListener(refusal));
        giveAll();
        refusal.armed.set(true);
        SDKCore.instance.sdkStorage.storeEventQueue("late");
        refusal.waitForItsEnd(20_000);
        check("events were on their way", false, refusal.armed.get());
        check("stored events", null, disk.stored().get(EVENTS_FILE));
    }

    /**
     * The SDK records profile changes also when the config does not enable them, so they wait and are deleted in this case too.
     * With a later yes they are recorded again.
     */
    @Test
    public void removeAll_deletesProfileChangesWithoutTheirFeature() throws InterruptedException {
        start(config().setFeatures(Config.Feature.Events));
        Countly.instance().userProfile().setProperty("name", "Lovelace");
        Countly.instance().userProfile().save();
        settle();
        checkNothingLeft();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        removeAll();
        Countly.instance().userProfile().setProperty("name", "Lovelace");
        Countly.instance().userProfile().save();
        sendRecorded();
        checkSent("consent of none");
        checkAsked("settings", "health check");
        checkStored(disk.deviceIdAndSettings(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        Countly.instance().userProfile().setProperty("name", "Ada");
        Countly.instance().userProfile().save();
        settle();
        checkSent("consent of none", "consent of events", "user");
        check("name of the user", "Ada", json(server.first("user"), "user_details").optString("name"));
    }

    /** A no after a yes is a normal consent change: what was recorded with consent is sent, the end of the session too. */
    @Test
    public void removeAll_afterAYesEndsTheSession() throws InterruptedException {
        start(config());
        Countly.session().begin();
        giveAll();
        Countly.instance().crashes().recordHandledException(new IllegalStateException("with consent"));
        removeAll();
        Countly.instance().events().recordEvent("after_the_no");
        doThingsWithoutConsent();
        sendRecorded();
        checkSent("begin", "consent of all", "crash", "end", "location erased", "consent of none");
        checkAsked("settings", "health check");
        checkTracking(false);
        checkNoWord("stored", disk.stored().toString(), WORDS_WITHOUT_CONSENT);
    }

    /**
     * A no after a yes leaves no session and no crash on the device, also when the app adds to a session that has ended, and
     * when another thread stores a crash in the last instant.
     */
    @Test
    public void removeAll_afterAYesDeletesStoredSessionsAndCrashes() throws InterruptedException {
        Interruption crash = new Interruption("[SDKCore] keepRecordedDataIn, what the SDK records goes to [NOWHERE]",
            () -> Storage.push(SDKCore.instance.config, new CrashImpl(SDKCore.instance.L).addThrowable(new IllegalStateException("late"))));
        start(config().setLogListener(crash));
        giveAll();
        Session ended = Countly.session();
        ended.end();
        ended.addParam("campaign", "winter");
        settle();
        crash.armed.set(true);
        removeAll();
        check("a crash was stored", false, crash.armed.get());
        checkNoWord("stored", disk.stored().keySet().toString(), "[CLY]_session", "[CLY]_crash");
    }

    /** An app that turns the location off in the config: the location is erased once, with a yes as with a no. */
    @Test
    public void disabledLocation_isErasedOnce() throws InterruptedException {
        for (Runnable decision : Arrays.<Runnable>asList(Countly::giveAllConsents, Countly::removeAllConsents)) {
            startAgainOnAnEmptyDevice(config().disableLocation());
            checkNothingLeft();
            decision.run();
            settle();
            check("erases", 1, Collections.frequency(server.sent(), "location erased"));
        }
    }

    /** The settings answer after a no asks for a connection test, which needs no consent: it runs and its report is sent. */
    @Test
    public void removeAll_aConnectionTestStillRuns() throws InterruptedException {
        server.settings.set(new ServerConfigBuilder().connectionTest(1).build());
        start(config());
        checkNothingLeft();
        removeAll();
        checkSent("location erased", "consent of none", "connection test");
    }

    /**
     * The memory holds as many requests as the settings say: when more are recorded, the oldest go and are counted. With a yes the
     * consent state takes the place of one more.
     */
    @Test
    public void limit_theNewestRequestsStay() throws InterruptedException {
        String settings = new ServerConfigBuilder().requestQueueSize(6).build();
        server.settings.set(settings);
        start(config().setEventQueueSizeToSend(1).setSdkBehaviorSettings(settings));
        Countly.session().begin();
        recordEvents("event_", 1, 12);
        settle();
        checkNothingLeft();

        giveAll();
        checkSent("events[event_8]", "events[event_9]", "events[event_10]", "events[event_11]", "events[event_12]", "consent of all");
        check("dropped requests", 8, server.healthCheck().getJSONObject("lc").optInt("w310") + countedLogCode("w310"));
    }

    /** Without a size in the settings the memory holds 1000 requests, also though the stored queue has no limit then. */
    @Test
    public void limit_isAThousandRequestsWithoutASetting() throws InterruptedException {
        server.reachable.set(false);
        start(config().setEventQueueSizeToSend(1));
        Countly.session().begin();
        recordEvents("event_", 1, 1002);
        giveAll();
        List<String> stored = disk.requests();
        check("stored requests", 1001, stored.size());
        check("oldest request", "events[event_3]", stored.get(0));
        check("newest recorded request", "events[event_1002]", stored.get(999));
        check("request behind them", "consent of all", stored.get(1000));
    }

    /** The size that the developer set limits the memory while the settings bring none. A size of 0 or less keeps one request. */
    @Test
    public void limit_isTheSizeOfTheConfigWithoutASetting() throws InterruptedException {
        start(config().setEventQueueSizeToSend(1).setRequestQueueMaxSize(3));
        Countly.session().begin();
        recordEvents("event_", 1, 5);
        settle();
        checkNothingLeft();
        giveAll();
        checkSent("events[event_3]", "events[event_4]", "events[event_5]", "consent of all");

        for (int size = 0; size > -3; size--) {
            startAgainOnAnEmptyDevice(config().setEventQueueSizeToSend(1).setRequestQueueMaxSize(size));
            recordEvents("event_", 1, 5);
            giveAll();
            checkSent("events[event_5]", "consent of all", "begin");
        }
    }

    /** What a yes stores goes behind the stored requests; when they do not fit together, the oldest go. */
    @Test
    public void limit_aYesDropsTheOldestStoredRequests() throws InterruptedException {
        String settings = new ServerConfigBuilder().requestQueueSize(6).build();
        server.settings.set(settings);
        server.reachable.set(false);
        start(consentConfig().setEventQueueSizeToSend(1).setSdkBehaviorSettings(settings));
        Countly.onConsent(Config.Feature.values());
        recordEvents("old_", 1, 2);
        Countly.session().end();
        settle();
        endProcess();

        start(config().setEventQueueSizeToSend(1));
        Countly.session().begin();
        recordEvents("new_", 1, 2);
        giveAll();
        reachTheServerAgain();
        sendRecorded();
        checkSent("events[old_2]", "end", "begin", "events[new_1]", "events[new_2]", "consent of all");
    }

    /** A call for single features decides nothing, and one without any neither: each is ignored with a warning and its log code. */
    @Test
    public void singleFeatures_callsDecideNothing() throws InterruptedException {
        start(config());
        Countly.session().begin();
        Countly.instance().events().recordEvent("opened_the_shop");
        Countly.onConsent(Config.Feature.Events, Config.Feature.RemoteConfig);
        Countly.onConsentRemoval(Config.Feature.Views, Config.Feature.Sessions);
        Countly.onConsent();
        settle();
        checkNothingLeft();
        checkTracking(false);

        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all", "events[opened_the_shop]");
        check("warnings", 3, server.healthCheck().optInt("wl"));
        check("log codes", "{\"w402\":3}", String.valueOf(server.healthCheck().opt("lc")));
    }

    /** After a decision a call for single features is ignored as well: it changes nothing. */
    @Test
    public void singleFeatures_callsAreIgnoredAfterTheDecision() throws InterruptedException {
        start(config());
        Countly.session().begin();
        giveAll();
        server.forget();
        Countly.onConsentRemoval(Config.Feature.Events, Config.Feature.Sessions);
        Countly.instance().events().recordEvent("still_with_consent");
        sendRecorded();
        checkSent("events[still_with_consent]");
        checkTracking(true);
        check("ignored calls", 1, countedLogCode("w402"));

        removeAll();
        server.forget();
        Countly.onConsent(Config.Feature.Events, Config.Feature.Sessions);
        Countly.instance().events().recordEvent("without_consent");
        sendRecorded();
        checkNothingLeft();
        checkTracking(false);
        check("ignored calls", 2, countedLogCode("w402"));
    }

    /**
     * A call that names every feature decides, as one that names all of those the config enabled does. An app without the
     * location feature has no location to erase.
     */
    @Test
    public void everyFeature_aCallThatNamesThemAllDecides() throws InterruptedException {
        start(config());
        Countly.session().begin();
        Countly.onConsent(Config.Feature.values());
        settle();
        checkSent("begin", "consent of all");
        checkTracking(true);

        startAgainOnAnEmptyDevice(config().setFeatures(Config.Feature.Sessions, Config.Feature.Events));
        Countly.session().begin();
        Countly.onConsent(Config.Feature.Events, Config.Feature.Sessions);
        settle();
        checkSent("begin", "consent of events, sessions");
        check("location of the session, which has no consent", "", server.first("begin").get("location"));
        Countly.onConsentRemoval(Config.Feature.Sessions, Config.Feature.Events);
        settle();
        checkSent("begin", "consent of events, sessions", "end", "consent of none");

        startAgainOnAnEmptyDevice(config());
        Countly.session().begin();
        Countly.onConsentRemoval(Config.Feature.values());
        settle();
        checkSent("location erased", "consent of none");
        checkAsked("settings", "health check");
        checkTracking(false);
    }

    /**
     * A crash that ends the process before the decision is lost: it leaves no file and no count, and the handler of before
     * the SDK still gets it. The next run knows nothing of it.
     */
    @Test
    public void crash_beforeTheDecisionLeavesNothing() throws InterruptedException {
        List<Throwable> passedOn = new CopyOnWriteArrayList<>();
        Thread.UncaughtExceptionHandler handlerOfTheTests = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> passedOn.add(throwable));
        try {
            start(config());
            visit();
            crashOnAnotherThread("crashed");
            settle();
            check("crashes the next handler got", 1, passedOn.size());
            checkNothingLeft();
            checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
            endProcess();

            start(config());
            Countly.session().begin();
            giveAll();
            checkSent("begin", "consent of all");
            check("counted calls", "{}", String.valueOf(server.healthCheck().opt("fu")));
        } finally {
            Countly.instance().halt();
            Thread.setDefaultUncaughtExceptionHandler(handlerOfTheTests);
        }
    }

    /** A crash of a thread that the process survives, or that the app reports itself, waits in memory and is sent with a yes. */
    @Test
    public void crash_theProcessSurvivesIsSentWithAYes() throws InterruptedException {
        Thread.UncaughtExceptionHandler handlerOfTheTests = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
        });
        try {
            start(config());
            Countly.session().begin();
            crashOnAnotherThread("of a thread");
            Countly.instance().crashes().recordUnhandledException(new IllegalStateException("of the app"));
            settle();
            checkNothingLeft();
            checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

            giveAll();
            checkSent("begin", "crash", "crash", "consent of all");
            check("the thread is first", true, json(server.first("crash"), "crash").optString("_error").contains("of a thread"));
            check("the crash was fatal", false, json(server.last("crash"), "crash").optBoolean("_nonfatal", true));
        } finally {
            Countly.instance().halt();
            Thread.setDefaultUncaughtExceptionHandler(handlerOfTheTests);
        }
    }

    /** "flushQueues" also empties what waits in memory: a later yes sends only what was recorded after it. */
    @Test
    public void flushQueues_emptiesWhatWaits() throws InterruptedException {
        start(config());
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        Countly.instance().flushQueues();
        Countly.instance().events().recordEvent("after_the_flush");
        settle();
        checkNothingLeft();

        giveAll();
        sendRecorded();
        checkSent("consent of all", "events[after_the_flush]");
    }

    /**
     * Changing the app key while undecided closes the session under the old key and begins one under the new key, all of it
     * held. Each request keeps the key it was recorded with, and the settings request and the health check go once.
     */
    @Test
    public void changeAppKey_whatWaitsKeepsItsKey() throws InterruptedException {
        start(config());
        Countly.session().begin();
        Countly.instance().events().recordEvent("of_the_old_app");
        Countly.instance().changeAppKey(NEW_APP_KEY);
        settle();
        checkNothingLeft();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        checkSent("begin", "events[of_the_old_app]", "end", "begin", "consent of all");
        check("app keys", Arrays.asList(APP_KEY, APP_KEY, APP_KEY, NEW_APP_KEY, NEW_APP_KEY), server.allValuesOf("app_key"));
        checkAsked("settings", "health check");
    }

    /** Replacing the app keys reaches the stored requests of an earlier run and what waits in memory, which stays there. */
    @Test
    public void replaceAppKeys_reachesWhatWaits() throws InterruptedException {
        runWithConsentAndNoServer();
        server.reachable.set(false);
        start(config());
        Countly.session().begin();
        Countly.instance().events().recordEvent("of_the_old_app");
        Countly.instance().changeAppKey(NEW_APP_KEY);
        Countly.instance().replaceAllAppKeysInQueueWithCurrentAppKey();
        reachTheServerAgain();
        sendRecorded();
        checkSent(and(THE_EARLIER_RUN, "events[of_the_earlier_run]", "end"));

        giveAll();
        checkSent(and(THE_EARLIER_RUN, "events[of_the_earlier_run]", "end", "begin", "events[of_the_old_app]", "end", "begin", "consent of all"));
        check("app keys", Collections.singletonList(NEW_APP_KEY), server.valuesOf("app_key"));
    }

    /** Removing the requests of another app reaches the stored ones and what waits in memory. */
    @Test
    public void removeDifferentAppKeys_reachesWhatWaits() throws InterruptedException {
        runWithConsentAndNoServer();
        server.reachable.set(false);
        start(config());
        Countly.session().begin();
        Countly.instance().events().recordEvent("of_the_old_app");
        Countly.instance().changeAppKey(NEW_APP_KEY);
        Countly.instance().removeDifferentAppKeysFromQueue();
        reachTheServerAgain();
        sendRecorded();
        checkNothingLeft();

        giveAll();
        checkSent("begin", "consent of all");
        check("app keys", Collections.singletonList(NEW_APP_KEY), server.valuesOf("app_key"));
    }

    /**
     * The server is told about every decision, also when no feature that records starts or stops with it: this app enables only
     * one that waits for the consent.
     */
    @Test
    public void everyDecision_isTold() throws InterruptedException {
        start(config().setFeatures(Config.Feature.RemoteConfig));
        removeAll();
        checkSent("consent of none");
        giveAll();
        removeAll();
        checkSent("consent of none", "consent of remote-config", "consent of none");
    }

    /** A new server is told about the decision at once, also about a no. */
    @Test
    public void changeServerUrl_tellsTheDecisionToTheNewServer() throws InterruptedException, IOException {
        start(config());
        removeAll();
        server = startServer();
        Countly.instance().changeServerUrl(server.url());
        settle();
        checkSent("consent of none");

        giveAll();
        server = startServer();
        Countly.instance().changeServerUrl(server.url());
        settle();
        checkSent("consent of all");
    }

    /** Changing the server URL while undecided sends nothing: a yes sends everything to the new server, each once. */
    @Test
    public void changeServerUrl_sendsNothingBeforeTheDecision() throws InterruptedException, IOException {
        StandInServer oldServer = server;
        start(config().enableRemoteConfigAutomaticTriggers());
        visit();
        server = startServer();
        Countly.instance().changeServerUrl(server.url());
        settle();
        checkNothingLeft();

        giveAll();
        checkSent(and(THE_VISIT, "consent of all"));
        checkAsked("settings", "health check", "remote config");
        check("requests to the old server", 0, oldServer.attempts.get());
    }

    /**
     * The health check that follows a decision reports no calls of the time before it, as they were made without a consent.
     * The warnings of that time and the codes that belong to no feature are reported. Calls after a yes are counted again.
     */
    @Test
    public void healthCheck_reportsNoCallsOfTheUndecidedTime() throws InterruptedException {
        start(config());
        Countly.session().begin();
        Countly.session().begin();
        Countly.instance().views().startView("Shop");
        Countly.instance().events().endEvent("never_started");
        Countly.instance().crashes().addCrashBreadcrumb("looked at the basket");
        Countly.instance().deviceId().changeWithMerge("");
        settle();
        checkNothingLeft();

        giveAll();
        check("counted calls", "{}", String.valueOf(server.healthCheck().opt("fu")));
        check("log codes", "{\"w601\":1}", String.valueOf(server.healthCheck().opt("lc")));
        check("warnings", 3, server.healthCheck().optInt("wl"));
        check("app version", "{\"_app_version\":\"1.0\"}", server.lastDirect("health check").get("metrics"));

        Countly.instance().events().recordEvent("with_consent");
        check("calls counted after the yes", "{events={record=1}}", String.valueOf(SDKCore.instance.healthCheckCounter.methodUsage));
    }

    /**
     * Makes a call on a new device, and refuses the consent on another thread when a log line tells that the call has passed
     * its consent check. Checks that only the refusal is sent and that nothing of the call is stored.
     */
    private void refuseDuring(String line, Runnable call) throws InterruptedException {
        Interruption refusal = new Interruption(line, Countly::removeAllConsents);
        startAgainOnAnEmptyDevice(config().setLogListener(refusal));
        refusal.armed.set(true);
        call.run();
        check("the call came to " + line, false, refusal.armed.get());
        refusal.waitForItsEnd(20_000);
        sendRecorded();
        checkSent("location erased", "consent of none");
        checkAsked("settings", "health check");
        checkStored(disk.deviceIdAndSettings(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
    }

    /** Stores what the features store past the request queue. */
    private static void storeLate() {
        SDKStorage storage = SDKCore.instance.sdkStorage;
        storage.storeEventQueue("late");
        storage.setRemoteConfigValues(new JSONObject("{\"late\":1}"));
        storage.setContentTriggerGaps("late");
        storage.incrementAutomaticCrashCount();
    }

    /** The requests of a run, the names of their parameters, its health check and what it stores, for a comparison of two runs. */
    private List<String> outcomeOf(Config config) throws InterruptedException {
        startAgainOnAnEmptyDevice(config);
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        settle();
        Countly.instance().events().startEvent("checkout");
        Countly.instance().userProfile().setProperty("plan", "gold");
        Countly.instance().deviceId().changeWithoutMerge("bob");
        Countly.instance().events().recordEvent("of_the_next_user");
        sendRecorded();
        Countly.session().end();
        settle();
        List<String> outcome = new ArrayList<>();
        for (Map<String, String> request : server.queued) {
            //only a session of some length has a duration
            request.remove("session_duration");
            outcome.add(StandInServer.describe(request) + " of " + request.get("device_id") + " with " + request.keySet());
        }
        outcome.addAll(new TreeSet<>(server.asked()));
        outcome.add(String.valueOf(server.healthCheck()));
        outcome.addAll(disk.stored().keySet());
        return outcome;
    }

    /** The requests of a run in backend mode, what it stores and what a consent call does, for a comparison of two runs. */
    private List<String> outcomeInBackendMode(Config config) throws InterruptedException {
        startAgainOnAnEmptyDevice(config.enableBackendMode());
        ModuleBackendMode.BackendMode backend = Countly.instance().backendM();
        backend.sessionBegin("device_1", null, null, null);
        backend.recordEvent("device_1", "opened_the_shop", 1, null, null, null, null);
        backend.sessionEnd("device_1", 5, null);
        Countly.onConsent(Config.Feature.Events);
        settle();
        List<String> outcome = server.sent();
        outcome.add("events are tracked: " + Countly.isTracking(Config.Feature.Events));
        outcome.addAll(new TreeSet<>(server.asked()));
        outcome.addAll(disk.stored().keySet());
        return outcome;
    }

    /** Checks that a time lies between two of the measured ones: the one with the given index and the next. */
    private static void checkTime(String what, List<Long> times, int index, Object time) {
        long first = times.get(index);
        long last = times.get(index + 1);
        long actual = Long.parseLong(String.valueOf(time));
        check(what + ", " + first + " <= " + actual + " < " + last, true, first <= actual && actual < last);
    }

    /** A crash that nobody handles, on a thread that ends with it. */
    private static void crashOnAnotherThread(String message) throws InterruptedException {
        Thread thread = new Thread(() -> {
            throw new IllegalStateException(message);
        });
        thread.start();
        thread.join();
    }

    /** Lets the SDK send its gathered log lines, as the update timer does, until one with the text arrives. */
    private void waitForLogLine(String text) throws InterruptedException {
        waitUntil(() -> {
            SDKCore.instance.L.flushGatheredLogs();
            return server.logLines().contains(text);
        });
    }

    /** How often the running SDK counted a log code since the last health check. */
    private static int countedLogCode(String code) {
        return SDKCore.instance.healthCheckCounter.snapshot().getJSONObject("lc").optInt(code);
    }
}
