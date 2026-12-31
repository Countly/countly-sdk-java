package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import dev.langchain4j.observability.api.listener.AiServiceCancelledListener;
import dev.langchain4j.observability.api.listener.AiServiceCompletedListener;
import dev.langchain4j.observability.api.listener.AiServiceErrorListener;
import dev.langchain4j.observability.api.listener.AiServiceListener;
import dev.langchain4j.observability.api.listener.AiServiceStartedListener;
import dev.langchain4j.observability.api.listener.ToolExecutedEventListener;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import ly.count.sdk.java.internal.ai.AiStatus;
import ly.count.sdk.java.internal.ai.AiToolStatus;

/**
 * Records LangChain4j model calls, AI service runs and tool calls as Countly AI events.
 * <pre>{@code
 * CountlyLangChain4j countly = new CountlyLangChain4j();
 * ChatModel model = OpenAiChatModel.builder()...listeners(List.of(countly)).build();
 * Assistant assistant = AiServices.builder(Assistant.class).chatModel(model).registerListeners(countly.aiServiceListeners()).build();
 * }</pre>
 * Every model call of one AI service invocation shares its run ID. While the invocation runs its model calls are kept,
 * so that each one carries the run's duration and the outcomes of its tools; they are recorded when the invocation
 * ends. A model called on its own is recorded when it answers. An AI service that a part of another one calls, like a tool
 * of it, belongs to the run of that one.
 * <p>
 * In backend mode the device ID comes from the invocation parameter "countly_device_id", the outer service, the device ID
 * given here, or the configuration's device ID provider, which is asked on the app's thread when the invocation or the call
 * starts. A single model call can have the same name among its listener attributes. The conversation comes from
 * "countly_thread_id" in the same places, or from the chat memory ID.
 */
public class CountlyLangChain4j implements ChatModelListener {

    static final String ADAPTER = "langchain4j";
    static final String VERSION = readVersion();
    private static final String DEVICE_ID = "countly_device_id";
    private static final String THREAD_ID = "countly_thread_id";

