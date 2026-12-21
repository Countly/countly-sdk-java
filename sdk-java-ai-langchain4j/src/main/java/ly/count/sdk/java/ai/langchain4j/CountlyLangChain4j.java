package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import dev.langchain4j.observability.api.listener.AiServiceCancelledListener;
import dev.langchain4j.observability.api.listener.AiServiceCompletedListener;
import dev.langchain4j.observability.api.listener.AiServiceErrorListener;
import dev.langchain4j.observability.api.listener.AiServiceListener;
import dev.langchain4j.observability.api.listener.AiServiceStartedListener;
import dev.langchain4j.observability.api.listener.ToolExecutedEventListener;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiRequestConfig;
import ly.count.sdk.java.internal.ai.AiStatus;
import ly.count.sdk.java.internal.ai.AiToolCall;
import ly.count.sdk.java.internal.ai.AiToolRun;
import ly.count.sdk.java.internal.ai.AiToolStatus;
import ly.count.sdk.java.internal.ai.AiUsage;

/**
 * Records LangChain4j model calls, AI service runs and tool calls as Countly AI events.
 * <pre>{@code
 * CountlyLangChain4j countly = new CountlyLangChain4j();
 * ChatModel model = OpenAiChatModel.builder()...listeners(List.of(countly)).build();
 * Assistant assistant = AiServices.builder(Assistant.class).chatModel(model).registerListeners(countly.aiServiceListeners()).build();
 * }</pre>
 * Every model call of one AI service invocation shares its run ID. While the invocation runs its model calls are kept,
 * so that each one carries the run's duration and the outcomes of its tools; they are recorded when the invocation
 * ends. A model called on its own is recorded when it answers. In backend mode the device ID comes from the
 * invocation parameter "countly_device_id", the device ID given here, or the configuration's device ID provider.
 */
public class CountlyLangChain4j implements ChatModelListener {

    static final String ADAPTER = "langchain4j";
    static final String VERSION = readVersion();
    static final String DEVICE_ID_PARAMETER = "countly_device_id";
    static final String THREAD_ID_PARAMETER = "countly_thread_id";
    private static final String STARTED = CountlyLangChain4j.class.getName() + ".started";
    private static final Map<ModelProvider, String> PROVIDERS = new HashMap<>();

    static {
        PROVIDERS.put(ModelProvider.OPEN_AI, "openai");
        PROVIDERS.put(ModelProvider.AZURE_OPEN_AI, "openai");
        PROVIDERS.put(ModelProvider.ANTHROPIC, "anthropic");
        PROVIDERS.put(ModelProvider.GOOGLE_AI_GEMINI, "google");
        PROVIDERS.put(ModelProvider.GOOGLE_GENAI, "google");
        PROVIDERS.put(ModelProvider.GOOGLE_VERTEX_AI_GEMINI, "google");
        PROVIDERS.put(ModelProvider.MISTRAL_AI, "mistral");
        PROVIDERS.put(ModelProvider.COHERE, "cohere");
    }

    private final String deviceId;
    private final String threadId;
    private final String baseUrl;
    private final Map<UUID, Run> runs = new ConcurrentHashMap<>();

    /**
     * Creates a listener whose calls go under the device ID the configuration resolves.
     */
    public CountlyLangChain4j() {
        this(null, null, null);
    }

    /**
     * Creates a listener with a device ID, a conversation and a base URL for every call it sees.
     *
     * @param deviceId the device ID in backend mode, {@code null} to resolve it as the configuration says
     * @param threadId the conversation, {@code null} to read it from each invocation
     * @param baseUrl the base URL the model calls, for its endpoint class, {@code null} when unknown
     */
    public CountlyLangChain4j(String deviceId, String threadId, String baseUrl) {
        this.deviceId = deviceId;
        this.threadId = threadId;
        this.baseUrl = baseUrl;
    }

    /**
     * The AI service listeners that mark where a run starts and ends and what its tools returned. Register them with
     * {@code AiServices.builder(...).registerListeners(...)}.
     *
     * @return the listeners
     */
    public List<AiServiceListener<?>> aiServiceListeners() {
        return Arrays.asList((AiServiceStartedListener) this::runStarted, (AiServiceCompletedListener) event -> runEnded(event.invocationContext()),
            (AiServiceErrorListener) event -> runEnded(event.invocationContext()), (AiServiceCancelledListener) event -> runEnded(event.invocationContext()),
            (ToolExecutedEventListener) this::toolExecuted);
    }

