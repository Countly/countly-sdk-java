package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.Session;

public class ModuleViews extends ModuleBase implements ViewIdProvider {
    String currentViewID = null;
    String previousViewID = null;
    //whether the running session has a view already, which decides which view is its first one
    private boolean sessionHasView = false;
    static final String KEY_VIEW_EVENT = "[CLY]_view";
    static final String KEY_NAME = "name";
    static final String KEY_VISIT = "visit";
    static final String KEY_VISIT_VALUE = "1";
    static final String KEY_SEGMENT = "segment";
    static final String KEY_START = "start";
    static final String KEY_START_VALUE = "1";
    Map<String, ViewData> viewDataMap = new LinkedHashMap<>(); // map viewIDs to its viewData
    String[] reservedSegmentationKeysViews = { KEY_NAME, KEY_VISIT, KEY_START, KEY_SEGMENT };
    //interface for SDK users
    Views viewsInterface;
    IdGenerator idGenerator;
    Map<String, Object> globalViewSegmentation = new ConcurrentHashMap<>();

    static class ViewData {
        String viewID;
        long viewStartTimeSeconds; // if this is 0 then the view is not started yet or was paused
        String viewName;
        boolean isAutoStoppedView = false;//views started with "startAutoStoppedView" would have this as "true". If set to "true" views should be automatically closed when another one is started.
        Map<String, Object> viewSegmentation = new ConcurrentHashMap<>();
    }

    ModuleViews() {
        super();
    }

    @Override
    public void init(InternalConfig config) {
        super.init(config);
        L.v("[ModuleViews] Initializing");
        viewsInterface = new Views();

        setGlobalViewSegmentationInternal(config.views.globalViewSegmentation);

        idGenerator = config.viewIdGenerator;
        config.viewIdProvider = this;
    }

    @Override
    public void deviceIdChanged(String oldDeviceId, boolean withMerge) {
        super.deviceIdChanged(oldDeviceId, withMerge);
        L.d("[ModuleViews] deviceIdChanged: oldDeviceId = " + oldDeviceId + ", withMerge = " + withMerge);
        if (!withMerge) {
            stopAllViewsInternal(null);
        }
    }

    @Override
    public void stop(InternalConfig config, boolean clear) {
        if (config.viewIdProvider == this) {
            config.viewIdProvider = SDKCore.NO_VIEW_IDS;
        }
        viewsInterface = null;
        viewDataMap.clear();
        globalViewSegmentation.clear();
    }

    private void removeReservedKeysFromViewSegmentation(Map<String, Object> segmentation) {
        if (segmentation == null) {
            return;
        }

        for (String key : reservedSegmentationKeysViews) {
            if (segmentation.containsKey(key)) {
                segmentation.remove(key);
                L.w("[ModuleViews] removeReservedKeysAndUnsupportedTypesFromViewSegmentation, You cannot use the key:[" + key + "] in your segmentation since it's reserved by the SDK");
            }
        }
    }

    /**
     * Checks the provided Segmentation by the user. Sanitizes it
     * and transfers the data into an internal Segmentation Object.
     */
    void setGlobalViewSegmentationInternal(@Nullable Map<String, Object> segmentation) {
        L.d("[ModuleViews] setGlobalViewSegmentationInternal, with[" + (segmentation == null ? "null" : segmentation.size()) + "] entries");

        globalViewSegmentation.clear();

        if (segmentation != null && !segmentation.isEmpty()) {
            removeReservedKeysFromViewSegmentation(segmentation);
            Utils.removeInvalidDataFromSegments(segmentation, L);
            globalViewSegmentation.putAll(segmentation);
        }
    }

    public void updateGlobalViewSegmentationInternal(@Nonnull Map<String, Object> segmentation) {
        removeReservedKeysFromViewSegmentation(segmentation);
        Utils.removeInvalidDataFromSegments(segmentation, L);

        globalViewSegmentation.putAll(segmentation);
    }

