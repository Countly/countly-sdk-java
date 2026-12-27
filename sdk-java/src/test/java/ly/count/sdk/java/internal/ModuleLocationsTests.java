package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class ModuleLocationsTests {
    @Before
    public void beforeTest() {
        TestUtils.createCleanTestState();
    }

    @After
    public void stop() {
        Countly.instance().halt();
    }

    /**
     * "disableLocation"
     * Validating that empty location parameter is sent
     * Request queue size should be 1, and it should be a location request
     */
    @Test
    public void disableLocation() {
        Countly.instance().init(TestUtils.getBaseConfig().setFeatures(Config.Feature.Location));
        Countly.session().begin();
        Countly.instance().location().disableLocation();
        validateLocationRequestInRQ(TestUtils.map("location", ""), 0);
    }

    /**
     * Removing the location consent erases the location on the server right away
     * Request queue should hold a location request and then one with an empty location
     */
    @Test
    public void locationConsentRemoval_erasesTheLocation() {
        Countly.instance().init(TestUtils.getBaseConfig().enableFeatures(Config.Feature.Location).setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Location);
        Countly.instance().location().setLocation("TR", "Izmir", "38.4,27.1", null);

        Countly.onConsentRemoval(Config.Feature.Location);

        List<String> locations = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("location")) {
                locations.add(request.get("location"));
            }
        }
        Assert.assertEquals(Arrays.asList("38.4,27.1", ""), locations);
    }

    /**
     * "disableLocation"
     * Validating that empty location parameter is not sent because location is not enabled
     * Request queue size should be 0
     */
    @Test
    public void disableLocation_noConsent() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Assert.assertSame(SDKCore.dormantLocation, Countly.instance().location());
        Countly.instance().location().disableLocation();
        Assert.assertEquals(0, TestUtils.getCurrentRQ().length);
    }

    /**
     * "setLocation"
     * Validating that location parameters are sent
     * Request queue size should be 1, and it should be a location request
     */
    @Test
    public void setLocation() {
        Countly.instance().init(TestUtils.getBaseConfig().setFeatures(Config.Feature.Location));
        Countly.session().begin();
        Countly.instance().location().setLocation("US", "New York", "1,2", "1.1.1.1");
        validateLocationRequestInRQ(TestUtils.map("country_code", "US", "city", "New York", "location", "1,2"), 0);
    }

    /**
     * "setLocation"
     * Validating that location parameters are sent
     * Request queue size should be 1, and it should be a location request
     */
    @Test
    public void setLocation_cityOnly() {
        Countly.instance().init(TestUtils.getBaseConfig().setFeatures(Config.Feature.Location));
        Countly.session().begin();
        Countly.instance().location().setLocation(null, "New York", "1,2", "1.1.1.1");
        validateLocationRequestInRQ(TestUtils.map("city", "New York", "location", "1,2"), 0);
    }

    /**
     * "setLocation" with not began session
     * Validating that location parameters are added to the session
     * Request queue size should be 2, one for config set location a began session request
     */
    @Test
    public void setLocation_notBeganSession() {
        Countly.instance().init(TestUtils.getBaseConfig().setFeatures(Config.Feature.Location, Config.Feature.Sessions));
        Countly.instance().location().setLocation("US", "New York", "1,2", "1.1.1.1");
        validateLocationRequestInRQ(TestUtils.map("country_code", "US", "city", "New York", "location", "1,2"), 0);
        Countly.session().begin();
        validateLocationRequestInRQ(TestUtils.map("country_code", "US", "city", "New York", "location", "1,2", "ip_address", "1.1.1.1", "begin_session", "1"), 1);
    }

    /**
     * "setLocation" with not began session with config setup
     * Validating that location parameters are added to the session
     * Request queue size should be 1, and it should be a began session request
     */
    @Test
    public void setLocation_notBeganSession_withConfig() throws InterruptedException {
        Countly.instance().init(TestUtils.getBaseConfig().setFeatures(Config.Feature.Location, Config.Feature.Sessions)
            .setLocation("US", "New York", "1,2", "1.1.1.1"));
        Thread.sleep(100);
        validateLocationRequestInRQ(TestUtils.map("country_code", "US", "city", "New York", "location", "1,2"), 0);
        Countly.session().begin();
        Thread.sleep(100);
        validateLocationRequestInRQ(TestUtils.map("country_code", "US", "city", "New York", "location", "1,2", "ip_address", "1.1.1.1", "begin_session", "1"), 1);
    }

    /**
     * "setLocation" with not began session with config disable location
     * Validating that location parameters are not added to the session and only empty location is sent
     * Request queue size should be 2, one for init and one for a began session request
     */
    @Test
    public void disableLocation_notBeganSession_withConfig() {
        Countly.instance().init(TestUtils.getBaseConfig().setFeatures(Config.Feature.Location, Config.Feature.Sessions)
            .setLocation("US", "New York", "1,2", "1.1.1.1")
            .disableLocation());
        validateLocationRequestInRQ(TestUtils.map("location", ""), 0);
        Countly.session().begin();
        validateLocationRequestInRQ(TestUtils.map("location", "", "begin_session", "1"), 1);
    }

    /**
     * "setLocation" with nothing but an IP address, during a session
     * The server uses it only when a session begins, so no request should be sent now, and the next session should carry it
     */
    @Test
    public void setLocation_ipAddressOnly() {
        Countly.instance().init(TestUtils.getBaseConfig().setFeatures(Config.Feature.Location, Config.Feature.Sessions));
        Countly.session().begin();
        Countly.instance().location().setLocation(null, null, null, "1.1.1.1");
        Assert.assertEquals(1, TestUtils.getCurrentRQ().length);

        Countly.session().end();
        Countly.session().begin();
        validateLocationRequestInRQ(TestUtils.map("ip_address", "1.1.1.1", "begin_session", "1"), 2);
    }

    /**
     * A session that begins while consent is required and the one for the location is not given
     * The session request should carry an empty location, so that the server does not look one up by the IP address,
     * also when the app never enabled the location feature
     */
    @Test
    public void sessionBegin_withoutLocationConsent() {
        for (Config.Feature feature : new Config.Feature[] { Config.Feature.Location, Config.Feature.Events }) {
            TestUtils.createCleanTestState();
            Countly.instance().init(TestUtils.getBaseConfig().enableFeatures(Config.Feature.Sessions, feature).setRequiresConsent(true)
                .setLocation("US", "New York", "1,2", null));

            //the SDK begins a session itself when it gets the consent
            Countly.onConsent(Config.Feature.Sessions);

            validateLocationRequestInRQ(TestUtils.map("location", "", "begin_session", "1"), TestUtils.getCurrentRQ().length - 1);
        }
    }

    /**
     * A session that begins while the SDK behavior settings turn the location off
     * The session request should carry an empty location instead of the set one
     */
    @Test
    public void sessionBegin_locationTurnedOffByTheServer() {
        Countly.instance().init(TestUtils.getBaseConfig().enableFeatures(Config.Feature.Sessions, Config.Feature.Location)
            .setSdkBehaviorSettings("{\"v\":1,\"t\":1,\"c\":{\"lt\":false}}"));
        int requestsOfInit = TestUtils.getCurrentRQ().length;

        Countly.session().begin();

        validateLocationRequestInRQ(TestUtils.map("location", "", "begin_session", "1"), requestsOfInit);
    }

    /**
     * Validates the location request in the request queue
     * Also validates that request queue size is requestIndex + 1
     *
     * @param expectedParams expected parameters in the request
     */
    protected void validateLocationRequestInRQ(Map<String, Object> expectedParams, int rqIdx) {
        if (expectedParams.isEmpty()) { // nothing to validate, just return
            Assert.assertEquals(0, TestUtils.getCurrentRQ().length);
            return;
        }
        Map<String, String>[] requestsInQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(rqIdx + 1, requestsInQ.length);

        TestUtils.validateRequiredParams(requestsInQ[rqIdx]); // this validates 10 params
        int expectedSessionParams = 0;
        if (expectedParams.containsKey("begin_session")) {
            TestUtils.validateMetrics(requestsInQ[rqIdx].get("metrics"));
            expectedSessionParams += 2; // we need to add 2 more params for metrics and session_id
        }
        Assert.assertEquals(10 + expectedParams.size() + expectedSessionParams, requestsInQ[rqIdx].size()); // so we need to add expect 9 + params size
        expectedParams.forEach((key, value) -> Assert.assertEquals(value.toString(), requestsInQ[rqIdx].get(key)));
    }
}
