package ly.count.sdk.java.internal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.Event;
import ly.count.sdk.java.Session;
import ly.count.sdk.java.Usage;
import ly.count.sdk.java.User;
import ly.count.sdk.java.View;

/**
 * This class represents session concept, that is one indivisible usage occasion of your application.
 * Any data sent to Countly server is processed in a context of Session.
 * Only one session can send requests at a time, so even if you create 2 parallel sessions,
 * they will be made consequent automatically at the time of Countly SDK choice with no
 * correctness guarantees, so please avoid having parallel sessions.
 */

public class SessionImpl implements Session, Storable, EventImpl.EventRecorder {

    protected Log L = null;
    /**
     * {@link System#nanoTime()} of time when {@link Session} object is created.
     */
    protected Long id;
    InternalConfig config;
    /**
     * {@link System#nanoTime()} of {@link #begin()}, {@link #update()} and {@link #end()} calls respectively.
     */
    protected Long began, updated, ended;

    /**
     * List of events still not added to request
     */
    protected final List<Event> events = new ArrayList<>();

    /**
     * Additional parameters to send with next request
     */
    protected final Params params = new Params();

    /**
     * Current view event, that is started, but not ended yet
     */
    protected View currentView = null;

    /**
     * Whether {@link #currentView} will be start view.
     */
    protected boolean startView = true;

    /**
     * Latest known consents for this {@link Session} instance.
     * Affects how it's handled during recovery.
     */
    private int consents;

    /**
     * Whether to push changes to storage on every change automatically (false only for testing)
     */
    private boolean pushOnChange = true;

    /**
     * Create session with a new storage id based on the current time.
     */
    protected SessionImpl(final InternalConfig config) {
        L = config.getLogger();
        this.id = TimeUtils.uniqueStorageId();
        this.config = config;
    }

    /**
     * Deserialization constructor (use existing id).
     */
    public SessionImpl(final InternalConfig config, Long id) {
        L = config.getLogger();
        this.config = config;
        this.id = id == null ? TimeUtils.uniqueStorageId() : id;
        if (SDKCore.instance != null) {
            this.consents = SDKCore.instance.consents;
        }
    }

    @Override
    public Session begin() {
        if (config.isBackendModeEnabled()) {
            L.w("[SessionImpl] begin: Skipping session begin, backend mode is enabled!");
            return this;
        }

        L.d("[SessionImpl] begin");
        L.recordUsage(HealthCheckCounter.AREA_SESSIONS, "begin");
        begin(null);
        return this;
    }

    /**
     * Begins the session on the SDK's own behalf, counted as "begin:a" in the health check.
     */
    void beginAutomatically() {
        if (config.isBackendModeEnabled()) {
            L.w("[SessionImpl] beginAutomatically: Skipping session begin, backend mode is enabled!");
            return;
        }

        L.d("[SessionImpl] beginAutomatically");
        L.recordUsage(HealthCheckCounter.AREA_SESSIONS, "begin:a");
        begin(null);
    }

    Future<Boolean> begin(Long now) {
        if (SDKCore.instance == null) {
            L.w("[SessionImpl] Countly is not initialized");
            Log.recordLogCodeWhileNotInitialized("w101");
            return null;
        } else if (!isSessionTrackingEnabled("begin")) {
            return null;
        } else if (began != null) {
            L.w("[SessionImpl] Session already began");
            L.recordLogCode("w760", HealthCheckCounter.AREA_SESSIONS);
            return null;
        } else if (ended != null) {
            L.w("[SessionImpl] Session already ended");
            L.recordLogCode("w760", HealthCheckCounter.AREA_SESSIONS);
            return null;
        } else {
            began = now == null ? System.nanoTime() : now;
        }

        this.consents = SDKCore.instance.consents;
        ModuleUserProfile.saveIfSentAutomatically(config);

        if (pushOnChange) {
            Storage.pushAsync(config, this);
        }
        ModuleLocation locationModule = config.sdk.module(ModuleLocation.class);
        if (!config.getConfigurationProvider().getLocationTrackingEnabled() || config.requiresConsent() && !hasConsent(CoreFeature.Location)) {
            //without an empty location the server looks one up by the IP address
            params.add("location", "");
        } else if (hasConsent(CoreFeature.Location) && locationModule != null) {
            params.add(locationModule.prepareLocationParams());
        }
        Future<Boolean> ret = ModuleRequests.sessionBegin(config, this);

        SDKCore.instance.onSessionBegan(config, this);

        return ret;
    }

