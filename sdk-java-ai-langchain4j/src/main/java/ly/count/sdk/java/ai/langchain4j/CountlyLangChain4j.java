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
import java.util.concurrent.CancellationException;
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
 * ends. A model called on its own is recorded when it answers.
 * <p>
 * In backend mode the device ID comes from the invocation parameter "countly_device_id", the device ID given here, or the
 * configuration's device ID provider, which is asked on the app's thread when the invocation or the call starts. A
 * single model call can have the same name among its listener attributes. The conversation comes from
 * "countly_thread_id" in the same places, or from the chat memory ID.
 */
public class CountlyLangChain4j implements ChatModelListener {

    static final String ADAPTER = "langchain4j";
    static final String VERSION = readVersion();
    private static final String DEVICE_ID = "countly_device_id";
    private static final String THREAD_ID = "countly_thread_id";
    private static final int MOST_CAUSES = 20;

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
        try {
            Map<Object, Object> attributes = context.attributes();
            if (attributes.containsKey(key)) {
                // the model has this listener twice
                return;
            }
            String device = text(attributes.get(DEVICE_ID));
            String thread = text(attributes.get(THREAD_ID));
            UUID invocationId = context.invocationId();
            Run run = runs.find(invocationId);
            if (run == null && invocationId == null) {
                run = run(device, thread, null, null, false);
                device = null;
            } else if (run == null) {
                run = run(null, null, null, invocationId, false);
                run = run == null ? null : runs.begin(run, invocationId);
            }
            if (run != null) {
                ModelCall call = new ModelCall(run, context.chatRequest(), context.modelProvider(), baseUrl, device, thread);
                attributes.put(key, call);
                runs.begin(call, attributes);
            }
        } catch (RuntimeException ignored) {
            // recording never reaches the app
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
            Object call = context.attributes().remove(key);
            if (call != null) {
                runs.end((ModelCall) call, context.chatResponse(), AiStatus.SUCCESS, null);
            }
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
            Object call = context.attributes().remove(key);
            if (call == null) {
                return;
            }
            if (isStop(error)) {
                runs.stop((ModelCall) call, false);
                return;
            }
            String message = error == null ? null : error.getMessage();
            runs.end((ModelCall) call, null, AiStatus.ERROR,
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
            begin(event.invocationContext(), true);
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Records the kept model calls and the tools no model call asked for, when an AI service invocation ends.
     *
     * @param invocation the invocation
     * @param cancelled whether the app cancelled it
     */
    private void runEnded(InvocationContext invocation, boolean cancelled) {
        try {
            runs.end(invocation.invocationId(), cancelled);
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Adds the outcome of a tool to the model call that asked for it, or records the tool on its own.
     *
     * @param event the tool call that ran
     */
    private void toolExecuted(ToolExecutedEvent event) {
        try {
            ToolExecutionRequest request = event.request();
            if (!Tool.isNamed(request)) {
                return;
            }
            Run known = runs.find(event.invocationContext().invocationId());
            Run run = known != null ? known : begin(event.invocationContext(), false);
            if (run != null) {
                runs.end(run, new Tool(request), event.isError() ? AiToolStatus.ERROR : AiToolStatus.SUCCESS, event.isError() ? event.resultText() : null);
            }
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Settles whose an invocation is. The chat memory names its conversation when the app names none.
     *
     * @param invocation the invocation
     * @param ends whether its end will be told, because it starts now
     * @return its run, {@code null} when it can't be recorded
     */
    private Run begin(InvocationContext invocation, boolean ends) {
        if (invocation == null || invocation.invocationId() == null) {
            return null;
        }
        InvocationParameters parameters = invocation.invocationParameters();
        Object memoryId = invocation.chatMemoryId();
        Run run = run(parameters == null ? null : text(parameters.get(DEVICE_ID)), parameters == null ? null : text(parameters.get(THREAD_ID)),
            memoryId == null || "default".equals(memoryId) ? null : memoryId.toString(), invocation.invocationId(), ends);
        return run == null ? null : runs.begin(run, invocation.invocationId());
    }

    /**
     * Settles whose a run is. Called on the app's thread, when the run starts.
     *
     * @param device the device ID that was given for it, {@code null} for the one of this listener
     * @param thread the conversation that was given for it, {@code null} for the one of this listener
     * @param otherThread the conversation when there is no other, {@code null} for none
     * @param id the ID of the run, {@code null} for a new one. Only its text is kept: the object lives for as long as the
     * invocation
     * @param ends whether its end will be told
     * @return the run, {@code null} while the SDK does not run
     */
    private Run run(String device, String thread, String otherThread, UUID id, boolean ends) {
        AiStartedCall start = AiAdapterCalls.start(ADAPTER, VERSION, device != null ? device : deviceId, id == null ? null : id.toString());
        String ownThread = thread != null ? thread : threadId;
        return start == null ? null : new Run(runs, start, ownThread != null ? ownThread : otherThread, ends);
    }

    /**
     * Whether the app stopped a call itself: it cancelled the call or interrupted the thread that waits for the answer. That
     * is no error of the model.
     *
     * @param error what the call failed with
     * @return {@code true} when it did
     */
    private static boolean isStop(Throwable error) {
        Throwable cause = error;
        for (int level = 0; cause != null && level < MOST_CAUSES; level++) {
            if (cause instanceof InterruptedException || cause instanceof CancellationException) {
                return true;
            }
            cause = cause.getCause();
        }
        return Thread.currentThread().isInterrupted();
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
