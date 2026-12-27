package ly.count.sdk.java.internal;

import ly.count.sdk.java.Config;

public class ModuleSessions extends ModuleBase {
    /**
     * Current Session instance
     */
    private SessionImpl session = null;
    private TimedEvents timedEvents;

    public SessionImpl getSession() {
        return session;
    }

    public synchronized SessionImpl session(InternalConfig config, Long id) {
        if (session == null) {
            session = new SessionImpl(config, id);
        }
        return session;
    }

    public synchronized void forgetSession() {
        session = null;
    }

    @Override
    public void initFinished(final InternalConfig config) {
        try {
            timedEvents = Storage.read(config, new TimedEvents());
            if (timedEvents == null) {
                timedEvents = new TimedEvents();
            }
        } catch (Throwable e) {
            L.e("[ModuleSessions] initFinished,  Cannot happen" + e);
            timedEvents = new TimedEvents();
        }
    }

    @Override
    protected void onTimer() {
        ConfigurationProvider configProvider = internalConfig.getConfigurationProvider();
        if (!configProvider.getTrackingEnabled() || !configProvider.getSessionTrackingEnabled()) {
            L.d("[ModuleSessions] onTimer, session tracking disabled by SDK behavior settings; skipping update");
            return;
        }
        SessionImpl running = getSession();
        if (!internalConfig.isBackendModeEnabled() && isActive() && running != null && running.isActive()) {
            L.i("[ModuleSessions] onTimer, updating session");
            running.updateAutomatically();
        }
    }

    @Override
    public void stop(InternalConfig config, boolean clear) {
        if (!clear) {
            Storage.pushAsync(config, timedEvents);
        }
        timedEvents = null;

        if (clear) {
            config.sdk.sdkStorage.storablePurge(config, SessionImpl.getStoragePrefix());
        }
    }

    /**
     * Handles one single case of device id change with auto sessions handling, see first {@code if} here. The session of the next
     * user begins when the consent allows it:
     *
     * @see ModuleDeviceIdCore#deviceIdChanged(String, boolean)
     */
    @Override
    public void deviceIdChanged(String oldDeviceId, boolean withMerge) {
        Config.DID deviceId = internalConfig.getDeviceId();
        L.d("[ModuleSessions] deviceIdChanged, " + deviceId + ", old " + oldDeviceId);
        //the session of an undecided user began for the new device ID, the one before was forgotten with its user
        if (!withMerge && session != null && session.isActive() && !internalConfig.sdk.isConsentUndecided()) {
            L.d("[ModuleSessions] deviceIdChanged, Ending session because device id was unset from [" + oldDeviceId + "]");
            session.endAutomatically(null, null, oldDeviceId);
        }
        
        if (deviceId != null && oldDeviceId != null && (session == null || !session.isActive()) && !withMerge && internalConfig.sdk.hasConsentForFeature(CoreFeature.Sessions)) {
            session(internalConfig, null).beginAutomatically();
        }
    }

    public TimedEvents timedEvents() {
        return timedEvents;
    }
}
