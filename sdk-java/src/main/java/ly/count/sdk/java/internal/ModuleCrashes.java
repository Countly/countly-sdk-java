package ly.count.sdk.java.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.Crash;
import ly.count.sdk.java.CrashProcessor;

/**
 * Crash reporting functionality
 */

public class ModuleCrashes extends ModuleBase {

    protected long started = 0;

    protected InternalConfig config;
    private final Object crashHandlerLock = new Object();
    //guarded by crashHandlerLock
    private Thread.UncaughtExceptionHandler previousHandler = null;
    //guarded by crashHandlerLock
    private Thread.UncaughtExceptionHandler installedHandler = null;
    //written under crashHandlerLock
    private volatile boolean stopped = false;
    protected CrashProcessor crashProcessor = null;
    //guarded by itself, as breadcrumbs are added on any thread and taken on the crash handler thread
    protected final List<String> logs = new ArrayList<>();

    Crashes crashInterface;

    @Override
    public void init(InternalConfig config) {
        super.init(config);
        this.config = config;
        if (config.getCrashProcessorClass() != null) {
            try {
                Class cls = Class.forName(config.getCrashProcessorClass());
                crashProcessor = (CrashProcessor) cls.getConstructors()[0].newInstance();
            } catch (Throwable t) {
                L.e("[ModuleCrash] Cannot instantiate CrashProcessor" + t);
            }
        }
        crashInterface = new Crashes();
    }

    @Override
    public void stop(InternalConfig config, boolean clear) {
        try {
            restoreUncaughtExceptionHandler();
            if (clear) {
                config.sdk.sdkStorage.storablePurge(config, CrashImpl.getStoragePrefix());
            }
        } catch (Throwable t) {
            L.e("[ModuleCrash] Exception while stopping crash reporting" + t);
        }
        synchronized (logs) {
            logs.clear();
        }
        crashInterface = null;
    }

    /**
     * Clears the breadcrumbs when the device ID changes without merge, so that no crash of the next user has them.
     */
    @Override
    protected void deviceIdChanged(String oldDeviceId, boolean withMerge) {
        super.deviceIdChanged(oldDeviceId, withMerge);
        if (!withMerge) {
            L.d("[ModuleCrash] deviceIdChanged, the device ID changed without merge, clearing the breadcrumbs");
            synchronized (logs) {
                logs.clear();
            }
        }
    }

    @Override
    public void initFinished(final InternalConfig config) {
        installUncaughtExceptionHandlerIfEnabled("initFinished");
        started = System.nanoTime();
    }

    /**
     * Installs the uncaught exception handler when a server response enabled automatic crash
     * reporting and it is not installed yet.
     *
     * @param config configuration of the running SDK
     */
    @Override
    protected void onSdkConfigurationChanged(InternalConfig config) {
        installUncaughtExceptionHandlerIfEnabled("onSdkConfigurationChanged");
    }

    /**
     * Installs the uncaught exception handler once, while crash reporting has consent and the SDK
     * behavior settings enable both crash reporting and automatic crash reporting. An installed
     * handler stays until the module stops and checks both settings again for every crash.
     *
     * @param caller the calling function, for the log
     */
    private void installUncaughtExceptionHandlerIfEnabled(@Nonnull String caller) {
        if (stopped) {
            return;
        }

        if (!isAutomaticCrashReportingEnabled()) {
            L.d("[ModuleCrash] " + caller + ", automatic crash reporting is disabled, the uncaught exception handler is not installed");
            return;
        }

        if (!internalConfig.sdk.hasConsentForFeature(CoreFeature.CrashReporting)) {
            L.d("[ModuleCrash] " + caller + ", crash reporting has no consent, the uncaught exception handler is not installed");
            return;
        }

        boolean installed = false;
        synchronized (crashHandlerLock) {
            if (installedHandler == null && !stopped) {
                previousHandler = Thread.getDefaultUncaughtExceptionHandler();
                installedHandler = createUncaughtExceptionHandler(previousHandler);
                Thread.setDefaultUncaughtExceptionHandler(installedHandler);
                installed = true;
            }
        }

        if (installed) {
            L.d("[ModuleCrash] " + caller + ", installed the uncaught exception handler");
        }
    }

    /**
     * Whether the SDK behavior settings enable both crash reporting and automatic crash reporting.
     *
     * @return {@code true} when unhandled crashes may be recorded
     */
    private boolean isAutomaticCrashReportingEnabled() {
        ConfigurationProvider configProvider = internalConfig.getConfigurationProvider();
        return configProvider.getCrashReportingEnabled() && configProvider.getAutomaticCrashReportingEnabled();
    }

