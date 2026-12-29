package ly.count.sdk.java.internal;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import ly.count.sdk.java.internal.ai.AiEvent;
import org.json.JSONArray;
import org.json.JSONObject;

public class ModuleBackendMode extends ModuleBase {

    protected InternalConfig internalConfig = null;

    //disabled is set when a empty module is created
    //in instances when the rating feature was not enabled
    //when a module is disabled, developer facing functions do nothing
    protected boolean disabledModule = false;

    protected int eventQSize = 0;
    protected final Map<String, JSONArray> eventQueues = new ConcurrentHashMap<>();

    final String[] userPredefinedKeys = { "name", "username", "email", "organization", "phone", "gender", "byear" };

    static final String[] DIRECT_REQUEST_PROTECTED_KEYS = { "checksum", "checksum256", "sdk_name", "sdk_version" };

    @Override
    public void init(InternalConfig config) {
        super.init(config);
        internalConfig = config;
        L.d("[BackendMode] init: config = " + config);
    }

    @Override
    protected void onTimer() {
        addEventsToRequestQ();
    }

    @Override
    public Boolean onRequest(Request request) {
        return true;
    }

    @Override
    public void onRequestCompleted(Request request, String response, int responseCode) {

    }

    @Override
    public void stop(InternalConfig config, final boolean clear) {
        super.stop(config, clear);
    }

    public void disableModule() {
        disabledModule = true;
        if (L == null) {
            // The placeholder handed out when backend mode is off is never init'ed, so it has no
            // logger of its own. Borrow the SDK's, or every call through it would fail on logging.
            L = SDKCore.logger();
        }
    }

    /**
     * The number of entries in a segmentation, which the log names instead of its content.
     *
     * @param segmentation the segmentation, can be null
     * @return the number
     */
    private static int numberOfEntries(Map<String, Object> segmentation) {
        return segmentation == null ? 0 : segmentation.size();
    }

    private void recordEventInternal(String deviceID, String key, int count, Double sum, Double dur, Map<String, Object> segmentation, Long timestamp) {
        L.d(String.format("recordEventInternal: deviceID = %s, key = %s,, count = %d, sum = %f, dur = %f, segmentation entries = %d, timestamp = %d", deviceID, key, count, sum, dur, numberOfEntries(segmentation), timestamp));

        final long recordedAt = validTimestamp(timestamp);

        queueEvents(deviceID, Collections.singletonList(buildEventJSONObject(key, count, sum, dur, removeInvalidDataFromSegments(segmentation), recordedAt)));
    }

    /**
     * Adds events to the queue of their device ID as one piece, and moves every queue into requests when they hold enough
     * events with all of them in it.
     *
     * @param deviceID the device ID
     * @param events the events
     * @return {@code false} when the SDK sent its queues for the last time since the call began, and the events are ignored
     */
    private synchronized boolean queueEvents(@Nonnull String deviceID, @Nonnull List<JSONObject> events) {
        if (comesTooLate("[BackendMode] queueEvents")) {
            return false;
        }
        JSONArray queue = eventQueues.computeIfAbsent(deviceID, id -> new JSONArray());
        events.forEach(queue::put);
        eventQSize += events.size();

        if (eventQSize >= internalConfig.getConfigurationProvider().getEventQueueSizeThreshold()) {
            addEventsToRequestQ();
        }
        return true;
    }

    /**
     * Records the events of one call of the AI module, all or none of them, with their segmentation as given, nested JSON
     * objects included.
     *
     * @param deviceID the device ID the events go under
     * @param aiEvents the events, in their order
     * @param timestamp the time of the events in milliseconds
     * @return {@code true} when the events were queued
     */
    public boolean recordAiEvents(@Nonnull String deviceID, @Nonnull List<AiEvent> aiEvents, long timestamp) {
        List<JSONObject> events = new ArrayList<>(aiEvents.size());
        for (AiEvent event : aiEvents) {
            L.d("[BackendMode] recordAiEvents: deviceID = " + deviceID + ", key = " + event.key());
            events.add(buildEventJSONObject(event.key(), 1, null, null, event.segmentation(), timestamp));
        }
        return queueEvents(deviceID, events);
    }

    private void sessionBeginInternal(String deviceID, Map<String, String> metrics, Map<String, String> location, Long timestamp) {
        L.d(String.format("sessionBeginInternal: deviceID = %s, timestamp = %d", deviceID, timestamp));

        final long recordedAt = validTimestamp(timestamp);

        Request request = new Request();
        request.params.add("device_id", deviceID);
        request.params.add("begin_session", 1);

        JSONObject metricsJson = new JSONObject((Map<?, ?>) Utils.fitForJson(metrics));
        request.params.add("metrics", metricsJson);
        addRequiredParameters(request);

        if (location != null) {
            for (Map.Entry<String, String> entry : location.entrySet()) {
                request.params.add(entry.getKey(), entry.getValue());
            }
        }

        addTimeInfoIntoRequest(request, recordedAt);

        addRequestToRequestQ(request);
    }

