package ly.count.sdk.java.internal;

import java.io.File;
import java.lang.reflect.Field;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import ly.count.sdk.java.Config;

/**
 * Internal to Countly SDK configuration class. Can and should contain options hidden from outside.
 * Only members of {@link InternalConfig} can be changed, members of {@link Config} are non-modifiable.
 */
public class InternalConfig extends Config {

    /**
     * Whether to use default networking, meaning networking in the same process with SDK
     */
    private boolean defaultNetworking = true;

    /**
     * {@link DID} instances generated from Countly SDK (currently maximum 2: Countly device id + FCM).
     * Stored to be able to refresh them.
     */
    private final List<DID> dids = new ArrayList<>();
    //the last requests of a user are made after the ID changed
    private DID previousDeviceId = null;

    ImmediateRequestGenerator immediateRequestGenerator = null;
    public SDKCore sdk;
    public StorageProvider storageProvider;
    protected IdGenerator viewIdGenerator;
    protected IdGenerator eventIdGenerator;
    protected ViewIdProvider viewIdProvider;
    /**
     * The SDK behavior settings of the running SDK, registered by {@link ModuleConfiguration} when it
     * initializes. Read it through {@link #getConfigurationProvider()}.
     */
    volatile ConfigurationProvider configProvider;

    /**
     * Shouldn't be used!
     */
    public InternalConfig(String url, String appKey) throws IllegalArgumentException {
        super(url, appKey);
        throw new IllegalStateException("InternalConfig(url, appKey) should not be used");
    }

    public InternalConfig() throws IllegalArgumentException {
        super("http://count.ly", "not a key");
    }

    public InternalConfig(final Config config) throws IllegalArgumentException {
        super(config.getServerURL().toString(), config.getServerAppKey());
        setFrom(config);
    }

    public void setFrom(Config config) {
        List<Field> priva = Utils.reflectiveGetDeclaredFields(getClass(), false);
        List<Field> local = Utils.reflectiveGetDeclaredFields(getClass(), true);
        List<Field> remot = Utils.reflectiveGetDeclaredFields(config.getClass(), true);

        for (Field r : remot) {
            if (priva.contains(r)) {
                continue;
            }
            for (Field l : local) {
                if (r.getName().equals(l.getName())) {
                    try {
                        r.setAccessible(true);
                        if (l.isAccessible()) {
                            l.set(this, r.get(config));
                        } else {
                            l.setAccessible(true);
                            l.set(this, r.get(config));
                            l.setAccessible(false);
                        }
                    } catch (IllegalAccessException | IllegalArgumentException iae) {
                        if (configLog != null) {
                            configLog.e("[InternalConfig] Cannot access field " + r.getName() + " " + iae);
                        }
                    }
                }
            }
        }
    }

    protected String getSDKNameInternal() {
        return sdkName;
    }

    public static String getStoragePrefix() {
        return "config";
    }

    public static Long storageId() {
        return 0L;
    }

    public DID getDeviceId() {
        if (!dids.isEmpty()) {
            return dids.get(0);
        } else {
            return null;
        }
    }

    public DID setDeviceId(DID id) {
        if (id == null) {
            if (configLog != null) {
                configLog.e("DID cannot be null");
            }
        }
        DID old = getDeviceId();
        if (old != null) {
            dids.remove(old);
        }
        dids.add(id);
        previousDeviceId = old;
        return old;
    }

    /**
     * The type of a device ID as a request tells it to the server.
     *
     * @param deviceId the current device ID or the one before it
     * @return 0 when the app gave the ID, 1 when the SDK made it
     */
    int getDeviceIdTypeForServer(@Nullable String deviceId) {
        DID previous = previousDeviceId;
        DID did = previous != null && previous.id.equals(deviceId) ? previous : getDeviceId();
        return did != null && did.strategy == DID.STRATEGY_UUID ? 1 : 0;
    }

    public boolean removeDeviceId(DID did) {
        return this.dids.remove(did);
    }

    public boolean removeDeviceId(String id) {
        for (DID did : dids) {
            if (did.id.equals(id)) {
                return this.dids.remove(did);
            }
        }
        return false;
    }

    public int getFeatures1() {
        return features;
    }

    public Set<Integer> getModuleOverrides() {
        return moduleOverrides == null ? new HashSet<Integer>() : moduleOverrides.keySet();
    }

    public boolean isDefaultNetworking() {
        return defaultNetworking;
    }

    public void setDefaultNetworking(boolean defaultNetworking) {
        this.defaultNetworking = defaultNetworking;
    }

    /**
     * The SDK behavior settings in effect. While no {@link ModuleConfiguration} is registered on
     * this configuration, as for a module built on its own in a test, the settings come from this
     * configuration alone.
     *
     * @return the settings, never {@code null}
     */
    @Nonnull
    ConfigurationProvider getConfigurationProvider() {
        ConfigurationProvider provider = configProvider;
        if (provider != null) {
            return provider;
        }
        return ModuleConfiguration.developerDefaults(this);
    }

    /**
     * Whether the SDK is currently allowed to perform network requests, the {@code networking}
     * switch of the SDK behavior settings.
     *
     * @return {@code true} if networking is allowed
     */
    public boolean getNetworkingEnabled() {
        return getConfigurationProvider().getNetworkingEnabled();
    }

