package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Centralized place for all requests construction & handling.
 */

public class ModuleRequests extends ModuleBase {

    //how long queueing a log batch waits for the storage, which never answers once it is shut down
    static final long SDK_LOGS_STORE_TIMEOUT_MS = 10_000L;

    private static Params metrics;

    public interface ParamsInjector {
        void call(Params params);
    }

    @Override
    public void initFinished(final InternalConfig config) {
        ModuleRequests.metrics = Device.dev.buildMetrics();
    }

    private static Request sessionRequest(InternalConfig config, SessionImpl session, String type, Long value) {
        Request request = Request.build().madeFrom(session);

        if (session != null && session.hasConsent(CoreFeature.Sessions)) {
            if (value != null && value > 0) {
                request.params.add(type, value);
            }

            request.params.add("session_id", session.id);

            if ("begin_session".equals(type)) {
                request.params.add(metrics);
            }
        }

        if (session != null) {
            synchronized (session.storageId()) {
                if (session.events.size() > 0 && session.hasConsent(CoreFeature.Events)) {
                    request.params.arr("events").put(session.events).add();
                    session.events.clear();
                } else {
                    session.events.clear();
                }

                if (session.params.length() > 0) {
                    request.params.add(session.params);
                    session.params.clear();
                }
            }
        }

        if (config.getDeviceId() != null) {
            request.params.add(Params.PARAM_DEVICE_ID, config.getDeviceId().id);
        }

        return request;
    }

    public static Future<Boolean> sessionBegin(InternalConfig config, SessionImpl session) {
        Request request = sessionRequest(config, session, "begin_session", 1L);
        return request.isEmpty() ? null : pushAsync(config, request, false, stored -> notifyContentTrigger(config, stored, ContentTriggers.Trigger.of(ContentTriggers.KEY_SESSION)));
    }

    /**
     * Tells the content module about something recorded that can be a content trigger, once its
     * request is stored, so a round it starts sends that request before it asks for content.
     *
     * @param config configuration of the running SDK
     * @param stored whether the request was stored
     * @param trigger what was recorded
     */
    static void notifyContentTrigger(@Nonnull InternalConfig config, @Nullable Boolean stored, @Nonnull ContentTriggers.Trigger trigger) {
        if (!Boolean.TRUE.equals(stored) || config.sdk == null) {
            return;
        }
        ModuleContent content = config.sdk.module(ModuleContent.class);
        if (content != null) {
            content.onContentTrigger(trigger);
        }
    }

    public static Future<Boolean> sessionUpdate(InternalConfig config, SessionImpl session, Long seconds) {
        Request request = sessionRequest(config, session, "session_duration", seconds);
        return request.isEmpty() ? null : pushAsync(config, request);
    }

    public static Future<Boolean> sessionEnd(InternalConfig config, SessionImpl session, Long seconds, String did, Tasks.Callback<Boolean> callback) {
        Request request = sessionRequest(config, session, "end_session", 1L);

        if (did != null && Utils.isNotEqual(did, request.params.get(Params.PARAM_DEVICE_ID))) {
            request.params.remove(Params.PARAM_DEVICE_ID);
            request.params.add(Params.PARAM_DEVICE_ID, did);
        }

        if (seconds != null && seconds > 0 && SDKCore.enabled(CoreFeature.Sessions)) {
            request.params.add("session_duration", seconds);
        }

        if (request.isEmpty()) {
            if (callback != null) {
                try {
                    callback.call(false);
                } catch (Throwable t) {
                    config.getLogger().e("Shouldn't happen " + t);
                }
            }
            return null;
        } else {
            return pushAsync(config, request, false, callback);
        }
    }

    public static Future<Boolean> location(InternalConfig config, double latitude, double longitude) {
        if (!SDKCore.enabled(CoreFeature.Location)) {
            return null;
        }

        if (!config.getConfigurationProvider().getLocationTrackingEnabled()) {
            config.getLogger().d("[ModuleRequests] location, location tracking is disabled by the SDK behavior settings, the location is not sent");
            return null;
        }

        Request request = sessionRequest(config, null, null, null);
        request.params.add("location", latitude + "," + longitude);
        return pushAsync(config, request);
    }

    public static Future<Boolean> changeId(InternalConfig config, String oldId) {
        // TODO
        return null;
    }

    public static Request nonSessionRequest(InternalConfig config) {
        return sessionRequest(config, null, null, null);
    }

