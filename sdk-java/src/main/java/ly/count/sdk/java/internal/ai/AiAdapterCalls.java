package ly.count.sdk.java.internal.ai;

import java.util.List;
import java.util.Map;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.Log;
import ly.count.sdk.java.internal.SDKCore;

/**
 * The entry of the Countly AI adapter artifacts (OpenAI, Anthropic, LangChain4j) into the SDK. Apps record through
 * {@code Countly.instance().ai()} instead. Calls made while the SDK does not run are not recorded.
 */
public final class AiAdapterCalls {

    private AiAdapterCalls() {
    }

    /**
     * Starts a model call or a run that an adapter observes. Call it on the app's own thread: it asks the providers of the
     * device ID and the run ID, whose answers are only right there.
     *
     * @param adapter the name of the adapter, sent as sdk_adapter
     * @param adapterVersion the version of the adapter artifact, sent as sdk_version
     * @param deviceId the device ID the app gave for the call, {@code null} for none
     * @param runId the run ID the app or the library gave, {@code null} for none
     * @return the started call, {@code null} while the SDK does not run
     */
    @Nullable
    public static AiStartedCall start(@Nonnull String adapter, @Nonnull String adapterVersion, @Nullable String deviceId, @Nullable String runId) {
        ModuleAi module = runningModule();
        return module == null ? null : module.start(adapter, adapterVersion, deviceId, runId);
    }

    /**
     * Records one model call that an adapter observed.
     *
     * @param adapter the name of the adapter, sent as sdk_adapter
     * @param adapterVersion the version of the adapter artifact, sent as sdk_version
     * @param interaction the model call
     * @return the IDs of the recorded generation, {@code null} when nothing was recorded
     */
    @Nullable
    public static AiPromptInfo recordInteraction(@Nonnull String adapter, @Nonnull String adapterVersion, @Nonnull AiInteraction interaction) {
        ModuleAi module = runningModule();
        if (module == null) {
            return null;
        }
        try {
            return module.recordInteraction(interaction, adapter, adapter, adapterVersion);
        } catch (RuntimeException e) {
            logError(adapter, e);
            return null;
        }
    }

    /**
     * Records the tool calls of a run that an adapter observed without a model call.
     *
     * @param adapter the name of the adapter, sent as sdk_adapter
     * @param adapterVersion the version of the adapter artifact, sent as sdk_version
     * @param run the run and its tool calls
     */
    public static void recordToolCalls(@Nonnull String adapter, @Nonnull String adapterVersion, @Nonnull AiToolRun run) {
        ModuleAi module = runningModule();
        if (module == null) {
            return;
        }
        try {
            module.recordToolCalls(run, adapter, adapter, adapterVersion);
        } catch (RuntimeException e) {
            logError(adapter, e);
        }
    }

    /**
     * The text of chat messages for a prompt preview: the text of the user and assistant messages, one per line.
     *
     * @param messages each message as its role ("user", "assistant", "system" or "tool") and its text
     * @return the text, {@code null} when there is none
     */
    @Nullable
    public static String messagesText(@Nonnull List<String[]> messages) {
        return AiValues.messagesText(messages);
    }

    /**
     * The vendor that the start of a model name names, the way the SDK reads it when no provider is given.
     *
     * @param model the model name
     * @return the vendor, {@code null} when the name names none
     */
    @Nullable
    public static String providerFromModel(@Nullable String model) {
        return AiValues.providerFromModel(model);
    }

    /**
     * Tool arguments that a provider sent as JSON text: a JSON object as a map that keeps the order of its keys, any
     * other text as it is.
     *
     * @param text the arguments
     * @return a map for a JSON object, else the text
     */
    @Nullable
    public static Object jsonArguments(@Nullable String text) {
        if (text == null) {
            return null;
        }
        try {
            Object parsed = AiJson.parse(text);
            return parsed instanceof Map ? parsed : text;
        } catch (IllegalArgumentException e) {
            return text;
        }
    }

    /**
     * Logs what an adapter can't observe, while the SDK runs.
     *
     * @param adapter the adapter
     * @param reason what is not recorded and why
     */
    public static void warn(@Nonnull String adapter, @Nonnull String reason) {
        Log log = SDKCore.logger();
        if (log != null) {
            log.w("[ModuleAi] " + adapter + ", " + reason);
        }
    }

    /**
     * The AI module of the running SDK.
     *
     * @return the module, {@code null} while the SDK does not run
     */
    @Nullable
    private static ModuleAi runningModule() {
        return Countly.instance().ai().runningModule();
    }

    /**
     * Logs an error that recording met, never throwing.
     *
     * @param adapter the adapter
     * @param error the error
     */
    static void logError(@Nonnull String adapter, @Nonnull RuntimeException error) {
        Log log = SDKCore.logger();
        if (log != null) {
            log.e("[ModuleAi] " + adapter + ", an unexpected error was caught: " + error);
        }
    }
}
