package ly.count.sdk.java.internal.ai;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * A model call or a run that an adapter observes, from its start. Whose it is, is settled on the thread that starts it,
 * because the record is often written later, on another thread or while the app serves another user. It is recorded only
 * while the SDK that ran at its start still does and has the same user, so it never reaches another one, and only when
 * the consent for events was given all the time.
 */
public final class AiStartedCall {

    private final ModuleAi module;
    private final String adapter;
    private final String adapterVersion;
    private final String deviceId;
    private final String runId;
    private int startedIn;
    private boolean kept = false;

    /**
     * Keeps what was settled at the start.
     *
     * @param module the module of the SDK that runs
     * @param adapter the name of the adapter
     * @param adapterVersion the version of the adapter artifact
     * @param deviceId the device ID in backend mode, {@code null} otherwise
     * @param runId the run ID
     * @param startedIn the period of the module that the call started in
     */
    AiStartedCall(@Nonnull ModuleAi module, @Nonnull String adapter, @Nonnull String adapterVersion, @Nullable String deviceId, @Nonnull String runId, int startedIn) {
        this.module = module;
        this.adapter = adapter;
        this.adapterVersion = adapterVersion;
        this.deviceId = deviceId;
        this.runId = runId;
        this.startedIn = startedIn;
    }

    /**
     * The device ID the call is recorded for.
     *
     * @return the device ID, {@code null} outside backend mode
     */
    @Nullable
    public String deviceId() {
        return deviceId;
    }

    /**
     * The ID of the run the call belongs to.
     *
     * @return the run ID
     */
    @Nonnull
    public String runId() {
        return runId;
    }

    /**
     * Has the SDK finish calls that are not recorded yet: when it stops, before its user changes, when the consent for
     * events is removed, or when the app dropped the object that it reads the answer from. Calling this again replaces
     * that object. When the SDK has stopped since the start, it finishes them at once.
     * <p>
     * A call starts with the first time: when the user or the consent changed since {@link AiAdapterCalls#start}, it belongs to
     * the user of this moment. So call this before the library sends the request.
     *
     * @param calls the calls, which must not refer to that object themselves
     * @param readByApp the object the app reads the answer from, {@code null} while only the adapter waits for it
     */
    public void keep(@Nonnull AiOpenCalls calls, @Nullable Object readByApp) {
        inOnePiece(() -> {
            if (!kept) {
                kept = true;
                startedIn = module.currentPeriod();
            }
            module.keep(calls, readByApp);
        });
    }

    /**
     * Ends {@link #keep(AiOpenCalls, Object)}, as everything of these calls is recorded.
     *
     * @param calls the calls
     */
    public void forget(@Nonnull AiOpenCalls calls) {
        module.forget(calls);
    }

    /**
     * Runs a step as one piece: a stop, a change of the user or a removed consent on another thread comes before it or after
     * it. An adapter notes that a call is over and records it in one step, because a user change in between would find neither
     * an open call nor its record. The prompt callback of the app runs after the step.
     *
     * @param step the step, which must not run code of the app; no thread may hold a lock that a step takes when it calls this
     */
    public void inOnePiece(@Nonnull Runnable step) {
        module.inOnePiece(step);
    }

    /**
     * Records a model call for the user and the run of its start, unless it names its own. A blank device ID names nobody.
     *
     * @param interaction the model call
     * @return the IDs of the recorded generation, {@code null} when nothing was recorded
     */
    @Nullable
    public AiPromptInfo recordInteraction(@Nonnull AiInteraction interaction) {
        interaction.deviceId = deviceId(interaction.deviceId);
        interaction.runId = interaction.runId != null ? interaction.runId : runId;
        AiPromptInfo[] info = new AiPromptInfo[1];
        try {
            inOnePiece(() -> info[0] = module.recordInteraction(interaction, adapter, adapter, adapterVersion, startedIn));
        } catch (RuntimeException e) {
            AiAdapterCalls.logError(adapter, e);
        }
        return info[0];
    }

    /**
     * Records tool calls that no model asked for, for the user of their start, unless they name their own. A blank device ID
     * names nobody.
     *
     * @param run the run and its tool calls
     */
    public void recordToolCalls(@Nonnull AiToolRun run) {
        run.deviceId = deviceId(run.deviceId);
        try {
            inOnePiece(() -> module.recordToolCalls(run, adapter, adapter, adapterVersion, startedIn));
        } catch (RuntimeException e) {
            AiAdapterCalls.logError(adapter, e);
        }
    }

    /**
     * Whose a call is. The device ID provider of the app is asked only at the start, on the thread of the app.
     *
     * @param given the device ID that the call names, {@code null} or blank for none
     * @return that one, else the one of the start
     */
    @Nullable
    private String deviceId(@Nullable String given) {
        return given == null || given.trim().isEmpty() ? deviceId : given;
    }
}