    /**
     * Builds the handler that records an unhandled crash, while the module runs and the SDK behavior
     * settings enable automatic crash reporting, and then always hands the crash to the handler it replaced.
     * While the crash is reported, the health check counts no method usage and no log codes; the
     * crash itself is counted as a stored number that the health check of the next start reports.
     *
     * @param previous the handler to hand every crash to, {@code null} for none
     * @return the handler
     */
    @Nonnull
    private Thread.UncaughtExceptionHandler createUncaughtExceptionHandler(@Nullable final Thread.UncaughtExceptionHandler previous) {
        return (thread, throwable) -> {
            try {
                if (isActive() && !stopped && isAutomaticCrashReportingEnabled()) {
                    L.stopHealthCheckRecordingForCrash();
                    try {
                        if (recordExceptionInternal(throwable, false, null, null)) {
                            internalConfig.storageProvider.incrementAutomaticCrashCount();
                        }
                    } finally {
                        L.resumeHealthCheckRecordingAfterCrash();
                    }
                }
            } catch (Throwable recordFailure) {
                L.e("[ModuleCrash] uncaughtException, failed to record the crash, [" + recordFailure + "]");
            } finally {
                if (previous != null) {
                    previous.uncaughtException(thread, throwable);
                }
            }
        };
    }

    /**
     * Stops the installed handler from recording and puts back the handler it replaced, if it is
     * still the default one. A handler installed over it keeps it in the chain, where it only hands
     * crashes on.
     */
    private void restoreUncaughtExceptionHandler() {
        String outcome = null;
        synchronized (crashHandlerLock) {
            stopped = true;
            if (installedHandler != null) {
                if (Thread.getDefaultUncaughtExceptionHandler() == installedHandler) {
                    Thread.setDefaultUncaughtExceptionHandler(previousHandler);
                    outcome = "restored the uncaught exception handler it replaced";
                } else {
                    outcome = "another uncaught exception handler was installed over this one, which stays in the chain and only hands crashes on";
                }
                installedHandler = null;
                previousHandler = null;
            }
        }

        if (outcome != null) {
            L.d("[ModuleCrash] stop, " + outcome);
        }
    }

    /**
     * Records a crash, unless the SDK behavior settings turn crash reporting off, backend mode is
     * on, or there is no throwable.
     *
     * @param t the throwable
     * @param handled whether the app handled it
     * @param segments custom segmentation, {@code null} for none
     * @param legacyCrashName the name of the deprecated crash report call, {@code null} for none
     * @return whether the crash was stored for sending
     */
    protected boolean recordExceptionInternal(Throwable t, boolean handled, Map<String, Object> segments, String legacyCrashName) {
        ConfigurationProvider configProvider = internalConfig.getConfigurationProvider();
        if (!configProvider.getTrackingEnabled()) {
            L.w("[ModuleCrash] recordExceptionInternal, tracking disabled by SDK behavior settings; ignoring");
            L.recordLogCode("w505", HealthCheckCounter.AREA_CRASHES);
            return false;
        }
        if (!configProvider.getCrashReportingEnabled()) {
            L.d("[ModuleCrash] recordExceptionInternal, crash reporting disabled by SDK behavior settings; ignoring");
            return false;
        }
        if (config.isBackendModeEnabled()) {
            L.w("[ModuleCrash] recordExceptionInternal, Skipping crash, backend mode is enabled!");
            return false;
        }

        if (t == null) {
            L.w("[ModuleCrash] recordExceptionInternal, Throwable cannot be null");
            L.recordLogCode("w700", HealthCheckCounter.AREA_CRASHES);
            return false;
        }

        CrashImpl crash = new CrashImpl(L).addThrowable(t).setFatal(!handled).addSegments(segments);

        // Guard was inverted: a real name was never applied and an empty one was sent as '_name:""'.
        if (!Utils.isEmptyOrNull(legacyCrashName)) {
            crash.setName(legacyCrashName);
        }

        boolean recorded = !comesTooLate("[ModuleCrash] recordExceptionInternal") && onCrash(config, crash) != null;
        if (recorded && handled && config.sdk != null) {
            ModuleContent content = config.sdk.module(ModuleContent.class);
            if (content != null) {
                content.onContentTrigger(ContentTriggers.Trigger.of(ContentTriggers.KEY_CRASH));
            }
        }
        return recorded;
    }