    @Override
    public Session update() {
        if (config.isBackendModeEnabled()) {
            L.w("[SessionImpl] update: Skipping session update, backend mode is enabled!");
            return this;
        }

        L.d("[SessionImpl] update");
        L.recordUsage(HealthCheckCounter.AREA_SESSIONS, "update");
        update(null);
        return this;
    }

    /**
     * Updates the running session on the SDK's own behalf, from the update timer, counted as
     * "update:a" in the health check. A session that does not run is left alone.
     */
    void updateAutomatically() {
        if (config.isBackendModeEnabled() || !isActive()) {
            return;
        }

        L.d("[SessionImpl] updateAutomatically");
        L.recordUsage(HealthCheckCounter.AREA_SESSIONS, "update:a");
        update(null);
    }

    Future<Boolean> update(Long now) {
        if (SDKCore.instance == null) {
            L.w("[SessionImpl] Countly is not initialized");
            Log.recordLogCodeWhileNotInitialized("w101");
            return null;
        } else if (!isSessionTrackingEnabled("update")) {
            return null;
        } else if (began == null) {
            L.w("[SessionImpl] Session is not began to update it");
            L.recordLogCode("w760", HealthCheckCounter.AREA_SESSIONS);
            return null;
        } else if (ended != null) {
            L.w("[SessionImpl] Session is already ended to update it");
            L.recordLogCode("w760", HealthCheckCounter.AREA_SESSIONS);
            return null;
        }

        this.consents = SDKCore.instance.consents;
        ModuleUserProfile.saveIfSentAutomatically(config);

        Long duration = updateDuration(now);

        if (pushOnChange) {
            Storage.pushAsync(config, this);
        }

        return ModuleRequests.sessionUpdate(config, this, duration);
    }

    @Override
    public void end() {
        if (config.isBackendModeEnabled()) {
            L.w("end: Skipping session end, backend mode is enabled!");
            return;
        }

        L.d("[SessionImpl] end");
        L.recordUsage(HealthCheckCounter.AREA_SESSIONS, "end");
        end(null, null, null);
    }

    /**
     * Ends the session on the SDK's own behalf, counted as "end:a" in the health check.
     *
     * @param now the time the session ends at, {@code null} for now
     * @param callback called once the end request is handled, {@code null} for none
     * @param did the device ID the session belongs to, {@code null} for the current one
     * @return the end request, {@code null} when nothing was sent
     */
    Future<Boolean> endAutomatically(Long now, final Tasks.Callback<Boolean> callback, String did) {
        if (config.isBackendModeEnabled()) {
            L.w("[SessionImpl] endAutomatically: Skipping session end, backend mode is enabled!");
            return null;
        }

        L.d("[SessionImpl] endAutomatically");
        L.recordUsage(HealthCheckCounter.AREA_SESSIONS, "end:a");
        return end(now, callback, did);
    }

    Future<Boolean> end(Long now, final Tasks.Callback<Boolean> callback, String did) {
        if (SDKCore.instance == null) {
            L.w("[SessionImpl] Countly is not initialized");
            Log.recordLogCodeWhileNotInitialized("w101");
            return null;
        } else if (!isSessionTrackingEnabled("end")) {
            return null;
        } else if (began == null) {
            L.w("[SessionImpl] Session is not began to end it");
            L.recordLogCode("w760", HealthCheckCounter.AREA_SESSIONS);
            return null;
        } else if (ended != null) {
            L.w("[SessionImpl] Session already ended");
            L.recordLogCode("w760", HealthCheckCounter.AREA_SESSIONS);
            return null;
        }
        ended = now == null ? System.nanoTime() : now;

        this.consents = SDKCore.instance.consents;
        ModuleUserProfile.saveIfSentAutomatically(config);

        if (currentView != null) {
            currentView.stop(true);
        } else {
            Storage.pushAsync(config, this);
        }

        //the server has to get the recorded events while the session still runs
        ModuleEvents eventsModule = config.sdk.module(ModuleEvents.class);
        if (eventsModule != null) {
            eventsModule.addEventsToRequestQ(did);
        }

        Long duration = updateDuration(now);

        Future<Boolean> ret = ModuleRequests.sessionEnd(config, this, duration, did, removed -> {
            if (!removed) {
                L.i("[SessionImpl] No data in session end request");
            }
            Storage.removeAsync(config, this, callback);
        });

        SDKCore.instance.onSessionEnded(config, this);

        return ret;
    }

