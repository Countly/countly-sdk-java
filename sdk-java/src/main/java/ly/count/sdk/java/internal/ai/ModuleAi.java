package ly.count.sdk.java.internal.ai;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import ly.count.sdk.java.internal.CoreFeature;
import ly.count.sdk.java.internal.InternalConfig;
import ly.count.sdk.java.internal.ModuleBackendMode;
import ly.count.sdk.java.internal.ModuleBase;
import ly.count.sdk.java.internal.ModuleEvents;
import ly.count.sdk.java.internal.SDKCore;
import ly.count.sdk.java.internal.TimeUtils;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * AI observability: records model calls, tool calls and ratings as the four {@code [CLY]_llm_*} events, through the
 * event queue, or in backend mode through the queue of the device ID each call resolves. Every event of one call gets
 * the same time. The events need the events consent from the start of a call to its end, except in backend mode, which
 * leaves the consent of its users to the app, and respect the server's tracking switch. The custom event settings, the
 * event filters and the segmentation limits of the SDK do not apply to their fields, the AI caps do; only the
 * {@code provider_metadata} has the segmentation limits. The number of argument events of a tool call is limited, because
 * the model picks the arguments.
 */
public class ModuleAi extends ModuleBase {

    static final String INTERACTION = "[CLY]_llm_interaction";
    static final String TOOL_USED = "[CLY]_llm_tool_used";
    static final String TOOL_PARAMETER = "[CLY]_llm_tool_usage_parameter";
    static final String FEEDBACK = "[CLY]_llm_interaction_feedback";
    static final int SCHEMA_VERSION = 2;
    static final String MANUAL = "manual";
    static final String RUN = "run";
    private static final String TAG = "[ModuleAi] ";
    private static final String AREA_EVENTS = "events";
    private static final int MAX_ARGUMENTS = 100;
    // the limits while none is set: an error of a provider can hold a whole page, and its metadata thousands of numbers
    private static final int DEFAULT_KEY_LENGTH = 128;
    private static final int DEFAULT_VALUE_SIZE = 256;
    private static final int DEFAULT_SEGMENTATION_VALUES = 100;
    // the last millisecond of the year 9999, a later time names no date
    private static final long LAST_DATE_MS = 253_402_300_799_999L;
    private static final Set<String> HOST_TYPES = new HashSet<>(Arrays.asList("vendor_direct", "azure_openai", "gateway", "local_infra", AiValues.UNKNOWN));
    private static final Set<String> BINARY_RATINGS = new HashSet<>(Arrays.asList(AiRating.THUMBS_UP.wireValue, AiRating.THUMBS_DOWN.wireValue));
    static final String PROCESS_DEVICE_ID = UUID.randomUUID().toString();
    private static final int NO_CONSENT = -1;

    private final AtomicBoolean warnedProcessId = new AtomicBoolean(false);
    private final AiOpenCallList openCalls = new AiOpenCallList();
    // grows when a call that started before can't be recorded any more
    private final AtomicInteger period = new AtomicInteger();
    // how many of them began on this thread
    private final ThreadLocal<Integer> periodsBegunHere = ThreadLocal.withInitial(() -> 0);
    // held while an adapter starts or records a call and while the open calls end, but not while a callback of the app runs. It
    // is one for all instances, because an adapter can hold calls of an SDK that stopped beside the ones of the running one
    private static final Object LOCK = new Object();
    // the prompt callbacks that this thread calls once it left the locks, null outside of callAppAfter
    private static final ThreadLocal<List<Runnable>> OWED_CALLBACKS = new ThreadLocal<>();
    // set for good when the SDK stops
    private volatile boolean ended = false;
    volatile Ai aiInterface = null;
    private volatile InternalConfig sdkConfig = null;
    // set once at init and read by whichever app thread records, so they are volatile for that thread to see them
    private volatile int level = 0;
    private volatile int previewLength = ConfigAi.DEFAULT_PREVIEW_LENGTH;
    private volatile int paramLength = ConfigAi.DEFAULT_PARAM_VALUE_LENGTH;
    private volatile String environment = "production";
    private volatile String source = "api";
    private volatile List<String> tags = Collections.emptyList();
    private volatile Map<String, AiModelPrice> prices = Collections.emptyMap();
    private volatile Supplier<String> runIdProvider = null;
    private volatile Consumer<AiPromptInfo> promptCallback = null;
    private volatile Supplier<String> deviceIdProvider = null;

    /**
     * Reads the AI options of the configuration once, so a later change of the configuration object does not reach
     * the running SDK, and logs them with the ones that were ignored.
     *
     * @param config configuration of the running SDK
     */
    @Override
    public void init(InternalConfig config) {
        super.init(config);
        sdkConfig = config;
        ConfigAi options = config.ai;
        if (options != null) {
            level = options.observabilityLevel;
            previewLength = options.textPreviewLength;
            paramLength = options.paramValueLength;
            environment = options.environment;
            source = options.source;
            tags = options.tags;
            prices = Collections.unmodifiableMap(new LinkedHashMap<>(options.modelPrices));
            runIdProvider = options.runIdProvider;
            promptCallback = options.promptCallback;
            deviceIdProvider = options.deviceIdProvider;
            for (String warning : options.takeWarnings()) {
                L.w(warning);
            }
        }
        aiInterface = new Ai();
        L.i(TAG + "init, observabilityLevel:[" + level + "], textPreviewLength:[" + previewLength + "], paramValueLength:[" + paramLength + "], environment:[" + environment
            + "], source:[" + source + "], tagCount:[" + tags.size() + "], modelPriceCount:[" + prices.size() + "], runIdProviderProvided:[" + (runIdProvider != null)
            + "], promptCallbackProvided:[" + (promptCallback != null) + "], deviceIdProviderProvided:[" + (deviceIdProvider != null) + "]");
    }

    /**
     * Settles whose a call is that an adapter starts to observe: asks the providers for the IDs that are not given.
     *
     * @param adapter the name of the adapter
     * @param adapterVersion the version of the adapter artifact
     * @param deviceId the device ID the app gave, {@code null} for none
     * @param runId the run ID that was given, {@code null} for none
     * @return the started call, {@code null} while the consent for events is not given
     */
    @Nullable
    AiStartedCall start(@Nonnull String adapter, @Nonnull String adapterVersion, @Nullable String deviceId, @Nullable String runId) {
        String device = device(deviceId, adapter);
        String run = runId(runId, adapter);
        // read after the providers, which are code of the app and can change the consent or the user
        int startedIn = currentPeriod();
        if (startedIn == NO_CONSENT) {
            L.v(TAG + adapter + ", the consent for events is not given, the call is not recorded");
            return null;
        }
        return new AiStartedCall(this, adapter, adapterVersion, device, run, startedIn);
    }