    private void sessionUpdateInternal(String deviceID, Double duration, Long timestamp) {
        L.d(String.format("sessionUpdateInternal: deviceID = %s, duration = %f, timestamp = %d", deviceID, duration, timestamp));

        final long recordedAt = validTimestamp(timestamp);

        Request request = new Request();
        request.params.add("device_id", deviceID);
        request.params.add("session_duration", duration);
        addRequiredParameters(request);

        addTimeInfoIntoRequest(request, recordedAt);
        addRequestToRequestQ(request);
    }

    private void sessionEndInternal(String deviceID, double duration, Long timestamp) {
        L.d(String.format("sessionEndInternal: deviceID = %s, duration = %f, timestamp = %d", deviceID, duration, timestamp));

        final long recordedAt = validTimestamp(timestamp);

        //Add events against device ID to request Q
        addEventsAgainstDeviceIdToRequestQ(deviceID);

        Request request = new Request();
        request.params.add("device_id", deviceID);
        request.params.add("end_session", 1);
        request.params.add("session_duration", duration);
        addRequiredParameters(request);

        addTimeInfoIntoRequest(request, recordedAt);
        addRequestToRequestQ(request);
    }

    public void recordExceptionInternal(String deviceID, String message, String stacktrace, Map<String, Object> segmentation, Map<String, String> crashDetails, Long timestamp) {
        L.d(String.format("recordExceptionInternal: deviceID = %s, message = %s, stacktrace = %s, segmentation = %s, timestamp = %d", deviceID, message, stacktrace, segmentation, timestamp));

        final long recordedAt = validTimestamp(timestamp);

        JSONObject crash = new JSONObject();
        crash.put("_error", stacktrace);
        crash.put("_custom", removeInvalidDataFromSegments(segmentation));
        crash.put("_name", message);

        if (crashDetails != null && !crashDetails.isEmpty()) {
            for (Map.Entry<String, String> entry : crashDetails.entrySet()) {
                if (entry.getKey() != null) {
                    crash.put(entry.getKey(), entry.getValue());
                }
            }
        }

        Request request = new Request();
        request.params.add("device_id", deviceID);
        request.params.add("crash", crash);
        addRequiredParameters(request);

        addTimeInfoIntoRequest(request, recordedAt);

        addRequestToRequestQ(request);
    }

    private void recordUserPropertiesInternal(String deviceID, Map<String, Object> userProperties, Long timestamp) {
        L.d(String.format("recordUserPropertiesInternal: deviceID = %s, userProperties = %s, timestamp = %d", deviceID, userProperties, timestamp));

        final long recordedAt = validTimestamp(timestamp);

        Map<String, Object> userDetail = new ConcurrentHashMap<>();
        Map<String, Object> customDetail = new ConcurrentHashMap<>();
        for (Map.Entry<String, Object> item : removeInvalidDataFromSegments(userProperties).entrySet()) {
            if (Arrays.stream(userPredefinedKeys).anyMatch(item.getKey()::equalsIgnoreCase)) {
                userDetail.put(item.getKey(), item.getValue());
            } else {
                Object v = item.getValue();
                if (v instanceof String) {
                    String value = (String) v;
                    if (!value.isEmpty() && value.charAt(0) == '{') {
                        try {
                            v = new JSONObject(value);
                        } catch (Exception ignored) {
                        }
                    }
                }
                customDetail.put(item.getKey(), v);
            }
        }

        userDetail.put("custom", customDetail);

        Request request = new Request();
        JSONObject properties = new JSONObject(userDetail);

        request.params.add("device_id", deviceID);
        request.params.add("user_details", properties);
        addRequiredParameters(request);

        addTimeInfoIntoRequest(request, recordedAt);
        addRequestToRequestQ(request);
    }

    void recordDirectRequestInternal(String deviceID, Map<String, String> requestData, Long timestamp) {
        L.d(String.format("recordDirectRequestInternal: deviceID = %s, requestJson = %s, timestamp = %d", deviceID, requestData, timestamp));

        final long recordedAt = validTimestamp(timestamp);

        Request request = new Request();
        request.params.add("device_id", deviceID);
        request.params.add("dr", "1");
        addTimeInfoIntoRequest(request, recordedAt);
        addRequiredParameters(request);

        for (Map.Entry<String, String> item : requestData.entrySet()) {
            if (!Arrays.asList(DIRECT_REQUEST_PROTECTED_KEYS).contains(item.getKey())) {
                request.params.remove(item.getKey());
                request.params.add(item.getKey(), item.getValue());
            }
        }

        addRequestToRequestQ(request);
    }