    /**
     * Ends a session left on disk by an earlier run, or removes it when there is nothing to end.
     * While session tracking is disabled by the SDK behavior settings, no session request may be
     * sent, so an unended session is removed without an end request: keeping it would end it on a
     * later run with a stale duration.
     *
     * @param config configuration of the SDK being initialized
     * @return whether the session was ended or removed, {@code null} when it is left as it is
     */
    Boolean recover(InternalConfig config) {
        Log L = config.getLogger();
        if ((System.currentTimeMillis() - id) < 0) {
            return null;
        } else if (!config.getConfigurationProvider().getSessionTrackingEnabled()) {
            L.d("[SessionImpl] recover, session tracking is disabled by the SDK behavior settings, removing session " + id + " without ending it");
            return Storage.remove(config, this);
        } else {
            Future<Boolean> future;
            if (began == null) {
                return Storage.remove(config, this);
            } else if (ended == null && updated == null) {
                future = endAutomatically(began, null, null);
            } else if (ended == null) {
                future = endAutomatically(updated, null, null);
            } else {
                // began != null && ended != null
                return Storage.remove(config, this);
            }

            if (future == null) {
                return null;
            }

            try {
                return future.get();
            } catch (InterruptedException | ExecutionException e) {
                if (L != null) {
                    L.e("[SessionImpl] Interrupted while resolving session recovery future" + e);
                }
                return false;
            }
        }
    }

    @Override
    public boolean isActive() {
        L.d("[SessionImpl] isActive");
        return began != null && ended == null;
    }

    /**
     * Whether the SDK behavior settings allow session tracking. While they do not, beginning,
     * updating and ending a session are ignored, and the session keeps its state.
     *
     * @param function the ignored call, for the log
     * @return {@code true} when session tracking is enabled
     */
    private boolean isSessionTrackingEnabled(String function) {
        if (config.getConfigurationProvider().getSessionTrackingEnabled()) {
            return true;
        }

        L.d("[SessionImpl] " + function + ", session tracking is disabled by the SDK behavior settings, ignoring the call");
        return false;
    }

    /**
     * Calculate time since last {@link #update()} or since {@link #begin()} if no {@link #update()} yet made,
     * set {@link #updated} to now.
     *
     * @return calculated session duration to send in seconds
     */
    private Long updateDuration(Long now) {
        now = now == null ? System.nanoTime() : now;
        long duration;

        if (updated == null) {
            duration = now - began;
        } else {
            duration = now - updated;
        }
        updated = now;
        return TimeUtils.nsToSec(duration);
    }

    public Event event(String key) {
        return new EventImpl(this, key, L);
    }

    /**
     * @param key key for this event, cannot be null or empty
     * @return timed Event instance.
     * @deprecated use {@link ModuleEvents.Events#startEvent(String)}} instead via <code>instance().events()</code> call
     */
    public Event timedEvent(String key) {
        L.w("[SessionImpl] timedEvent, this function is deprecated, use 'events().startEvent' instead");
        L.recordLogCode("w120");
        L.recordUsage(HealthCheckCounter.AREA_EVENTS, "timedEvent:d");
        return timedEvents().event(config, key);
    }

    /**
     * @return {@link TimedEvents} instance
     * @deprecated use {@link ModuleEvents.Events} instead via <code>instance().events()</code> call
     */
    protected TimedEvents timedEvents() {
        return SDKCore.instance.timedEvents();
    }

    /**
     * Record event to session.
     *
     * @param event
     * @deprecated use {@link ModuleEvents.Events#recordEvent(String, Map, int, Double, Double)} instead
     */
    @Override
    public void recordEvent(Event event) {
        ModuleEvents eventsModule = SDKCore.instance.runningModule(CoreFeature.Events, ModuleEvents.class);
        if (eventsModule == null) {
            L.i("[SessionImpl] recordEvent: Skipping event - feature is not enabled");
            return;
        }
        L.d("[SessionImpl] recordEvent");

        if (began == null) {
            beginAutomatically();
        }

        EventImpl eventImpl = (EventImpl) event;
        eventsModule.recordEventInternal(eventImpl.key, eventImpl.count, eventImpl.sum, eventImpl.duration, eventImpl.segmentation, eventImpl.id);
    }

    @Override
    public User user() {
        if (SDKCore.instance == null) {
            L.e("[SessionImpl] Countly is not initialized");
            return null;
        } else {
            return SDKCore.instance.user();
        }
    }

