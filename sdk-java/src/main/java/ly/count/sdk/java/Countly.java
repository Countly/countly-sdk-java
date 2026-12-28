package ly.count.sdk.java;

import java.io.File;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Consumer;
import ly.count.sdk.java.internal.Device;
import ly.count.sdk.java.internal.DeviceIdType;
import ly.count.sdk.java.internal.InternalConfig;
import ly.count.sdk.java.internal.Log;
import ly.count.sdk.java.internal.ModuleBackendMode;
import ly.count.sdk.java.internal.ModuleContent;
import ly.count.sdk.java.internal.ModuleCrashes;
import ly.count.sdk.java.internal.ModuleDeviceIdCore;
import ly.count.sdk.java.internal.ModuleEvents;
import ly.count.sdk.java.internal.ModuleFeedback;
import ly.count.sdk.java.internal.ModuleLocation;
import ly.count.sdk.java.internal.ModuleRemoteConfig;
import ly.count.sdk.java.internal.ModuleUserProfile;
import ly.count.sdk.java.internal.ModuleViews;
import ly.count.sdk.java.internal.SDKCore;
import ly.count.sdk.java.internal.ai.ModuleAi;

/**
 * Main Countly SDK API class.
 * <ul>
 *     <li>Initialize Countly SDK using {@code #init(Application, Config)}.</li>
 *     <li>Stop Countly SDK with {@link #stop(boolean)} if needed.</li>
 * </ul>
 */

public class Countly implements Usage {

    /**
     * A class responsible for storage of device information sent to Countly server.
     * Call respective setters (i.e. {@link Device#setAppVersion(String)} prior to
     * initializing the SDK to make sure data is reported.
     */
    public static final Device device = Device.dev;

    private static final Countly cly = SingletonHolder.INSTANCE;
    protected SDKCore sdk;
    protected Log L;

    private static class SingletonHolder {
        private static final Countly INSTANCE = new Countly();

        private static boolean isNull() {
            return INSTANCE.sdk == null;
        }

        /**
         * Lets the next init start, unless one started already after another thread stopped the same instance.
         *
         * @param stopped the core that was stopped
         */
        private static void empty(SDKCore stopped) {
            if (INSTANCE.sdk == stopped) {
                INSTANCE.L = null;
                INSTANCE.sdk = null;
            }
        }
    }

    protected Countly(SDKCore sdk, final Log logger) {
        L = logger;
        this.sdk = sdk;
    }

    public Countly() {
        super();
    }

    /**
     * Initialize Countly.
     * To be called only once on application start.
     *
     * @param config configuration object
     */
    public void init(final Config config) {
        if (config == null) {
            System.out.println("[ERROR][Countly] Config cannot be null");
            return;
        }

        // Read only after the null check: doing it first made the check unreachable.
        File directory = config.sdkStorageRootDirectory;

        InternalConfig internalConfig;

        if (config instanceof InternalConfig) {
            internalConfig = (InternalConfig) config;
        } else {
            internalConfig = new InternalConfig(config);
        }

        Log L = new Log(internalConfig.loggingLevel, internalConfig.logListener);

        if (directory == null) {
            L.e("[Countly] File cannot be null");
            return;
        }

        if (!directory.isDirectory()) {
            L.e("[Countly] File must be a directory");
            return;
        }
        if (!directory.exists()) {
            L.e("[Countly] File must exist");
            return;
        }

        if (isInitialized()) {
            Log running = cly.L != null ? cly.L : L;
            running.w("[Countly] Countly shouldn't be initialized twice. Please either use Countly.isInitialized() to check status or call Countly.stop() before second Countly.init(). Calling 'init' the second time will now do nothing");
            running.recordLogCode("w110");
            return;
        }
        internalConfig.setLogger(L);

        for (String ignoredValue : config.ignoredValues) {
            L.w(ignoredValue);
            L.recordLogCode("w121");
        }

        if (internalConfig.enableBackendMode) {
            internalConfig.sdkName = "java-native-backend";
        }

        if (internalConfig.requestQueueMaxSize < 1) {
            L.w("[Countly] init: Request queue max size can not be less than 1.");
            L.recordLogCode("w121");
            internalConfig.requestQueueMaxSize = 1;
        }

        device.setLog(L);
        device.setMetricOverride(internalConfig.getMetricOverride());
        if (internalConfig.getApplicationVersion() != null) {
            device.setAppVersion(internalConfig.getApplicationVersion());
        }

        SDKCore sdk = new SDKCore();
        sdk.init(internalConfig);

        this.sdk = sdk;
        this.L = L;
    }

