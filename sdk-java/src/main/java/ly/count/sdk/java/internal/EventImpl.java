package ly.count.sdk.java.internal;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import ly.count.sdk.java.Event;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Event base class implementation
 */

class EventImpl implements Event, JSONable {
    protected final EventRecorder recorder;
    protected final String key;

    protected Map<String, Object> segmentation;

    protected int count;
    protected Double sum;
    protected Double duration;

    protected long timestamp;
    protected int hour;
    protected int dow;

    protected String id;
    protected String pvid;
    protected String cvid;
    protected String peid;

    final Log L;

    protected static final String SEGMENTATION_KEY = "segmentation";
    protected static final String KEY_KEY = "key";
    protected static final String COUNT_KEY = "count";
    protected static final String SUM_KEY = "sum";
    protected static final String DUR_KEY = "dur";
    protected static final String TIMESTAMP_KEY = "timestamp";
    protected static final String DAY_OF_WEEK = "dow";
    protected static final String HOUR = "hour";
    protected static final String ID_KEY = "id";
    protected static final String PV_ID_KEY = "pvid";
    protected static final String CV_ID_KEY = "cvid";
    protected static final String PE_ID_KEY = "peid";
    /**
     * The start of the keys of the AI events; only their stored form holds a nested object, the provider metadata.
     */
    static final String AI_EVENT_KEY_PREFIX = "[CLY]_llm_";

    public interface EventRecorder {
        void recordEvent(Event event);
    }

    /**
     * True when some validation failed in any Event method. Results in event being discarded in
     * production mode and {@link IllegalStateException} in test mode thanks to {@link Log#e(String)}.
     */
    private boolean invalid = false;

    EventImpl(@Nonnull String key, int count, Double sum, Double duration, @Nonnull Map<String, Object> segmentation, @Nonnull Log givenL, String id, String pvid, String cvid, String peid) {
        L = givenL;

        this.recorder = null;
        this.key = key;
        this.count = count;
        this.sum = sum;
        this.duration = duration;
        this.segmentation = segmentation;
        TimeUtils.Instant instant = TimeUtils.getCurrentInstant();
        this.timestamp = instant.timestamp;
        this.hour = instant.hour;
        this.dow = instant.dow;
        this.id = id;
        this.pvid = pvid;
        this.cvid = cvid;
        this.peid = peid;
    }

    EventImpl(@Nonnull EventRecorder recorder, @Nonnull String key, @Nonnull Log givenL) {
        L = givenL;
        if (recorder == null) {
            invalid = true;

            L.w("[EventImpl] recorder cannot be null for an event");
        }
        if (key == null || "".equals(key)) {
            invalid = true;
            L.w("[EventImpl] Event key cannot be null or empty");
        }
        this.recorder = recorder;
        this.key = key;
        this.count = 1;
        TimeUtils.Instant instant = TimeUtils.getCurrentInstant();
        this.timestamp = instant.timestamp;
        this.hour = instant.hour;
        this.dow = instant.dow;
    }

    @Override
    public void record() {
        if (SDKCore.instance != null && SDKCore.instance.config.isBackendModeEnabled()) {
            L.e("[EventImpl] record: Skipping event, backend mode is enabled!");
            return;
        }

        L.w("[EventImpl] record, this function is deprecated, use 'events().recordEvent' instead");
        L.recordLogCode("w120");
        L.recordUsage(HealthCheckCounter.AREA_EVENTS, "record:d");
        recordInternal();
    }

    /**
     * Hands the event to its recorder once.
     */
    private void recordInternal() {
        if (recorder != null && !invalid) {
            invalid = true;
            recorder.recordEvent(this);

            L.d("[EventImpl] record: " + this.toString());
        }
    }

    @Override
    public void endAndRecord() {
        if (SDKCore.instance != null && SDKCore.instance.config.isBackendModeEnabled()) {
            L.e("[EventImpl] endAndRecord: Skipping event, backend mode is enabled!");
            return;
        }

        L.w("[EventImpl] endAndRecord, this function is deprecated, use 'events().endEvent' instead");
        L.recordLogCode("w120");
        L.recordUsage(HealthCheckCounter.AREA_EVENTS, "endAndRecord:d");
        setDuration((TimeUtils.timestampMs() - timestamp) / 1000);
        recordInternal();
    }