    /**
     * The period a call that starts now belongs to. The call is recorded only when it ends in the same one: a new period
     * begins when the consent for events is removed, when the SDK changes to another user and when it stops.
     *
     * @return the period, or {@link #NO_CONSENT} while the consent for events is not given, which backend mode does not need,
     *     and once the SDK stopped
     */
    int currentPeriod() {
        if (ended) {
            return NO_CONSENT;
        }
        // read before the consent, so that a removal on another thread is seen in one of the two
        int current = period.get();
        SDKCore core = sdkConfig.sdk;
        return sdkConfig.isBackendModeEnabled() || core != null && eventsModule(core) != null ? current : NO_CONSENT;
    }

    /**
     * The period of a call that the app records itself. The call is over when the app tells it, so a change of the user or of
     * the consent on another thread does not end it: it goes to the user of the moment it is queued in. Only a provider of the
     * app, which runs inside the call and on its thread, can still end it.
     *
     * @return the period, or {@link #NO_CONSENT} while the consent for events is not given
     */
    private int currentPeriodOfThisThread() {
        return currentPeriod() == NO_CONSENT ? NO_CONSENT : periodsBegunHere.get();
    }

    /**
     * Begins a period: no call that started before can be recorded any more.
     */
    private void beginPeriod() {
        period.incrementAndGet();
        periodsBegunHere.set(periodsBegunHere.get() + 1);
    }

    /**
     * The module that takes the events outside backend mode.
     *
     * @param core the running SDK
     * @return the module, {@code null} while the consent for events is not given
     */
    @Nullable
    private static ModuleEvents eventsModule(@Nonnull SDKCore core) {
        return core.hasConsentForFeature(CoreFeature.Events) ? core.module(ModuleEvents.class) : null;
    }

    /**
     * Keeps calls until they are recorded. The ones that come after the SDK stopped end at once, as nothing else ends them. The
     * caller holds the lock.
     *
     * @param calls the calls
     * @param readByApp the object the app reads the answer from, {@code null} for none
     */
    void keep(@Nonnull AiOpenCalls calls, @Nullable Object readByApp) {
        if (ended) {
            finish(calls, false);
        } else {
            openCalls.keep(calls, readByApp);
        }
    }

    /**
     * Forgets calls that are recorded.
     *
     * @param calls the calls
     */
    void forget(@Nonnull AiOpenCalls calls) {
        openCalls.forget(calls);
    }

    /**
     * Runs a step as one piece: a stop, a change of the user or a removed consent on another thread ends the open calls before
     * the step or after it. The prompt callbacks of what the step records run after it, because they are code of the app and
     * could wait for another thread that makes a call.
     *
     * @param step the step, which must not run code of the app
     */
    public void inOnePiece(@Nonnull Runnable step) {
        callAppAfter(() -> {
            synchronized (LOCK) {
                step.run();
            }
        });
    }

    /**
     * Runs a step that holds a lock of the SDK. The prompt callbacks of what it records run after it, because they are code of
     * the app and could wait for another thread that needs the lock.
     *
     * @param step the step
     */
    public void callAppAfter(@Nonnull Runnable step) {
        if (OWED_CALLBACKS.get() != null) {
            step.run();
            return;
        }
        List<Runnable> callbacks = new ArrayList<>();
        OWED_CALLBACKS.set(callbacks);
        try {
            step.run();
        } finally {
            OWED_CALLBACKS.remove();
            callbacks.forEach(Runnable::run);
        }
    }

    /**
     * Records the calls whose answer the app dropped. This is left to the timer, because the prompt callback of the app
     * must not run in the middle of another call.
     */
    @Override
    protected void onTimer() {
        inOnePiece(this::finishDropped);
    }

    /**
     * Records the calls that are still open. None of them is recorded after that. What another thread records before is in the
     * queue of the current user, and what it starts after belongs to the next one.
     */
    @Override
    protected void finishOpen() {
        inOnePiece(() -> {
            finishCalls();
            beginPeriod();
        });
    }

    /**
     * Drops the calls that are still open. Their period is over before they end, so a consent that another thread gives at
     * the same time brings none of them back.
     */
    @Override
    protected void dropOpen() {
        inOnePiece(() -> {
            beginPeriod();
            finishCalls();
        });
    }

    /**
     * Drops the calls that are still open: all of them when the data is cleared, else the ones that started while the SDK stopped.
     * An adapter learns that way that they are over, so what goes on after the next initialization starts anew.
     *
     * @param config configuration of the SDK that stops
     * @param clear whether the data is cleared
     */
    @Override
    public void stop(InternalConfig config, boolean clear) {
        inOnePiece(() -> {
            ended = true;
            dropOpen();
        });
    }

    /**
     * Ends the calls that are still open. The caller holds the lock.
     */
    private void finishCalls() {
        finishDropped();
        for (int left = openCalls.size(); left > 0; left--) {
            AiOpenCalls calls = openCalls.takeOldest();
            if (calls != null) {
                finish(calls, false);
            }
        }
    }

    /**
     * Ends the calls whose answer the app dropped. The caller holds the lock from before they leave the list, so a change of the
     * user on another thread finds them there or recorded.
     */
    private void finishDropped() {
        for (AiOpenCalls calls = openCalls.takeDropped(); calls != null; calls = openCalls.takeDropped()) {
            finish(calls, true);
        }
    }

    /**
     * Has open calls recorded. One that fails keeps no other back. The caller holds the lock.
     *
     * @param calls the calls
     * @param dropped whether the app dropped their answer
     */
    private void finish(@Nonnull AiOpenCalls calls, boolean dropped) {
        try {
            calls.finishOpen(dropped);
        } catch (Throwable e) {
            L.e(TAG + "finish, an open call can't be recorded, [" + e + "]");
        }
    }

