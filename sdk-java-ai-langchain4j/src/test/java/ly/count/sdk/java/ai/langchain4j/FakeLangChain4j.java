package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.observability.api.DefaultAiServiceListenerRegistrar;
import dev.langchain4j.observability.api.event.AiServiceCancelledEvent;
import dev.langchain4j.observability.api.event.AiServiceCompletedEvent;
import dev.langchain4j.observability.api.event.AiServiceErrorEvent;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import ly.count.sdk.java.internal.AiTestSdk;

/**
 * LangChain4j without a server. A real AI service runs on a model with prepared answers, and the listeners can be called by
 * hand, for an order of events that a real service can't be made to have.
 */
final class FakeLangChain4j {

    static final String INTERACTION = "[CLY]_llm_interaction";
    static final String TOOL_USED = "[CLY]_llm_tool_used";
    static final String PARAM = "[CLY]_llm_tool_usage_parameter";

    final List<ChatModelListener> listeners = new ArrayList<>();
    private final CountlyLangChain4j countly;
    private final DefaultAiServiceListenerRegistrar services = new DefaultAiServiceListenerRegistrar();

    /**
     * Plays the library for a listener.
     *
     * @param countly the listener
     */
    FakeLangChain4j(CountlyLangChain4j countly) {
        this.countly = countly;
        listeners.add(countly);
        services.register(countly.aiServiceListeners());
    }

    /**
     * A model that gives prepared answers, one for each call.
     *
     * @param answers what each call does. An asynchronous call whose answer is {@code null} goes on for ever
     * @return the model, which tells the listeners of its calls
     */
    @SafeVarargs
    final ChatModel model(Supplier<ChatResponse>... answers) {
        Queue<Supplier<ChatResponse>> left = new ArrayDeque<>(Arrays.asList(answers));
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return left.remove().get();
            }

            @Override
            public CompletableFuture<ChatResponse> doChatAsync(ChatRequest request) {
                ChatResponse response = left.remove().get();
                return response == null ? new CompletableFuture<>() : CompletableFuture.completedFuture(response);
            }

            @Override
            public List<ChatModelListener> listeners() {
                return listeners;
            }

