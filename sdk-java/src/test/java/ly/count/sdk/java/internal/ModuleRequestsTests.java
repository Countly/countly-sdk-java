package ly.count.sdk.java.internal;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * The parameters every request has.
 */
@RunWith(JUnit4.class)
public class ModuleRequestsTests {

    @Before
    public void beforeTest() {
        TestUtils.createCleanTestState();
    }

    @After
    public void stop() {
        TestUtils.createCleanTestState();
        Device.dev.setAppVersion(TestUtils.APPLICATION_VERSION);
    }

    /**
     * Requests of a user whose device ID the SDK made, then of one whose ID the app gave
     * each request should have the type of its own device ID, "1" for the first user and "0" for the second
     */
    @Test
    public void deviceIdType() {
        Countly.instance().init(TestUtils.getConfigDeviceId(null));
        String firstUser = Countly.instance().deviceId().getID();
        Assert.assertEquals("1", ModuleRequests.prepareRequiredParams(SDKCore.instance.config).get("t"));

        Countly.session().begin();
        Countly.instance().events().recordEvent("of_the_first_user");
        Countly.instance().deviceId().changeWithoutMerge("second_user");
        Assert.assertEquals("0", ModuleRequests.prepareRequiredParams(SDKCore.instance.config).get("t"));

        Map<String, Integer> requestsOfUsers = new ConcurrentHashMap<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            String user = request.get("device_id");
            Assert.assertEquals(user.equals(firstUser) ? "1" : "0", request.get("t"));
            requestsOfUsers.merge(user, 1, Integer::sum);
        }
        Assert.assertEquals(TestUtils.map(firstUser, 3, "second_user", 1), requestsOfUsers);
    }

    /**
     * An app version that only the device metrics have, then one from the metric override
     * requests should carry the version that the "_app_version" metric has
     */
    @Test
    public void appVersion() {
        Config config = new Config(TestUtils.SERVER_URL, TestUtils.SERVER_APP_KEY, TestUtils.getTestSDirectory()).setCustomDeviceId(TestUtils.DEVICE_ID);
        Countly.instance().init(config);
        Device.dev.setAppVersion("1.2.3");
        Assert.assertEquals("1.2.3", ModuleRequests.prepareRequiredParams(SDKCore.instance.config).get("av"));

        Device.dev.setMetricOverride(Collections.singletonMap("_app_version", "4.5.6"));
        Assert.assertEquals("4.5.6", ModuleRequests.prepareRequiredParams(SDKCore.instance.config).get("av"));
    }
}