    /**
     * Records one generation and the tool events its level allows.
     *
     * @param interaction the generation
     * @param method the public method or the adapter, for the log
     * @param adapter the name of the adapter, "manual" for the app's own calls
     * @param adapterVersion the version of the adapter artifact, {@code null} for the core's
     * @param startedIn the period the generation started in, as {@link #call} needs it
     * @return its IDs, {@code null} when nothing was recorded
     */
    @Nullable
    AiPromptInfo recordInteraction(@Nullable AiInteraction interaction, @Nonnull String method, @Nonnull String adapter, @Nullable String adapterVersion, int startedIn) {
        if (interaction == null) {
            warn(method, "the interaction is missing, the call is ignored", "w700");
            return null;
        }
        Call call = call(method, adapter, adapterVersion, startedIn, interaction.deviceId, interaction.endedAt, runId(interaction.runId, method), interaction.threadId);
        List<AiToolCall> tools = tools(interaction.tools, method);
        Map<String, Object> fields = interactionFields(interaction, call, tools);
        String eventId = (String) fields.get("event_id");
        List<AiEvent> events = new ArrayList<>();
        events.add(new AiEvent(INTERACTION, fields));
        events.addAll(toolEvents(tools, call, eventId, INTERACTION, context(interaction.agentName, interaction.workflowName, interaction.traceId, method)));
        if (!record(events, call)) {
            return null;
        }
        AiPromptInfo info = new AiPromptInfo(call.runId, eventId, (Integer) fields.get("generation_index"), (String) fields.get("provider"),
            (String) fields.get("model"), (String) fields.get("status"), call.threadId);
        notifyPromptCallback(info, method);
        return info;
    }

    /**
     * Records the tool calls of a run that called no model, with the run as their parent.
     *
     * @param run the run
     * @param method the public method or the adapter, for the log
     * @param adapter the name of the adapter, "manual" for the app's own calls
     * @param adapterVersion the version of the adapter artifact, {@code null} for the core's
     * @param startedIn the period the run started in, as {@link #call} needs it
     */
    void recordToolCalls(@Nullable AiToolRun run, @Nonnull String method, @Nonnull String adapter, @Nullable String adapterVersion, int startedIn) {
        if (run == null) {
            warn(method, "the run is missing, the call is ignored", "w700");
            return;
        }
        String runId = text(run.runId, method, false);
        List<AiToolCall> tools = tools(run.tools, method);
        if (runId == null || tools.isEmpty()) {
            warn(method, "a run_id and at least one tool are required, the call is ignored", "w700");
            return;
        }
        if (level < 1) {
            L.d(TAG + method + ", observability level 0 records no tool events");
            return;
        }
        Call call = call(method, adapter, adapterVersion, startedIn, run.deviceId, run.endedAt, runId, run.threadId);
        record(toolEvents(tools, call, runId, RUN, context(run.agentName, run.workflowName, run.traceId, method)), call);
    }

    /**
     * Records one rating of a run, or of one generation when a different run ID is given.
     *
     * @param feedback the rating
     * @param method the public method or the adapter, for the log
     * @param adapter the name of the adapter, "manual" for the app's own calls
     * @param adapterVersion the version of the adapter artifact, {@code null} for the core's
     */
    void recordFeedback(@Nullable AiFeedback feedback, @Nonnull String method, @Nonnull String adapter, @Nullable String adapterVersion) {
        if (feedback == null) {
            warn(method, "the feedback is missing, the call is ignored", "w700");
            return;
        }
        String promptId = text(feedback.promptId, method, false);
        String rating = text(feedback.rating, method, true);
        if (promptId == null || rating == null) {
            warn(method, "a prompt_id and a rating are required, the call is ignored", "w700");
            return;
        }
        String runId = text(feedback.runId, method, false);
        if (runId == null) {
            runId = promptId;
        }
        Call call = call(method, adapter, adapterVersion, currentPeriodOfThisThread(), feedback.deviceId, null, runId, feedback.threadId);
        Map<String, Object> fields = envelope(call);
        fields.put("prompt_id", promptId);
        fields.put("parent_event_key", runId.equals(promptId) ? RUN : INTERACTION);
        fields.put("rating", rating);
        Number score = AiValues.plain(feedback.score);
        if (feedback.score != null && score == null) {
            warn(method, "the score must be a finite number, it is ignored", "w750");
        }
        String category = text(feedback.category, method, true);
        if (BINARY_RATINGS.contains(rating)) {
            fields.put("rating_kind", "binary");
        } else if (score != null) {
            fields.put("rating_kind", "score");
        } else {
            fields.put("rating_kind", category != null ? "category" : "other");
        }
        put(fields, "score", score);
        put(fields, "category", category);
        put(fields, "comment", text(feedback.comment, method, true));
        put(fields, "model", text(feedback.model, method, true));
        put(fields, "provider", AiValues.normalizeProvider(text(feedback.provider, method, true)));
        fields.putAll(context(feedback.agentName, feedback.workflowName, feedback.traceId, method));
        record(Collections.singletonList(new AiEvent(FEEDBACK, fields)), call);
    }

