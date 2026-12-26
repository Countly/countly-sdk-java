package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
 * {@link Countly#recordMetrics(Map)}: the device metrics as a request of their own, without a session.
 */
@RunWith(JUnit4.class)
public class RecordMetricsTests {

    /**
     * Starts every test without data of the SDK.
     */
    @Before
    public void beforeTest() {
        TestUtils.createCleanTestState();
    }

    /**
     * Stops the SDK and clears its data, with the metrics the test overrides.
     */
    @After
    public void afterTest() {
        TestUtils.createCleanTestState();
    }

    /**
     * A call queues one request with the metrics of the device. The values of the call win over the ones
     * of the configuration, and those over the device's own, for this call only. No session begins.
     */
    @Test
    public void recordMetrics_sendsTheMetricsWithoutASession() {
        Map<String, String> ofTheConfig = new ConcurrentHashMap<>();
        ofTheConfig.put("_device", "config device");
        ofTheConfig.put("_locale", "de_DE");
        Countly.instance().init(TestUtils.getConfigSessions().setMetricOverride(ofTheConfig));
        Map<String, String> ofTheCall = new ConcurrentHashMap<>();
        ofTheCall.put("_locale", "fr_FR");
        ofTheCall.put("_store", "beta");

        Countly.instance().recordMetrics(ofTheCall);
        TestUtils.letTheClockCatchUp();
        Countly.instance().recordMetrics();

        Map<String, String>[] requests = TestUtils.getCurrentRQ();
        Assert.assertEquals(2, requests.length);
        for (Map<String, String> request : requests) {
            TestUtils.validateRequiredParams(request);
            Assert.assertFalse(request.containsKey("begin_session"));
            Assert.assertFalse(request.containsKey("session_id"));
        }
        JSONObject first = new JSONObject(requests[0].get("metrics"));
        JSONObject second = new JSONObject(requests[1].get("metrics"));
        Assert.assertEquals("fr_FR", first.getString("_locale"));
        Assert.assertEquals("beta", first.getString("_store"));
        Assert.assertEquals("config device", first.getString("_device"));
        Assert.assertEquals(TestUtils.getOS(), first.getString("_os"));
        Assert.assertEquals("de_DE", second.getString("_locale"));
        Assert.assertFalse(second.has("_store"));
        Assert.assertEquals(new JSONObject(Device.dev.buildMetrics().get("metrics")).toMap(), second.toMap());
        Assert.assertNull(SDKCore.instance.getSession());
    }

    /**
     * An entry of the call with an empty key or value is ignored with log code w700, and the device's own
     * value stays.
     */
    @Test
    public void recordMetrics_ignoresEntriesWithAnEmptyKeyOrValue() {
        Countly.instance().init(TestUtils.getConfigSessions());

        Countly.instance().recordMetrics(Collections.singletonMap("", "no key"));
        TestUtils.letTheClockCatchUp();
        Countly.instance().recordMetrics(Collections.singletonMap("_os", ""));
        TestUtils.letTheClockCatchUp();
        Countly.instance().recordMetrics(Collections.singletonMap("_locale", null));

        Map<String, Object> expected = new JSONObject(Device.dev.buildMetrics().get("metrics")).toMap();
        List<Map<String, String>> requests = metricsRequests();
        Assert.assertEquals(3, requests.size());
        for (Map<String, String> request : requests) {
            Assert.assertEquals(expected, metricsOf(request));
        }
        Assert.assertEquals(3, SDKCore.instance.healthCheckCounter.snapshot().getJSONObject("lc").getInt("w700"));
    }

    /**
     * An override of the configuration with an empty key is left out, and init goes on.
     */
    @Test
    public void metricsOfTheConfig_withAnEmptyKeyAreLeftOut() {
        Countly.instance().init(TestUtils.getConfigSessions().setMetricOverride(Collections.singletonMap("", "no key")));

        Countly.instance().recordMetrics();

        Assert.assertTrue(Countly.isInitialized());
        Assert.assertFalse(new JSONObject(TestUtils.getCurrentRQ()[0].get("metrics")).has(""));
    }

    /**
     * While consent is required, the call needs the one of the sessions feature.
     */
    @Test
    public void recordMetrics_needsTheConsentOfTheSessions() {
        Countly.instance().init(TestUtils.getConfigSessions(Config.Feature.Events).setRequiresConsent(true));
        Countly.onConsent(Config.Feature.Events);
        Countly.instance().recordMetrics();
        Assert.assertTrue(metricsRequests().isEmpty());

        Countly.onConsent(Config.Feature.Sessions);
        TestUtils.letTheClockCatchUp();
        Countly.instance().recordMetrics();
        Assert.assertEquals(1, metricsRequests().size());
    }

    /**
     * The SDK behavior settings stop the metrics together with all tracking, not with the sessions.
     */
    @Test
    public void recordMetrics_stopsWithAllTracking() {
        Countly.instance().init(TestUtils.getConfigSessions().setSdkBehaviorSettings(new ServerConfigBuilder().tracking(false).build()));
        Countly.instance().recordMetrics();
        Assert.assertTrue(metricsRequests().isEmpty());

        TestUtils.createCleanTestState();
        Countly.instance().init(TestUtils.getConfigSessions().setSdkBehaviorSettings(new ServerConfigBuilder().sessionTracking(false).build()));
        Countly.instance().recordMetrics();
        Assert.assertEquals(1, metricsRequests().size());
    }

    /**
     * Before init and in backend mode the call does nothing.
     */
    @Test
    public void recordMetrics_isIgnoredBeforeInitAndInBackendMode() {
        Countly.instance().recordMetrics();
        Countly.instance().init(TestUtils.getConfigSessions().enableBackendMode());
        Countly.instance().recordMetrics();

        Assert.assertTrue(metricsRequests().isEmpty());
        Assert.assertTrue(SDKCore.instance.requestQueueMemory.isEmpty());
    }

    /**
     * The metrics a request carries.
     */
    private static Map<String, Object> metricsOf(Map<String, String> request) {
        return new JSONObject(request.get("metrics")).toMap();
    }

    /**
     * The stored requests that carry metrics and no session.
     */
    private static List<Map<String, String>> metricsRequests() {
        List<Map<String, String>> requests = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("metrics") && !request.containsKey("begin_session")) {
                requests.add(request);
            }
        }
        return requests;
    }
}