    private Map<String, Object> createViewEventSegmentation(@Nonnull ViewData vd, boolean firstView, boolean visit, Map<String, Object> customViewSegmentation) {
        ConfigurationProvider limits = internalConfig.getConfigurationProvider();
        Map<String, Object> viewSegmentation = new ConcurrentHashMap<>();
        viewSegmentation.putAll(globalViewSegmentation);
        viewSegmentation.putAll(vd.viewSegmentation);

        if (customViewSegmentation != null) {
            viewSegmentation.putAll(customViewSegmentation);
        }

        viewSegmentation = applyInternalLimits(viewSegmentation, limits);

        viewSegmentation.put(KEY_NAME, UtilsInternalLimits.truncateKey(vd.viewName, limits.getMaxKeyLength(), L, "[ModuleViews] createViewEventSegmentation"));
        if (visit) {
            viewSegmentation.put(KEY_VISIT, KEY_VISIT_VALUE);
        }
        if (firstView) {
            viewSegmentation.put(KEY_START, KEY_START_VALUE);
        }
        viewSegmentation.put(KEY_SEGMENT, internalConfig.getSdkPlatform());
        return viewSegmentation;
    }

    /**
     * Applies the key length, value size and segmentation entry limits of the SDK behavior settings
     * to the segmentation of a view event, before the SDK adds its own keys, which are neither cut
     * nor counted. A key cut to one of the reserved keys is removed, and entries of unsupported
     * types are removed before the entry limit counts, so they take no place under it.
     *
     * @param viewSegmentation the merged segmentation, which this module owns and may change
     * @param limits the settings in effect
     * @return the segmentation within the limits
     */
    private Map<String, Object> applyInternalLimits(@Nonnull Map<String, Object> viewSegmentation, @Nonnull ConfigurationProvider limits) {
        Map<String, Object> truncated = UtilsInternalLimits.truncateSegmentationKeysAndValues(viewSegmentation, limits.getMaxKeyLength(), limits.getMaxValueSize(), L, "[ModuleViews] createViewEventSegmentation");
        for (String reservedKey : reservedSegmentationKeysViews) {
            if (truncated.remove(reservedKey) != null) {
                L.w("[ModuleViews] createViewEventSegmentation, a key truncated to the reserved key [" + reservedKey + "] is removed");
            }
        }

        if (truncated.size() > limits.getMaxSegmentationValues()) {
            Utils.removeInvalidDataFromSegments(truncated, L);
        }
        return UtilsInternalLimits.limitSegmentationEntries(truncated, limits.getMaxSegmentationValues(), L, "[ModuleViews] createViewEventSegmentation");
    }

    private void autoCloseRequiredViews(boolean closeAllViews, Map<String, Object> customViewSegmentation) {
        L.d("[ModuleViews] autoCloseRequiredViews");
        List<String> viewsToRemove = new ArrayList<>();

        for (Map.Entry<String, ViewData> entry : viewDataMap.entrySet()) {
            ViewData vd = entry.getValue();
            if (closeAllViews || vd.isAutoStoppedView) {
                viewsToRemove.add(vd.viewID);
            }
        }

        if (!viewsToRemove.isEmpty()) {
            L.d("[ModuleViews] autoCloseRequiredViews, about to close [" + viewsToRemove.size() + "] views");
        }

        removeReservedKeysFromViewSegmentation(customViewSegmentation);
        viewsToRemove.forEach(s -> stopViewWithIDInternal(s, customViewSegmentation));
    }