    /**
     * The fields of an interaction event.
     *
     * @param it the generation
     * @param call what every event of the call shares
     * @param tools the valid tool calls
     * @return the fields
     */
    @Nonnull
    private Map<String, Object> interactionFields(@Nonnull AiInteraction it, @Nonnull Call call, @Nonnull List<AiToolCall> tools) {
        String method = call.method;
        Map<String, Object> fields = envelope(call);
        fields.put("prompt_id", fields.get("event_id"));
        fields.put("parent_event_key", INTERACTION);
        fields.put("generation_index", index(it.generationIndex, method));
        put(fields, "parent_prompt_id", text(it.parentRunId, method, false));
        String model = text(it.model, method, false);
        String givenProvider = text(it.provider, method, false);
        String provider = AiValues.normalizeProvider(givenProvider);
        if (provider == null) {
            provider = AiValues.providerFromModel(model);
        }
        if (provider == null) {
            provider = AiValues.UNKNOWN;
        }
        fields.put("model", model != null ? cut(model, method) : AiValues.UNKNOWN);
        fields.put("provider", cut(provider, method));
        String[] host = AiValues.classifyApiHost(it.apiBaseUrl);
        String hostType = host[0];
        if (it.apiHostType != null) {
            if (HOST_TYPES.contains(it.apiHostType)) {
                hostType = it.apiHostType;
            } else {
                warn(method, "api_host_type is not a known endpoint class, it is ignored", "w700");
            }
        }
        fields.put("api_host_type", hostType);
        fields.put("status", it.status != null ? it.status.wireValue : AiValues.UNKNOWN);
        String[] finishReason = AiValues.normalizeFinishReason(it.finishReason);
        fields.put("finish_reason", finishReason[0]);
        AiValues.UsageSplit usage = AiValues.splitUsage(usage(it.usage, method));
        if (usage.clamped) {
            warn(method, "the token parts add up to more than their total and were cut", "w700");
        }
        fields.put("usage_state", usage.reported ? "reported" : AiValues.NOT_REPORTED);
        AiCost.Result cost = AiCost.calculate(model, usage, prices);
        fields.put("cost_priced", cost.priced);
        JSONObject metadata = metadata(it.providerMetadata, method);
        if (givenProvider != null && !givenProvider.equals(provider)) {
            metadata.put("provider_id", cut(givenProvider, method));
        }
        if (!metadata.isEmpty()) {
            fields.put("provider_metadata", metadata);
        }
        put(fields, "api_host", host[1] != null ? cut(host[1], method) : null);
        Number latency = number(it.latencyMs, "latency_ms", method);
        Number runLatency = number(it.runLatencyMs, "run_latency_ms", method);
        put(fields, "latency_total", latency);
        put(fields, "run_latency_total", runLatency != null ? runLatency : latency);
        fields.putAll(usage.fields());
        fields.putAll(cost.fields());
        fields.putAll(context(it.agentName, it.workflowName, it.traceId, method));
        Number stepCount = number(it.stepCount, "step_count", method);
        if (stepCount != null && stepCount.doubleValue() != 0) {
            fields.put("step_count", stepCount);
        }
        put(fields, "span_id", text(it.spanId, method, true));
        put(fields, "parent_span_id", text(it.parentSpanId, method, true));
        put(fields, "response_id", text(it.responseId, method, true));
        put(fields, "response_model", text(it.responseModel, method, true));
        String requested = text(it.modelRequested, method, false);
        if (requested != null && !requested.equals(model)) {
            fields.put("model_requested", cut(requested, method));
        }
        if (finishReason[1] != null) {
            fields.put("finish_reason_raw", cut(finishReason[1], method));
        }
        put(fields, "latency_ttft", number(it.timeToFirstTokenMs, "time_to_first_token_ms", method));
        fields.putAll(requestFields(it.requestConfig, method));
        put(fields, "error", text(it.error, method, true));
        if (!tools.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (AiToolCall tool : tools) {
                names.add(cut(tool.name, method));
            }
            fields.put("tools_requested", AiValues.joinNames(AiValues.uniqueNames(names)));
            fields.put("tool_request_count", tools.size());
        }
        if (level >= 2) {
            putPreview(fields, "text_input_preview", it.textInput);
            putPreview(fields, "text_output_preview", it.textOutput);
            putPreview(fields, "text_reasoning_preview", it.textReasoning);
        }
        return fields;
    }

    /**
     * Adds a text preview and its state, when there is text.
     *
     * @param fields the fields
     * @param name the name of the preview field
     * @param value the text
     */
    private void putPreview(@Nonnull Map<String, Object> fields, @Nonnull String name, @Nullable String value) {
        AiValues.Cut cut = AiValues.preview(value, previewLength);
        if (cut != null) {
            fields.put(name, cut.text);
            fields.put(name + "_state", cut.truncated ? "truncated" : "complete");
        }
    }

    /**
     * The events of tool calls: one for each tool call from level 1, and at level 2 its error text and one event for each
     * argument value, up to the limit.
     *
     * @param tools the tool calls
     * @param call what every event of the call shares
     * @param parentId the event ID of the generation, or the run ID
     * @param parentKey the key of the parent: the interaction event, or "run"
     * @param context the agent, workflow and trace
     * @return the events in the order they are recorded, empty at level 0
     */
    @Nonnull
    private List<AiEvent> toolEvents(@Nonnull List<AiToolCall> tools, @Nonnull Call call, @Nonnull String parentId, @Nonnull String parentKey, @Nonnull Map<String, Object> context) {
        List<AiEvent> events = new ArrayList<>();
        if (level < 1) {
            return events;
        }
        String method = call.method;
        for (AiToolCall tool : tools) {
            Map<String, Object> fields = child(call, parentId, parentKey, tool, context);
            if (tool.type == null) {
                warn(method, "the tool type is not known, function_call is used", "w700");
            }
            fields.put("type", tool.type != null ? tool.type.wireValue : AiToolType.FUNCTION_CALL.wireValue);
            fields.put("status", tool.status != null ? tool.status.wireValue : AiValues.UNKNOWN);
            put(fields, "latency", number(tool.latencyMs, "latency_ms", method));
            if (level >= 2) {
                put(fields, "error", text(tool.error, method, true));
            }
            events.add(new AiEvent(TOOL_USED, fields));
        }
        if (level < 2) {
            return events;
        }
        int most = Math.min(MAX_ARGUMENTS, sdkConfig.getConfigurationProvider().getMaxSegmentationValues());
        for (AiToolCall tool : tools) {
            List<Map.Entry<String, Object>> arguments = arguments(tool.arguments, method);
            if (arguments.size() > most) {
                warn(method, "a tool call has [" + arguments.size() + "] arguments, more than the limit of [" + most + "], the rest is left out", "w203");
                arguments = arguments.subList(0, most);
            }
            for (Map.Entry<String, Object> argument : arguments) {
                String text = AiValues.paramText(argument.getValue());
                if (text == null) {
                    L.d(TAG + method + ", an argument value can't be written as JSON and is left out");
                    continue;
                }
                AiValues.Cut value = AiValues.cutText(text, paramLength);
                Map<String, Object> fields = child(call, parentId, parentKey, tool, context);
                fields.put("param_name", cut(argument.getKey(), method));
                fields.put("param_value", value.text);
                fields.put("param_value_state", value.truncated ? "truncated" : "complete");
                if (value.truncated) {
                    fields.put("param_value_length", value.length);
                }
                events.add(new AiEvent(TOOL_PARAMETER, fields));
            }
        }
        return events;
    }