    /**
     * The time of a record: the one the app gave, or the current time when it gave none or one that names no date, as
     * a time in nanoseconds does not.
     *
     * @param given the time the app gave in milliseconds, {@code null} for none
     * @return the time in milliseconds
     */
    private long validTimestamp(Long given) {
        if (given == null) {
            return TimeUtils.uniqueTimestampMs();
        }
        if (given < 1 || given > TimeUtils.LAST_DATE_MS) {
            L.w("[BackendMode] the timestamp [" + given + "] is not valid, the current time is used");
            L.recordLogCode("w750");
            return TimeUtils.uniqueTimestampMs();
        }
        return given;
    }

    /**
     * Warns about a number of a record that is not finite. JSON cannot hold it, so it is left out.
     *
     * @param name what the number is
     * @param value the number
     */
    private void warnNotFinite(String name, Double value) {
        L.w("[BackendMode] the " + name + " [" + value + "] is not a finite number, it is left out");
        L.recordLogCode("w750");
    }

    private JSONObject buildEventJSONObject(String key, int count, Double sum, Double dur, Map<String, Object> segmentation, Long timestamp) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(timestamp);
        final int hour = calendar.get(Calendar.HOUR_OF_DAY);
        final int dow = calendar.get(Calendar.DAY_OF_WEEK) - 1;

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("key", key);

        if (Utils.fitsJson(sum)) {
            jsonObject.put("sum", sum);
        } else {
            warnNotFinite("sum", sum);
        }

        if (count > 0) {
            jsonObject.put("count", count);
        }
        if (Utils.fitsJson(dur)) {
            jsonObject.put("dur", dur);
        } else {
            warnNotFinite("duration", dur);
        }

        jsonObject.put("segmentation", segmentation);
        jsonObject.put("dow", dow);
        jsonObject.put("hour", hour);
        jsonObject.put("timestamp", timestamp);

        // without what is in it: an event can hold what a user wrote
        L.d("[BackendMode] buildEventJSONObject: key = " + key + ", timestamp = " + timestamp);