    /**
     * Record a view manually, without automatic tracking
     * or tracks a view that is not automatically tracked
     * like a fragment, Message box or a transparent Activity
     * with segmentation if provided. (This is the internal function)
     *
     * @param viewName String - name of the view
     * @param customViewSegmentation Map<String, Object> - segmentation that will be added to the view, set 'null' if none should be added
     * @return Returns link to Countly for call chaining
     */
    @Nullable String startViewInternal(@Nullable String viewName, @Nullable Map<String, Object> customViewSegmentation, boolean viewShouldBeAutomaticallyStopped) {
        if (comesTooLate("[ModuleViews] startViewInternal")) {
            return null;
        }
        ConfigurationProvider configProvider = internalConfig.getConfigurationProvider();
        if (!configProvider.getTrackingEnabled()) {
            L.w("[ModuleViews] startViewInternal, tracking disabled by SDK behavior settings; ignoring");
            L.recordLogCode("w505", HealthCheckCounter.AREA_VIEWS);
            return null;
        }
        if (!configProvider.getViewTrackingEnabled()) {
            L.d("[ModuleViews] startViewInternal, view tracking disabled by SDK behavior settings; ignoring");
            return null;
        }

        if (viewName == null || viewName.isEmpty()) {
            L.w("[ModuleViews] startViewInternal, Trying to record view with null or empty view name, ignoring request");
            L.recordLogCode("w710", HealthCheckCounter.AREA_VIEWS);
            return null;
        }

        removeReservedKeysFromViewSegmentation(customViewSegmentation);

        int segmCount = 0;
        if (customViewSegmentation != null) {
            segmCount = customViewSegmentation.size();
        }
        Session session = internalConfig.sdk.getSession();
        boolean firstView = session != null && session.isActive() && !sessionHasView;
        L.d("[ModuleViews] Recording view with name: [" + viewName + "], previous view ID:[" + currentViewID + "] custom view segment count:[" + segmCount + "], first:[" + firstView + "], autoStop:[" + viewShouldBeAutomaticallyStopped + "]");

        //stop views that should be automatically stopped
        //no segmentation should be used in this case
        autoCloseRequiredViews(false, null);

        ViewData currentViewData = new ViewData();
        currentViewData.viewID = idGenerator.generateId();
        currentViewData.viewName = viewName;
        currentViewData.viewStartTimeSeconds = TimeUtils.uniqueTimestampS();
        currentViewData.isAutoStoppedView = viewShouldBeAutomaticallyStopped;

        viewDataMap.put(currentViewData.viewID, currentViewData);
        previousViewID = currentViewID;
        currentViewID = currentViewData.viewID;

        Map<String, Object> viewSegmentation = createViewEventSegmentation(currentViewData, firstView, true, customViewSegmentation);

        if (firstView) {
            L.d("[ModuleViews] Recording view as the first one in the session. [" + viewName + "]");
            sessionHasView = true;
        }

        recordView(currentViewID, 0.0, viewSegmentation);
        return currentViewData.viewID;
    }

    /**
     * @param viewId the ID of a started view, which is also the ID of its view events
     * @return the name the app passed for the view, {@code null} when no started view has the ID
     */
    @Nullable
    String viewNameFor(@Nullable String viewId) {
        ViewData vd = viewId == null ? null : viewDataMap.get(viewId);
        return vd == null ? null : vd.viewName;
    }

    @Override
    public void onSessionBegan(Session session, InternalConfig config) {
        sessionHasView = false;
    }

    void stopViewWithNameInternal(@Nullable String viewName, @Nullable Map<String, Object> customViewSegmentation) {
        String viewID = validateViewWithName(viewName, "stopViewWithNameInternal");
        if (viewID == null) {
            return;
        }

        stopViewWithIDInternal(viewID, customViewSegmentation);
    }

    void stopViewWithIDInternal(@Nullable String viewID, @Nullable Map<String, Object> customViewSegmentation) {
        if (!isViewTrackingEnabled("stopViewWithIDInternal")) {
            return;
        }

        ViewData vd = validateViewID(viewID, "stopViewWithIDInternal");
        if (vd == null) {
            return;
        }
        removeReservedKeysFromViewSegmentation(customViewSegmentation);

        L.d("[ModuleViews] View [" + vd.viewName + "], id:[" + vd.viewID + "] is getting closed, reporting duration: [" + (TimeUtils.uniqueTimestampS() - vd.viewStartTimeSeconds) + "] s, current timestamp: [" + TimeUtils.uniqueTimestampMs() + "]");
        recordViewEndEvent(vd, customViewSegmentation, "stopViewWithIDInternal");

        viewDataMap.remove(vd.viewID);
    }