    @Override
    public Session addCrashReport(Throwable t, boolean fatal) {
        return addCrashReport(t, fatal, null, null);
    }

    @Override
    public Session addCrashReport(Throwable t, boolean fatal, String name, Map<String, String> segments, String... logs) {
        ModuleCrashes crashesModule = SDKCore.instance.runningModule(CoreFeature.CrashReporting, ModuleCrashes.class);
        if (crashesModule == null) {
            L.i("[SessionImpl] addCrashReport: Skipping event - feature is not enabled");
            return this;
        }

        L.w("[SessionImpl] addCrashReport, this function is deprecated, use 'crashes().recordHandledException' or 'crashes().recordUnhandledException' instead");
        L.recordLogCode("w120");
        L.recordUsage(HealthCheckCounter.AREA_CRASHES, "addCrashReport:d");

        Map<String, Object> crashSegments = null;
        if (segments != null && !segments.isEmpty()) {
            crashSegments = new ConcurrentHashMap<>(segments);
        }

        for (String log : logs) {
            crashesModule.addBreadcrumbInternal(log);
        }

        crashesModule.recordExceptionInternal(t, fatal, crashSegments, name);
        return this;
    }

    @Override
    public Session addLocation(double latitude, double longitude) {

        if (config.isBackendModeEnabled()) {
            L.w("[SessionImpl] addLocation: Skipping location, backend mode is enabled!");
            return this;
        }

        if (!SDKCore.enabled(CoreFeature.Location)) {
            L.i("[SessionImpl] addLocation: Skipping event - feature is not enabled");
            return this;
        }
        L.d("[SessionImpl] addLocation");
        Countly.instance().location().setLocation(null, null, latitude + "," + longitude, null);
        return this;
    }

    /**
     * Start view
     *
     * @param name String representing name of this View
     * @param start whether this view is first in current application launch
     * @return View instance
     * @deprecated use {@link ModuleViews.Views#startView(String)} instead via {@link Countly#views()}
     */
    public View view(String name, boolean start) {
        if (!SDKCore.enabled(CoreFeature.Views)) {
            L.i("[SessionImpl] view: Skipping view - feature is not enabled");
            return null;
        }
        L.d("[SessionImpl] view: start = " + start);
        L.w("[SessionImpl] view, this function is deprecated, use 'views().startView' instead");
        L.recordLogCode("w120");
        L.recordUsage(HealthCheckCounter.AREA_VIEWS, "view:d");
        if (currentView != null) {
            currentView.stop(false);
        }

        currentView = new ViewImpl(this, name, L);

        currentView.start(start);
        startView = false;
        return currentView;
    }

    /**
     * Start view
     *
     * @param name String representing name of this View
     * @return View instance
     * @deprecated use {@link ModuleViews.Views#startView(String)} instead via {@link Countly#views()}
     */
    public View view(String name) {
        return view(name, startView);
    }

    @Override
    public Usage login(String id) {
        SDKCore.instance.login(id);
        return this;
    }

    @Override
    public Usage logout() {
        SDKCore.instance.logout();
        return this;
    }

    /**
     * @deprecated use {@link ModuleDeviceIdCore.DeviceId#getID()} instead
     */
    @Override
    public String getDeviceId() {
        return config.getDeviceId().id;
    }

    /**
     * @deprecated use {@link ModuleDeviceIdCore.DeviceId#changeWithMerge(String)} instead
     */
    @Override
    public Usage changeDeviceIdWithMerge(String id) {
        if (config.isBackendModeEnabled()) {
            L.w("[SessionImpl] changeDeviceIdWithMerge: Skipping change device id with merge, backend mode is enabled!");
            return this;
        }

        L.d("[SessionImpl] changeDeviceIdWithoutMerge: id = " + id);
        SDKCore.instance.changeDeviceIdWithMerge(config, id);
        return this;
    }

    /**
     * @deprecated use {@link ModuleDeviceIdCore.DeviceId#changeWithoutMerge(String)} instead
     */
    @Override
    public Usage changeDeviceIdWithoutMerge(String id) {
        if (config.isBackendModeEnabled()) {
            L.w("[SessionImpl] changeDeviceIdWithoutMerge: Skipping change device id without merge, backend mode is enabled!");
            return this;
        }

        L.d("[SessionImpl] changeDeviceIdWithoutMerge: id = " + id);
        SDKCore.instance.changeDeviceIdWithoutMerge(config, id);
        return this;
    }

