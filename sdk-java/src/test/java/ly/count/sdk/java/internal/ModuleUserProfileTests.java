package ly.count.sdk.java.internal;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.User;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class ModuleUserProfileTests {
    @Before
    public void beforeTest() {
        TestUtils.createCleanTestState();
    }

    @After
    public void stop() {
        Countly.instance().halt();
    }

    /**
     * "setProperties", "setProperty" with user basics
     * Validating new calls to "setProperties" and "setProperty" with user basics
     * Values should be under "user_details" key and request must generate
     */
    @Test
    public void setUserBasics() {
        Countly.instance().init(TestUtils.getBaseConfig());

        Map<String, Object> basics = new ConcurrentHashMap<>();
        basics.put("name", "Test");
        basics.put("username", "TestUsername");
        basics.put("email", "test@test.test");
        basics.put("organization", "TestOrg");
        basics.put("phone", "123456789");

        Countly.instance().userProfile().setProperties(basics);
        Countly.instance().userProfile().setProperty("byear", 1999);
        Countly.instance().userProfile().setProperty("gender", User.Gender.MALE);

        Countly.instance().userProfile().save();

        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details", TestUtils.json(
            "name", "Test",
            "username", "TestUsername",
            "email", "test@test.test",
            "organization", "TestOrg",
            "phone", "123456789",
            "byear", 1999,
            "gender", "M"
        )));
    }

    /**
     * A value that is not a finite number, which JSON cannot hold, is ignored. It keeps neither the other properties
     * from being sent nor the next event from being recorded, and neither does a product that grows out of range. In an
     * array only the number is left out, however deep it is.
     */
    @Test
    public void aNumberThatIsNotFinite_costsNoOtherPropertyAndNoEvent() {
        Countly.instance().init(TestUtils.getConfigEvents(1000));
        Countly.instance().userProfile().setProperty("ratio", Double.NaN);
        Countly.instance().userProfile().setProperty("list", new Object[] { 1, Double.POSITIVE_INFINITY, "a" });
        Countly.instance().userProfile().setProperty("cart", new Object[] { TestUtils.map("id", 7, "price", Double.NaN), Arrays.asList(1, Float.NaN) });
        Countly.instance().userProfile().setProperty("level", 5);
        Countly.instance().userProfile().saveMax("best", Double.POSITIVE_INFINITY);
        Countly.instance().userProfile().push("scores", Double.NaN);
        Countly.instance().userProfile().multiply("size", 1e200);
        Countly.instance().userProfile().multiply("size", 1e200);
        Countly.instance().userProfile().increment("visits");

        Countly.instance().events().recordEvent("login");

        Assert.assertEquals(Collections.singletonList("login"), TestUtils.keysInEQ());
        Map<String, String>[] requests = TestUtils.getCurrentRQ();
        Assert.assertEquals(1, requests.length);
        JSONObject expected = new JSONObject("{\"custom\":{\"list\":[1,\"a\"],\"cart\":[{\"id\":7},[1]],\"level\":5,\"size\":{\"$mul\":1e200},\"visits\":{\"$inc\":1}}}");
        Assert.assertTrue(requests[0].get("user_details"), expected.similar(new JSONObject(requests[0].get("user_details"))));
    }

    /**
     * A property without a key is ignored. It keeps neither the other properties from being sent nor the next event from
     * being recorded.
     */
    @Test
    public void aPropertyWithoutAKey_costsNoOtherPropertyAndNoEvent() {
        Countly.instance().init(TestUtils.getConfigEvents(1000));
        Map<String, Object> given = new HashMap<>(TestUtils.map("level", 5));
        given.put(null, "no key");
        Countly.instance().userProfile().setProperties(given);
        Countly.instance().userProfile().setProperty(null, "no key");
        Countly.instance().userProfile().push(null, "no key");
        Countly.instance().userProfile().increment("visits");

        Countly.instance().events().recordEvent("login");

        Assert.assertEquals(Collections.singletonList("login"), TestUtils.keysInEQ());
        Map<String, String>[] requests = TestUtils.getCurrentRQ();
        Assert.assertEquals(1, requests.length);
        JSONObject expected = new JSONObject("{\"custom\":{\"level\":5,\"visits\":{\"$inc\":1}}}");
        Assert.assertTrue(requests[0].get("user_details"), expected.similar(new JSONObject(requests[0].get("user_details"))));
    }

    /**
     * The timer saves the pending changes on its own thread. A change that the app makes while it does is sent once,
     * whether the app's thread saves it itself with an event or leaves it to the next save.
     */
    @Test(timeout = 30_000)
    public void aChangeMadeWhileThePropertiesAreSaved_isSentOnce() throws InterruptedException {
        for (boolean appSaves : new boolean[] { false, true }) {
            Countly.instance().halt();
            Thread app = new Thread(() -> {
                Countly.instance().userProfile().increment("visits");
                if (appSaves) {
                    Countly.instance().events().recordEvent("login");
                }
            });
            Countly.instance().init(whileLogging("saveInternal, generated params", app, TestUtils.getConfigEvents(1000)));
            Countly.instance().userProfile().increment("visits");

            SDKCore.instance.module(ModuleUserProfile.class).onTimer();
            app.join();
            Countly.instance().userProfile().save();

            int sent = 0;
            for (Map<String, String> request : TestUtils.getCurrentRQ()) {
                if (request.containsKey("user_details")) {
                    sent += new JSONObject(request.get("user_details")).getJSONObject("custom").getJSONObject("visits").getInt("$inc");
                }
            }
            Assert.assertEquals(2, sent);
        }
    }

    /**
     * A location value of the deprecated user editor that is set while the values are taken for a request is not lost.
     */
    @Test(timeout = 30_000)
    public void aLocationValueSetWhileTheValuesAreTaken_isKept() throws InterruptedException {
        Countly.instance().init(TestUtils.getBaseConfig().enableFeatures(Config.Feature.Location));
        ModuleLocation location = SDKCore.instance.module(ModuleLocation.class);
        location.setLocationLegacy(null, "Izmir", null);
        Thread app = new Thread(() -> location.setLocationLegacy(null, "Ankara", null));

        Params first = new Params() {
            @Override
            public Params add(String key, Object value) {
                startAndLetItRun(app);
                return super.add(key, value);
            }
        };
        location.saveLocationToParamsLegacy(first);
        app.join();
        Params second = new Params();
        location.saveLocationToParamsLegacy(second);

        Assert.assertEquals("city=Izmir", first.toString());
        Assert.assertEquals("city=Ankara", second.toString());
    }

    /**
     * Lets another thread run at the first log line with a text, until it is done or waits for a lock.
     *
     * @param text the text of the log line
     * @param thread the thread, not started yet
     * @param config the configuration to log with
     * @return the configuration
     */
    private static Config whileLogging(String text, Thread thread, Config config) {
        return config.setLogListener((message, level) -> {
            if (message.contains(text) && Thread.currentThread() != thread) {
                startAndLetItRun(thread);
            }
        });
    }

    /**
     * Starts a thread, unless it was started before, and waits until it is done or waits for a lock.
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
     * "clear"
     * Validating that after "clear" call, registered user details are cleared
     * Values should be under "user_details" key and request must generate and only first saved props must exist
     */
    @Test
    public void clear() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Map<String, Object> mixed = new ConcurrentHashMap<>();
        mixed.put("name", "Test");
        mixed.put("username", "TestUsername");
        mixed.put("level", 56);

        Countly.instance().userProfile().setProperties(mixed);
        Countly.instance().userProfile().save();
        mixed.clear();
        Countly.instance().userProfile().setProperty("byear", 1999);
        Countly.instance().userProfile().setProperty("gender", User.Gender.MALE);
        Countly.instance().userProfile().clear();
        Countly.instance().userProfile().save();

        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details", TestUtils.json(
            "name", "Test",
            "username", "TestUsername",
            "custom", TestUtils.map("level", 56)
        )));
    }

    /**
     * "setProperties" with null and empty maps
     * Validating that no request is generated with null and empty maps
     * No request must be generated
     */
    @Test
    public void setProperties_empty_null() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Countly.instance().userProfile().setProperties(null);
        Countly.instance().userProfile().setProperties(new ConcurrentHashMap<>());
        Countly.instance().userProfile().save();
        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map());
    }

    /**
     * "increment", "incrementBy"
     * Validating that "increment" and "incrementBy" calls are generating correct requests
     * Values should be under "user_details" key and request must generate
     */
    @Test
    public void increment() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Countly.instance().userProfile().increment("test");
        Countly.instance().userProfile().incrementBy("test", 2);
        Countly.instance().userProfile().save();
        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details",
            UserEditorTests.c(UserEditorTests.opJson("test", "$inc", 3))
        ));
    }

    /**
     * "saveMax", "saveMin"
     * Validating that "saveMax" and "saveMin" calls are generating correct requests
     * Values should be under "user_details" key and request must generate
     */
    @Test
    public void saveMax_Min() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Countly.instance().userProfile().saveMax(TestUtils.eKeys[0], 6);
        Countly.instance().userProfile().saveMax(TestUtils.eKeys[0], 9.62);

        Countly.instance().userProfile().saveMin(TestUtils.eKeys[1], 2);
        Countly.instance().userProfile().saveMin(TestUtils.eKeys[1], 0.002);
        Countly.instance().userProfile().save();
        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details", UserEditorTests.c(
            UserEditorTests.opJson(TestUtils.eKeys[1], "$min", 0.002),
            UserEditorTests.opJson(TestUtils.eKeys[0], "$max", 9.62)
        )));
    }

    /**
     * "multiply"
     * Validating that "multiply" call are generating correct requests
     * Values should be under "user_details" key and request must generate
     */
    @Test
    public void multiply() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Countly.instance().userProfile().multiply("test", 2);
        Countly.instance().userProfile().save();
        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details",
            UserEditorTests.c(UserEditorTests.opJson("test", "$mul", 2))
        ));
    }

    /**
     * "pushUnique" with multiple calls
     * Validating that multiple calls to pushUnique with same key will result in only one key in the request
     * All added values must be form an array in the request except null
     */
    @Test
    public void pushUnique() {
        Countly.instance().init(TestUtils.getBaseConfig());
        pullPush_base("$addToSet", Countly.instance().userProfile()::pushUnique);
    }

    /**
     * "pull" with multiple calls
     * Validating that multiple calls to pushUnique with same key will result in only one key in the request
     * All added values must be form an array in the request
     */
    @Test
    public void pull() {
        Countly.instance().init(TestUtils.getBaseConfig());
        pullPush_base("$pull", Countly.instance().userProfile()::pull);
    }

    /**
     * "push" with multiple calls
     * Validating that multiple calls to pushUnique with same key will result in only one key in the request
     * All added values must be form an array in the request
     */
    @Test
    public void push() {
        Countly.instance().init(TestUtils.getBaseConfig());
        pullPush_base("$push", Countly.instance().userProfile()::push);
    }

    public void pullPush_base(String op, BiConsumer<String, Object> opFunction) {
        opFunction.accept(TestUtils.eKeys[0], TestUtils.eKeys[1]);
        opFunction.accept(TestUtils.eKeys[0], TestUtils.eKeys[2]);
        opFunction.accept(TestUtils.eKeys[0], 89);
        opFunction.accept(TestUtils.eKeys[0], TestUtils.eKeys[2]);
        opFunction.accept(TestUtils.eKeys[3], TestUtils.eKeys[2]);
        opFunction.accept(TestUtils.eKeys[0], null);
        opFunction.accept(TestUtils.eKeys[0], "");

        Countly.instance().userProfile().save();

        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details", UserEditorTests.c(
                UserEditorTests.opJson(TestUtils.eKeys[3], op, TestUtils.eKeys[2]),
                UserEditorTests.opJson(TestUtils.eKeys[0], op, TestUtils.eKeys[1], TestUtils.eKeys[2], 89, TestUtils.eKeys[2], "")
            )
        ));
    }

    /**
     * "setOnce" with multiple calls
     * Validating that multiple calls to setOnce with same key will result in only one key in the request
     * Last calls' value should be the one in the request
     */
    @Test
    public void setOnce() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Countly.instance().userProfile().setOnce(TestUtils.eKeys[0], 56);
        Countly.instance().userProfile().setOnce(TestUtils.eKeys[0], TestUtils.eKeys[1]);
        Countly.instance().userProfile().save();
        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details", UserEditorTests.c(
            UserEditorTests.opJson(TestUtils.eKeys[0], "$setOnce", TestUtils.eKeys[1]))));
    }
}