    @Override
    public Event addSegment(@Nonnull String key, @Nonnull String value) {
        L.d("[EventImpl] addSegment: key = " + key + " value = " + value);
        if (key == null || "".equals(key)) {
            invalid = true;
            L.e("[EventImpl] Segmentation key " + key + " for event " + this.key + " is empty");
            return this;
        }

        if (value == null || "".equals(value)) {
            invalid = true;
            L.e("[EventImpl] Segmentation value " + value + " (" + key + ") for event " + this.key + " is empty");
            return this;
        }

        if (segmentation == null) {
            segmentation = new HashMap<>();
        }

        segmentation.put(key, value);

        return this;
    }

    @Override
    public Event addSegments(@Nonnull String... segmentation) {
        L.d("[EventImpl] addSegment: segmentation = " + segmentation);

        if (segmentation == null || segmentation.length == 0) {
            invalid = true;
            L.e("[EventImpl] Segmentation varargs array is empty");
            return this;
        }

        if (segmentation.length % 2 != 0) {
            invalid = true;
            L.e("[EventImpl] Segmentation varargs array length is not even");
            return this;
        }

        for (int i = 0; i < segmentation.length; i += 2) {
            addSegment(segmentation[i], segmentation[i + 1]);
        }
        return this;
    }

    @Override
    public Event setSegmentation(@Nonnull Map<String, String> segmentation) {
        L.d("[EventImpl] setSegmentation: segmentation = " + segmentation);

        if (segmentation == null) {
            invalid = true;
            L.e("[EventImpl] Segmentation map is null");
            return this;
        }

        this.segmentation = new HashMap<>();
        for (String k : segmentation.keySet()) {
            addSegment(k, segmentation.get(k));
        }

        return this;
    }

    @Override
    public Event setCount(int count) {
        L.d("[EventImpl] setCount: count = " + count);
        if (count <= 0) {
            invalid = true;
            L.e("[EventImpl] Event " + key + " count cannot be 0 or less");
            return this;
        }
        this.count = count;
        return this;
    }

    @Override
    public Event setSum(double sum) {
        L.d("[EventImpl] setSum: sum = " + sum);
        if (Double.isInfinite(sum) || Double.isNaN(sum)) {
            invalid = true;
            L.e("[EventImpl] NaN infinite value cannot be event '" + key + "' sum");
        } else {
            this.sum = sum;
        }
        return this;
    }

    @Override
    public Event setDuration(double duration) {
        L.d("[EventImpl] setDuration: duration = " + duration);
        if (Double.isInfinite(duration) || Double.isNaN(duration) || duration < 0) {
            invalid = true;
            L.e("[EventImpl] NaN, infinite or negative value cannot be event '" + key + "' duration");
        } else {
            this.duration = duration;
        }
        return this;
    }

