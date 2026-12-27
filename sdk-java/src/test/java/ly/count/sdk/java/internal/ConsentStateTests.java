package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * The consent state the server is told.
 */
@RunWith(JUnit4.class)
public class ConsentStateTests {

    private static final Set<String> FEATURES = new HashSet<>(Arrays.asList("sessions", "events", "views", "crashes", "location", "users", "feedback", "remote-config", "content"));

    @Before
    public void beforeTest() {
        TestUtils.createCleanTestState();
    }

    @After
    public void stop() {
        TestUtils.createCleanTestState();
    }

    /**
     * Init with consent required, then calls that change consents and calls that change none
     * the state of all features should be sent once at the end of init and once after each change, before a session the
     * change begins and after a session the change ends
     */
    @Test
    public void state_afterInitAndAfterEachChange() {
        Countly.instance().init(config().setRequiresConsent(true));
        Assert.assertEquals(Collections.singletonList("consent []"), requests());

        Countly.onConsent(Config.Feature.Sessions, Config.Feature.Events);
        Countly.onConsent(Config.Feature.Events);
        //views are not enabled, so their consent is never given
        Countly.onConsent(Config.Feature.Views);
        Countly.onConsentRemoval(Config.Feature.Sessions);
        Countly.onConsentRemoval(Config.Feature.Sessions);

        Assert.assertEquals(Arrays.asList("consent []", "consent [events, sessions]", "begin_session", "end_session", "consent [events]"), requests());
    }

    /**
     * Every consent removed in one call, while a view runs and a user property waits for its save
     * the end of the view should be sent before the end of the session, and the user property not at all
     */
    @Test
    public void removal_endsTheViewsBeforeTheSession() {
        Config.Feature[] features = {Config.Feature.Sessions, Config.Feature.Events, Config.Feature.Views, Config.Feature.UserProfiles};
        Countly.instance().init(config().enableFeatures(features).setRequiresConsent(true));
        Countly.onConsent(features);
        Countly.instance().views().startView("Home");
        Countly.instance().userProfile().setProperty("waits", 1);
        Countly.onConsentRemoval(features);

        Assert.assertEquals(Arrays.asList("consent []", "consent [events, sessions, users, views]", "begin_session", "events", "end_session", "consent []"), requests());
        List<EventImpl> views = TestUtils.readEventsFromRequest(3, TestUtils.DEVICE_ID);
        Assert.assertEquals(2, views.size());
        Assert.assertTrue(views.get(0).segmentation.containsKey("visit"));
        Assert.assertFalse(views.get(1).segmentation.containsKey("visit"));
    }

    /**
     * A change of the server URL and of the app key
     * the new server and the new app know no state yet, so it should be sent again after each change
     */
    @Test
    public void state_afterServerUrlAndAppKeyChange() {
        Countly.instance().init(config().setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Events);

        Countly.instance().changeServerUrl("https://other.server.com");
        Countly.instance().changeAppKey("other_app_key");

        Assert.assertEquals(Arrays.asList("consent []", "consent [events]", "consent [events]", "consent [events]"), requests());
        Assert.assertEquals("other_app_key", TestUtils.getCurrentRQ()[3].get("app_key"));
    }

    /**
     * A change of the device ID with merge, then one without, then the consent of the new user
     * the merge should keep the consents. The new user should have none, the server should not be told about the removal, and
     * the session of the new user should begin once they give the consent
     */
    @Test
    public void state_ofANewUser() {
        Countly.instance().init(config().setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Sessions, Config.Feature.Events);

        Countly.instance().deviceId().changeWithMerge("same_user");
        Assert.assertTrue(Countly.isTracking(Config.Feature.Events));
        Assert.assertTrue(Countly.session().isActive());

        Countly.instance().deviceId().changeWithoutMerge("new_user");
        Assert.assertFalse(Countly.isTracking(Config.Feature.Events));
        Assert.assertFalse(Countly.session().isActive());
        Assert.assertEquals(Arrays.asList("consent []", "consent [events, sessions]", "begin_session"), requestsOf(TestUtils.DEVICE_ID));
        Assert.assertEquals(Arrays.asList("old_device_id", "end_session"), requestsOf("same_user"));
        Assert.assertEquals(Collections.emptyList(), requestsOf("new_user"));

        Countly.onConsent(Config.Feature.Sessions);
        Assert.assertEquals(Arrays.asList("consent [sessions]", "begin_session"), requestsOf("new_user"));
    }