    /**
     * Initialize Countly.
     * To be called only once on application start.
     *
     * @param sdkStorageRootDirectory storage location for Countly
     * @param config configuration object
     * @deprecated use {@link #init(Config)} instead via instance() call
     */
    public static void init(final File sdkStorageRootDirectory, final Config config) {
        if (config == null) {
            System.out.println("[ERROR][Countly] Config cannot be null");
            return;
        }
        config.sdkStorageRootDirectory = sdkStorageRootDirectory;
        SingletonHolder.INSTANCE.init(config);
    }

    /**
     * Stop Countly SDK. Stops all tasks and releases resources.
     * Waits for some tasks to complete, might block for some time.
     * Also clears all the data if called with {@code clearData = true}.
     *
     * @param clearData whether to clear all Countly data or not
     * @deprecated use {@link #halt()} instead via instance() call to clear data
     * or {@link #stop()} to keep data
     */
    public static void stop(boolean clearData) {
        SDKCore running = cly.sdk;
        Log logger = cly.L;
        if (running != null) {
            if (logger != null) {
                logger.i("[Countly] Stopping SDK");
            }
            try {
                running.stop(clearData);
            } finally {
                SingletonHolder.empty(running);
            }
        }
        //todo fix in the future
        //if(cly.L != null) {
        //    cly.L.e("[Countly] Countly isn't initialized to stop it");
        //}
    }

    /**
     * Stop Countly SDK. Stops all tasks. Model calls that an AI adapter observes and that are still open are recorded as
     * incomplete.
     * In backend mode it first sends what is queued, for at most one request timeout. The queues of backend mode are
     * only in memory, so call it before the process ends: what is not sent by then is lost.
     */
    public void stop() {
        stop(false);
    }

    /**
     * Stop Countly SDK. Stops all tasks and releases resources.
     */
    public void halt() {
        stop(true);
    }

    /**
     * Returns whether Countly SDK has been already initialized or not.
     *
     * @return true if already initialized
     */
    public static boolean isInitialized() {
        return !SingletonHolder.isNull();
    }

    /**
     * Returns whether Countly SDK has been given consent to record data for a particular {@link Config.Feature} or not.
     *
     * @return true if consent has been given
     */
    public static boolean isTracking(Config.Feature feature) {
        return isInitialized() && ((Countly) cly).sdk.isTracking(feature.getIndex());
    }

    /**
     * Returns active {@link Session} if any or creates new {@link Session} instance.
     *
     * NOTE: {@link Session} instances can expire, for example when {@link Config.DID} changes.
     * {@link Session} also holds application context.
     * So either do not store {@link Session} instances in any static variables and use this method every time you need it,
     * or check {@link Session#isActive()} before using it.
     *
     * @return active {@link Session} instance
     */
    public static Session session() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");