        return jsonObject;
    }

    /**
     * Adds the parameters every backend mode request carries: the common ones and the device ID type
     * "developer supplied" (t=0), because every backend mode call provides its device ID.
     *
     * @param request the request to add the parameters to
     */
    private void addRequiredParameters(Request request) {
        ModuleRequests.addRequiredParametersToParams(internalConfig, request.params);
        request.params.add("t", 0);
    }

    private void addTimeInfoIntoRequest(Request request, Long timestamp) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(timestamp);

        final int hour = calendar.get(Calendar.HOUR_OF_DAY);
        final int dow = calendar.get(Calendar.DAY_OF_WEEK) - 1;

        request.params.add("dow", dow);
        request.params.add("hour", hour);
        request.params.add("timestamp", timestamp);
        request.params.add("tz", Device.dev.getTimezoneOffset());
    }

    /**
     * Moves the queued events of a device ID into a request. They leave the queue in the same step, so an event that
     * another thread records meanwhile stays queued.
     *
     * @param deviceID the device ID
     */
    private synchronized void addEventsAgainstDeviceIdToRequestQ(String deviceID) {
        JSONArray events = eventQueues.remove(deviceID);
        if (events == null || events.isEmpty()) {
            return;
        }

        eventQSize -= events.length();

        Request request = new Request();
        request.params.add("device_id", deviceID);
        request.params.add("events", events);
        addRequiredParameters(request);

        addTimeInfoIntoRequest(request, System.currentTimeMillis());
        request.own(ModuleBackendMode.class);
        addRequestToRequestQ(request);
    }

    synchronized void addEventsToRequestQ() {
        L.d("[BackendMode] addEventsToRequestQ");

        for (String s : eventQueues.keySet()) {
            addEventsAgainstDeviceIdToRequestQ(s);
        }

        eventQSize = 0;
        eventQueues.clear();
    }

    /**
     * Moves the last queued events into requests, because the SDK stops. What is recorded later is ignored, as nothing would
     * send it: so a call that another thread records meanwhile is sent whole or not at all.
     */
    synchronized void addLastEventsToRequestQ() {
        addEventsToRequestQ();
        setStopped();
    }

    private void addRequestToRequestQ(Request request) {
        // not the static instance, which is gone when a call ends after the SDK stopped
        SDKCore core = internalConfig.sdk;
        synchronized (core.lockBRQStorage) {
            L.d("[BackendMode] addRequestToRequestQ");
            if (internalConfig.getConfigurationProvider().getRequestQueueMaxSize() == core.requestQueueMemory.size()) {
                L.d("[BackendMode] addRequestToRequestQ: In Memory request queue is full, dropping the oldest request");
                core.requestQueueMemory.remove();
            }

            core.requestQueueMemory.add(request);
            core.networking.check(internalConfig);
        }
    }

    /**
     * The values that can be sent: with a key, of a supported type, and finite when they are numbers.
     *
     * @param segments the values the app gave, which are not changed
     * @return a copy with the valid ones, or the given map when it is {@code null} or empty
     */
    protected Map<String, Object> removeInvalidDataFromSegments(Map<String, Object> segments) {

        if (segments == null || segments.isEmpty()) {
            return segments;
        }

        Map<String, Object> valid = new HashMap<>(segments);
        for (Map.Entry<String, Object> item : segments.entrySet()) {
            Object type = item.getValue();

            boolean isValidDataType = type instanceof Boolean
                || type instanceof Integer
                || type instanceof Long
                || type instanceof String
                || (type instanceof Double || type instanceof Float) && Utils.fitsJson(type);

            if (item.getKey() == null || !isValidDataType) {
                valid.remove(item.getKey());
                L.w("[BackendMode] RemoveSegmentInvalidDataTypes: In segmentation Data type '" + type + "' of item '" + item.getKey() + "' isn't valid.");
            }
        }

        return valid;
    }

    public class BackendMode {
        /**
         * Record a view.
         *
         * @param deviceID device id, cannot be null or empty
         * @param name String representing name of this View, cannot be null or empty
         * @param segmentation additional view segmentation you want to set, leave null if you don't want to add anything
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void recordView(String deviceID, String name, Map<String, Object> segmentation, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format(":recordView: deviceID = %s, key = %s, segmentation entries = %d, timestamp = %d", deviceID, name, numberOfEntries(segmentation), timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] recordView: DeviceID can not be null or empty.");
                return;
            }

            if (name == null || name.isEmpty()) {
                L.e("[BackendMode] recordView: Name can not be null or empty.");
                return;
            }

            final Map<String, Object> viewSegmentation = segmentation == null ? new HashMap<>() : new HashMap<>(segmentation);
            viewSegmentation.put("name", name);

            recordEventInternal(deviceID, "[CLY]_view", 1, null, null, viewSegmentation, timestamp);
        }

        /**
         * Record an event.
         *
         * @param deviceID device id, cannot be null or empty
         * @param key key for this event, cannot be null or empty
         * @param count how many of these events have occurred, default value is "1"
         * @param sum set sum if needed, leave null if you don't have it.
         * @param dur set duration if needed, default value is "0"
         * @param segmentation additional view segmentation you want to set, leave null if you don't want to add anything
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void recordEvent(String deviceID, String key, int count, Double sum, Double dur, Map<String, Object> segmentation, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format("recordEvent: deviceID = %s, key = %s, count = %d, sum = %f, dur = %f, segmentation entries = %d, timestamp = %d", deviceID, key, count, sum, dur, numberOfEntries(segmentation), timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] recordEvent: DeviceID can not be null or empty.");
                return;
            }

            if (key == null || key.isEmpty()) {
                L.e("[BackendMode] recordEvent: Event key can not be null or empty.");
                return;
            }

            recordEventInternal(deviceID, key, Math.max(count, 1), sum, dur, segmentation, timestamp);
        }

        /**
         * Start the session.
         *
         * @param deviceID device id, cannot be null or empty
         * @param metrics additional information you want to set, leave null if you don't want to add anything
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void sessionBegin(String deviceID, Map<String, String> metrics, Map<String, String> location, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format("sessionBegin: deviceID = %s, timestamp = %d", deviceID, timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] sessionBegin: DeviceID can not be null or empty.");
                return;
            }

            sessionBeginInternal(deviceID, metrics, location, timestamp);
        }

        /**
         * Send update request to the server saying that user is still using the app.
         *
         * @param deviceID device id, cannot be null or empty
         * @param duration app usage duration
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void sessionUpdate(String deviceID, double duration, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format("sessionUpdate: deviceID = %s, duration = %f, timestamp = %d", deviceID, duration, timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] sessionUpdate: DeviceID can not be null or empty.");
                return;
            }

            sessionUpdateInternal(deviceID, duration < 0 || Utils.isNotFinite(duration) ? 0 : duration, timestamp);
        }

        /**
         * End this session, add corresponding request to queue
         *
         * @param deviceID device id, cannot be null or empty
         * @param duration app usage duration
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void sessionEnd(String deviceID, double duration, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format("sessionEnd: deviceID = %s, duration = %f, timestamp = %d", deviceID, duration, timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] sessionEnd: DeviceID can not be null or empty.");
                return;
            }

            sessionEndInternal(deviceID, duration < 0 || Utils.isNotFinite(duration) ? 0 : duration, timestamp);
        }

        /**
         * Record a crash.
         *
         * @param deviceID device id, cannot be null or empty
         * @param throwable {@link Throwable} to log
         * @param segmentation (optional, can be {@code null}) additional crash segments map
         * @param crashDetails (optional, can be {@code null}) a map contains crash detail
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void recordException(String deviceID, Throwable throwable, Map<String, Object> segmentation, Map<String, String> crashDetails, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format("recordException: deviceID = %s, throwable = %s, segmentation = %s, timestamp = %d", deviceID, throwable, segmentation, timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] recordException: DeviceID can not be null or empty.");
                return;
            }

            if (throwable == null) {
                L.e("[BackendMode] recordException: throwable can not be null.");
                return;
            }

            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            throwable.printStackTrace(pw);

            recordExceptionInternal(deviceID, throwable.getMessage(), sw.toString(), segmentation, crashDetails, timestamp);
        }

        /**
         * Record a crash.
         *
         * @param deviceID device id, cannot be null or empty
         * @param message a string that contain detailed description of the exception
         * @param stacktrace a string that describes the contents of the callstack.
         * @param segmentation (optional, can be {@code null}) additional crash information
         * @param crashDetails (optional, can be {@code null}) a map contains crash detail
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void recordException(String deviceID, String message, String stacktrace, Map<String, Object> segmentation, Map<String, String> crashDetails, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format("recordException: deviceID = %s, message = %s, stacktrace = %s, segmentation = %s, timestamp = %d", deviceID, message, stacktrace, segmentation, timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] recordException: DeviceID can not be null or empty.");
                return;
            }

            if (message == null || message.isEmpty()) {
                L.e("[BackendMode] recordException: message can not be null or empty.");
                return;
            }

            if (stacktrace == null || stacktrace.isEmpty()) {
                L.e("[BackendMode] recordException: stacktrace can not be null.");
                return;
            }

            recordExceptionInternal(deviceID, message, stacktrace, segmentation, crashDetails, timestamp);
        }

        /**
         * Record user detail and user custom detail.
         *
         * @param deviceID device id, cannot be null or empty
         * @param userProperties a map contains user detail, it can not be null or empty
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void recordUserProperties(String deviceID, Map<String, Object> userProperties, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format("recordUserProperties: deviceID = %s, userProperties = %s, timestamp = %d", deviceID, userProperties, timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] recordUserProperties: DeviceID can not be null or empty.");
                return;
            }
            if (userProperties == null || userProperties.isEmpty()) {
                L.e("[BackendMode] recordUserProperties: userProperties can not be null or empty.");
                return;
            }

            recordUserPropertiesInternal(deviceID, userProperties, timestamp);
        }

        /**
         * Record a direct request. A value in the map replaces the base request's value of the same key,
         * except sdk_name, sdk_version, checksum and checksum256, so each key is sent once. The given map is not changed.
         *
         * @param deviceID device id, cannot be null or empty
         * @param requestData a map contains request data, it can not be null or empty
         * @param timestamp record time in milliseconds, leave null if you don't have it
         */
        public void recordDirectRequest(String deviceID, Map<String, String> requestData, Long timestamp) {
            if (disabledModule) {
                return;
            }

            L.i(String.format("recordDirectRequest: deviceID = %s, requestData = %s, timestamp = %d", deviceID, requestData, timestamp));

            if (deviceID == null || deviceID.isEmpty()) {
                L.e("[BackendMode] recordDirectRequest: DeviceID can not be null or empty.");
                return;
            }
            if (requestData == null || requestData.isEmpty()) {
                L.e("[BackendMode] recordDirectRequest: requestData can not be null or empty.");
                return;
            }
            recordDirectRequestInternal(deviceID, requestData, timestamp);
        }

        /**
         * Return queue size
         *
         * @return sum of request queue size and event queue size, 0 while the SDK does not run, as both queues are in memory only
         */
        public int getQueueSize() {
            SDKCore core = SDKCore.instance;
            return core == null ? 0 : core.requestQueueMemory.size() + eventQueues.size();
        }

        protected ModuleBase getModule() {
            return ModuleBackendMode.this;
        }
    }
}