            @Override
            public ChatRequestParameters defaultRequestParameters() {
                return ChatRequestParameters.builder().modelName("gpt-4o-mini").build();
            }
        };
    }

    /**
     * An answer of a model.
     *
     * @param text the text, {@code null} for none
     * @param requests the tools it asks for
     * @return the answer
     */
    static ChatResponse answer(String text, ToolExecutionRequest... requests) {
        return ChatResponse.builder().id("chatcmpl-1").modelName("gpt-4o-mini-2024-07-18").tokenUsage(new TokenUsage(30, 5))
            .finishReason(requests.length > 0 ? FinishReason.TOOL_EXECUTION : FinishReason.STOP)
            .aiMessage(AiMessage.builder().text(text).toolExecutionRequests(Arrays.asList(requests)).build()).build();
    }

    /**
     * A tool that a model asks for.
     *
     * @param id its call ID, {@code null} for none
     * @param name its name
     * @param orderId its argument
     * @return the request
     */
    static ToolExecutionRequest request(String id, String name, String orderId) {
        return ToolExecutionRequest.builder().id(id).name(name).arguments("{\"order_id\": \"" + orderId + "\"}").build();
    }

    /**
     * An invocation of an AI service that did not start yet.
     *
     * @param parameters names and values of its invocation parameters, in turn
     * @return its context
     */
    static InvocationContext invocation(String... parameters) {
        InvocationParameters given = new InvocationParameters();
        for (int i = 0; i < parameters.length; i += 2) {
            given.put(parameters[i], parameters[i + 1]);
        }
        return InvocationContext.builder().invocationId(UUID.randomUUID()).chatMemoryId("default").invocationParameters(given).build();
    }

    /**
     * An invocation that a part of another one makes, a tool for example.
     *
     * @param parent the context of the other one
     * @param parameters names and values of its own invocation parameters, in turn
     * @return its context
     */
    static InvocationContext nested(InvocationContext parent, String... parameters) {
        return invocation(parameters).toBuilder().parentInvocationId(parent.invocationId()).build();
    }

    /**
     * Tells the listeners that an invocation starts.
     *
     * @param invocation its context
     * @return the context
     */
    InvocationContext started(InvocationContext invocation) {
        services.fireEvent(AiServiceStartedEvent.builder().invocationContext(invocation).userMessage(UserMessage.from("Hi")).build());
        return invocation;
    }

    /**
     * Tells the listeners that an invocation is done.
     *
     * @param invocation its context
     */
    void completed(InvocationContext invocation) {
        services.fireEvent(AiServiceCompletedEvent.builder().invocationContext(invocation).result("done").build());
    }

    /**
     * Tells the listeners that the app cancelled an invocation.
     *
     * @param invocation its context
     */
    void cancelled(InvocationContext invocation) {
        services.fireEvent(AiServiceCancelledEvent.builder().invocationContext(invocation).build());
    }

    /**
     * Tells the listeners that an invocation failed.
     *
     * @param invocation its context
     */
    void failed(InvocationContext invocation) {
        services.fireEvent(AiServiceErrorEvent.builder().invocationContext(invocation).error(new IllegalStateException("failed")).build());
    }

    /**
     * Tells the listeners that a tool ran.
     *
     * @param invocation the context of its invocation
     * @param request what the model asked for
     * @param error the text of its failure, {@code null} when it worked
     */
    void ran(InvocationContext invocation, ToolExecutionRequest request, String error) {
        ran(ToolExecutedEvent.builder().invocationContext(invocation).request(request).resultText(error == null ? "shipped" : error)
            .isError(error != null).build());
    }

    /**
     * Tells the listeners that a tool ran.
     *
     * @param event what is told
     */
    void ran(ToolExecutedEvent event) {
        services.fireEvent(event);
    }

    /**
     * Tells the listener that a model call starts.
     *
     * @param invocation the context of its invocation, {@code null} for a call on its own
     * @return the call
     */
    Call call(InvocationContext invocation) {
        return call(invocation, "Hi");
    }

    /**
     * Tells the listener that a model call starts.
     *
     * @param invocation the context of its invocation, {@code null} for a call on its own
     * @param prompt the text of the user
     * @return the call
     */
    Call call(InvocationContext invocation, String prompt) {
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from(prompt)).modelName("gpt-4o-mini").build();
        return call(invocation, ModelProvider.OPEN_AI, request);
    }

    /**
     * Tells the listener that a model call starts.
     *
     * @param invocation the context of its invocation, {@code null} for a call on its own
     * @param provider the provider that LangChain4j names, {@code null} for none
     * @param request the request
     * @return the call
     */
    Call call(InvocationContext invocation, ModelProvider provider, ChatRequest request) {
        Call call = new Call(invocation == null ? null : invocation.invocationId(), provider, request);
        countly.onRequest(ChatModelRequestContext.builder().chatRequest(request).modelProvider(provider).attributes(call.attributes)
            .invocationId(call.invocationId).build());
        return call;
    }

    /**
     * Some fields of the recorded events of one kind.
     *
     * @param key the event key
     * @param names the fields
     * @return the values of each event, one space apart
     */
    static List<String> rows(String key, String... names) {
        return rows(AiTestSdk.events(key), names);
    }

    /**
     * Some fields of the events of one kind that are recorded for a user.
     *
     * @param deviceId the device ID of the user
     * @param key the event key
     * @param names the fields
     * @return the values of each event, one space apart
     */
    static List<String> rowsOf(String deviceId, String key, String... names) {
        return rows(AiTestSdk.eventsOf(deviceId, key), names);
    }

    /**
     * Some fields of events.
     *
     * @param events the segmentation of each event
     * @param names the fields
     * @return the values of each event, one space apart
     */
    private static List<String> rows(List<Map<String, Object>> events, String... names) {
        List<String> rows = new ArrayList<>();
        for (Map<String, Object> event : events) {
            rows.add(row(event, names));
        }
        return rows;
    }

    /**
     * Some fields of an event.
     *
     * @param event the segmentation of the event
     * @param names the fields
     * @return the values, one space apart
     */
    static String row(Map<String, Object> event, String... names) {
        List<String> values = new ArrayList<>();
        for (String name : names) {
            values.add(String.valueOf(event.get(name)));
        }
        return String.join(" ", values);
    }

    /**
     * A model call whose events the test decides.
     */
    final class Call {
        private final UUID invocationId;
        private final ModelProvider provider;
        private final ChatRequest request;
        private final Map<Object, Object> attributes = new ConcurrentHashMap<>();

        /**
         * Makes a call.
         *
         * @param invocationId the ID of its invocation, {@code null} for none
         * @param provider the provider that LangChain4j names, {@code null} for none
         * @param request the request
         */
        private Call(UUID invocationId, ModelProvider provider, ChatRequest request) {
            this.invocationId = invocationId;
            this.provider = provider;
            this.request = request;
        }

        /**
         * Tells the listener that the model answered.
         *
         * @param response the answer
         */
        void answered(ChatResponse response) {
            countly.onResponse(ChatModelResponseContext.builder().chatResponse(response).chatRequest(request).modelProvider(provider)
                .attributes(attributes).invocationId(invocationId).build());
        }

        /**
         * Tells the listener that the call failed.
         *
         * @param error the failure
         */
        void failed(Throwable error) {
            countly.onError(ChatModelErrorContext.builder().error(error).chatRequest(request).modelProvider(provider).attributes(attributes)
                .invocationId(invocationId).build());
        }
    }
}