    private void recordView(String id, Double duration, Map<String, Object> segmentation) {
        ModuleEvents events = internalConfig.sdk.module(ModuleEvents.class);
        if (events == null) {
            L.e("[ModuleViews] recordView, events module is not initialized");
            return;
        }

        events.recordEventInternal(KEY_VIEW_EVENT, 1, 0.0, duration, segmentation, id);
    }

    private void recordViewEndEvent(ViewData vd, @Nullable Map<String, Object> filteredCustomViewSegmentation, String viewRecordingSource) {
        double lastElapsedDurationSeconds = 0.0;
        //we do sanity check the time component and print error in case of problem
        if (vd.viewStartTimeSeconds < 0) {
            L.e("[ModuleViews] " + viewRecordingSource + ", view start time value is not normal: [" + vd.viewStartTimeSeconds + "], ignoring that duration");
        } else if (vd.viewStartTimeSeconds == 0) {
            L.i("[ModuleViews] " + viewRecordingSource + ", view is either paused or didn't run, ignoring start timestamp");
        } else {
            lastElapsedDurationSeconds = (double) (TimeUtils.uniqueTimestampS() - vd.viewStartTimeSeconds);
        }

        //only record view if the view name is not null
        if (vd.viewName == null) {
            L.e("[ModuleViews] " + viewRecordingSource + " , view has no internal name, ignoring it");
            return;
        }

        Map<String, Object> segments = createViewEventSegmentation(vd, false, false, filteredCustomViewSegmentation);
        recordView(vd.viewID, lastElapsedDurationSeconds, segments);
    }

    void pauseViewWithIDInternal(String viewID) {
        if (!isViewTrackingEnabled("pauseViewWithIDInternal")) {
            return;
        }

        ViewData vd = validateViewID(viewID, "pauseViewWithIDInternal");
        if (vd == null) {
            return;
        }

        L.d("[ModuleViews] pauseViewWithIDInternal, pausing view for ID:[" + viewID + "], name:[" + vd.viewName + "]");

        if (vd.viewStartTimeSeconds == 0) {
            L.w("[ModuleViews] pauseViewWithIDInternal, pausing a view that is already paused. ID:[" + viewID + "], name:[" + vd.viewName + "]");
            L.recordLogCode("w731", HealthCheckCounter.AREA_VIEWS);
            return;
        }

        recordViewEndEvent(vd, null, "pauseViewWithIDInternal");

        vd.viewStartTimeSeconds = 0;
    }

    void resumeViewWithIDInternal(String viewID) {
        if (!isViewTrackingEnabled("resumeViewWithIDInternal")) {
            return;
        }

        ViewData vd = validateViewID(viewID, "resumeViewWithIDInternal");
        if (vd == null) {
            return;
        }

        L.d("[ModuleViews] resumeViewWithIDInternal, resuming view for ID:[" + viewID + "], name:[" + vd.viewName + "]");

        if (vd.viewStartTimeSeconds > 0) {
            L.w("[ModuleViews] resumeViewWithIDInternal, resuming a view that is already running. ID:[" + viewID + "], name:[" + vd.viewName + "]");
            L.recordLogCode("w731", HealthCheckCounter.AREA_VIEWS);
            return;
        }

        vd.viewStartTimeSeconds = TimeUtils.uniqueTimestampS();
    }

    void stopAllViewsInternal(Map<String, Object> viewSegmentation) {
        L.d("[ModuleViews] stopAllViewsInternal");
        if (!isViewTrackingEnabled("stopAllViewsInternal")) {
            return;
        }

        autoCloseRequiredViews(true, viewSegmentation);
    }

    /**
     * Whether the SDK behavior settings allow view tracking. While they do not, stopping, pausing
     * and resuming views is ignored, so every view keeps its state until view tracking is allowed again.
     *
     * @param function the ignored call, for the log
     * @return {@code true} when view tracking is enabled
     */
    private boolean isViewTrackingEnabled(@Nonnull String function) {
        if (internalConfig.getConfigurationProvider().getViewTrackingEnabled()) {
            return true;
        }

        L.d("[ModuleViews] " + function + ", view tracking is disabled by the SDK behavior settings, ignoring the call");
        return false;
    }