    private final String deviceId;
    private final String threadId;
    private final String baseUrl;
    private final Object key = new Object();
    final Runs runs = new Runs();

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
        return Arrays.asList((AiServiceStartedListener) this::runStarted, (AiServiceCompletedListener) event -> runEnded(event.invocationContext(), false),
            (AiServiceErrorListener) event -> runEnded(event.invocationContext(), false),
            (AiServiceCancelledListener) event -> runEnded(event.invocationContext(), true), (ToolExecutedEventListener) this::toolExecuted);
    }

    /**
     * Starts the timer of a model call, and settles whose it is.
     *
     * @param context the request of the call
     */
    @Override
    public void onRequest(ChatModelRequestContext context) {
        guard(() -> {
            Map<Object, Object> attributes = context.attributes();
            if (attributes.containsKey(key)) {
                // the model has this listener twice
                return;
            }
            String device = text(attributes.get(DEVICE_ID));
            String thread = text(attributes.get(THREAD_ID));
            UUID id = context.invocationId();
            Invocation invocation = runs.find(id);
            if (invocation == null) {
                AiStartedCall start = start(id == null && device != null ? device : deviceId, id == null ? null : id.toString());
                if (start == null) {
                    return;
                }
                if (id == null) {
                    invocation = new Invocation(runs, null, null, new Run(start.runId()), start, threadId, false);
                    device = null;
                } else {
                    invocation = runs.begin(id, null, start, threadId, false);
                }
            }
            ModelCall call = new ModelCall(invocation, context.chatRequest(), context.modelProvider(), baseUrl, device, thread);
            attributes.put(key, call);
            runs.begin(call, id, attributes);
        });
    }

    /**
     * Records a model call that answered, or keeps it until its run ends.
     *
     * @param context the answer of the call
     */
    @Override
    public void onResponse(ChatModelResponseContext context) {
        guard(() -> {
            Object call = context.attributes().remove(key);
            if (call != null) {
                runs.end((ModelCall) call, context.chatResponse(), AiStatus.SUCCESS, null);
            }
        });
    }

    /**
     * Records a model call that failed, or keeps it until its run ends.
     *
     * @param context the error of the call
     */
    @Override
    public void onError(ChatModelErrorContext context) {
        guard(() -> {
            Object call = context.attributes().remove(key);
            if (call != null && Failures.isStop(context.error())) {
                runs.stop((ModelCall) call, false);
            } else if (call != null) {
                runs.end((ModelCall) call, null, AiStatus.ERROR, Failures.textOf(context.error()));
            }
        });
    }

    /**
     * Starts a run when an AI service invocation starts.
     *
     * @param event the start of the invocation
     */
    private void runStarted(AiServiceStartedEvent event) {
        guard(() -> begin(event.invocationContext(), true));
    }

    /**
     * Records the kept model calls and the tools no model call asked for, when an AI service invocation ends.
     *
     * @param invocation the invocation
     * @param cancelled whether the app cancelled it
     */
    private void runEnded(InvocationContext invocation, boolean cancelled) {
        guard(() -> runs.end(invocation.invocationId(), cancelled));
    }

    /**
     * Adds the outcome of a tool to the model call that asked for it, or records the tool on its own.
     *
     * @param event the tool call that ran
     */
    private void toolExecuted(ToolExecutedEvent event) {
        guard(() -> {
            ToolExecutionRequest request = event.request();
            if (!Tool.isNamed(request)) {
                return;
            }
            UUID id = event.invocationContext().invocationId();
            Invocation known = runs.find(id);
            Invocation invocation = known != null ? known : begin(event.invocationContext(), false);
            if (invocation != null) {
                AiToolStatus status = statusOf(event);
                runs.end(invocation, id, request, status, status == AiToolStatus.ERROR ? Failures.textOf(event.resultContents()) : null);
            }
        });
    }

    /**
     * Settles whose an invocation is: what the app names for it, else what the invocation has that a part of called it, else
     * what the app gave this listener. The chat memory names the conversation when nothing else does.
     *
     * @param context the invocation
     * @param ends whether its end will be told, because it starts now
     * @return the invocation, {@code null} when it can't be recorded
     */
    private Invocation begin(InvocationContext context, boolean ends) {
        if (context == null || context.invocationId() == null) {
            return null;
        }
        Invocation parent = runs.find(context.parentInvocationId());
        InvocationParameters parameters = context.invocationParameters();
        String device = parameters == null ? null : text(parameters.get(DEVICE_ID));
        String thread = parameters == null ? null : text(parameters.get(THREAD_ID));
        String otherDevice = parent == null ? deviceId : parent.start.deviceId();
        String otherThread = parent == null ? threadId : parent.threadId;
        Object memoryId = context.chatMemoryId();
        if (thread == null && otherThread == null && memoryId != null && !"default".equals(memoryId)) {
            otherThread = memoryId.toString();
        }
        AiStartedCall start = start(device != null ? device : otherDevice, parent == null ? context.invocationId().toString() : parent.run.id);
        return start == null ? null : runs.begin(context.invocationId(), parent, start, thread != null ? thread : otherThread, ends);
    }

    /**
     * Settles the user of an invocation or a model call. Called on the app's thread, when it starts.
     *
     * @param device the device ID that was given for it, {@code null} for none
     * @param runId the ID of its run, {@code null} for a new one
     * @return the start, {@code null} while the SDK does not run or has no consent for events
     */
    private static AiStartedCall start(String device, String runId) {
        return AiAdapterCalls.start(ADAPTER, VERSION, device, runId);
    }

    /**
     * Does a part of the recording. Nothing that goes wrong in it reaches the app, which the library does not prevent in
     * every case, and the rest is recorded all the same.
     *
     * @param work the part
     */
    static void guard(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            AiAdapterCalls.warn(ADAPTER, "a part of a call is not recorded: " + e);
        }
    }

    /**
     * The outcome of a tool.
     *
     * @param event the tool call that ran
     * @return the outcome, {@code null} when it is not known: a framework that runs its own AI services does not have to say
     * whether a tool failed
     */
    private static AiToolStatus statusOf(ToolExecutedEvent event) {
        try {
            return event.isError() ? AiToolStatus.ERROR : AiToolStatus.SUCCESS;
        } catch (UnsupportedOperationException notReported) {
            return null;
        }
    }

    /**
     * A value that the app gave as a text.
     *
     * @param value the value
     * @return the text, {@code null} when it is none
     */
    private static String text(Object value) {
        return value instanceof String && !((String) value).isEmpty() ? (String) value : null;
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
}
