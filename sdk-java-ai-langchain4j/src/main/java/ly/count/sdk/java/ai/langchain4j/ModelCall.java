package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import ly.count.sdk.java.internal.TimeUtils;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiOpenCalls;
import ly.count.sdk.java.internal.ai.AiPromptInfo;
import ly.count.sdk.java.internal.ai.AiRequestConfig;
import ly.count.sdk.java.internal.ai.AiStatus;
import ly.count.sdk.java.internal.ai.AiToolCall;

/**
 * One model call, from its request to its answer.
 */
final class ModelCall implements AiOpenCalls {

    private static final int LONGEST_PREVIEW = 2 * 8192;
    // by name, so that this class still loads when LangChain4j takes one of them away
    private static final Map<String, String> PROVIDERS = new HashMap<>();

    static {
        PROVIDERS.put("OPEN_AI", "openai");
        PROVIDERS.put("AZURE_OPEN_AI", "openai");
        PROVIDERS.put("GOOGLE_AI_GEMINI", "google");
        PROVIDERS.put("GOOGLE_GENAI", "google");
        PROVIDERS.put("GOOGLE_VERTEX_AI_GEMINI", "google");
        PROVIDERS.put("GOOGLE_VERTEX_AI_ANTHROPIC", "anthropic");
        PROVIDERS.put("MISTRAL_AI", "mistral");
        PROVIDERS.put("OTHER", null);
    }

    // set again by Runs when the call starts, and not after that
    Invocation invocation;
    final List<Tool> tools = new ArrayList<>();
    final AiInteraction interaction;
    private final ModelProvider library;
    private String requestedModel;
    private final long started = System.nanoTime();
    private final long startedAt = System.currentTimeMillis();
    private double latencyMs = 0;

    /**
     * Starts the timer of a call and reads its request.
     *
     * @param invocation the invocation it is part of, or its own
     * @param request the request
     * @param library the provider LangChain4j names
     * @param baseUrl the base URL the model calls, {@code null} when unknown
     * @param deviceId the device ID the app gave for this call alone, {@code null} for the one of the invocation
     * @param threadId the conversation the app gave for this call alone, {@code null} for the one of the invocation
     */
    ModelCall(Invocation invocation, ChatRequest request, ModelProvider library, String baseUrl, String deviceId, String threadId) {
        this.invocation = invocation;
        this.library = library;
        this.interaction = new AiInteraction().setApiBaseUrl(baseUrl).setDeviceId(deviceId).setThreadId(threadId != null ? threadId : invocation.threadId)
            .setTraceId(invocation.run.id);
        CountlyLangChain4j.guard(() -> {
            requestedModel = request.modelName();
            interaction.setTextInput(promptText(request.messages())).setRequestConfig(settings(request));
        });
    }

    /**
     * Ends the call when its end can't be told any more: the SDK stops, its user changes, the consent for events is removed, or
     * the app cancelled the call, which the library tells no listener. It is recorded, unless the consent was removed.
     *
     * @param dropped whether the library gave the call up, some time ago
     */
    @Override
    public void finishOpen(boolean dropped) {
        invocation.runs.stop(this, dropped);
    }

    /**
     * Ends the call without an answer.
     *
     * @param dropped whether the library gave it up some time ago. Nobody knows when, so it has the time of its start and no
     * duration
     */
    void stop(boolean dropped) {
        end(null, AiStatus.INCOMPLETE, null);
        if (dropped) {
            latencyMs = 0;
            interaction.setEndedAt(startedAt).setLatencyMs(null);
        }
    }

    /**
     * Sets how long the run of the call took. That is at least as long as the call did, which can end after its run.
     *
     * @param latencyMs the duration in milliseconds
     */
    void setRunLatency(double latencyMs) {
        interaction.setRunLatencyMs(Math.max(latencyMs, this.latencyMs));
    }