    /**
     * A change of the device ID without merge while everything of the old user is open, then calls without and with the consent
     * of the new user
     * what the old user did should be sent under the old device ID and the server should keep their location. For the new user
     * nothing should be recorded before the consent, and nothing of the old user should come back with it
     */
    @Test
    public void newUser_startsWithoutConsentAndWithoutTheOldUser() {
        Config.Feature[] features = {Config.Feature.Sessions, Config.Feature.Events, Config.Feature.Views, Config.Feature.UserProfiles, Config.Feature.CrashReporting, Config.Feature.Location};
        Countly.instance().init(config().enableFeatures(features).setRequiresConsent(true));
        Countly.onConsent(features);
        Countly.instance().location().setLocation("TR", "Izmir", null, null);
        int sentBefore = requestsOf(TestUtils.DEVICE_ID).size();
        Countly.instance().views().startView("Home");
        Countly.instance().events().startEvent("timed");
        Countly.instance().crashes().addCrashBreadcrumb("of the old user");
        Countly.instance().userProfile().setProperty("plan", "gold");

        Countly.instance().deviceId().changeWithoutMerge("new_user");
        List<String> ofOldUser = requestsOf(TestUtils.DEVICE_ID);
        Assert.assertEquals(Arrays.asList("events", "user_details", "events", "end_session"), ofOldUser.subList(sentBefore, ofOldUser.size()));

        recordOneOfEach("without the consent");
        Assert.assertEquals(Collections.emptyList(), requestsOf("new_user"));

        Countly.onConsent(features);
        recordOneOfEach("with the consent");
        Countly.instance().events().endEvent("timed");
        Countly.instance().deviceId().changeWithoutMerge("another_user");
        Assert.assertEquals(Arrays.asList("consent [crashes, events, location, sessions, users, views]", "begin_session", "crash", "events", "user_details", "events", "end_session"), requestsOf("new_user"));
        String everything = Arrays.stream(TestUtils.getCurrentRQ()).filter(request -> "new_user".equals(request.get("device_id"))).map(Map::toString).collect(Collectors.joining());
        Assert.assertTrue(everything, everything.contains("with the consent"));
        for (String unwanted : new String[] { "without the consent", "Home", "timed", "of the old user", "gold", "Izmir" }) {
            Assert.assertFalse(unwanted + " in " + everything, everything.contains(unwanted));
        }
    }

    /**
     * Consent that is not required, and backend mode, where a request is for a device of its own
     * no state should be sent
     */
    @Test
    public void state_isNotSent() {
        Countly.instance().init(config());
        Countly.onConsent(Config.Feature.Events);
        Countly.instance().changeAppKey("other_app_key");
        Assert.assertEquals(Collections.emptyList(), requests());

        TestUtils.createCleanTestState();
        Countly.instance().init(config().setRequiresConsent(true).enableBackendMode());
        Assert.assertEquals(Collections.emptyList(), requests());
        Assert.assertEquals(0, SDKCore.instance.requestQueueMemory.size());
    }

    /**
     * Records a handled crash after a breadcrumb, a view and an event, and sets a user property.
     *
     * @param text the text that each of them has
     */
    private void recordOneOfEach(String text) {
        Countly.instance().crashes().addCrashBreadcrumb(text);
        Countly.instance().crashes().recordHandledException(new IllegalStateException(text));
        Countly.instance().views().startView(text);
        Countly.instance().events().recordEvent(text);
        Countly.instance().userProfile().setProperty("text", text);
    }

    private Config config() {
        return TestUtils.getBaseConfig().enableFeatures(Config.Feature.Sessions, Config.Feature.Events);
    }

    /**
     * What each queued request is about, a consent state with the features that have consent.
     */
    private List<String> requests() {
        List<String> result = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("consent")) {
                result.add("consent " + featuresWithConsent(request.get("consent")));
            } else {
                result.add(Stream.of("begin_session", "end_session", "events", "user_details", "crash", "old_device_id", "location").filter(request::containsKey).findFirst().orElse(request.keySet().toString()));
            }
        }
        return result;
    }

    /**
     * What the queued requests of one device ID are about, see {@link #requests()}.
     *
     * @param deviceId the device ID
     * @return one entry for each of its requests
     */
    private List<String> requestsOf(String deviceId) {
        List<String> all = requests();
        List<String> result = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            if (deviceId.equals(TestUtils.getCurrentRQ()[i].get("device_id"))) {
                result.add(all.get(i));
            }
        }
        return result;
    }

    private Set<String> featuresWithConsent(String consent) {
        JSONObject state = new JSONObject(consent);
        Assert.assertEquals(FEATURES, state.keySet());
        Set<String> features = new TreeSet<>(FEATURES);
        features.removeIf(feature -> !state.getBoolean(feature));
        return features;
    }
}