    /**
     * Queues a request with the metrics the device has now, apart from any session.
     *
     * @param config configuration of the running SDK
     * @param metricOverride metrics that win over the others, {@code null} for none
     */
    static void recordMetrics(@Nonnull InternalConfig config, @Nullable Map<String, String> metricOverride) {
        Request request = nonSessionRequest(config);
        request.params.add(Device.dev.buildMetrics(metricOverride));
        pushAsync(config, request);
    }

    public static void injectParams(InternalConfig config, ParamsInjector injector) {
        SessionImpl session = SDKCore.instance.getSession();
        if (session == null) {
            Request request = nonSessionRequest(config);
            injector.call(request.params);
            pushAsync(config, request);
        } else {
            injector.call(session.params);
        }
    }

    static void addRequiredTimeParametersToParams(Params params) {
        TimeUtils.Instant instant = TimeUtils.getCurrentInstantUnique();
        params.add("timestamp", instant.timestamp)
            .add("tz", instant.tz)
            .add("hour", instant.hour)
            .add("dow", instant.dow);
    }

    static void addRequiredParametersToParams(InternalConfig config, Params params) {
        Map<String, String> map = params.map();
        if (map.isEmpty() || (map.size() == 1 && map.containsKey(Params.PARAM_DEVICE_ID))) {
            //if nothing was in the request, no need to add these mandatory fields
            return;
        }

        //check if it has the device ID
        if (!params.has(Params.PARAM_DEVICE_ID)) {
            if (config.getDeviceId() == null) {
                //no ID possible, no reason to send a request that is not tied to a user, return null
                return;
            } else {
                //ID possible, add it to the request
                params.add(Params.PARAM_DEVICE_ID, config.getDeviceId().id);
            }
        }

        //add app key if needed
        if (!params.has("app_key")) {
            params.add("app_key", config.getServerAppKey());
        }

        //add other missing fields
        if (!params.has("sdk_name")) {
            params.add("sdk_name", config.getSdkName())
                .add("sdk_version", config.getSdkVersion());
        }

        addDeviceIdType(config, params);

        String appVersion = Device.dev.getAppVersionForServer(config.getApplicationVersion());
        if (!Utils.isEmptyOrNull(appVersion)) {
            params.add("av", appVersion);
        }
    }

    /**
     * Adds the type of the device ID the request is for. A request of backend mode is for a device of its own and gets
     * the type there.
     */
    private static void addDeviceIdType(InternalConfig config, Params params) {
        if (!config.isBackendModeEnabled() && !params.has("t")) {
            params.add("t", config.getDeviceIdTypeForServer(params.get(Params.PARAM_DEVICE_ID)));
        }
    }

    public static Params prepareRequiredParams(InternalConfig config) {
        Params params = new Params();

        addRequiredTimeParametersToParams(params);
        addRequiredParametersToParams(config, params);

        return params;
    }

    public static String prepareRequiredParamsAsString(InternalConfig config, Object... paramsObj) {
        return prepareRequiredParams(config).add(paramsObj).toString();
    }

    /**
     * Common store-request logic: store & send a ping to the service.
     *
     * @param config InternalConfig to run in
     * @param request Request to store
     * @return {@link Future} which resolves to {@code} true if stored successfully, false otherwise
     */
    public static Future<Boolean> pushAsync(InternalConfig config, Request request) {
        return pushAsync(config, request, false, null);
    }

    /**
     * Common store-request logic: store & send a ping to the service. While the SDK behavior
     * settings set the request queue size, storing a request drops the oldest ones the queue holds
     * over that size. While the request carries a batch of gathered log lines, the storage thread is
     * marked as doing their transport work until the callback returned, so nothing logged about
     * queueing the batch is gathered.
     *
     * @param config InternalConfig to run in
     * @param request Request to store
     * @param noControl do not check empty validity of the request
     * @param callback Callback (nullable) to call when storing is done, called in {@link Storage} {@link Thread},
     * or on the calling thread with {@code false} when the request is not stored
     * @return {@link Future} which resolves to {@code} true if stored successfully, false otherwise
     */
    public static Future<Boolean> pushAsync(final InternalConfig config, final Request request, final boolean noControl, final Tasks.Callback<Boolean> callback) {
        config.getLogger().d("New request " + request.storageId() + ": " + request);

        if (!config.getConfigurationProvider().getTrackingEnabled()) {
            config.getLogger().w("[ModuleRequests] pushAsync, tracking disabled by SDK behavior settings; dropping request");
            config.getLogger().recordLogCode("w505");
            if (callback != null) {
                try {
                    callback.call(false);
                } catch (Exception e) {
                    config.getLogger().e("[ModuleRequests] Exception in a callback " + e);
                }
            }
            return null;
        }

        if (!noControl && request.isEmpty()) {
            if (callback != null) {
                try {
                    callback.call(false);
                } catch (Exception e) {
                    config.getLogger().e("[ModuleRequests] Exception in a callback " + e);
                }
            }
            return null;
        }

        addRequiredTimeParametersToParams(request.params);
        addRequiredParametersToParams(config, request.params);

        final boolean uploadsGatheredLogs = request.params.has(Log.keySdkLogs);
        return Storage.pushAsync(config, request, param -> {
            Log logger = config.getLogger();
            boolean markedBefore = logger.isOwnTransportWork();
            logger.setOwnTransportWork(markedBefore || uploadsGatheredLogs);
            try {
                if (Boolean.TRUE.equals(param)) {
                    dropOldestRequestsOverQueueLimit(config);
                }
                SDKCore.instance.onRequest(config, request);
                if (callback != null) {
                    callback.call(param);
                }
            } finally {
                logger.setOwnTransportWork(markedBefore);
            }
        });
    }