    /**
     * The named arguments of a tool call: each entry of a map, or a single value named "input".
     *
     * @param arguments the arguments, {@code null} or a JSON null for none
     * @param method the public method or the adapter, for the log
     * @return the arguments by name, empty for none and when the app's map throws while it is read
     */
    @Nonnull
    private List<Map.Entry<String, Object>> arguments(@Nullable Object arguments, @Nonnull String method) {
        List<Map.Entry<String, Object>> items = new ArrayList<>();
        if (JSONObject.NULL.equals(arguments) || "".equals(arguments)) {
            return items;
        }
        try {
            Object source = arguments instanceof JSONObject ? ((JSONObject) arguments).toMap() : arguments;
            if (source instanceof Map) {
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) source).entrySet()) {
                    items.add(new AbstractMap.SimpleEntry<>(String.valueOf(entry.getKey()), entry.getValue()));
                }
            } else {
                items.add(new AbstractMap.SimpleEntry<>("input", source));
            }
            return items;
        } catch (RuntimeException e) {
            warn(method, "the arguments of a tool can't be read and are left out, [" + e + "]", "w206");
            return Collections.emptyList();
        }
    }

    /**
     * The fields every tool event of a parent shares.
     *
     * @param call what every event of the call shares
     * @param parentId the event ID of the generation, or the run ID
     * @param parentKey the key of the parent
     * @param tool the tool call
     * @param context the agent, workflow and trace
     * @return the fields
     */
    @Nonnull
    private Map<String, Object> child(@Nonnull Call call, @Nonnull String parentId, @Nonnull String parentKey, @Nonnull AiToolCall tool, @Nonnull Map<String, Object> context) {
        Map<String, Object> fields = envelope(call);
        fields.put("prompt_id", parentId);
        fields.put("parent_event_key", parentKey);
        fields.put("tool_name", cut(tool.name, call.method));
        put(fields, "call_id", text(tool.callId, call.method, true));
        fields.putAll(context);
        return fields;
    }

    /**
     * The fields every AI event carries.
     *
     * @param call what every event of the call shares
     * @return the fields
     */
    @Nonnull
    private Map<String, Object> envelope(@Nonnull Call call) {
        Map<String, Object> fields = new LinkedHashMap<>();
        String coreVersion = sdkConfig.getSdkVersion();
        fields.put("event_id", newId());
        fields.put("run_id", call.runId);
        fields.put("schema_version", SCHEMA_VERSION);
        fields.put("sdk_version", call.adapterVersion != null ? call.adapterVersion : coreVersion);
        fields.put("sdk_core_version", coreVersion);
        fields.put("sdk_adapter", call.adapter);
        fields.put("environment", cut(environment, call.method));
        fields.put("source", cut(source, call.method));
        put(fields, "thread_id", call.threadId);
        if (!tags.isEmpty()) {
            List<String> cutTags = new ArrayList<>();
            for (String tag : tags) {
                cutTags.add(cut(tag, call.method));
            }
            fields.put("tags", AiValues.joinNames(cutTags));
        }
        return fields;
    }

    /**
     * Records the events of one call: through the event queue, stored with one write, or in backend mode through the
     * queue of the call's device ID. What the app passed was read before, so an object of the app that throws can't
     * leave a call half recorded. The call of an adapter is recorded in one piece, so its user can't change in between.
     *
     * @param aiEvents the events, in their order
     * @param call what every event of the call shares
     * @return {@code true} when they were recorded
     */
    private boolean record(@Nonnull List<AiEvent> aiEvents, @Nonnull Call call) {
        SDKCore core = sdkConfig.sdk;
        if (ended || core == null) {
            L.d(TAG + call.method + ", the SDK was stopped before the call ended, the call is not recorded");
            return false;
        }
        if (sdkConfig.isBackendModeEnabled()) {
            if (!sdkConfig.getConfigurationProvider().getTrackingEnabled()) {
                warn(call.method, "tracking is turned off by the server, the call is not recorded", "w505");
                return false;
            }
            ModuleBackendMode backendMode = core.module(ModuleBackendMode.class);
            if (backendMode == null) {
                return false;
            }
            return backendMode.recordAiEvents(call.deviceId, aiEvents, call.timestamp);
        }
        ModuleEvents events = eventsModule(core);
        if (events == null) {
            L.v(TAG + call.method + ", the consent for events is not given, the call is not recorded");
            return false;
        }
        if (!call.goesOn) {
            L.d(TAG + call.method + ", the consent for events was not given for the whole call or the user has changed, nothing is recorded");
            return false;
        }
        return events.recordAiEvents(aiEvents, call.timestamp);
    }

    /**
     * What every event of one record call shares. The provider of the device ID runs first: it is code of the app, which can
     * change the consent or the user.
     *
     * @param method the public method or the adapter
     * @param adapter the name of the adapter
     * @param adapterVersion the version of the adapter artifact, {@code null} for the core's
     * @param startedIn the period the call started in, from {@link #currentPeriodOfThisThread()} for the app's own calls and
     *     from {@link #currentPeriod()} for the ones of an adapter
     * @param deviceId the device ID the call gave
     * @param endedAt the end time the call gave
     * @param runId the run ID
     * @param threadId the conversation the call gave
     * @return the shared values
     */
    @Nonnull
    private Call call(@Nonnull String method, @Nonnull String adapter, @Nullable String adapterVersion, int startedIn, @Nullable String deviceId, @Nullable Long endedAt,
        @Nonnull String runId, @Nullable String threadId) {
        String device = device(deviceId, method);
        int now = MANUAL.equals(adapter) ? currentPeriodOfThisThread() : currentPeriod();
        boolean goesOn = startedIn != NO_CONSENT && startedIn == now;
        return new Call(method, adapter, adapterVersion, goesOn, device, timestamp(endedAt, method), runId, text(threadId, method, true));
    }

    /**
     * The device ID an event goes under in backend mode: the call's, the provider's, the configuration's, or one
     * random ID of this process. Outside backend mode the SDK's own device ID is used, so a given one is ignored.
     *
     * @param given the device ID the call gave
     * @param method the public method or the adapter, for the log
     * @return the device ID, {@code null} outside backend mode
     */
    @Nullable
    private String device(@Nullable String given, @Nonnull String method) {
        if (!sdkConfig.isBackendModeEnabled()) {
            if (given != null) {
                warn(method, "device_id is read only in backend mode, the SDK's device ID is used", "w700");
            }
            return null;
        }
        if (given != null && !given.trim().isEmpty()) {
            return given;
        }
        if (given != null) {
            warn(method, "device_id must be a non-empty string, it is ignored", "w700");
        }
        if (deviceIdProvider != null) {
            String answer = null;
            try {
                answer = deviceIdProvider.get();
            } catch (RuntimeException e) {
                L.w(TAG + method + ", the device ID provider threw " + e);
            }
            if (answer != null && !answer.trim().isEmpty()) {
                return answer;
            }
        }
        String configured = sdkConfig.getCustomDeviceId();
        if (configured != null && !configured.trim().isEmpty()) {
            return configured;
        }
        if (warnedProcessId.compareAndSet(false, true)) {
            warn(method, "no device ID is given or configured, AI events go under a random ID of this process, which is no user", "w601");
        }
        return PROCESS_DEVICE_ID;
    }

    /**
     * The time of a call's events: the end time the call gave when it names a date, else the current time.
     *
     * @param endedAt the end time the call gave
     * @param method the public method or the adapter, for the log
     * @return the time in milliseconds
     */
    private long timestamp(@Nullable Long endedAt, @Nonnull String method) {
        if (endedAt == null) {
            return TimeUtils.uniqueTimestampMs();
        }
        if (endedAt <= 0 || endedAt > LAST_DATE_MS) {
            warn(method, "ended_at is not a valid millisecond timestamp, the current time is used", "w750");
            return TimeUtils.uniqueTimestampMs();
        }
        return endedAt;
    }

    /**
     * The ID of a run: the given one, the run ID provider's, or a new one.
     *
     * @param given the run ID that was given
     * @param method the public method or the adapter, for the log
     * @return the run ID
     */
    @Nonnull
    private String runId(@Nullable String given, @Nonnull String method) {
        String runId = text(given, method, false);
        if (runId == null) {
            runId = providedRunId(method);
        }
        return runId != null ? runId : newId();
    }

    /**
     * The app's own ID of the current run, from the run ID provider.
     *
     * @param method the public method or the adapter, for the log
     * @return the run ID, {@code null} when there is no provider or it gave none
     */
    @Nullable
    private String providedRunId(@Nonnull String method) {
        if (runIdProvider == null) {
            return null;
        }
        try {
            return text(runIdProvider.get(), method, false);
        } catch (RuntimeException e) {
            L.w(TAG + method + ", the run ID provider threw " + e + ", a new run ID is used");
            return null;
        }
    }

    /**
     * Hands the IDs of a recorded generation to the prompt callback, once this thread is out of the lock.
     *
     * @param info the IDs
     * @param method the public method or the adapter, for the log
     */
    private void notifyPromptCallback(@Nonnull AiPromptInfo info, @Nonnull String method) {
        if (promptCallback == null) {
            return;
        }
        List<Runnable> owed = OWED_CALLBACKS.get();
        if (owed != null) {
            owed.add(() -> callPromptCallback(info, method));
        } else {
            callPromptCallback(info, method);
        }
    }

    /**
     * Calls the prompt callback of the app. Whatever it throws ends here: a stop or a change of the user goes on after it.
     *
     * @param info the IDs of a recorded generation
     * @param method the public method or the adapter, for the log
     */
    private void callPromptCallback(@Nonnull AiPromptInfo info, @Nonnull String method) {
        try {
            promptCallback.accept(info);
        } catch (Throwable e) {
            L.w(TAG + method + ", the prompt callback threw " + e);
        }
    }

    /**
     * The agent, workflow and trace fields.
     *
     * @param agent the agent name
     * @param workflow the workflow name
     * @param trace the trace ID
     * @param method the public method or the adapter, for the log
     * @return the fields that were given
     */
    @Nonnull
    private Map<String, Object> context(@Nullable String agent, @Nullable String workflow, @Nullable String trace, @Nonnull String method) {
        Map<String, Object> context = new LinkedHashMap<>();
        put(context, "agent_name", text(agent, method, true));
        put(context, "workflow_name", text(workflow, method, true));
        put(context, "trace_id", text(trace, method, true));
        return context;
    }

    /**
     * The tool calls that can be recorded: each needs a name.
     *
     * @param tools the tool calls given
     * @param method the public method or the adapter, for the log
     * @return the valid tool calls, none when the app's list throws while it is read
     */
    @Nonnull
    private List<AiToolCall> tools(@Nullable List<AiToolCall> tools, @Nonnull String method) {
        List<AiToolCall> valid = new ArrayList<>();
        if (tools == null) {
            return valid;
        }
        try {
            for (AiToolCall tool : tools) {
                if (tool != null && tool.name != null && !tool.name.trim().isEmpty()) {
                    valid.add(tool);
                }
            }
            if (valid.size() < tools.size()) {
                warn(method, "a tool without a name is left out", "w700");
            }
            return valid;
        } catch (RuntimeException e) {
            warn(method, "the tools can't be read and are left out, [" + e + "]", "w206");
            return new ArrayList<>();
        }
    }

    /**
     * The token counts with every count that is not a number of at least 0 left out.
     *
     * @param usage the counts given
     * @param method the public method or the adapter, for the log
     * @return the valid counts, {@code null} for none
     */
    @Nullable
    private AiUsage usage(@Nullable AiUsage usage, @Nonnull String method) {
        if (usage == null) {
            return null;
        }
        AiUsage valid = new AiUsage();
        valid.input = count(usage.input, method);
        valid.output = count(usage.output, method);
        valid.cacheRead = count(usage.cacheRead, method);
        valid.cacheWrite = count(usage.cacheWrite, method);
        valid.reasoning = count(usage.reasoning, method);
        valid.inputAudio = count(usage.inputAudio, method);
        valid.inputImage = count(usage.inputImage, method);
        valid.outputAudio = count(usage.outputAudio, method);
        valid.outputImage = count(usage.outputImage, method);
        return valid;
    }

    /**
     * A token count, or {@code null} with a warning when it is not a number of at least 0.
     *
     * @param value the count given
     * @param method the public method or the adapter, for the log
     * @return the count
     */
    @Nullable
    private Number count(@Nullable Number value, @Nonnull String method) {
        if (value == null) {
            return null;
        }
        Number count = AiValues.count(value);
        if (count == null) {
            warn(method, "a token count must be a number of at least 0, it is ignored", "w750");
        }
        return count;
    }

    /**
     * The request settings fields.
     *
     * @param config the settings
     * @param method the public method or the adapter, for the log
     * @return the fields of the settings that were given and valid
     */
    @Nonnull
    private Map<String, Object> requestFields(@Nullable AiRequestConfig config, @Nonnull String method) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (config == null) {
            return fields;
        }
        Object[][] settings = {
            { "config_temperature", config.temperature }, { "config_top_p", config.topP }, { "config_max_tokens", config.maxTokens },
            { "config_frequency_penalty", config.frequencyPenalty }, { "config_presence_penalty", config.presencePenalty },
        };
        for (Object[] setting : settings) {
            if (setting[1] == null) {
                continue;
            }
            Number value = AiValues.plain((Number) setting[1]);
            if (value != null) {
                fields.put((String) setting[0], value);
            } else {
                warn(method, "a request setting must be a finite number, it is ignored", "w750");
            }
        }
        put(fields, "config_stream", config.stream);
        return fields;
    }

    /**
     * A copy of the provider metadata that JSON can hold, as one JSON object within the limits of a segmentation.
     *
     * @param metadata the values given
     * @param method the public method or the adapter, for the log
     * @return the object, empty for none and when the app's map throws while it is read
     */
    @Nonnull
    private JSONObject metadata(@Nullable Map<String, ?> metadata, @Nonnull String method) {
        JSONObject copy = new JSONObject();
        if (metadata == null) {
            return copy;
        }
        try {
            for (Map.Entry<String, ?> entry : metadata.entrySet()) {
                Object value = AiJson.copy(entry.getValue());
                if (value == null) {
                    warn(method, "a provider_metadata value can't be written as JSON and is left out", "w206");
                    continue;
                }
                copy.put(String.valueOf(entry.getKey()), value);
            }
        } catch (RuntimeException e) {
            warn(method, "provider_metadata can't be read and is left out, [" + e + "]", "w206");
            return new JSONObject();
        }
        int most = limit(sdkConfig.getConfigurationProvider().getMaxSegmentationValues(), DEFAULT_SEGMENTATION_VALUES);
        // the count holds the object itself
        int given = AiJson.countOfValues(copy) - 1;
        if (given > most) {
            warn(method, "provider_metadata has [" + given + "] values, more than the limit of [" + most + "], the rest is left out", "w203");
        }
        return entriesThatFit(copy, new AtomicInteger(most), method);
    }

    /**
     * Copies the entries of a JSON object that fit into the places left, with names and texts cut to the limits of a
     * segmentation. The entries are read in the order of their names. Every value takes one place, nested ones included.
     * A nested object keeps the entries that fit, any other value fits as a whole or is left out, because a part of a list
     * can say something else.
     *
     * @param entries values from {@link AiJson#copy(Object)}
     * @param places how many values fit, lowered by the ones that are kept
     * @param method the public method or the adapter, for the log
     * @return the entries that fit
     */
    @Nonnull
    private JSONObject entriesThatFit(@Nonnull JSONObject entries, @Nonnull AtomicInteger places, @Nonnull String method) {
        JSONObject kept = new JSONObject();
        for (String name : new TreeSet<>(entries.keySet())) {
            Object value = entries.get(name);
            boolean isObject = value instanceof JSONObject;
            int needed = isObject ? 1 : AiJson.countOfValues(value);
            if (needed > places.get()) {
                continue;
            }
            places.addAndGet(-needed);
            kept.put(cutName(name, method), isObject ? entriesThatFit((JSONObject) value, places, method) : cutTexts(value, method));
        }
        return kept;
    }

    /**
     * Cuts the names and texts of a value, nested ones included, to the limits of a segmentation.
     *
     * @param value a value from {@link AiJson#copy(Object)}
     * @param method the public method or the adapter, for the log
     * @return the value, a copy when it holds others
     */
    @Nonnull
    private Object cutTexts(@Nonnull Object value, @Nonnull String method) {
        if (value instanceof String) {
            return cut((String) value, method);
        }
        if (value instanceof JSONArray) {
            JSONArray items = new JSONArray();
            for (Object item : (JSONArray) value) {
                items.put(cutTexts(item, method));
            }
            return items;
        }
        if (value instanceof JSONObject) {
            JSONObject object = new JSONObject();
            for (String name : new TreeSet<>(((JSONObject) value).keySet())) {
                object.put(cutName(name, method), cutTexts(((JSONObject) value).get(name), method));
            }
            return object;
        }
        return value;
    }

    /**
     * The generation index, 0 when it is not given or not a whole number of at least 0.
     *
     * @param index the index given
     * @param method the public method or the adapter, for the log
     * @return the index
     */
    private int index(@Nullable Integer index, @Nonnull String method) {
        if (index == null) {
            return 0;
        }
        if (index < 0) {
            warn(method, "generation_index must be a whole number of at least 0, 0 is used", "w750");
            return 0;
        }
        return index;
    }

    /**
     * A number of at least 0, or {@code null} with a warning when it is not.
     *
     * @param value the number given
     * @param name the name of the value, for the log
     * @param method the public method or the adapter, for the log
     * @return the number
     */
    @Nullable
    private Number number(@Nullable Number value, @Nonnull String name, @Nonnull String method) {
        if (value == null) {
            return null;
        }
        Number number = AiValues.count(value);
        if (number == null) {
            warn(method, name + " must be a number of at least 0, it is ignored", "w750");
        }
        return number;
    }

    /**
     * A text value: {@code null} when blank, else cut to the value size limit when asked.
     *
     * @param value the text given
     * @param method the public method or the adapter, for the log
     * @param cut whether to cut it
     * @return the text
     */
    @Nullable
    private String text(@Nullable String value, @Nonnull String method, boolean cut) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        return cut ? cut(value, method) : value;
    }

    /**
     * A limit of a segmentation, which AI events have also while the SDK has none for other events.
     *
     * @param given the limit in effect, {@link Integer#MAX_VALUE} while none is set
     * @param standard the limit while none is set
     * @return the limit
     */
    private static int limit(int given, int standard) {
        return given != Integer.MAX_VALUE ? given : standard;
    }

    /**
     * Cuts the name of a value to the key length limit, or to 128 characters while none is set.
     *
     * @param name the name
     * @param method the public method or the adapter, for the log
     * @return the name, cut when it is longer than the limit
     */
    @Nonnull
    private String cutName(@Nonnull String name, @Nonnull String method) {
        int limit = limit(sdkConfig.getConfigurationProvider().getMaxKeyLength(), DEFAULT_KEY_LENGTH);
        String cut = AiValues.truncate(name, limit);
        if (cut.length() < name.length()) {
            // without the name itself, because the model or the app can put what a user wrote into one
            L.w(TAG + method + ", a name of [" + name.length() + "] characters is longer than the key length limit of [" + limit + "], it is truncated");
            L.recordLogCode("w201");
        }
        return cut;
    }

    /**
     * Cuts a text to the value size limit, or to 256 characters while none is set.
     *
     * @param value the text
     * @param method the public method or the adapter, for the log
     * @return the text, cut when it is longer than the limit
     */
    @Nonnull
    private String cut(@Nonnull String value, @Nonnull String method) {
        int limit = limit(sdkConfig.getConfigurationProvider().getMaxValueSize(), DEFAULT_VALUE_SIZE);
        String cut = AiValues.truncate(value, limit);
        if (cut.length() < value.length()) {
            L.w(TAG + method + ", a value of [" + value.length() + "] characters is longer than the value size limit of [" + limit + "], it is truncated");
            L.recordLogCode("w202");
        }
        return cut;
    }

    /**
     * Logs a value or call that was ignored, with its log code.
     *
     * @param method the public method or the adapter
     * @param reason what was ignored and why
     * @param code the log code
     */
    private void warn(@Nonnull String method, @Nonnull String reason, @Nonnull String code) {
        L.w(TAG + method + ", " + reason);
        L.recordLogCode(code, AREA_EVENTS);
    }

    /**
     * Adds a field when its value is given.
     *
     * @param fields the fields
     * @param name the name of the field
     * @param value the value, {@code null} to leave it out
     */
    private static void put(@Nonnull Map<String, Object> fields, @Nonnull String name, @Nullable Object value) {
        if (value != null) {
            fields.put(name, value);
        }
    }

    /**
     * A new random ID.
     *
     * @return the ID
     */
    @Nonnull
    private static String newId() {
        return UUID.randomUUID().toString();
    }

    /**
     * What every event of one record call shares.
     */
    private static final class Call {
        final String method;
        final String adapter;
        final String adapterVersion;
        final boolean goesOn;
        final String deviceId;
        final long timestamp;
        final String runId;
        final String threadId;

        /**
         * Keeps the shared values.
         *
         * @param method the public method or the adapter
         * @param adapter the name of the adapter
         * @param adapterVersion the version of the adapter artifact, {@code null} for the core's
         * @param goesOn whether neither the user nor the consent for events changed since the call started
         * @param deviceId the device ID in backend mode, {@code null} otherwise
         * @param timestamp the time of the events
         * @param runId the run ID
         * @param threadId the conversation, {@code null} for none
         */
        Call(String method, String adapter, String adapterVersion, boolean goesOn, String deviceId, long timestamp, String runId, String threadId) {
            this.method = method;
            this.adapter = adapter;
            this.adapterVersion = adapterVersion;
            this.goesOn = goesOn;
            this.deviceId = deviceId;
            this.timestamp = timestamp;
            this.runId = runId;
            this.threadId = threadId;
        }
    }

    /**
     * The AI observability interface, reached through {@code Countly.instance().ai()}.
     */
    public class Ai {

        /**
         * The interface a call goes to: this one while its module runs, the running module's when this one was handed
         * out before that started or kept from one that stopped, and {@code null} while the SDK does not run.
         *
         * @param call the call, for the log line
         * @return the interface, {@code null} for none
         */
        private Ai target(String call) {
            ModuleAi running = runningInstance(call);
            return running == null ? null : running.aiInterface;
        }

        /**
         * The module the SDK runs, for the adapters' calls. While the SDK starts, a module is found before it is initialized.
         *
         * @return the running module, {@code null} while the SDK does not run
         */
        ModuleAi runningModule() {
            ModuleAi running = runningInstance("[Ai] adapter");
            return running == null || running.aiInterface == null ? null : running;
        }

        /**
         * Record one model call, and its tool calls as the observability level allows. In backend mode the events go
         * under the device ID the interaction gives, the device ID provider's, or the configured device ID.
         *
         * @param interaction the model call
         * @return the IDs of the recorded generation, to rate its answer later; {@code null} when nothing was recorded,
         *     as without the events consent
         */
        public AiPromptInfo recordInteraction(AiInteraction interaction) {
            Ai target = target("[Ai] recordInteraction");
            if (target != this) {
                return target == null ? null : target.recordInteraction(interaction);
            }
            try {
                L.i("[Ai] recordInteraction, interaction:[" + interaction + "]");
                return ModuleAi.this.recordInteraction(interaction, "recordInteraction", MANUAL, null, currentPeriodOfThisThread());
            } catch (RuntimeException e) {
                L.e("[Ai] recordInteraction, an unexpected error was caught: " + e);
                return null;
            }
        }

        /**
         * Record the tool calls of a run that called no model. Observability level 0 records none. The tools that a model
         * asked for belong to its call, see {@link AiInteraction#setTools(java.util.List)}.
         *
         * @param run the run and its tool calls
         */
        public void recordToolCalls(AiToolRun run) {
            Ai target = target("[Ai] recordToolCalls");
            if (target != this) {
                if (target != null) {
                    target.recordToolCalls(run);
                }
                return;
            }
            try {
                L.i("[Ai] recordToolCalls, run:[" + run + "]");
                ModuleAi.this.recordToolCalls(run, "recordToolCalls", MANUAL, null, currentPeriodOfThisThread());
            } catch (RuntimeException e) {
                L.e("[Ai] recordToolCalls, an unexpected error was caught: " + e);
            }
        }

        /**
         * Record a rating of a run, or of one generation when its event ID and its run ID are given.
         *
         * @param feedback the rating
         */
        public void recordFeedback(AiFeedback feedback) {
            Ai target = target("[Ai] recordFeedback");
            if (target != this) {
                if (target != null) {
                    target.recordFeedback(feedback);
                }
                return;
            }
            try {
                L.i("[Ai] recordFeedback, feedback:[" + feedback + "]");
                ModuleAi.this.recordFeedback(feedback, "recordFeedback", MANUAL, null);
            } catch (RuntimeException e) {
                L.e("[Ai] recordFeedback, an unexpected error was caught: " + e);
            }
        }
    }
}