            return null;
        }
        return cly.sdk.session(null);
    }

    /**
     * Returns Backend Mode interface to use backend mode feature.
     *
     * @return {@link ModuleBackendMode.BackendMode} instance
     * @deprecated use {@link #backendM()} instead via instance() call
     */
    public static ModuleBackendMode.BackendMode backendMode() {
        return Countly.instance().backendM();
    }

    /**
     * Returns Backend Mode interface to use backend mode feature.
     *
     * @return {@link ModuleBackendMode.BackendMode} instance
     */
    public ModuleBackendMode.BackendMode backendM() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return null;
        } else {
            ModuleBackendMode mbm = cly.sdk.module(ModuleBackendMode.class);
            if (cly.sdk.config.enableBackendMode && mbm != null) {
                return mbm.new BackendMode();
            }
            //if it is null, feature was not enabled, return mock
            if (cly.L != null) {
                cly.L.w("[Countly] BackendMode was not enabled, returning dummy module");
            }
            ModuleBackendMode emptyMbm = new ModuleBackendMode();
            emptyMbm.disableModule();
            return emptyMbm.new BackendMode();
        }
    }

    /**
     * Alternative to {@link #session()} method for accessing Countly SDK API.
     *
     * @return {@link Usage} instance
     */
    public static Usage api() {
        return instance();
    }

    /**
     * Alternative to {@link #api()} & {@link #session()} method for accessing Countly Shared Instance.
     *
     * @return {@link Countly} instance
     */
    public static Countly instance() {
        return SingletonHolder.INSTANCE;
    }

    @Override
    public Usage login(String id) {
        if (L != null) {
            L.d("[Countly] login");
        }
        sdk.login(id);
        return this;
    }

    @Override
    public Usage logout() {
        if (L != null) {
            L.d("[Countly] logout");
        }
        sdk.logout();
        return this;
    }

    /**
     * Get current device id.
     *
     * @return device id string
     * @deprecated use "getID()" via deviceId() call
     */
    @Override
    public String getDeviceId() {
        return deviceId().getID();
    }

    /*
     * Get device ID type.
     *
     * @return see {@link DeviceIdType}
     */
    public DeviceIdType getDeviceIdType() {
        return DeviceIdType.fromInt(sdk.config.getDeviceId().strategy, L);
    }

    /**
     * Change device id with merging
     *
     * @param id new user / device id string, cannot be empty
     * @return {@link Usage} instance
     * @deprecated use "changeWithMerge(String)" via deviceId() call
     */
    @Override
    public Usage changeDeviceIdWithMerge(String id) {
        if (L != null) {
            L.d("[Countly] changeDeviceIdWithoutMerge: id = " + id);
        }
        deviceId().changeWithMerge(id);
        return this;
    }

    /**
     * Change device id without merging
     *
     * @param id new user / device id string, cannot be empty
     * @return {@link Usage} instance
     * @deprecated use "changeWithoutMerge(String)" via deviceId() call
     */
    @Override
    public Usage changeDeviceIdWithoutMerge(String id) {
        if (L != null) {
            L.d("[Countly] changeDeviceIdWithoutMerge: id = " + id);
        }
        deviceId().changeWithoutMerge(id);
        return this;
    }

    /**
     * Consent function which enables corresponding features of SDK with respect to GDPR.
     * Activates corresponding SDK features.
     * Works only when {@link Config#setRequiresConsent(boolean)} is {@code true}.
     *
     * @param features features to turn on
     */
    public static void onConsent(Config.Feature... features) {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
        } else {
            if (cly.L != null) {
                cly.L.i("[Countly] onConsent: features = " + Arrays.toString(features));
            }
            cly.sdk.onConsent(consentFeatureIndexes("onConsent", features));
        }
    }

    /**
     * The feature bits a consent call names. A call that names no feature, or a {@code null}
     * feature, is reported as log code w402; such a name is ignored.
     *
     * @param call the consent call, for the log
     * @param features the features the call names
     * @return the bits of the named features
     */
    private static int consentFeatureIndexes(String call, Config.Feature... features) {
        int ftrs = 0;
        if (features == null || features.length == 0) {
            if (cly.L != null) {
                cly.L.w("[Countly] " + call + ", no feature is given, the call does nothing");
                cly.L.recordLogCode("w402");
            }
            return ftrs;
        }

        for (Config.Feature f : features) {
            if (f == null) {
                if (cly.L != null) {
                    cly.L.w("[Countly] " + call + ", a 'null' feature is given, it is ignored");
                    cly.L.recordLogCode("w402");
                }
                continue;
            }
            ftrs = ftrs | f.getIndex();
        }
        return ftrs;
    }

    /**
     * Consent function which disables corresponding features of SDK with respect to GDPR.
     * Gracefully deactivates corresponding SDK features. Closes session if needed.
     * Works only when {@link Config#setRequiresConsent(boolean)} is {@code true}.
     *
     * @param features features to turn offf
     */
    public static void onConsentRemoval(Config.Feature... features) {
        if (cly.L != null) {
            cly.L.i("[Countly] onConsentRemoval: features = " + Arrays.toString(features));
        }
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
        } else {
            cly.sdk.onConsentRemoval(cly.sdk.config, consentFeatureIndexes("onConsentRemoval", features));
        }
    }

    /**
     * Consent function which enables every feature of the SDK that the configuration enabled, as
     * {@link #onConsent(Config.Feature...)} with all of them does. With
     * {@link Config#enableTempConsentMode()} it stores and sends what was recorded until now.
     * Works only when {@link Config#setRequiresConsent(boolean)} is {@code true}.
     */
    public static void giveAllConsents() {
        callIfInitialized("giveAllConsents", sdk -> sdk.onConsent(sdk.config().getFeatures1()));
    }

    /**
     * Consent function which disables every feature of the SDK, as
     * {@link #onConsentRemoval(Config.Feature...)} with all of them does. With
     * {@link Config#enableTempConsentMode()} it deletes what was recorded before the user decided.
     * Works only when {@link Config#setRequiresConsent(boolean)} is {@code true}.
     */
    public static void removeAllConsents() {
        callIfInitialized("removeAllConsents", sdk -> sdk.onConsentRemoval(sdk.config(), consentFeatureIndexes("removeAllConsents", Config.Feature.values())));
    }

    /**
     * Changes the server URL while the SDK runs. Every later request goes to the new URL, queued
     * ones included; a request being sent finishes at the old one. The app key, salt and custom
     * request headers stay. Then the SDK requests its behavior settings from the new server, and
     * remote config when it downloads automatically. Kept in memory only: the next initialization
     * uses the URL of the configuration again. An invalid URL is ignored with an error log.
     *
     * @param serverUrl an absolute http or https URL with a host, https only while certificate or
     * public key pins are set; trailing "/" characters are removed
     */
    public void changeServerUrl(String serverUrl) {
        callIfInitialized("changeServerUrl, serverUrl:[" + serverUrl + "]", sdk -> sdk.changeServerUrl(serverUrl));
    }

    /**
     * Changes the app key while the SDK runs, so the SDK reports to another app. First, under the
     * old key, the running views are stopped, the queued events and pending user profile changes
     * are stored as requests, and a running session is ended, then begun again under the new key.
     * Queued requests keep their key: see {@link #replaceAllAppKeysInQueueWithCurrentAppKey()} and
     * {@link #removeDifferentAppKeysFromQueue()}. Then the SDK requests the behavior settings of
     * the new app, and its remote config when remote config downloads automatically; the remote
     * config values of the old app are cleared, or marked as cached with value caching. Kept in
     * memory only: the next initialization uses the key of the configuration again. An invalid key
     * is ignored with an error log. The key in use is ignored, and so is any call in backend mode.
     *
     * @param appKey the new app key, neither empty nor "YOUR_APP_KEY"
     */
    public void changeAppKey(String appKey) {
        callIfInitialized("changeAppKey, appKey:[" + appKey + "]", sdk -> sdk.changeAppKey(appKey));
    }

    /**
     * Clears the request queue and the event queue: all pending data is discarded. Started timed
     * events, running views, pending user profile changes and the health check counters are kept,
     * and a request that is being sent is not stopped. Ignored in backend mode.
     */
    public void flushQueues() {
        callIfInitialized("flushQueues", SDKCore::flushQueues);
    }

    /**
     * Replaces the app key of every queued request with the current app key, so requests queued
     * under another key are sent to the current app. Ignored in backend mode.
     */
    public void replaceAllAppKeysInQueueWithCurrentAppKey() {
        callIfInitialized("replaceAllAppKeysInQueueWithCurrentAppKey", SDKCore::replaceAllAppKeysInQueueWithCurrentAppKey);
    }

    /**
     * Removes every queued request whose app key differs from the current app key, so it is never
     * sent. Ignored in backend mode.
     */
    public void removeDifferentAppKeysFromQueue() {
        callIfInitialized("removeDifferentAppKeysFromQueue", SDKCore::removeDifferentAppKeysFromQueue);
    }

    /**
     * Packs the queued events into a request and starts sending the request queue right away,
     * without waiting for the next timer tick. During a backoff pause, or while the SDK behavior
     * settings turn networking off, sending waits as usual.
     */
    public void attemptToSendStoredRequests() {
        callIfInitialized("attemptToSendStoredRequests", SDKCore::attemptToSendStoredRequests);
    }

    /**
     * Sends the device metrics without a session, see {@link #recordMetrics(Map)}.
     */
    public void recordMetrics() {
        recordMetrics(null);
    }

    /**
     * Sends the device metrics without a session, for example after an update of the application, so
     * the user profile and the metric reports get the new values. While consent is required, it needs
     * the consent of the {@link Config.Feature#Sessions} feature. Ignored in backend mode.
     *
     * @param metricOverride metrics that win over the ones of the device and of
     *     {@link Config#setMetricOverride(Map)} in this call only, {@code null} for none; an entry with
     *     an empty key or value is ignored
     */
    public void recordMetrics(Map<String, String> metricOverride) {
        callIfInitialized("recordMetrics, overridden metrics:" + (metricOverride == null ? "[]" : metricOverride.keySet()), sdk -> sdk.recordMetrics(metricOverride));
    }

    /**
     * Logs a call at info level and runs it on the SDK, or only records log code w101 before init.
     *
     * @param logLine the call and its arguments, as logged
     * @param call the call on the SDK
     */
    private static void callIfInitialized(String logLine, Consumer<SDKCore> call) {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return;
        }
        if (cly.L != null) {
            cly.L.i("[Countly] " + logLine);
        }
        call.accept(cly.sdk);
    }

    /**
     * <code>Feedback</code> interface to use feedback widgets nps,rating and forms.
     * And do manual reporting of feedbacks.
     *
     * @return {@link ModuleFeedback.Feedback} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     */
    public ModuleFeedback.Feedback feedback() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantFeedback;
        }
        return sdk.feedback();
    }

    /**
     * <code>Content</code> interface to enter, leave and refresh content zones, and to preview a
     * content block. A {@link ly.count.sdk.java.internal.ContentDisplay} has to be registered
     * before a content zone can be entered; the "ly.count.sdk:java-ui" artifact ships a JavaFX one.
     *
     * @return {@link ModuleContent.Content} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public ModuleContent.Content content() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantContent;
        }
        return sdk.content();
    }

    /**
     * <code>Ai</code> interface to record model calls, tool calls and ratings of answers for AI Analytics. The events
     * need the events consent, in backend mode the app checks the consent of its users. Options are on {@link Config#ai}.
     *
     * @return {@link ModuleAi.Ai} instance, never {@code null}: before init, one that ignores calls
     */
    public ModuleAi.Ai ai() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantAi;
        }
        return sdk.ai();
    }

    /**
     * <code>RemoteConfig</code> interface to use remote config feature.
     *
     * @return {@link ModuleRemoteConfig.RemoteConfig} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     */
    public ModuleRemoteConfig.RemoteConfig remoteConfig() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantRemoteConfig;
        }
        return sdk.remoteConfig();
    }

    /**
     * <code>DeviceId</code> interface to use device id functionalities.
     *
     * @return {@link ModuleDeviceIdCore.DeviceId} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     */
    public ModuleDeviceIdCore.DeviceId deviceId() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantDeviceId;
        }
        return sdk.deviceId();
    }

    /**
     * Record event with provided key.
     *
     * @param key key for this event, cannot be null or empty
     * @return Builder object for this event
     * @deprecated use {@link #events()} instead via instance() call
     */
    @Override
    public Event event(String key) {
        L.d("[Countly] event: key = " + key);
        return ((Session) sdk.session(null)).event(key);
    }

    /**
     * Event module calls
     *
     * @return {@link ModuleEvents.Events} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     */
    public ModuleEvents.Events events() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantEvents;
        }
        return sdk.events();
    }

    /**
     * Crash module calls
     *
     * @return {@link ModuleCrashes.Crashes} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     */
    public ModuleCrashes.Crashes crashes() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantCrashes;
        }
        return sdk.crashes();
    }

    /**
     * <code>Views</code> interface to use views feature.
     *
     * @return {@link ModuleViews.Views} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     */
    public ModuleViews.Views views() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantViews;
        }
        return sdk.views();
    }

    /**
     * Get existing or create new timed event object, don't record it.
     *
     * @param key key for this event, cannot be null or empty
     * @return timed Event instance.
     * @deprecated use {@link ModuleEvents.Events#startEvent(String)}} instead via <code>instance().events()</code> call
     */
    @Override
    public Event timedEvent(String key) {
        L.d("[Countly] timedEvent: key = " + key);
        return ((Session) sdk.session(null)).timedEvent(key);
    }

    /**
     * <code>UserProfile</code> interface to use user profile feature.
     *
     * @return {@link ModuleUserProfile.UserProfile} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     */
    public ModuleUserProfile.UserProfile userProfile() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantUserProfile;
        }
        return sdk.userProfile();
    }

    /**
     * <code>Location</code> interface to use location feature.
     *
     * @return {@link ModuleLocation.Location} instance, never {@code null}: before init, or while the feature does not
     * run, as its consent is not given or it is not enabled, one that ignores calls until it runs
     */
    public ModuleLocation.Location location() {
        if (!isInitialized()) {
            Log.recordLogCodeWhileNotInitialized("w101");
            return SDKCore.dormantLocation;
        }

        return sdk.location();
    }

    /**
     * Get current User Profile object.
     *
     * @return current User Profile instance
     * @see User#edit() to get {@link UserEditor} object
     * @see UserEditor#commit() to submit changes to the server
     */
    @Override
    public User user() {
        L.d("[Countly] user");
        return ((Session) sdk.session(null)).user();
    }

    @Override
    public Usage addParam(String key, Object value) {
        L.d("[Countly] addParam: key = " + key);
        return ((Session) sdk.session(null)).addParam(key, value);
    }

    @Override
    public Usage addCrashReport(Throwable t, boolean fatal) {
        L.d("[Countly] addCrashReport: fatal = " + fatal);
        return ((Session) sdk.session(null)).addCrashReport(t, fatal);
    }

    @Override
    public Usage addCrashReport(Throwable t, boolean fatal, String name, Map<String, String> segments, String... logs) {
        L.d("[Countly] addCrashReport: fatal = " + fatal);
        return ((Session) sdk.session(null)).addCrashReport(t, fatal, name, segments, logs);
    }

    @Override
    public Usage addLocation(double latitude, double longitude) {
        L.d("[Countly] addLocation");
        return ((Session) sdk.session(null)).addLocation(latitude, longitude);
    }

    /**
     * {@inheritDoc}
     *
     * @deprecated use {@link ModuleViews.Views#startView(String)} instead via {@link Countly#views()} instance() call
     */
    @Override
    public View view(String name, boolean start) {
        L.d("[Countly] view: start = " + start);
        return ((Session) sdk.session(null)).view(name, start);
    }

    /**
     * {@inheritDoc}
     *
     * @deprecated use {@link ModuleViews.Views#startView(String)} instead via {@link Countly#views()} instance() call
     */
    @Override
    public View view(String name) {
        L.d("[Countly] view");
        return ((Session) sdk.session(null)).view(name);
    }
}