    public String getSdkBehaviorSettings() {
        return sdkBehaviorSettings;
    }

    public boolean isSdkBehaviorSettingsRequestsDisabled() {
        return sdkBehaviorSettingsRequestsDisabled;
    }

    /**
     * Whether the developer turned request compression on, see {@link Config#enableRequestCompression()}.
     *
     * @return {@code true} after {@link Config#enableRequestCompression()}
     */
    boolean isRequestCompressionEnabled() {
        return requestCompressionEnabled;
    }

    /**
     * Whether the SDK sends its health check, see {@link Config#disableHealthCheck()}.
     *
     * @return {@code true} unless the health check was disabled
     */
    boolean isHealthCheckEnabled() {
        return healthCheckEnabled;
    }

    /**
     * Whether the developer left the backoff mechanism on, the value the {@code bom} setting of the
     * SDK behavior settings starts from.
     *
     * @return {@code false} after {@link Config#disableBackoffMechanism()}
     */
    boolean isBackoffMechanismEnabled() {
        return backoffMechanismEnabled;
    }

    /**
     * Whether the developer enabled the temporary consent mode, see {@link Config#enableTempConsentMode()}.
     *
     * @return {@code true} after {@link Config#enableTempConsentMode()}
     */
    boolean isTempConsentModeEnabled() {
        return tempConsentModeEnabled;
    }

    /**
     * This feature is not yet implemented
     * If someday we decide to support temporary device ID mode
     *
     * @return false
     */
    public boolean isTemporaryIdEnabled() {
        return false;
    }

    //region remote config
    public boolean isRemoteConfigAutomaticDownloadTriggersEnabled() {
        return enableRemoteConfigAutomaticDownloadTriggers;
    }

    public boolean isRemoteConfigValueCachingEnabled() {
        return enableRemoteConfigValueCaching;
    }

    public boolean isAutoEnrollFlagEnabled() {
        return enableAutoEnrollFlag;
    }

    public List<RCDownloadCallback> getRemoteConfigGlobalCallbackList() {
        return remoteConfigGlobalCallbacks;
    }
    //endregion

    public Map<String, String> getMetricOverride() {
        return metricOverride;
    }

    public void setLogger(Log logger) {
        this.configLog = logger;
    }

    /**
     * Replaces the server URL every later request is sent to, in this configuration only.
     *
     * @param serverURL the new server URL
     */
    void setServerURL(@Nonnull URL serverURL) {
        this.serverURL = serverURL;
    }

    /**
     * Replaces the app key every later request carries, in this configuration only.
     *
     * @param serverAppKey the new app key
     */
    void setServerAppKey(@Nonnull String serverAppKey) {
        this.serverAppKey = serverAppKey;
    }

    File getSdkStorageRootDirectory() {
        return sdkStorageRootDirectory;
    }

    Log getLogger() {
        return configLog;
    }

    boolean isUnhandledCrashReportingEnabled() {
        return unhandledCrashReportingEnabled;
    }

    int getMaxBreadcrumbCount() {
        return maxBreadcrumbCount;
    }

    /**
     * The key length limit the developer set.
     *
     * @return the limit, {@link Integer#MAX_VALUE} when none is set
     */
    int getMaxKeyLength() {
        return maxKeyLength;
    }

    /**
     * The value size limit the developer set.
     *
     * @return the limit, {@link Integer#MAX_VALUE} when none is set
     */
    int getMaxValueSize() {
        return maxValueSize;
    }

    /**
     * The limit of the user's picture the developer set, which the SDK behavior settings do not change.
     *
     * @return the limit, {@link Integer#MAX_VALUE} when none is set
     */
    int getMaxValueSizePicture() {
        return maxValueSizePicture;
    }

    /**
     * The segmentation entry limit the developer set.
     *
     * @return the limit, {@link Integer#MAX_VALUE} when none is set
     */
    int getMaxSegmentationValues() {
        return maxSegmentationValues;
    }

    /**
     * The limit of the stack trace lines per thread the developer set.
     *
     * @return the limit, {@link Integer#MAX_VALUE} when none is set
     */
    int getMaxStackTraceLinesPerThread() {
        return maxStackTraceLinesPerThread;
    }

    /**
     * The stack trace line length limit the developer set.
     *
     * @return the limit, {@link Integer#MAX_VALUE} when none is set
     */
    int getMaxStackTraceLineLength() {
        return maxStackTraceLineLength;
    }

    /**
     * The request drop age the developer set.
     *
     * @return the age in hours, {@code 0} to keep every request
     */
    int getRequestDropAgeHours() {
        return requestDropAgeHours;
    }

    /**
     * The user properties to send at the end of init.
     *
     * @return the properties, {@code null} for none
     */
    @Nullable
    Map<String, Object> getUserProperties() {
        return userProperties;
    }

    String[] getLocationParams() {
        return new String[] { country, city, location, ip };
    }

    boolean isLocationDisabled() {
        return !locationEnabled;
    }

    boolean isAutoSendUserProperties() {
        return autoSendUserProperties;
    }
}