    public Session addParam(String key, Object value) {
        params.add(key, value);
        if (pushOnChange) {
            Storage.pushAsync(config, this);
        }
        return this;
    }

    @Override
    public Long getId() {
        return id;
    }

    @Override
    public Long getBegan() {
        return began;
    }

    @Override
    public Long getEnded() {
        return ended;
    }

    public Long storageId() {
        return this.id;
    }

    public String storagePrefix() {
        return getStoragePrefix();
    }

    @Override
    public void setId(Long id) {
        this.id = id;
    }

    public static String getStoragePrefix() {
        return "session";
    }

    public byte[] store(Log L) {
        ByteArrayOutputStream bytes = null;
        ObjectOutputStream stream = null;
        try {
            bytes = new ByteArrayOutputStream();
            stream = new ObjectOutputStream(bytes);
            stream.writeLong(id);
            stream.writeLong(began == null ? 0 : began);
            stream.writeLong(updated == null ? 0 : updated);
            stream.writeLong(ended == null ? 0 : ended);
            stream.writeInt(events.size());
            for (Event event : events) {
                stream.writeUTF(event.toString());
            }
            stream.writeUTF(params.toString());
            stream.writeInt(consents);
            stream.close();
            return bytes.toByteArray();
        } catch (IOException e) {
            if (L != null) {
                L.e("[SessionImpl] Cannot serialize session" + e);
            }
        } finally {
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException e) {
                    if (L != null) {
                        L.e("[SessionImpl] Cannot happen" + e);
                    }
                }
            }
            if (bytes != null) {
                try {
                    bytes.close();
                } catch (IOException e) {
                    if (L != null) {
                        L.e("[SessionImpl] Cannot happen" + e);
                    }
                }
            }
        }
        return null;
    }

    public boolean restore(byte[] data, Log L) {
        ByteArrayInputStream bytes = null;
        ObjectInputStream stream = null;

        try {
            bytes = new ByteArrayInputStream(data);
            stream = new ObjectInputStream(bytes);
            if (id != stream.readLong()) {
                if (L != null) {
                    L.e("[SessionImpl] Wrong file for session deserialization");
                }
            }

            began = stream.readLong();
            began = began == 0 ? null : began;
            updated = stream.readLong();
            updated = updated == 0 ? null : updated;
            ended = stream.readLong();
            ended = ended == 0 ? null : ended;

            int count = stream.readInt();
            for (int i = 0; i < count; i++) {
                Event event = EventImpl.fromJSON(stream.readUTF(), null, L);
                if (event != null) {
                    events.add(event);
                }
            }

            params.add(stream.readUTF());
            consents = stream.readInt();

            return true;
        } catch (IOException e) {
            if (L != null) {
                L.e("[SessionImpl] Cannot deserialize session" + e);
            }
        } finally {
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException e) {
                    if (L != null) {
                        L.e("[SessionImpl] Cannot happen" + e);
                    }
                }
            }
            if (bytes != null) {
                try {
                    bytes.close();
                } catch (IOException e) {
                    if (L != null) {
                        L.e("[SessionImpl] Cannot happen" + e);
                    }
                }
            }
        }

        return false;
    }

    SessionImpl setPushOnChange(boolean pushOnChange) {
        this.pushOnChange = pushOnChange;
        return this;
    }

    boolean hasConsent(CoreFeature feature) {
        return hasConsent(feature.getIndex());
    }

    boolean hasConsent(int feature) {
        return (consents & feature) > 0;
    }

    void setConsents(final InternalConfig config, int features) {
        consents = features;
        Storage.pushAsync(config, this);
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof SessionImpl)) {
            return false;
        }

        SessionImpl session = (SessionImpl) obj;
        if (!id.equals(session.id)) {
            return false;
        }
        if (began != null && !began.equals(session.began) || (session.began != null && !session.began.equals(began))) {
            return false;
        }
        if (updated != null && !updated.equals(session.updated) || (session.updated != null && !session.updated.equals(updated))) {
            return false;
        }
        if (ended != null && !ended.equals(session.ended) || (session.ended != null && !session.ended.equals(ended))) {
            return false;
        }
        if (!params.equals(session.params)) {
            return false;
        }
        if (!events.equals(session.events)) {
            return false;
        }
        return true;
    }

    @Override
    public String toString() {
        return params.toString();
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }
}
