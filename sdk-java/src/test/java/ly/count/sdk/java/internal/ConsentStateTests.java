package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
     * A change of the device ID with merge, then one without
     * the state should be sent again only for the new user, who keeps the consents, before the new session begins
     */
    @Test
    public void state_ofANewUser() {
        Countly.instance().init(config().setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Sessions);

        Countly.instance().deviceId().changeWithMerge("same_user");
        Countly.instance().deviceId().changeWithoutMerge("new_user");

        List<String> ofNewUser = new ArrayList<>();
        List<String> states = new ArrayList<>();
        for (int i = 0; i < requests().size(); i++) {
            String request = requests().get(i);
            if (request.startsWith("consent")) {
                states.add(request);
            }
            if ("new_user".equals(TestUtils.getCurrentRQ()[i].get("device_id"))) {
                ofNewUser.add(request);
            }
        }
        Assert.assertEquals(Arrays.asList("consent []", "consent [sessions]", "consent [sessions]"), states);
        Assert.assertEquals(Arrays.asList("consent [sessions]", "begin_session"), ofNewUser);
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
                result.add(Stream.of("begin_session", "end_session", "events").filter(request::containsKey).findFirst().orElse(request.keySet().toString()));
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
