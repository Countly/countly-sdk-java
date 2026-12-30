package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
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
     * The user properties of the configuration are sent at the end of init, as setProperties and save
     * send them. What the application changes in its map afterwards does not count.
     */
    @Test
    public void setUserProperties_areSentAtTheEndOfInit() {
        Map<String, Object> properties = new ConcurrentHashMap<>();
        properties.put("name", "Test");
        properties.put("plan", "gold");
        properties.put("seats", 5);
        Config config = TestUtils.getBaseConfig().enableFeatures(Config.Feature.UserProfiles).setUserProperties(properties);
        properties.put("name", "changed later");

        Countly.instance().init(config);

        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details", TestUtils.json(
            "name", "Test",
            "custom", TestUtils.map("plan", "gold", "seats", 5)
        )));
    }

    /**
     * Without the consent at init the user properties of the configuration are ignored. A consent given
     * later does not bring them back, as it can be the one of another user.
     */
    @Test
    public void setUserProperties_needTheConsentAtInit() {
        List<String> warnings = new ArrayList<>();
        Countly.instance().init(TestUtils.getBaseConfig().enableFeatures(Config.Feature.UserProfiles).setRequiresConsent(true)
            .setLogListener((message, level) -> {
                if (message.contains("ignoring the user properties of the configuration")) {
                    warnings.add(message);
                }
            }).setUserProperties(TestUtils.map("name", "Test")));
        Assert.assertEquals(1, warnings.size());

        Countly.onConsent(Config.Feature.UserProfiles);
        TestUtils.letTheClockCatchUp();
        Countly.instance().userProfile().setProperty("plan", "gold");
        Countly.instance().userProfile().save();

        List<String> details = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("user_details")) {
                details.add(request.get("user_details"));
            }
        }
        Assert.assertEquals(Collections.singletonList("{\"custom\":{\"plan\":\"gold\"}}"), details);
    }

    /**
     * What was changed but not saved before a device ID change without merge belongs to the old user, also when the
     * application sends the user properties itself. Nothing of it waits for the new user.
     */
    @Test
    public void deviceIdChange_withoutMerge_savesTheChangesOfTheOldUser() {
        for (Config config : new Config[] { TestUtils.getBaseConfig(), TestUtils.getBaseConfig().disableAutoSendUserProperties() }) {
            TestUtils.createCleanTestState();
            Countly.instance().init(config);
            String oldUser = Countly.instance().deviceId().getID();
            Countly.instance().userProfile().setProperty("color", "red");
            Countly.instance().userProfile().incrementBy("visits", 2);

            Countly.instance().deviceId().changeWithoutMerge("new_user");
            Countly.instance().userProfile().setProperty("size", 1);
            Countly.instance().userProfile().save();

            Assert.assertEquals(Arrays.asList(
                oldUser + " {color=red, visits={$inc=2}}", "new_user {size=1}"), customPropertiesByUser());
            Countly.instance().halt();
        }
    }

    /**
     * With merge both IDs are the same user, so what waits is sent under the new ID.
     */
    @Test
    public void deviceIdChange_withMerge_keepsTheChanges() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Countly.instance().userProfile().setProperty("color", "red");
        Countly.instance().deviceId().changeWithMerge("same_user");
        Countly.instance().userProfile().save();

        Assert.assertEquals(Collections.singletonList("same_user {color=red}"), customPropertiesByUser());
    }

    /**
     * @return the custom properties of every queued request with user details, each after its device ID
     */
    private static List<String> customPropertiesByUser() {
        return Arrays.stream(TestUtils.getCurrentRQ())
            .filter(request -> request.containsKey("user_details"))
            .map(request -> request.get("device_id") + " "
                + new TreeMap<>(new JSONObject(request.get("user_details")).getJSONObject("custom").toMap()))
            .collect(Collectors.toList());
    }

    /**
     * While consent is required, user properties need the "UserProfiles" consent. Changes made before it is given are
     * ignored, also once it is given, and nothing is sent for them, whichever other consent is given.
     */
    @Test
    public void changesWithoutTheConsent_areIgnored() {
        Countly.instance().init(TestUtils.getBaseConfig().enableFeatures(Config.Feature.UserProfiles, Config.Feature.Events, Config.Feature.Sessions).setRequiresConsent(true));
        Countly.instance().userProfile().setProperty("early", 1);
        Countly.instance().userProfile().increment("early_visits");
        Countly.instance().userProfile().save();

        Countly.onConsent(Config.Feature.Sessions, Config.Feature.Events);
        Countly.instance().userProfile().setProperty("still_early", 1);
        Countly.instance().events().recordEvent("consented");
        Countly.session().end();
        Assert.assertEquals(Collections.emptyList(), sentCustomProperties());

        Countly.onConsent(Config.Feature.UserProfiles);
        Countly.instance().userProfile().setProperty("late", 1);
        Countly.instance().userProfile().save();
        Assert.assertEquals(Collections.singletonList("{\"late\":1}"), sentCustomProperties());
    }

    /**
     * Without required consent the user properties work as before, also when the feature is not enabled.
     */
    @Test
    public void consentNotRequired_theFeatureNeedNotBeEnabled() {
        Countly.instance().init(new Config(TestUtils.SERVER_URL, TestUtils.SERVER_APP_KEY, TestUtils.getTestSDirectory()).setCustomDeviceId("user").enableFeatures(Config.Feature.Events));
        Countly.instance().userProfile().setProperty("plan", "gold");
        Countly.instance().userProfile().save();
        Assert.assertEquals(Collections.singletonList("{\"plan\":\"gold\"}"), sentCustomProperties());
    }

    /**
     * @return the custom properties of every queued request with user details
     */
    private static List<String> sentCustomProperties() {
        List<String> found = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("user_details")) {
                found.add(new JSONObject(request.get("user_details")).getJSONObject("custom").toString());
            }
        }
        return found;
    }

    /**
     * JSON has no NaN and no infinity. A change with such a number is ignored, an earlier one of the same property stays, and
     * the other changes are sent.
     */
    @Test
    public void numbersThatAreNotFinite_areIgnored() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Countly.instance().userProfile().setProperty("score", 5);
        Countly.instance().userProfile().setProperty("score", Double.NaN);
        Countly.instance().userProfile().setProperties(TestUtils.map("infinite", Float.POSITIVE_INFINITY, "plan", "gold"));
        Countly.instance().userProfile().setProperty("values", new Object[] { 1, Double.NaN });
        Countly.instance().userProfile().multiply("factor", Double.NaN);
        Countly.instance().userProfile().saveMax("top", Double.POSITIVE_INFINITY);
        Countly.instance().userProfile().saveMin("low", Double.NEGATIVE_INFINITY);
        Countly.instance().userProfile().push("list", Double.NaN);
        Countly.instance().userProfile().save();

        JSONObject details = new JSONObject(TestUtils.getCurrentRQ()[0].get("user_details"));
        Assert.assertEquals("{plan=gold, score=5, values=[1]}", new TreeMap<>(details.getJSONObject("custom").toMap()).toString());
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
     * "setProperty" with the picture
     * A web address should be sent as "picture", an empty one should remove the picture
     * and a text that is no web address should be ignored
     */
    @Test
    public void setProperty_pictureUrl() {
        Countly.instance().init(TestUtils.getBaseConfig());

        for (String picture : new String[] { "https://example.com/picture.jpg", "", "picture.jpg" }) {
            Countly.instance().userProfile().setProperty("picture", picture);
            Countly.instance().userProfile().save();
        }

        Map<String, String>[] requests = TestUtils.getCurrentRQ();
        Assert.assertEquals(2, requests.length);
        Assert.assertEquals("{\"picture\":\"https://example.com/picture.jpg\"}", requests[0].get("user_details"));
        Assert.assertEquals("{\"picture\":null}", requests[1].get("user_details"));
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
     * First calls' value should be the one in the request, as the server would keep it too
     */
    @Test
    public void setOnce() {
        Countly.instance().init(TestUtils.getBaseConfig());
        Countly.instance().userProfile().setOnce(TestUtils.eKeys[0], 56);
        Countly.instance().userProfile().setOnce(TestUtils.eKeys[0], TestUtils.eKeys[1]);
        Countly.instance().userProfile().save();
        UserEditorTests.validateUserDetailsRequestInRQ(TestUtils.map("user_details", UserEditorTests.c(
            UserEditorTests.opJson(TestUtils.eKeys[0], "$setOnce", 56))));
    }

    /**
     * The server cannot apply two different changes to one property in one request. So a different change of a property that
     * has one pending sends the pending ones first, and all changes arrive in the order of the calls.
     */
    @Test
    public void differentChangesOfOneProperty_arriveInTheirOrder() {
        Countly.instance().init(TestUtils.getBaseConfig().disableAutoSendUserProperties());
        Countly.instance().userProfile().setProperty("score", 1);
        Countly.instance().userProfile().increment("score");
        Countly.instance().userProfile().incrementBy("score", 2);
        Countly.instance().userProfile().setProperty("score", 5);
        Countly.instance().userProfile().push("list", "x");
        Countly.instance().userProfile().pull("list", "x");
        Countly.instance().userProfile().setProperty("other", true);
        Countly.instance().userProfile().save();

        String sent = Arrays.stream(TestUtils.getCurrentRQ())
            .map(request -> new TreeMap<>(new JSONObject(request.get("user_details")).getJSONObject("custom").toMap()).toString())
            .collect(Collectors.joining(", "));
        Assert.assertEquals("{score=1}, {score={$inc=3}}, {list={$push=x}, score=5}, {list={$pull=x}, other=true}", sent);
    }
}