    private ViewData validateViewID(String viewID, String function) {
        if (viewID == null || viewID.isEmpty()) {
            L.w("[ModuleViews] validateViewID, " + function + ", Trying to process view with null or empty view ID, ignoring request");
            L.recordLogCode("w700", HealthCheckCounter.AREA_VIEWS);
            return null;
        }

        if (!viewDataMap.containsKey(viewID)) {
            L.w("[ModuleViews] validateViewID, " + function + ",  there is no view with the provided view id");
            L.recordLogCode("w730", HealthCheckCounter.AREA_VIEWS);
            return null;
        }

        ViewData vd = viewDataMap.get(viewID);
        if (vd == null) {
            L.e("[ModuleViews] validateViewID, " + function + ",  view id:[" + viewID + "] has a 'null' value. This should not be happening");
        }

        return vd;
    }

    private String validateViewWithName(String viewName, String function) {
        if (viewName == null || viewName.isEmpty()) {
            L.w("[ModuleViews] " + function + ", Trying to process the view with null or empty view name, ignoring request");
            L.recordLogCode("w700", HealthCheckCounter.AREA_VIEWS);
            return null;
        }

        String viewID = null;

        for (Map.Entry<String, ViewData> entry : viewDataMap.entrySet()) {
            ViewData vd = entry.getValue();
            if (vd != null && viewName.equals(vd.viewName)) {
                viewID = entry.getKey();
            }
        }

        if (viewID == null) {
            L.w("[ModuleViews] " + function + ", No view entry found with the provided name :[" + viewName + "]");
            L.recordLogCode("w730", HealthCheckCounter.AREA_VIEWS);
        }

        return viewID;
    }

    void addSegmentationToViewWithNameInternal(@Nullable String viewName, @Nullable Map<String, Object> viewSegmentation) {
        String viewID = validateViewWithName(viewName, "addSegmentationToViewWithNameInternal");
        if (viewID == null) {
            return;
        }
        addSegmentationToViewWithIDInternal(viewID, viewSegmentation);
    }

    private void addSegmentationToViewWithIDInternal(String viewID, Map<String, Object> viewSegmentation) {
        ViewData vd = validateViewID(viewID, "addSegmentationToViewWithIdInternal");
        if (vd == null) {
            return;
        }

        if (viewSegmentation == null || viewSegmentation.isEmpty()) {
            L.w("[ModuleViews] addSegmentationToViewWithIdInternal, Trying to add segmentation with null or empty view segmentation, ignoring request");
            L.recordLogCode("w700", HealthCheckCounter.AREA_VIEWS);
            return;
        }
        removeReservedKeysFromViewSegmentation(viewSegmentation);
        vd.viewSegmentation.putAll(viewSegmentation);
    }

    public @Nonnull String getCurrentViewId() {
        return currentViewID == null ? "" : currentViewID;
    }

    public @Nonnull String getPreviousViewId() {
        return previousViewID == null ? "" : previousViewID;
    }

    public class Views {

        /**
         * The interface a call goes to: this one while its module runs, the running module's when
         * this one was handed out before that started or kept from one that stopped, and
         * {@code null} while the feature does not run.
         *
         * @param call the call, for the log line
         * @return the interface, {@code null} for none
         */
        private Views target(String call) {
            ModuleViews running = runningInstance(call);
            return running == null ? null : running.viewsInterface;
        }

        /**
         * Record a view manually, without automatic tracking
         * or tracks a view that is not automatically tracked
         * like a fragment, Message box or a transparent Activity
         *
         * @param viewName String - name of the view
         * @return Returns View ID
         */
        public String startAutoStoppedView(@Nonnull String viewName) {
            Views target = target("[Views] startAutoStoppedView");
            if (target != this) {
                if (target == null) {
                    return null;
                }
                return target.startAutoStoppedView(viewName);
            }
            synchronized (Countly.instance()) {
                return startAutoStoppedView(viewName, null);
            }
        }