    /**
     * Stores a request as it is, without the checks of {@link #pushAsync(InternalConfig, Request, boolean, Tasks.Callback)},
     * then drops the oldest requests the queue holds over the request queue size of the SDK behavior
     * settings. Waits until both are done.
     *
     * @param config configuration of the running SDK
     * @param request the request, with every parameter it is sent with
     * @return whether the request was stored
     */
    static boolean pushWithinQueueLimit(@Nonnull final InternalConfig config, @Nonnull final Request request) {
        try {
            return Boolean.TRUE.equals(Storage.pushAsync(config, request, stored -> {
                if (Boolean.TRUE.equals(stored)) {
                    dropOldestRequestsOverQueueLimit(config);
                }
            }).get());
        } catch (InterruptedException | ExecutionException e) {
            config.getLogger().e("[ModuleRequests] pushWithinQueueLimit, failed to store request " + request.storageId() + ", [" + e + "]");
            return false;
        }
    }

    /**
     * Queues one batch of gathered SDK log lines as a request of its own, the batch as its
     * {@code sdk_logs} parameter next to the required ones, through the checks of
     * {@link #pushAsync(InternalConfig, Request)}, and waits until it is stored. When the wait times
     * out or is interrupted, the store is cancelled, as a store left queued would still write the
     * request after its lines were kept for another batch.
     *
     * @param config configuration of the running SDK
     * @param payload the batch, as JSON text
     * @return the storage ID of the stored request, {@code null} when it was refused, as while
     *     tracking is off, could not be stored or its store was cancelled
     */
    @Nullable
    static Long pushSdkLogs(@Nonnull InternalConfig config, @Nonnull String payload) {
        Request request = nonSessionRequest(config);
        request.params.add(Log.keySdkLogs, payload);
        Future<Boolean> stored = null;
        boolean queued;
        try {
            stored = pushAsync(config, request);
            queued = stored != null && Boolean.TRUE.equals(stored.get(SDK_LOGS_STORE_TIMEOUT_MS, TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            config.getLogger().w("[ModuleRequests] pushSdkLogs, interrupted while storing request " + request.storageId());
            queued = !cancelStore(config, request, stored);
        } catch (TimeoutException e) {
            config.getLogger().w("[ModuleRequests] pushSdkLogs, storing request " + request.storageId() + " took over [" + SDK_LOGS_STORE_TIMEOUT_MS + "] ms");
            queued = !cancelStore(config, request, stored);
        } catch (ExecutionException | RuntimeException e) {
            config.getLogger().w("[ModuleRequests] pushSdkLogs, failed to store request " + request.storageId() + ", [" + e + "]");
            queued = false;
        }
        return queued ? request.storageId() : null;
    }

    /**
     * Cancels the store of a log batch whose caller stopped waiting for it. A store that cannot be
     * cancelled has already completed, so its batch counts as queued.
     *
     * @param config configuration of the running SDK
     * @param request the request carrying the batch
     * @param stored the store
     * @return whether the store was cancelled, so its batch is not queued
     */
    private static boolean cancelStore(@Nonnull InternalConfig config, @Nonnull Request request, @Nonnull Future<Boolean> stored) {
        if (stored.cancel(false)) {
            config.getLogger().w("[ModuleRequests] cancelStore, cancelled storing request " + request.storageId() + ", its batch is not queued");
            return true;
        }

        config.getLogger().w("[ModuleRequests] cancelStore, storing request " + request.storageId() + " completed before it could be cancelled, its batch counts as queued");
        return false;
    }

    /**
     * Drops the oldest stored requests while the queue holds more than the request queue size of the
     * SDK behavior settings. Without a size from the settings the queue has no limit. Must run on the
     * storage thread, as it works on the stored files directly. The files are removed unread, so
     * their owners are not told; the journey triggers they carried are settled instead. While new
     * requests are kept in memory, the limit counts those, and is the request queue size of the
     * developer without a size from the settings.
     *
     * @param config configuration of the running SDK
     * @return how many requests were dropped
     */
    static int dropOldestRequestsOverQueueLimit(@Nonnull InternalConfig config) {
        ConfigurationProvider configProvider = config.getConfigurationProvider();
        boolean inMemory = config.sdk != null && config.sdk.sdkStorage.keepsRecordedDataInMemory();
        if (!inMemory && !configProvider.isRequestQueueMaxSizeFromBehaviorSettings()) {
            return 0;
        }

        List<Long> droppedIds = new ArrayList<>();
        try {
            int maxSize = configProvider.getRequestQueueMaxSize();
            SDKStorage storage = config.sdk.sdkStorage;
            List<Long> requestIds = inMemory ? storage.storableListInMemory(Request.getStoragePrefix()) : storage.storableList(config, Request.getStoragePrefix(), 0);
            int overflow = requestIds.size() - maxSize;
            if (overflow <= 0) {
                return 0;
            }

            Collections.sort(requestIds);
            for (int i = 0; i < overflow; i++) {
                Long requestId = requestIds.get(i);
                if (Boolean.TRUE.equals(config.sdk.sdkStorage.storableRemove(config, new Request(requestId)))) {
                    droppedIds.add(requestId);
                }
            }

            String exceeded = inMemory ? "the requests that wait for the consent went over the request queue size of [" + maxSize + "]" : "the request queue went over its size of [" + maxSize + "] set by the SDK behavior settings";
            config.getLogger().w("[ModuleRequests] dropOldestRequestsOverQueueLimit, " + exceeded + ", dropped the [" + droppedIds.size() + "] oldest requests");
            config.getLogger().recordLogCode("w310", droppedIds.size());
        } catch (Exception e) {
            config.getLogger().e("[ModuleRequests] dropOldestRequestsOverQueueLimit, failed to keep the request queue within its size, [" + e + "]");
        }

        return droppedIds.size();
    }

    /**
     * Sets the current app key on every queued request that carries another one, or none, as one
     * storage task. The checksum is computed when a request is sent, so it matches the new key.
     *
     * @param config configuration of the running SDK
     * @return how many requests were changed
     */
    static int replaceAppKeysInQueue(@Nonnull InternalConfig config) {
        final String appKey = config.getServerAppKey();
        final AtomicInteger replaced = new AtomicInteger();
        Storage.transform(config, Request.getStoragePrefix(), (id, data) -> {
            Request request = new Request(id);
            if (!request.restore(data, config.getLogger()) || appKey.equals(request.params.get("app_key"))) {
                return null;
            }
            request.params.remove("app_key");
            request.params.add("app_key", appKey);
            replaced.incrementAndGet();
            return request.store(config.getLogger());
        });
        return replaced.get();
    }

    /**
     * Removes the queued requests a filter selects, unsent, in one storage task, so no other storage
     * work interleaves. A request being sent finishes, then the network removes it by its storage
     * ID, so no other request is lost. Settles the journey triggers the removed requests carried.
     *
     * @param config configuration of the running SDK
     * @param filter selects a request to remove, {@code null} to remove every request without reading it
     * @return how many requests were removed
     */
    static int removeQueuedRequests(@Nonnull InternalConfig config, @Nullable Predicate<Request> filter) {
        List<Long> removedIds = Storage.runAndWait(config, () -> {
            List<Long> removed = new ArrayList<>();
            List<Long> queued = config.sdk.sdkStorage.storableList(config, Request.getStoragePrefix(), 0);
            queued.addAll(config.sdk.sdkStorage.storableListInMemory(Request.getStoragePrefix()));
            for (Long id : queued) {
                Request request = new Request(id);
                boolean selected = filter == null || (Boolean.TRUE.equals(config.sdk.sdkStorage.storableRead(config, request)) && filter.test(request));
                if (selected && Boolean.TRUE.equals(config.sdk.sdkStorage.storableRemove(config, request))) {
                    removed.add(id);
                }
            }
            return removed;
        });
        if (removedIds == null) {
            return 0;
        }

        return removedIds.size();
    }
}