    /**
     * Starts the timer of a model call.
     *
     * @param context the request of the call
     */
    @Override
    public void onRequest(ChatModelRequestContext context) {
        try {
            context.attributes().put(STARTED, System.nanoTime());
        } catch (RuntimeException ignored) {
            // a call without a start time is recorded without its duration
        }
    }

    /**
     * Records a model call that answered, or keeps it until its run ends.
     *
     * @param context the answer of the call
     */
    @Override
    public void onResponse(ChatModelResponseContext context) {
        try {
            ended(context.invocationId(), context.attributes(), context.chatRequest(), context.modelProvider(), context.chatResponse(), AiStatus.SUCCESS, null);
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Records a model call that failed, or keeps it until its run ends.
     *
     * @param context the error of the call
     */
    @Override
    public void onError(ChatModelErrorContext context) {
        try {
            Throwable error = context.error();
            String message = error == null ? null : error.getMessage();
            ended(context.invocationId(), context.attributes(), context.chatRequest(), context.modelProvider(), null, AiStatus.ERROR,
                message != null && !message.isEmpty() ? message : error == null ? null : error.getClass().getSimpleName());
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Starts a run when an AI service invocation starts.
     *
     * @param event the start of the invocation
     */
    private void runStarted(AiServiceStartedEvent event) {
        try {
            InvocationContext invocation = event.invocationContext();
            if (invocation == null || invocation.invocationId() == null) {
                return;
            }
            runs.put(invocation.invocationId(), new Run(parameter(invocation, DEVICE_ID_PARAMETER), thread(invocation)));
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Records the kept model calls and the tools no model call asked for, when an AI service invocation ends.
     *
     * @param invocation the invocation
     */
    private void runEnded(InvocationContext invocation) {
        try {
            Run run = invocation == null || invocation.invocationId() == null ? null : runs.remove(invocation.invocationId());
            if (run == null) {
                return;
            }
            String runId = invocation.invocationId().toString();
            List<Generation> held;
            List<AiToolCall> unmatched;
            synchronized (run) {
                held = new ArrayList<>(run.held);
                unmatched = new ArrayList<>(run.unmatched);
            }
            double runLatency = (System.nanoTime() - run.started) / 1_000_000.0;
            for (Generation generation : held) {
                AiAdapterCalls.recordInteraction(ADAPTER, VERSION, generation.interaction.setRunLatencyMs(runLatency).setTools(generation.calls));
            }
            if (!unmatched.isEmpty()) {
                AiAdapterCalls.recordToolCalls(ADAPTER, VERSION, new AiToolRun(runId, unmatched).setThreadId(run.threadId).setTraceId(runId).setDeviceId(run.deviceId));
            }
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Adds the outcome of a tool to the kept model call that asked for it: by its call ID, else the first call of its
     * name without an outcome. A tool outside a run is recorded under the invocation.
     *
     * @param event the tool call that ran
     */
    private void toolExecuted(ToolExecutedEvent event) {
        try {
            ToolExecutionRequest request = event.request();
            if (request == null || request.name() == null || request.name().isEmpty()) {
                return;
            }
            AiToolStatus status = event.isError() ? AiToolStatus.ERROR : AiToolStatus.SUCCESS;
            String error = event.isError() ? event.resultText() : null;
            InvocationContext invocation = event.invocationContext();
            UUID invocationId = invocation == null ? null : invocation.invocationId();
            Run run = invocationId == null ? null : runs.get(invocationId);
            if (run != null) {
                synchronized (run) {
                    if (!run.attachOutcome(request, status, error)) {
                        run.unmatched.add(toolCall(request).setStatus(status).setError(error));
                    }
                }
                return;
            }
            String runId = invocationId != null ? invocationId.toString() : UUID.randomUUID().toString();
            AiAdapterCalls.recordToolCalls(ADAPTER, VERSION, new AiToolRun(runId, Collections.singletonList(toolCall(request).setStatus(status).setError(error)))
                .setDeviceId(deviceId).setThreadId(threadId));
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Builds the interaction of a model call, and records it, or keeps it when its run is still going.
     *
     * @param invocationId the AI service invocation, {@code null} for a call on its own
     * @param attributes the attributes of the call
     * @param request the request
     * @param provider the provider LangChain4j names
     * @param response the answer, {@code null} for a failed call
     * @param status the outcome
     * @param error the error message, {@code null} for none
     */
    private void ended(UUID invocationId, Map<Object, Object> attributes, ChatRequest request, ModelProvider provider, ChatResponse response, AiStatus status,
        String error) {
        Object started = attributes == null ? null : attributes.get(STARTED);
        Double latency = started instanceof Long ? (System.nanoTime() - (Long) started) / 1_000_000.0 : null;
        Run run = invocationId == null ? null : runs.get(invocationId);
        AiMessage message = response == null ? null : response.aiMessage();
        String model = response != null && response.modelName() != null ? response.modelName() : request == null ? null : request.modelName();
        String providerName = AiAdapterCalls.providerFromModel(model) == null && provider != null ? PROVIDERS.get(provider) : null;
        TokenUsage tokens = response == null ? null : response.tokenUsage();
        Generation generation = new Generation(message == null ? null : message.toolExecutionRequests());
        AiInteraction interaction = new AiInteraction().setModel(model).setProvider(providerName).setApiBaseUrl(baseUrl).setStatus(status)
            .setFinishReason(response == null ? null : finishReason(response.finishReason())).setError(error)
            .setUsage(tokens == null ? null : new AiUsage().setInput(tokens.inputTokenCount()).setOutput(tokens.outputTokenCount())).setLatencyMs(latency)
            .setResponseId(response == null ? null : response.id()).setRequestConfig(requestConfig(request))
            .setTextInput(request == null ? null : promptText(request.messages())).setTextOutput(message == null ? null : message.text())
            .setTextReasoning(message == null ? null : message.thinking());
        String runId = invocationId != null ? invocationId.toString() : null;
        if (run == null) {
            AiAdapterCalls.recordInteraction(ADAPTER, VERSION, interaction.setRunId(runId).setTraceId(runId).setDeviceId(deviceId).setThreadId(threadId)
                .setTools(generation.calls));
            return;
        }
        synchronized (run) {
            interaction.setRunId(runId).setTraceId(runId).setGenerationIndex(run.held.size()).setDeviceId(run.deviceId != null ? run.deviceId : deviceId)
                .setThreadId(threadId != null ? threadId : run.threadId);
            generation.interaction = interaction;
            run.held.add(generation);
        }
    }

    /**
     * The settings of a call.
     *
     * @param request the request
     * @return the settings, {@code null} without a request
     */
    private static AiRequestConfig requestConfig(ChatRequest request) {
        if (request == null) {
            return null;
        }
        return new AiRequestConfig().setTemperature(request.temperature()).setTopP(request.topP()).setMaxTokens(request.maxOutputTokens())
            .setFrequencyPenalty(request.frequencyPenalty()).setPresencePenalty(request.presencePenalty());
    }

    /**
     * The finish reason in the words the providers use.
     *
     * @param reason LangChain4j's reason
     * @return the reason, {@code null} when not reported
     */
    private static String finishReason(FinishReason reason) {
        if (reason == null) {
            return null;
        }
        return reason == FinishReason.TOOL_EXECUTION ? "tool_calls" : reason.name().toLowerCase(Locale.ROOT);
    }

    /**
     * The preview text of the messages: the text of the user and assistant messages.
     *
     * @param messages the messages
     * @return the text, {@code null} when there is none
     */
    private static String promptText(List<ChatMessage> messages) {
        if (messages == null) {
            return null;
        }
        List<String[]> roles = new ArrayList<>();
        for (ChatMessage message : messages) {
            if (message instanceof UserMessage) {
                roles.add(new String[] { "user", userText((UserMessage) message) });
            } else if (message instanceof AiMessage) {
                roles.add(new String[] { "assistant", ((AiMessage) message).text() });
            }
        }
        return AiAdapterCalls.messagesText(roles);
    }

    /**
     * The text of a user message: its text parts, one space apart.
     *
     * @param message the message
     * @return the text
     */
    private static String userText(UserMessage message) {
        if (message.hasSingleText()) {
            return message.singleText();
        }
        StringBuilder out = new StringBuilder();
        for (Content content : message.contents()) {
            if (content instanceof TextContent && ((TextContent) content).text() != null && !((TextContent) content).text().isEmpty()) {
                if (out.length() > 0) {
                    out.append(' ');
                }
                out.append(((TextContent) content).text());
            }
        }
        return out.toString();
    }

    /**
     * A tool call of a request, with its arguments.
     *
     * @param request the request
     * @return the tool call
     */
    private static AiToolCall toolCall(ToolExecutionRequest request) {
        return new AiToolCall(request.name()).setCallId(request.id()).setArguments(AiAdapterCalls.jsonArguments(request.arguments()));
    }

    /**
     * A text invocation parameter.
     *
     * @param invocation the invocation
     * @param name the name of the parameter
     * @return the value, {@code null} when it is not text
     */
    private static String parameter(InvocationContext invocation, String name) {
        InvocationParameters parameters = invocation.invocationParameters();
        Object value = parameters == null || !parameters.containsKey(name) ? null : parameters.get(name);
        return value instanceof String && !((String) value).isEmpty() ? (String) value : null;
    }

    /**
     * The conversation of an invocation: its "countly_thread_id" parameter, else its chat memory ID.
     *
     * @param invocation the invocation
     * @return the conversation, {@code null} when there is none
     */
    private static String thread(InvocationContext invocation) {
        String thread = parameter(invocation, THREAD_ID_PARAMETER);
        if (thread != null) {
            return thread;
        }
        Object memoryId = invocation.chatMemoryId();
        return memoryId == null || "default".equals(memoryId) ? null : memoryId.toString();
    }

    /**
     * The version of this artifact, written into its resources at build time.
     *
     * @return the version
     */
    private static String readVersion() {
        Properties properties = new Properties();
        try (InputStream in = CountlyLangChain4j.class.getResourceAsStream("version.properties")) {
            if (in != null) {
                properties.load(in);
            }
        } catch (Exception ignored) {
            // the version is only a label of the events
        }
        return properties.getProperty("version", "unknown");
    }

    /**
     * One model call kept until its run ends, with the tool calls it asked for.
     */
    private static final class Generation {
        AiInteraction interaction;
        final List<AiToolCall> calls = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final List<Boolean> done = new ArrayList<>();

        /**
         * Keeps the tool calls a model asked for, those with a name.
         *
         * @param requests the requests of the model, {@code null} for none
         */
        Generation(List<ToolExecutionRequest> requests) {
            if (requests == null) {
                return;
            }
            for (ToolExecutionRequest request : requests) {
                if (request != null && request.name() != null && !request.name().isEmpty()) {
                    calls.add(toolCall(request));
                    ids.add(request.id());
                    names.add(request.name());
                    done.add(Boolean.FALSE);
                }
            }
        }
    }

    /**
     * One AI service invocation: its model calls and the tools no model call asked for.
     */
    private static final class Run {
        final long started = System.nanoTime();
        final String deviceId;
        final String threadId;
        final List<Generation> held = new ArrayList<>();
        final List<AiToolCall> unmatched = new ArrayList<>();

        /**
         * Starts a run.
         *
         * @param deviceId the device ID the invocation gives, {@code null} for none
         * @param threadId the conversation of the invocation, {@code null} for none
         */
        Run(String deviceId, String threadId) {
            this.deviceId = deviceId;
            this.threadId = threadId;
        }

        /**
         * Adds the outcome of a tool to the first kept tool call it belongs to: the one with its call ID, else the
         * first one of its name without an outcome.
         *
         * @param request the tool call that ran
         * @param status its outcome
         * @param error its error, {@code null} for none
         * @return {@code false} when no kept tool call matches
         */
        boolean attachOutcome(ToolExecutionRequest request, AiToolStatus status, String error) {
            for (int pass = 0; pass < 2; pass++) {
                for (Generation generation : held) {
                    for (int i = 0; i < generation.calls.size(); i++) {
                        boolean match = pass == 0 ? request.id() != null && request.id().equals(generation.ids.get(i)) : request.name().equals(generation.names.get(i));
                        if (match && !generation.done.get(i)) {
                            generation.calls.get(i).setStatus(status).setError(error);
                            generation.done.set(i, Boolean.TRUE);
                            return true;
                        }
                    }
                }
            }
            return false;
        }
    }
}