        /**
         * Record a view manually, without automatic tracking
         * or tracks a view that is not automatically tracked
         * like a fragment, Message box or a transparent Activity
         * with segmentation. (This is the main function that is used)
         *
         * @param viewName String - name of the view
         * @param viewSegmentation Map<String, Object> - segmentation that will be added to the view, set 'null' if none should be added
         * @return String - view ID
         */
        public String startAutoStoppedView(@Nonnull String viewName, @Nullable Map<String, Object> viewSegmentation) {
            Views target = target("[Views] startAutoStoppedView");
            if (target != this) {
                if (target == null) {
                    return null;
                }
                return target.startAutoStoppedView(viewName, viewSegmentation);
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling startAutoStoppedView [" + viewName + "] sg[" + viewSegmentation + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "startAuto");
                return startViewInternal(viewName, viewSegmentation, true);
            }
        }

        /**
         * Starts a view which would not close automatically (For multi view tracking)
         *
         * @param viewName - String
         * @return String - View ID
         */
        public @Nullable String startView(@Nonnull String viewName) {
            Views target = target("[Views] startView");
            if (target != this) {
                if (target == null) {
                    return null;
                }
                return target.startView(viewName);
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling startView vn[" + viewName + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "start");
                return startViewInternal(viewName, null, false);
            }
        }

        /**
         * Starts a view which would not close automatically (For multi view tracking)
         *
         * @param viewName String - name of the view
         * @param viewSegmentation Map<String, Object> - segmentation that will be added to the view, set 'null' if none should be added
         * @return String - View ID
         */
        public @Nullable String startView(@Nonnull String viewName, @Nullable Map<String, Object> viewSegmentation) {
            Views target = target("[Views] startView");
            if (target != this) {
                if (target == null) {
                    return null;
                }
                return target.startView(viewName, viewSegmentation);
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling startView vn[" + viewName + "] sg[" + viewSegmentation + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "start");
                return startViewInternal(viewName, viewSegmentation, false);
            }
        }

        /**
         * Stops a view with the given name if it was open
         *
         * @param viewName String - view name
         */
        public void stopViewWithName(@Nonnull String viewName) {
            Views target = target("[Views] stopViewWithName");
            if (target != this) {
                if (target != null) {
                    target.stopViewWithName(viewName);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling stopViewWithName vn[" + viewName + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "stop");
                stopViewWithNameInternal(viewName, null);
            }
        }

        /**
         * Stops a view with the given name if it was open
         *
         * @param viewName String - view name
         * @param viewSegmentation Map<String, Object> - view segmentation
         */
        public void stopViewWithName(@Nonnull String viewName, @Nullable Map<String, Object> viewSegmentation) {
            Views target = target("[Views] stopViewWithName");
            if (target != this) {
                if (target != null) {
                    target.stopViewWithName(viewName, viewSegmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling stopViewWithName vn[" + viewName + "] sg[" + viewSegmentation + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "stop");
                stopViewWithNameInternal(viewName, viewSegmentation);
            }
        }

        /**
         * Stops a view with the given ID if it was open
         *
         * @param viewID String - view ID
         */
        public void stopViewWithID(@Nonnull String viewID) {
            Views target = target("[Views] stopViewWithID");
            if (target != this) {
                if (target != null) {
                    target.stopViewWithID(viewID);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling stopViewWithID vi[" + viewID + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "stop");
                stopViewWithIDInternal(viewID, null);
            }
        }

        /**
         * Stops a view with the given ID if it was open
         *
         * @param viewID String - view ID
         * @param viewSegmentation Map<String, Object> - view segmentation
         */
        public void stopViewWithID(@Nonnull String viewID, @Nullable Map<String, Object> viewSegmentation) {
            Views target = target("[Views] stopViewWithID");
            if (target != this) {
                if (target != null) {
                    target.stopViewWithID(viewID, viewSegmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling stopViewWithID vi[" + viewID + "] sg[" + viewSegmentation + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "stop");
                stopViewWithIDInternal(viewID, viewSegmentation);
            }
        }

        /**
         * Pauses a view with the given ID
         *
         * @param viewID String - view ID
         */
        public void pauseViewWithID(@Nonnull String viewID) {
            Views target = target("[Views] pauseViewWithID");
            if (target != this) {
                if (target != null) {
                    target.pauseViewWithID(viewID);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling pauseViewWithID vi[" + viewID + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "pause");
                pauseViewWithIDInternal(viewID);
            }
        }

        /**
         * Resumes a view with the given ID
         *
         * @param viewID String - view ID
         */
        public void resumeViewWithID(@Nonnull String viewID) {
            Views target = target("[Views] resumeViewWithID");
            if (target != this) {
                if (target != null) {
                    target.resumeViewWithID(viewID);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling resumeViewWithID vi[" + viewID + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "resume");
                resumeViewWithIDInternal(viewID);
            }
        }

        /**
         * Stops all views and records a segmentation if set
         *
         * @param viewSegmentation Map<String, Object> - view segmentation
         */
        public void stopAllViews(@Nullable Map<String, Object> viewSegmentation) {
            Views target = target("[Views] stopAllViews");
            if (target != this) {
                if (target != null) {
                    target.stopAllViews(viewSegmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling stopAllViews sg[" + viewSegmentation + "]");
                L.recordUsage(HealthCheckCounter.AREA_VIEWS, "stopAll");
                stopAllViewsInternal(viewSegmentation);
            }
        }

        /**
         * Adds segmentation to a view with the given name
         *
         * @param viewName String
         * @param viewSegmentation Map<String, Object>
         */
        public void addSegmentationToViewWithName(@Nonnull String viewName, @Nullable Map<String, Object> viewSegmentation) {
            Views target = target("[Views] addSegmentationToViewWithName");
            if (target != this) {
                if (target != null) {
                    target.addSegmentationToViewWithName(viewName, viewSegmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling addSegmentationToViewWithName vn[" + viewName + "] sg[" + viewSegmentation + "]");
                addSegmentationToViewWithNameInternal(viewName, viewSegmentation);
            }
        }

        /**
         * Adds segmentation to a view with the given ID
         *
         * @param viewId String
         * @param viewSegmentation Map<String, Object>
         */
        public void addSegmentationToViewWithID(@Nonnull String viewId, @Nullable Map<String, Object> viewSegmentation) {
            Views target = target("[Views] addSegmentationToViewWithID");
            if (target != this) {
                if (target != null) {
                    target.addSegmentationToViewWithID(viewId, viewSegmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling addSegmentationToViewWithID vi[" + viewId + "] sg[" + viewSegmentation + "]");
                addSegmentationToViewWithIDInternal(viewId, viewSegmentation);
            }
        }

        /**
         * Set a segmentation to be recorded with all views
         *
         * @param segmentation Map<String, Object> - global view segmentation
         */
        public void setGlobalViewSegmentation(@Nullable Map<String, Object> segmentation) {
            Views target = target("[Views] setGlobalViewSegmentation");
            if (target != this) {
                if (target != null) {
                    target.setGlobalViewSegmentation(segmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling setGlobalViewSegmentation sg[" + (segmentation == null ? null : segmentation.size()) + "]");

                setGlobalViewSegmentationInternal(segmentation);
            }
        }

        /**
         * Updates the global segmentation for views
         *
         * @param segmentation Map<String, Object> - global view segmentation
         */
        public void updateGlobalViewSegmentation(@Nullable Map<String, Object> segmentation) {
            Views target = target("[Views] updateGlobalViewSegmentation");
            if (target != this) {
                if (target != null) {
                    target.updateGlobalViewSegmentation(segmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Views] Calling updateGlobalViewSegmentation sg[" + (segmentation == null ? null : segmentation.size()) + "]");

                if (segmentation == null) {
                    L.w("[View] When updating segmentation values, they can't be 'null'.");
                    L.recordLogCode("w700", HealthCheckCounter.AREA_VIEWS);
                    return;
                }

                updateGlobalViewSegmentationInternal(segmentation);
            }
        }
    }
}