    /**
     * Adds the outcome of the call and what the answer says.
     *
     * @param response the answer, {@code null} when there is none
     * @param status the outcome
     * @param error the error message, {@code null} for none
     */
    void end(ChatResponse response, AiStatus status, String error) {
        latencyMs = (System.nanoTime() - started) / 1_000_000.0;
        interaction.setLatencyMs(latencyMs).setStatus(status).setError(error).setEndedAt(TimeUtils.uniqueTimestampMs());
        interaction.setModel(requestedModel).setProvider(provider(requestedModel));
        if (response != null) {
            CountlyLangChain4j.guard(() -> read(response));
        }
    }

    /**
     * Adds what the answer says.
     *
     * @param response the answer
     */
    private void read(ChatResponse response) {
        String model = response.modelName() != null ? response.modelName() : requestedModel;
        interaction.setModel(model).setProvider(provider(model));
        interaction.setResponseId(response.id()).setFinishReason(finishReason(response.finishReason())).setUsage(TokenCounts.of(response.tokenUsage()));
        AiMessage message = response.aiMessage();
        if (message == null) {
            return;
        }
        interaction.setTextOutput(message.text()).setTextReasoning(message.thinking());
        for (ToolExecutionRequest request : message.toolExecutionRequests()) {
            if (Tool.isNamed(request)) {
                tools.add(new Tool(invocation, request));
            }
        }
    }

    /**
     * Records the call, with the tools it asked for and what is known of their outcomes.
     *
     * @return {@code false} when it is not recorded, as when the consent for events was removed since its start
     */
    boolean record() {
        List<AiToolCall> calls = new ArrayList<>();
        for (Tool tool : tools) {
            calls.add(tool.call);
        }
        AiPromptInfo[] recorded = new AiPromptInfo[1];
        CountlyLangChain4j.guard(() -> recorded[0] = invocation.start.recordInteraction(interaction.setTools(calls)));
        return recorded[0] != null;
    }

    /**
     * The vendor of the model: the one that its name says, else the one that the requested name says, else LangChain4j's name
     * for the provider that the app calls.
     *
     * @param model the model that answered, {@code null} when it is not known
     * @return the vendor, {@code null} when nothing names it
     */
    private String provider(String model) {
        String vendor = AiAdapterCalls.providerFromModel(model);
        vendor = vendor == null ? AiAdapterCalls.providerFromModel(requestedModel) : vendor;
        if (vendor != null || library == null) {
            return vendor;
        }
        return PROVIDERS.containsKey(library.name()) ? PROVIDERS.get(library.name()) : library.name().toLowerCase(Locale.ROOT);
    }

    /**
     * The settings of a call.
     *
     * @param request the request
     * @return the settings
     */
    private static AiRequestConfig settings(ChatRequest request) {
        // OpenAI has a limit of its own, the only one that its reasoning models take
        Number limit = TokenCounts.count(request.parameters(), "maxCompletionTokens");
        if (limit == null) {
            limit = request.maxOutputTokens();
        }
        return new AiRequestConfig().setTemperature(request.temperature()).setTopP(request.topP()).setMaxTokens(limit)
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
     * The preview text of the messages: the text of the user and assistant messages. It is cut when it is longer than a
     * preview can be, which has at most 8192 characters of one or two {@code char} values: a run keeps the text of each of its
     * calls, and each holds the whole conversation so far.
     *
     * @param messages the messages
     * @return the text, {@code null} when there is none
     */
    private static String promptText(List<ChatMessage> messages) {
        List<String[]> roles = new ArrayList<>();
        for (ChatMessage message : messages) {
            if (message instanceof UserMessage) {
                roles.add(new String[] { "user", userText((UserMessage) message) });
            } else if (message instanceof AiMessage) {
                roles.add(new String[] { "assistant", ((AiMessage) message).text() });
            }
        }
        String text = AiAdapterCalls.messagesText(roles);
        return text == null || text.length() <= LONGEST_PREVIEW ? text : text.substring(0, LONGEST_PREVIEW + 1);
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
}
