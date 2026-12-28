package ly.count.sdk.java.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.SortedMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.Session;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * {@link Config#enableTempConsentMode()} over several runs and for several users: what an earlier run left, what the next run
 * finds, and what a device ID change does before and after the decision.
 */
@RunWith(JUnit4.class)
public class TempConsentRunsAndUsersTests extends TempConsentTestBase {
    private static final List<Runnable> CALLS_THAT_RECORD = Arrays.asList(
        () -> Countly.instance().userProfile().save(),
        () -> Countly.instance().crashes().recordHandledException(new IllegalStateException("late")),
        () -> Countly.instance().location().setLocation("TR", "late", null, null),
        () -> Countly.instance().views().startView("late"),
        () -> Countly.instance().views().setGlobalViewSegmentation(TestUtils.map("season", "late")),
        () -> Countly.instance().views().updateGlobalViewSegmentation(TestUtils.map("season", "late"))
    );

    private static final List<Runnable> SESSION_CALLS = Arrays.asList(
        () -> Countly.session().begin(),
        () -> Countly.session().addParam("campaign", "late")
    );

    /** A run that ends without a decision leaves nothing: the next one starts undecided, and its yes sends only its own. */
    @Test
    public void newStart_hasNothingOfAnUndecidedRun() throws InterruptedException {
        start(config());
        visit();
        settle();
        endProcess();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        start(config());
        Countly.session().begin();
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all");
    }

    /** The decision is not stored: after a yes and after a no the next run starts undecided. */
    @Test
    public void newStart_theDecisionOfTheRunBeforeDoesNotCount() throws InterruptedException {
        for (Runnable decision : Arrays.<Runnable>asList(Countly::giveAllConsents, Countly::removeAllConsents)) {
            startAgainOnAnEmptyDevice(config());
            decision.run();
            settle();
            checkAsked("settings", "health check");
            endProcess();

            server.forget();
            start(config());
            Countly.instance().events().recordEvent("opened_the_shop");
            sendRecorded();
            checkAsked();
            check("events", Collections.emptyList(), server.eventNames());
            checkTracking(false);
        }
    }

    /** Stopping an undecided SDK stores and sends nothing, and its next init starts undecided again. */
    @Test
    public void stop_losesWhatWasRecordedWhileUndecided() throws InterruptedException {
        start(config());
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        Countly.instance().userProfile().setProperty("plan", "gold");
        Countly.instance().stop();
        settle();
        checkNothingLeft();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        start(config());
        Countly.session().begin();
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all");
    }

    /**
     * Stopping the SDK after a yes keeps the last words of the features, as without the option: the next run sends the end of the
     * session and the events that were not packed yet.
     */
    @Test
    public void stop_afterAYesKeepsTheLastWords() throws InterruptedException {
        List<String> withoutTheOption = whatARunLeavesWhenItStops(consentConfig(), () -> Countly.onConsent(Config.Feature.values()));
        check("what init tells the server without the option", "consent of none", withoutTheOption.remove(0));
        check("requests", withoutTheOption, whatARunLeavesWhenItStops(config(), Countly::giveAllConsents));
        check("requests", Arrays.asList(and(and(new String[] { "consent of all" }, THE_VISIT), "events[not_packed_yet]", "end")), withoutTheOption);
    }

    /**
     * What a run with consent left on the device is sent as usual while the user of this run is undecided: its requests, its
     * events, a crash and a session it could not finish. The events come before the end of their session. Nothing of this run is
     * among it.
     */
    @Test
    public void earlierRun_itsDataIsSentWhileUndecided() throws InterruptedException {
        runWithConsentAndNoServer();
        disk.write("[CLY]_crash_1", "{\"_error\":\"unfinished\"}");
        start(config());
        visit();
        settle();

        checkSent(and(THE_EARLIER_RUN, "events[of_the_earlier_run]", "crash", "end"));
        checkAsked();
        check("device IDs", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));
        check("the unfinished crash", "unfinished", json(server.last("crash"), "crash").optString("_error"));
        SortedMap<String, Object> allowed = disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED);
        allowed.put(EVENTS_FILE, "");
        checkStored(allowed);
    }

    /** The count of remaining requests that goes with each request tells nothing about those that wait in memory. */
    @Test
    public void earlierRun_theRemainingRequestCountLeavesOutWhatWaits() throws InterruptedException {
        runWithConsentAndNoServer();
        server.reachable.set(false);
        start(config());
        visit();
        reachTheServerAgain();
        sendRecorded();

        checkSent(and(THE_EARLIER_RUN, "events[of_the_earlier_run]", "end"));
        check("remaining requests", Arrays.asList("5", "4", "3", "2", "1", "0"), server.allValuesOf("rr"));
    }

    /** A no deletes what this run recorded, not what an earlier run stored with consent. */
    @Test
    public void earlierRun_aNoKeepsItsRequests() throws InterruptedException {
        runWithConsentAndNoServer();
        server.reachable.set(false);
        start(config());
        visit();
        removeAll();
        reachTheServerAgain();
        sendRecorded();
        checkSent(and(THE_EARLIER_RUN, "events[of_the_earlier_run]", "end", "location erased", "consent of none"));
    }

    /**
     * A stored request is on its way while the user says yes: it is sent once, and what was recorded goes behind the rest of
     * the stored requests.
     */
    @Test
    public void earlierRun_aRequestIsOnItsWayDuringTheYes() throws InterruptedException {
        runWithConsentAndNoServer();
        server.holdAnswersOfTheQueue("begin");
        start(config());
        visit();
        giveAll();
        checkSent("consent of none", "consent of all", "begin");
        server.release();
        settle();

        checkSent(and(and(and(THE_EARLIER_RUN, "events[of_the_earlier_run]", "end"), THE_VISIT), "consent of all"));
    }

    /**
     * An app that kept the events interface of before init records on another thread while init runs: its event waits like
     * everything of this run, apart from the events of the earlier one.
     */
    @Test
    public void earlierRun_anEventDuringInitWaits() throws InterruptedException {
        runWithConsentAndNoServer();
        SDKCore.testDummyModule = new ModuleBase() {
            @Override
            public void init(InternalConfig config) {
                SDKCore.dormantEvents.recordEvent("during_init");
            }
        };
        start(config());
        checkNoWord("stored", disk.stored().toString(), "during_init");
        Countly.session().begin();
        sendRecorded();
        checkSent(and(THE_EARLIER_RUN, "events[of_the_earlier_run]", "end"));
        checkAsked();

        server.forget();
        giveAll();
        checkSent("begin", "events[during_init]", "consent of all");
    }

    /**
     * The device ID of an earlier run is lost, and only its events are left: they wait with those of this run, and go first.
     */
    @Test
    public void earlierRun_eventsWithoutADeviceIdGoFirst() throws InterruptedException {
        disk.write(EVENTS_FILE, EVENT_OF_THE_EARLIER_RUN);
        start(config());
        Countly.session().begin();
        Countly.instance().events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        checkNoWord("stored", disk.stored().toString(), "opened_the_shop");

        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all", "events[of_the_earlier_run, opened_the_shop]");
    }

    /** "flushQueues" also deletes events of an earlier run that are still stored, as they wait for a device ID. */
    @Test
    public void earlierRun_flushQueuesDeletesItsStoredEvents() throws InterruptedException {
        disk.write(EVENTS_FILE, EVENT_OF_THE_EARLIER_RUN);
        start(config());
        Countly.instance().flushQueues();
        settle();
        checkStored(disk.deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
    }

    /**
     * The remote config that an earlier run stored with consent is of its user, and so are the times at which they triggered a
     * content: a user change deletes both, and so does a no.
     */
    @Test
    public void earlierRun_itsRemoteConfigAndTriggerTimesGoWithItsUser() throws InterruptedException {
        for (Runnable end : Arrays.asList(CHANGE_THE_USER, Countly::removeAllConsents)) {
            startAgainOnAnEmptyDevice(consentConfig());
            giveAll();
            Countly.instance().remoteConfig().downloadAllKeys(null);
            settle();
            SDKCore.instance.sdkStorage.setContentTriggerGaps("{\"opened_the_shop\":1}");
            endProcess();
            start(config());
            check("stored values", "{\"color\":{\"c\":1,\"v\":\"red\"}}", String.valueOf(disk.stored().get(REMOTE_CONFIG_KEY)));
            check("stored times", "{\"opened_the_shop\":1}", disk.stored().get(TRIGGER_GAPS_KEY));

            end.run();
            settle();
            check("stored values", null, disk.stored().get(REMOTE_CONFIG_KEY));
            check("stored times", null, disk.stored().get(TRIGGER_GAPS_KEY));
            giveAll();
            check("color", null, Countly.instance().remoteConfig().getValue("color").value);
        }
    }

    /** A timed event of the older calls that an earlier run stored comes back once its feature runs. Until then the call returns nothing. */
    @Test
    @SuppressWarnings("deprecation")
    public void earlierRun_itsOlderTimedEventWaitsForItsFeature() throws InterruptedException, IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream stream = new ObjectOutputStream(bytes)) {
            stream.writeInt(1);
            stream.writeUTF("checkout");
            stream.writeUTF(EVENT_OF_THE_EARLIER_RUN);
        }
        disk.write("[CLY]_timedEvent_0", new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1));
        start(consentConfig());
        check("timed event", null, Countly.instance().timedEvent("checkout"));

        giveAll();
        check("timed event", "checkout", ((EventImpl) Countly.instance().timedEvent("checkout")).key);
        check("timed event of the earlier run", "of_the_earlier_run", ((EventImpl) Countly.instance().timedEvent("checkout")).key);
    }

    /**
     * A merge request that an earlier run left holds nothing back, as without the option: with either decision the settings
     * request leaves although networking is off, and turns it on again.
     */
    @Test
    public void earlierRun_itsMergeRequestWithoutNetworkingHoldsNothingBack() throws InterruptedException {
        decideAfterAMergeWithoutNetworking(Countly::giveAllConsents);
        decideAfterAMergeWithoutNetworking(Countly::removeAllConsents);
    }

    /** A merge request of an earlier run holds nothing back either while the server does not take it. */
    @Test
    public void earlierRun_itsMergeRequestInAStuckQueueHoldsNothingBack() throws InterruptedException {
        server.reachable.set(false);
        start(consentConfig());
        Countly.onConsent(Config.Feature.values());
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        settle();
        endProcess();

        server.holdAnswersOfTheQueue("begin");
        reachTheServerAgain();
        start(config().enableRemoteConfigAutomaticTriggers());
        checkAsked();
        giveAll();
        checkSent("consent of none", "consent of all", "begin");
        checkAsked("settings", "health check", "remote config");
    }

    /** When the app does not enable events any more, those of an earlier run are not sent. */
    @Test
    public void earlierRun_itsEventsStayWithoutTheirFeature() throws InterruptedException {
        runWithConsentAndNoServer();
        start(config().setFeatures(Config.Feature.Sessions));
        checkSent(and(THE_EARLIER_RUN, "end"));
    }

    /** A session that an earlier run began without consent is not reported, also not its end. */
    @Test
    public void earlierRun_aSessionWithoutConsentIsNotReported() throws InterruptedException {
        start(consentConfig());
        Countly.session().begin();
        settle();
        endProcess();
        server.forget();

        start(config());
        checkNothingLeft();
        checkNoWord("stored", disk.stored().keySet().toString(), "[CLY]_session");
        giveAll();
        check("ends", 0, Collections.frequency(server.sent(), "end"));
    }

    /** With a merge the user stays the same: the recorded data stays, and the merge request waits behind it. */
    @Test
    public void deviceIdWithMerge_keepsTheDataAndPutsTheMergeBehindIt() throws InterruptedException {
        start(config().setCustomDeviceId(null));
        String generated = Countly.instance().deviceId().getID();
        visit();
        Countly.instance().deviceId().setID("lovelace_id");
        Countly.instance().crashes().recordHandledException(new IllegalStateException("after the merge"));
        settle();
        checkNothingLeft();
        checkStored(disk.deviceIdOnly("lovelace_id", DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        checkSent(and(THE_VISIT, "merge", "crash", "consent of all"));
        check("device IDs", Arrays.asList(generated, generated, generated, generated, generated, "lovelace_id", "lovelace_id", "lovelace_id"), server.allValuesOf("device_id"));
        check("old device ID of the merge", generated, server.first("merge").get("old_device_id"));
    }

    /**
     * A request under the new device ID makes the server create that user, so the direct requests that a yes sends wait until
     * the server has got the merge request.
     */
    @Test
    public void deviceIdWithMerge_directRequestsFollowTheMerge() throws InterruptedException {
        server.holdAnswersOfTheQueue("merge");
        start(config().enableRemoteConfigAutomaticTriggers());
        Countly.session().begin();
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        settle();
        checkNothingLeft();
        giveAll();
        checkSent("begin", "merge");
        checkAsked();

        server.release();
        settle();
        checkAsked("settings", "health check", "remote config");
    }

    /** A yes on another thread in the middle of a login comes after it, so the direct requests wait for its merge request too. */
    @Test
    public void deviceIdWithMerge_aYesDuringALoginComesAfterIt() throws InterruptedException {
        Interruption yes = new Interruption("[SDKCore] notifyModulesDeviceIdChanged", Countly::giveAllConsents);
        server.holdAnswersOfTheQueue("merge");
        start(config().setLogListener(yes));
        Countly.session().begin();
        yes.armed.set(true);
        Countly.instance().login("lovelace_id");
        yes.waitForItsEnd(20_000);
        settle();
        checkSent("begin", "merge");
        checkAsked();
        server.release();
        settle();
        checkAsked("settings", "health check");
    }

    /** After several merges the direct requests, which carry the last device ID, wait for the last one. */
    @Test
    public void deviceIdWithMerge_directRequestsFollowTheLastMerge() throws InterruptedException {
        server.holdAnswersOfTheQueue("crash");
        start(config());
        Countly.session().begin();
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        Countly.instance().crashes().recordHandledException(new IllegalStateException("between the merges"));
        Countly.instance().deviceId().changeWithMerge("ada_id");
        giveAll();
        checkSent("begin", "merge", "crash");
        checkAsked();

        server.release();
        settle();
        checkSent("begin", "merge", "crash", "merge", "consent of all");
        checkAsked("settings", "health check");
    }

    /** What still waits for the merge when another user comes is not sent for them: they get their own remote config with their yes. */
    @Test
    public void deviceIdWithMerge_aDownloadThatWaitsForItIsForgottenWithTheUser() throws InterruptedException {
        List<RequestResult> results = new CopyOnWriteArrayList<>();
        server.holdAnswersOfTheQueue("merge");
        start(config().enableRemoteConfigAutomaticTriggers());
        Countly.instance().remoteConfig().registerDownloadCallback((result, error, fullUpdate, values) -> results.add(result));
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        giveAll();
        CHANGE_THE_USER.run();
        server.release();
        settle();
        checkAsked();
        check("results that the app was told", Collections.emptyList(), results);
        giveAll();
        checkAsked("settings", "health check", "remote config");
        check("results that the app was told", Collections.singletonList(RequestResult.Success), results);
    }

    /** While the settings turn networking off, only the settings request can turn it on again, so it does not wait for the merge. */
    @Test
    public void deviceIdWithMerge_theSettingsRequestLeavesWithoutNetworking() throws InterruptedException {
        start(config().setSdkBehaviorSettings(new ServerConfigBuilder().networking(false).build()));
        Countly.session().begin();
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        settle();
        checkNothingLeft();
        giveAll();
        check("the settings request left", true, server.asked().contains("settings"));
        checkSent("begin", "merge", "consent of all");
    }

    /** When the app removes the merge request from the queue, the direct requests that wait for it leave at once. */
    @Test
    public void deviceIdWithMerge_theDirectRequestsDoNotWaitForARemovedOne() throws InterruptedException {
        removeTheMerge(() -> Countly.instance().flushQueues());
        removeTheMerge(() -> {
            Countly.instance().changeAppKey(NEW_APP_KEY);
            Countly.instance().removeDifferentAppKeysFromQueue();
        });
    }

    /** A no deletes the merge request with the data: the refusal goes out under the new device ID. */
    @Test
    public void deviceIdWithMerge_aNoDeletesTheMergeRequestToo() throws InterruptedException {
        start(config());
        visit();
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        settle();
        checkNothingLeft();
        removeAll();
        checkSent("location erased", "consent of none");
        check("device IDs", Collections.singletonList("lovelace_id"), server.valuesOf("device_id"));
    }

    /** After a no, a device ID change with merge is reported as without consent. */
    @Test
    public void deviceIdWithMergeAfterANo_isReported() throws InterruptedException {
        start(config());
        removeAll();
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        settle();
        checkSent("location erased", "consent of none", "merge");
    }

    /**
     * Without a merge another user comes: what the previous one did while undecided is deleted, and the next one is undecided
     * too. A session begins for them, and a yes sends only what they did.
     */
    @Test
    public void deviceIdWithoutMerge_deletesTheDataOfThePreviousUser() throws InterruptedException {
        start(config());
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        Countly.instance().events().startEvent("checkout");
        Countly.instance().crashes().addCrashBreadcrumb("looked at the basket");
        Countly.instance().userProfile().setProperty("plan", "gold");
        Countly.instance().deviceId().changeWithoutMerge("bob");
        settle();
        checkNothingLeft();
        checkTracking(false);
        checkStored(disk.deviceIdOnly("bob", DeviceIdType.DEVELOPER_SUPPLIED));

        check("the timed event was forgotten", false, Countly.instance().events().endEvent("checkout"));
        Countly.instance().events().recordEvent("at_the_door");
        Countly.instance().views().startView("Home");
        Countly.instance().crashes().recordHandledException(new IllegalStateException("of the next user"));
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "crash", "consent of all", "events[at_the_door, +Home start]");
        checkAsked("settings", "health check");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
        checkFirstEventsNameNoOthers();
        checkNoWord("requests", server.queued.toString(), WORDS_OF_THE_VISIT);
        checkNoWord("requests", server.queued.toString(), "not_packed_yet", "looked at the basket", "gold");
    }

    /** What the config brings for a feature counts for the next user too. */
    @Test
    public void deviceIdWithoutMerge_valuesOfTheConfigCountForTheNextUser() throws InterruptedException {
        Config config = config().setLocation("TR", "Izmir", null, null).setCrashProcessorClass(SeasonProcessor.class);
        config.views.setGlobalViewSegmentation(TestUtils.map("season", "spring"));
        start(config);
        Countly.instance().deviceId().changeWithoutMerge("bob");
        Countly.instance().views().startView("Home");
        Countly.instance().crashes().recordHandledException(new IllegalStateException("of the next user"));
        giveAll();
        sendRecorded();

        checkSent("begin", "location", "crash", "consent of all", "events[+Home start]");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
        check("city of the location", "Izmir", server.first("location").get("city"));
        check("season of the view", "spring", StandInServer.eventsIn(server.first("events")).get(0).getJSONObject("segmentation").optString("season"));
        check("season of the crash", "{\"season\":\"spring\"}", String.valueOf(json(server.first("crash"), "crash").opt("_custom")));
    }

    /** A request that another thread was about to queue when the next user came does not go to them. */
    @Test
    public void deviceIdWithoutMerge_aRequestOnItsWayToTheQueueIsNotSent() throws InterruptedException {
        Interruption change = new Interruption("New request ", () -> Countly.instance().deviceId().changeWithoutMerge("bob"));
        start(config().setLogListener(change));
        Countly.instance().events().recordEvent("of_the_first_user");
        change.armed.set(true);
        Countly.instance().attemptToSendStoredRequests();
        change.waitForItsEnd(20_000);
        check("a request was on its way", false, change.armed.get());
        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /** An error that is turned into a request only when the next user is there does not go to them. */
    @Test
    public void deviceIdWithoutMerge_anErrorOnItsWayToTheQueueIsNotSent() throws InterruptedException {
        start(config());
        CrashImpl crash = new CrashImpl(SDKCore.instance.L).addThrowable(new IllegalStateException("late"));
        CHANGE_THE_USER.run();
        disk.write("[CLY]_crash_" + crash.storageId(), new String(crash.store(SDKCore.instance.L), StandardCharsets.ISO_8859_1));
        SDKCore.instance.onSignal(SDKCore.instance.config, SDKCore.Signal.Crash.getIndex(), String.valueOf(crash.storageId()));
        giveAll();
        checkSent("begin", "consent of all");
    }

    /** What another thread does with a session in the middle of a yes after a no is not sent: the yes begins a new session. */
    @Test
    public void giveAllAfterANo_aSessionCallDuringItIsForgotten() throws InterruptedException {
        for (Runnable call : SESSION_CALLS) {
            Interruption session = startForAnInterruption(config(), "[SDKCore] keepRecordedDataIn, what the SDK records goes to [DISK]", call);
            removeAll();
            server.forget();
            session.armed.set(true);
            giveAll();
            check("the call came during the yes", false, session.armed.get());
            checkSent("consent of all", "begin");
            checkNoWord("requests", server.queued.toString(), "late");
            check("the session runs", true, Countly.session().isActive());
        }
    }

    /** What another thread does with a session in the middle of the change is of nobody: the next user gets a new session. */
    @Test
    public void deviceIdWithoutMerge_aSessionCallDuringItIsForgotten() throws InterruptedException {
        for (Runnable call : SESSION_CALLS) {
            Interruption session = startForAnInterruption(config(), "[SDKCore] notifyModulesDeviceIdChanged", call);
            session.armed.set(true);
            CHANGE_THE_USER.run();
            session.waitForItsEnd(20_000);
            giveAll();
            checkSent("begin", "consent of all");
            checkNoWord("requests", server.queued.toString(), "late");
            check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
            check("the session runs", true, Countly.session().isActive());
        }
    }

    /** A session that another thread begins once the next user is there is theirs: it goes on, and nothing leaves for the user before. */
    @Test
    public void deviceIdWithoutMerge_aSessionBegunForTheNextUserGoesOn() throws InterruptedException {
        Interruption session = startForAnInterruption(config(), "[ModuleSessions] deviceIdChanged", () -> Countly.session().begin());
        session.armed.set(true);
        CHANGE_THE_USER.run();
        session.waitForItsEnd(20_000);
        check("a session began during the change", false, session.armed.get());
        giveAll();
        checkSent("begin", "consent of all");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
        check("the session runs", true, Countly.session().isActive());
    }

    /** Calls that find their feature running and then wait while the user changes come too late: they bring nothing and do not fail. */
    @Test
    public void deviceIdWithoutMerge_callsThatWaitForItAreIgnored() throws InterruptedException {
        start(config());
        Countly.instance().userProfile().setProperty("name", "Lovelace");
        whileCallsWait(CHANGE_THE_USER, CALLS_THAT_RECORD);
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all");
    }

    /** An event call does not wait: when the user changes in the middle of it, the event is neither sent nor stored for the next one. */
    @Test
    @SuppressWarnings("deprecation")
    public void deviceIdWithoutMerge_anEventInProgressIsIgnored() throws InterruptedException {
        String line = "[ModuleEvents] recordEventInternal, Recording event";
        Interruption change = startForAnInterruption(config().setEventQueueSizeToSend(1), line, CHANGE_THE_USER);
        checkIgnored(change, () -> Countly.instance().events().recordEvent("late"));
        change = startForAnInterruption(config().setEventQueueSizeToSend(1), line, CHANGE_THE_USER);
        checkIgnored(change, () -> Countly.instance().event("late").record());
        change = startForAnInterruption(config().setEventQueueSizeToSend(1), line, CHANGE_THE_USER);
        Countly.instance().events().startEvent("late");
        checkIgnored(change, () -> Countly.instance().events().endEvent("late"));

        change = startForAnInterruption(config(), "[EventQueue] Adding event", () -> {
            CHANGE_THE_USER.run();
            Countly.giveAllConsents();
        });
        checkIgnored(change, () -> Countly.instance().events().recordEvent("late"));
    }

    /** The same for an error of the older call, and for a profile change that an event brings along. */
    @Test
    @SuppressWarnings("deprecation")
    public void deviceIdWithoutMerge_anErrorOrAProfileChangeInProgressIsIgnored() throws InterruptedException {
        Interruption change = startForAnInterruption(config(), "[SessionImpl] addCrashReport", CHANGE_THE_USER);
        checkIgnored(change, () -> Countly.instance().addCrashReport(new IllegalStateException("late"), false));
        change = startForAnInterruption(config(), "[ModuleUserProfile] saveInternal, generated params", CHANGE_THE_USER);
        Countly.instance().userProfile().setProperty("name", "late");
        checkIgnored(change, () -> Countly.instance().events().recordEvent("late"));
    }

    /** A session that begins, goes on or ends on another thread while the user changes is not one of the next user, who gets their own. */
    @Test
    public void deviceIdWithoutMerge_aSessionCallInProgressIsIgnored() throws InterruptedException {
        String line = "[ModuleUserProfile] saveInternal";
        Interruption change = startForAnInterruption(config(), line, CHANGE_THE_USER);
        checkIgnored(change, () -> Countly.session().begin());
        change = startForAnInterruption(config(), line, CHANGE_THE_USER);
        Session updated = Countly.session().begin();
        checkIgnored(change, updated::update);
        change = startForAnInterruption(config(), line, CHANGE_THE_USER);
        Session ended = Countly.session().begin();
        checkIgnored(change, ended::end);
    }

    /** The older calls find no running feature for an instant while the user changes: they are ignored then, and do not fail. */
    @Test
    @SuppressWarnings("deprecation")
    public void deviceIdWithoutMerge_olderCallsDuringItDoNotFail() throws InterruptedException {
        callDuringTheChange(() -> Countly.instance().event("late").record());
        callDuringTheChange(() -> Countly.instance().addCrashReport(new IllegalStateException("late"), false));
    }

    /**
     * After a yes, everything of the user is sent when the next one comes, the end of the running view included, and under the
     * old device ID. A running timed event is cleared. The server is not told that the user removed the consent. The next user is undecided: nothing about them leaves
     * until their own yes. The settings are requested for them then, and the health check is not repeated.
     */
    @Test
    public void deviceIdWithoutMergeAfterAYes_sendsTheOldUserAndHoldsTheNext() throws InterruptedException {
        start(config());
        Countly.session().begin();
        giveAll();
        server.forget();
        Countly.instance().views().startView("Shop");
        Countly.instance().events().recordEvent("opened_the_shop");
        Countly.instance().events().startEvent("checkout");
        Countly.instance().userProfile().setProperty("name", "Lovelace");
        Countly.instance().deviceId().changeWithoutMerge("bob");
        Countly.instance().events().recordEvent("of_the_next_user");
        sendRecorded();

        List<String> events = server.eventNames();
        Collections.sort(events);
        check("events of the old user", Arrays.asList("+Shop start", "-Shop", "opened_the_shop"), events);
        check("profile changes of the old user", 1, Collections.frequency(server.sent(), "user"));
        check("ends of the old session", 1, Collections.frequency(server.sent(), "end"));
        check("erases of the location", 0, Collections.frequency(server.sent(), "location erased"));
        checkNoWord("requests", server.sent().toString(), "consent of");
        check("device IDs", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));
        checkAsked();
        checkTracking(false);
        checkNoWord("stored", disk.stored().toString(), "of_the_next_user");

        server.forget();
        giveAll();
        sendRecorded();
        checkSent("begin", "events[of_the_next_user]", "consent of all");
        checkAsked("settings");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /** A profile change that is not saved yet belongs to the old user, also when no session runs any more. */
    @Test
    public void deviceIdWithoutMergeAfterAYes_sendsAProfileChangeWithoutASession() throws InterruptedException {
        start(config());
        giveAll();
        Countly.session().end();
        Countly.instance().userProfile().setProperty("name", "Lovelace");
        Countly.instance().deviceId().changeWithoutMerge("bob");
        settle();
        checkSent("consent of all", "begin", "end", "user");
        check("device IDs", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));
    }

    /**
     * When the next user comes after a yes, the features that need the server stop until the next yes. The remote config of
     * the user before is gone, also when its answer comes late.
     */
    @Test
    public void deviceIdWithoutMergeAfterAYes_theFeaturesOfTheServerWaitAgain() throws InterruptedException {
        start(config());
        giveAll();
        FeaturesOfTheServer features = new FeaturesOfTheServer();
        check("refused calls", Collections.emptyList(), features.use());
        settle();
        check("color of the user", "red", Countly.instance().remoteConfig().getValue("color").value);

        server.holdDirectAnswers("remote config");
        Countly.instance().remoteConfig().downloadAllKeys(null);
        settle();
        Countly.instance().deviceId().changeWithoutMerge("bob");
        server.release();
        settle();
        server.forget();
        check("refused calls", Arrays.asList("remote config", "feedback"), features.use());
        settle();
        checkNothingLeft();
        checkStored(disk.deviceIdAndSettings("bob", DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        check("color of the next user", null, Countly.instance().remoteConfig().getValue("color").value);
    }

    /** The calls of the features that need the server come too late too: they ask nothing for a user who is undecided, and the app gets an error. */
    @Test
    public void deviceIdWithoutMergeAfterAYes_callsThatWaitForItAreIgnored() throws InterruptedException {
        List<String> errors = startAndMakeCallsThatWait(config(), CHANGE_THE_USER);
        checkSent("end");
        checkAsked();
        check("errors of the calls " + errors, 4, errors.size());
        check("no address of a widget page", true, errors.contains("URL null"));

        server.forget();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all");
        checkAsked("settings");
    }

    /** Calls that wait while the consent is removed bring nothing either, also not with a later yes. Without the option it is the same. */
    @Test
    public void removeAll_callsThatWaitForItAreIgnored() throws InterruptedException {
        for (Config config : Arrays.asList(config(), consentConfig())) {
            List<String> errors = startAndMakeCallsThatWait(config, Countly::removeAllConsents);
            checkSent("end", "location erased", "consent of none");
            checkAsked();
            check("errors of the calls " + errors, 4, errors.size());
            check("no address of a widget page", true, errors.contains("URL null"));

            server.forget();
            giveAll();
            sendRecorded();
            checkSent("consent of all", "begin");
            checkAsked();
        }
    }

    /** An answer of remote config that arrives after the next user came and gave the consent is not theirs. */
    @Test
    public void deviceIdWithoutMergeAfterAYes_aLateAnswerOfRemoteConfigIsIgnored() throws InterruptedException {
        start(config());
        giveAll();
        server.holdDirectAnswers("remote config");
        Countly.instance().remoteConfig().downloadAllKeys(null);
        settle();
        CHANGE_THE_USER.run();
        giveAll();
        server.release();
        settle();
        check("color of the next user", null, Countly.instance().remoteConfig().getValue("color").value);
    }

    /** A yes on another thread in the middle of a user change is the one of the next user: it neither gets lost nor counts for both. */
    @Test
    public void deviceIdWithoutMergeAfterAYes_aYesDuringItIsTheOneOfTheNextUser() throws InterruptedException {
        giveDuring(() -> Countly.instance().deviceId().changeWithoutMerge("bob"));
        giveDuring(() -> Countly.instance().logout());
    }

    /** A no counts for one user only: the next one is undecided, and what they do is recorded and sent with their yes. */
    @Test
    public void deviceIdWithoutMergeAfterANo_theNextUserIsUndecided() throws InterruptedException {
        start(config());
        visit();
        removeAll();
        checkSent("location erased", "consent of none");

        server.forget();
        Countly.instance().deviceId().changeWithoutMerge("bob");
        Countly.instance().events().recordEvent("of_the_next_user");
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all", "events[of_the_next_user]");
        checkAsked("settings");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /** What a user does after a no is not sent for the next user either, also not the end of a session that the app kept. */
    @Test
    public void deviceIdWithoutMergeAfterANo_whatFollowedTheNoIsForgotten() throws InterruptedException {
        start(config());
        removeAll();
        server.forget();
        doThingsWithoutConsent();
        Session withoutConsent = Countly.session();
        Countly.instance().deviceId().changeWithoutMerge("bob");
        withoutConsent.end();
        Countly.instance().views().startAutoStoppedView("Home");
        settle();
        checkNothingLeft();

        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all", "events[+Home start]");
        checkNoWord("requests", server.queued.toString(), WORDS_WITHOUT_CONSENT);
    }

    /** A login keeps the recorded data, and a logout deletes it: the user after it is another one. */
    @Test
    public void loginAndLogout_changeTheUserToo() throws InterruptedException {
        start(config().setCustomDeviceId(null));
        Countly.instance().events().recordEvent("before_the_login");
        Countly.instance().login("lovelace_id");
        Countly.instance().events().recordEvent("after_the_login");
        Countly.instance().logout();
        Countly.instance().events().recordEvent("after_the_logout");
        settle();
        checkNothingLeft();
        String next = Countly.instance().deviceId().getID();
        checkStored(disk.deviceIdOnly(next, DeviceIdType.SDK_GENERATED));

        giveAll();
        sendRecorded();
        checkSent("begin", "consent of all", "events[after_the_logout]");
        check("device IDs", Collections.singletonList(next), server.valuesOf("device_id"));
    }

    /** The server starts to require consent, which counts from the next init on: that run starts undecided. */
    @Test
    public void serverRequiresConsent_theNextRunStartsUndecided() throws InterruptedException {
        server.settings.set(new ServerConfigBuilder().consentRequired(true).build());
        start(config().setRequiresConsent(false));
        visit();
        Countly.session().end();
        settle();
        checkSent(and(THE_VISIT, "end"));
        endProcess();

        server.forget();
        start(config().setRequiresConsent(false));
        visit();
        sendRecorded();
        checkNothingLeft();
        checkTracking(false);
        giveAll();
        checkSent(and(THE_VISIT, "consent of all"));
        checkAsked("settings", "health check");
    }

    /** The server lifts the requirement, which counts from the next init on: that run records and sends as usual. */
    @Test
    public void serverLiftsTheRequirement_theNextRunSendsAsUsual() throws InterruptedException {
        start(config().setRequiresConsent(false).setSdkBehaviorSettings(new ServerConfigBuilder().consentRequired(true).build()));
        visit();
        settle();
        checkNothingLeft();
        giveAll();
        Countly.session().end();
        settle();
        checkSent(and(THE_VISIT, "consent of all", "end"));
        endProcess();

        server.forget();
        start(config().setRequiresConsent(false));
        checkAsked("settings", "health check");
        visit();
        settle();
        checkSent(THE_VISIT);
        checkTracking(true);
    }

    /**
     * A settings answer that was on its way when the next user came is applied and stored as usual: its queue size limits what
     * waits in memory from then on. The connection test it asks for opens no connection while the user is undecided. The settings of
     * the next user are requested with their decision.
     */
    @Test
    public void settingsAnswer_onItsWayIsAppliedWhileUndecided() throws InterruptedException {
        server.settings.set(new ServerConfigBuilder().requestQueueSize(4).connectionTest(1).build());
        server.holdDirectAnswers("settings");
        start(config().setEventQueueSizeToSend(1));
        giveAll();
        Countly.instance().deviceId().changeWithoutMerge("bob");
        settle();
        server.forget();
        server.release();
        settle();
        checkNothingLeft();
        check("stored size of the queue", 4, new JSONObject(String.valueOf(disk.stored().get(SETTINGS_KEY))).getJSONObject("c").optInt("rqs"));

        recordEvents("event_", 1, 5);
        settle();
        checkNothingLeft();
        server.settings.set(new ServerConfigBuilder().requestQueueSize(4).build());
        giveAll();
        checkSent("events[event_3]", "events[event_4]", "events[event_5]", "consent of all");
        checkAsked("settings");
    }

    /** A settings request that another thread prepares while the next user comes does not tell the server their device ID. */
    @Test
    public void settingsRequest_inPreparationDuringAUserChangeWaits() throws InterruptedException {
        Interruption change = new Interruption("[ModuleConfiguration] fetchConfigFromServer", () -> Countly.instance().deviceId().changeWithoutMerge("bob"));
        start(config().setLogListener(change));
        giveAll();
        server.forget();
        change.armed.set(true);
        SDKCore.instance.module(ModuleConfiguration.class).fetchConfigFromServer(SDKCore.instance.config);
        change.waitForItsEnd(20_000);
        settle();
        check("a request was in preparation", false, change.armed.get());
        check("a direct request tells the next device ID", false, server.direct.toString().contains("bob"));
    }

    /** A settings request that becomes due while the next user is undecided waits, and goes out once with the decision. */
    @Test
    public void settingsRequest_dueWhileUndecidedWaitsForTheDecision() throws InterruptedException {
        start(config());
        giveAll();
        Countly.instance().deviceId().changeWithoutMerge("bob");
        settle();
        server.forget();
        ModuleConfiguration configuration = SDKCore.instance.module(ModuleConfiguration.class);
        configuration.fetchConfigFromServer(SDKCore.instance.config);
        configuration.fetchConfigFromServer(SDKCore.instance.config);
        settle();
        checkNothingLeft();
        giveAll();
        checkAsked("settings");
    }

    /** The requests that the next run sends for a run on an empty device that got the consent, never reached the server and was stopped. */
    private List<String> whatARunLeavesWhenItStops(Config config, Runnable consent) throws InterruptedException {
        server.reachable.set(false);
        startAgainOnAnEmptyDevice(config);
        consent.run();
        visit();
        Countly.instance().events().recordEvent("not_packed_yet");
        settle();
        Countly.instance().stop();
        server.reachable.set(true);
        server.forget();
        start(config());
        return server.sent();
    }

    /**
     * Gives the consent on an empty device, and makes one call of every kind that finds its feature running and then waits while
     * something happens. Returns the errors that the calls of the features of the server tell the app.
     */
    private List<String> startAndMakeCallsThatWait(Config config, Runnable event) throws InterruptedException {
        startAgainOnAnEmptyDevice(config);
        giveAll();
        server.forget();
        CountlyFeedbackWidget widget = new CountlyFeedbackWidget();
        widget.widgetId = "late";
        widget.type = FeedbackWidgetType.nps;
        List<String> errors = new CopyOnWriteArrayList<>();
        List<Runnable> calls = new ArrayList<>(CALLS_THAT_RECORD);
        calls.add(() -> Countly.instance().feedback().getAvailableFeedbackWidgets((widgets, error) -> errors.add(error.toString())));
        calls.add(() -> Countly.instance().feedback().getFeedbackWidgetData(widget, (data, error) -> errors.add(error.toString())));
        calls.add(() -> errors.add("URL " + Countly.instance().feedback().constructFeedbackWidgetUrl(widget)));
        calls.add(() -> Countly.instance().feedback().reportFeedbackWidgetManually(widget, null, null));
        calls.add(() -> Countly.instance().remoteConfig().downloadAllKeys((result, error, fullUpdate, values) -> errors.add(error.toString())));
        calls.add(() -> Countly.instance().remoteConfig().enrollIntoABTestsForKeys(new String[] { "late" }));
        calls.add(() -> Countly.instance().remoteConfig().exitABTestsForKeys(new String[] { "late" }));
        calls.add(() -> Countly.instance().content().recordContentEvents("[{\"key\":\"late\"}]"));
        calls.add(() -> Countly.instance().content().enterContentZone());
        whileCallsWait(event, calls);
        settle();
        return errors;
    }

    /** Makes a call in the middle of which the user changes. Checks that the next one gets a session with their yes, and nothing of the call. */
    private void checkIgnored(Interruption change, Runnable call) throws InterruptedException {
        change.armed.set(true);
        call.run();
        check("the user changed during the call", false, change.armed.get());
        change.waitForItsEnd(20_000);
        giveAll();
        checkNoWord("stored", disk.stored().toString(), "late");
        sendRecorded();
        checkSent("begin", "consent of all");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
        check("the session of the next user runs", true, Countly.session().isActive());
    }

    /** Changes the user on a new device, and makes a call on another thread before the features run again. Checks that it returns. */
    private void callDuringTheChange(Runnable call) throws InterruptedException {
        AtomicBoolean returned = new AtomicBoolean(false);
        Interruption late = new Interruption("[SessionImpl] beginAutomatically", () -> {
            call.run();
            returned.set(true);
        });
        startAgainOnAnEmptyDevice(config().setLogListener(late));
        late.armed.set(true);
        Countly.instance().deviceId().changeWithoutMerge("bob");
        late.waitForItsEnd(20_000);
        check("the call returned", true, returned.get());
    }

    /**
     * Leaves a merge request of a run with consent on a new device, with networking turned off by the settings, and decides in the
     * next run. Checks that the settings request and then the merge request reach the server.
     */
    private void decideAfterAMergeWithoutNetworking(Runnable decision) throws InterruptedException {
        server.settings.set(new ServerConfigBuilder().networking(false).build());
        startAgainOnAnEmptyDevice(consentConfig());
        Countly.onConsent(Config.Feature.values());
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        settle();
        endProcess();

        server.forget();
        server.settings.set(new ServerConfigBuilder().build());
        start(config());
        checkNothingLeft();
        decision.run();
        settle();
        check("the settings request left", true, server.asked().contains("settings"));
        check("merge requests", 1, Collections.frequency(server.sent(), "merge"));
    }

    /**
     * Merges an undecided user on a new device into another device ID, and gives the consent while the server does not take the
     * request before the merge. Checks that the direct requests leave when the merge request is removed.
     */
    private void removeTheMerge(Runnable removal) throws InterruptedException {
        server.holdAnswersOfTheQueue("begin");
        startAgainOnAnEmptyDevice(config());
        Countly.session().begin();
        Countly.instance().deviceId().changeWithMerge("lovelace_id");
        giveAll();
        checkSent("begin");
        checkAsked();
        removal.run();
        settle();
        checkAsked("settings", "health check");
        server.release();
        settle();
    }

    /**
     * Changes the user after a yes on a new device, and gives the consent on another thread in the middle of it. Checks that the
     * next user has consent and got a session.
     */
    private void giveDuring(Runnable change) throws InterruptedException {
        Interruption yes = new Interruption("[ModuleEvents] addEventsToRequestQ", Countly::giveAllConsents);
        startAgainOnAnEmptyDevice(config().setCustomDeviceId(null).setLogListener(yes));
        giveAll();
        yes.armed.set(true);
        change.run();
        check("the user was about to change", false, yes.armed.get());
        yes.waitForItsEnd(20_000);
        settle();
        checkTracking(true);
        check("user of the last session", Countly.instance().deviceId().getID(), server.last("begin").get("device_id"));
    }
}