    @Override
    public int hashCode() {
        return (key + timestamp).hashCode();
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof EventImpl)) {
            return false;
        }
        EventImpl event = (EventImpl) obj;
        if (timestamp != event.timestamp) {
            return false;
        }
        if (key == null || event.key == null || !key.equals(event.key)) {
            return false;
        }
        if (count != event.count) {
            return false;
        }
        if (sum != null && !sum.equals(event.sum) || (event.sum != null && !event.sum.equals(sum))) {
            return false;
        }
        if (duration != null && !duration.equals(event.duration) || (event.duration != null && !event.duration.equals(duration))) {
            return false;
        }
        if (segmentation != null && !segmentation.equals(event.segmentation) || (event.segmentation != null && !event.segmentation.equals(segmentation))) {
            return false;
        }
        return true;
    }

    /**
     * Serialize to JSON format according to Countly server requirements
     *
     * @param log the logger to use, {@code null} for the one of the event
     * @return JSON string
     */
    public String toJSON(@Nullable Log log) {
        final JSONObject json = new JSONObject();

        try {
            json.put(KEY_KEY, key);
            json.put(COUNT_KEY, count);
            json.put(TIMESTAMP_KEY, timestamp);
            json.put(HOUR, hour);
            json.put(DAY_OF_WEEK, dow);

            if (segmentation != null) {
                json.put(SEGMENTATION_KEY, new JSONObject(segmentation));
            }

            if (sum != null) {
                json.put(SUM_KEY, sum);
            }

            if (duration != null) {
                json.put(DUR_KEY, duration);
            }

            //set the ID's only if they are not 'null'
            if (id != null) {
                json.put(ID_KEY, id);
            }

            if (pvid != null) {
                json.put(PV_ID_KEY, pvid);
            }

            if (cvid != null) {
                json.put(CV_ID_KEY, cvid);
            }

            if (peid != null) {
                json.put(PE_ID_KEY, peid);
            }
        } catch (JSONException e) {
            (log == null ? L : log).e("[EventImpl] Cannot serialize event to JSON " + e);
        }

        return json.toString();
    }

    /**
     * Deserialize from JSON format according to Countly server requirements
     *
     * @return JSON string
     */
    static EventImpl fromJSON(@Nonnull String jsonString, EventRecorder recorder, @Nonnull final Log L) {
        try {
            JSONObject json = new JSONObject(jsonString);

            if (!json.has(KEY_KEY) || json.isNull(KEY_KEY)) {
                L.e("[EventImpl][fromJSON] Bad JSON for deserialization of event: " + jsonString);
                return null;
            }
            EventImpl event = new EventImpl(recorder == null ? new EventRecorder() {
                @Override
                public void recordEvent(Event event) {
                    L.e("[EventImpl] Shouldn't record serialized events");
                }
            } : recorder, json.getString(KEY_KEY), L);

            event.count = json.optInt(COUNT_KEY, 1);
            if (json.has(SUM_KEY) && !json.isNull(SUM_KEY)) {
                event.sum = json.optDouble(SUM_KEY, 0);
            }
            if (json.has(DUR_KEY) && !json.isNull(DUR_KEY)) {
                event.duration = json.optDouble(DUR_KEY, 0);
            }
            event.timestamp = json.optLong(TIMESTAMP_KEY);
            event.hour = json.optInt(HOUR);
            event.dow = json.optInt(DAY_OF_WEEK);

            // the parsed ID's might not be set, or it might be set as null
            if (!json.isNull(ID_KEY)) {
                event.id = json.getString(ID_KEY);
            }
            if (!json.isNull(PV_ID_KEY)) {
                event.pvid = json.getString(PV_ID_KEY);
            }
            if (!json.isNull(CV_ID_KEY)) {
                event.cvid = json.getString(CV_ID_KEY);
            }
            if (!json.isNull(PE_ID_KEY)) {
                event.peid = json.getString(PE_ID_KEY);
            }

            if (!json.isNull(SEGMENTATION_KEY)) {
                final JSONObject segm = json.getJSONObject(SEGMENTATION_KEY);
                final HashMap<String, Object> segmentation = new HashMap<>(segm.length());
                final Iterator<String> nameItr = segm.keys();
                while (nameItr.hasNext()) {
                    final String key = nameItr.next();
                    if (!segm.isNull(key)) {
                        Object segmKeyValue = segm.get(key);
                        if (segmKeyValue instanceof JSONArray) {
                            segmKeyValue = ((JSONArray) segmKeyValue).toList();
                        }
                        if (Utils.isValidDataType(segmKeyValue) || segmKeyValue instanceof List || segmKeyValue instanceof JSONObject && event.key.startsWith(AI_EVENT_KEY_PREFIX)) {
                            segmentation.put(key, segmKeyValue);
                        } else {
                            L.w("[EventImpl] fromJSON: Invalid data type for segmentation key: " + key + " value: " + segmKeyValue);
                        }
                    }
                }
                event.segmentation = segmentation;
            }

            return event;
        } catch (JSONException e) {
            L.e("[EventImpl] Cannot deserialize event from JSON " + e);
        }

        return null;
    }

    long getTimestamp() {
        return timestamp;
    }

    public String getKey() {
        return key;
    }

    public int getCount() {
        return count;
    }

    public Double getSum() {
        return sum;
    }

    public Double getDuration() {
        return duration;
    }

    public Object getSegment(String key) {
        return segmentation.get(key);
    }

    public boolean isInvalid() {
        return invalid;
    }

    public int getHour() {
        return hour;
    }

    public int getDow() {
        return dow;
    }

    public Map<String, Object> getSegmentation() {
        return segmentation;
    }

    @Override
    public String toString() {
        return toJSON(L);
    }
}