    public CrashImpl onCrash(InternalConfig config, CrashImpl crash) {
        long running = started == 0 ? 0 : TimeUtils.nsToMs(System.nanoTime() - started);
        crash.putMetrics(running / TimeUtils.MS_IN_SECOND);

        if (!crash.getData().has("_os")) {
            L.w("[ModuleCrash] onCrash, While recording an exception 'OS name' was either null or empty");
        }

        if (!crash.getData().has("_app_version")) {
            L.w("[ModuleCrash] onCrash, While recording an exception 'App version' was either null or empty");
        }

        synchronized (logs) {
            if (!logs.isEmpty()) {
                crash.setLogs(logs.toArray(new String[0]));
                logs.clear();
            }
        }

        L.i("[ModuleCrash] onCrash: " + crash.getJSON());

        if (crashProcessor != null) {
            try {
                Crash result = crashProcessor.process(crash);

                if (result == null) {
                    L.i("[ModuleCrash] Crash is set to be ignored by CrashProcessor#process(Crash) " + crashProcessor);
                    Storage.remove(config, crash);
                    return null;
                }
            } catch (Throwable t) {
                L.e("[ModuleCrash] Error when calling CrashProcessor#process(Crash)" + t);
            }
        }

        //after the processor, so it matches against the whole crash and what it adds is limited too
        crash.applyInternalLimits(config.getConfigurationProvider(), "[ModuleCrash] onCrash");
        if (!Storage.push(config, crash)) {
            L.w("[ModuleCrash] Couldn't persist a crash, so dumping it here: " + crash.getJSON());
            L.recordLogCode("w504");
        } else {
            SDKCore.instance.onSignal(config, SDKCore.Signal.Crash.getIndex(), crash.storageId().toString());
        }
        return crash;
    }

    protected void addBreadcrumbInternal(String record) {
        if (Utils.isEmptyOrNull(record)) {
            L.w("[ModuleCrash] addBreadcrumbInternal, record cannot be null or empty");
            L.recordLogCode("w700", HealthCheckCounter.AREA_CRASHES);
            return;
        }

        ConfigurationProvider configProvider = internalConfig.getConfigurationProvider();
        String breadcrumb = UtilsInternalLimits.truncateValue(record, configProvider.getMaxValueSize(), L, "[ModuleCrash] addBreadcrumbInternal");

        int maxBreadcrumbCount = configProvider.getMaxBreadcrumbCount();
        synchronized (logs) {
            //a loop, as the limit can shrink while breadcrumbs are kept
            while (!logs.isEmpty() && logs.size() >= maxBreadcrumbCount) {
                logs.remove(0);
            }

            logs.add(breadcrumb);
        }
    }

    public class Crashes {

        /**
         * The interface a call goes to: this one while its module runs, the running module's when
         * this one was handed out before that started or kept from one that stopped, and
         * {@code null} while the feature does not run.
         *
         * @param call the call, for the log line
         * @return the interface, {@code null} for none
         */
        private Crashes target(String call) {
            ModuleCrashes running = runningInstance(call);
            return running == null ? null : running.crashInterface;
        }

        /**
         * Add crash breadcrumb like log record to the log that will be sent together with crash report
         *
         * @param record String a bread crumb for the crash report
         */
        public void addCrashBreadcrumb(String record) {
            Crashes target = target("[Crashes] addCrashBreadcrumb");
            if (target != this) {
                if (target != null) {
                    target.addCrashBreadcrumb(record);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.i("[Crashes] Adding crash breadcrumb");
                L.recordUsage(HealthCheckCounter.AREA_CRASHES, "log");
                addBreadcrumbInternal(record);
            }
        }

        /**
         * Log handled exception to report it to server as non-fatal crash
         *
         * @param exception Throwable to log
         */
        public void recordHandledException(Throwable exception) {
            Crashes target = target("[Crashes] recordHandledException");
            if (target != this) {
                if (target != null) {
                    target.recordHandledException(exception);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.recordUsage(HealthCheckCounter.AREA_CRASHES, "record");
                recordExceptionInternal(exception, true, null, null);
            }
        }

        /**
         * Log unhandled exception to report it to server as fatal crash
         *
         * @param exception Throwable to log
         */
        public void recordUnhandledException(Throwable exception) {
            Crashes target = target("[Crashes] recordUnhandledException");
            if (target != this) {
                if (target != null) {
                    target.recordUnhandledException(exception);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.recordUsage(HealthCheckCounter.AREA_CRASHES, "record");
                recordExceptionInternal(exception, false, null, null);
            }
        }

        /**
         * Log handled exception to report it to server as non-fatal crash
         *
         * @param exception Throwable to log
         */
        public void recordHandledException(final Throwable exception, final Map<String, Object> customSegmentation) {
            Crashes target = target("[Crashes] recordHandledException");
            if (target != this) {
                if (target != null) {
                    target.recordHandledException(exception, customSegmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.recordUsage(HealthCheckCounter.AREA_CRASHES, "record");
                recordExceptionInternal(exception, true, customSegmentation, null);
            }
        }

        /**
         * Log unhandled exception to report it to server as fatal crash
         *
         * @param exception Throwable to log
         */
        public void recordUnhandledException(final Throwable exception, final Map<String, Object> customSegmentation) {
            Crashes target = target("[Crashes] recordUnhandledException");
            if (target != this) {
                if (target != null) {
                    target.recordUnhandledException(exception, customSegmentation);
                }
                return;
            }
            synchronized (Countly.instance()) {
                L.recordUsage(HealthCheckCounter.AREA_CRASHES, "record");
                recordExceptionInternal(exception, false, customSegmentation, null);
            }
        }
    }
}
