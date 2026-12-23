package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClient;
import com.openai.core.RequestOptions;
import com.openai.core.http.HttpResponseFor;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.services.blocking.ChatService;
import com.openai.services.blocking.ResponseService;
import com.openai.services.blocking.chat.ChatCompletionService;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiStartedCall;

/**
 * Records the model calls of an OpenAI client as Countly AI events: chat completions and responses, with and without
 * streams, through {@code withRawResponse()} too.
 * <pre>{@code
 * OpenAIClient client = CountlyOpenAI.observe(OpenAIOkHttpClient.fromEnv(), "https://api.openai.com/v1");
 * }</pre>
 * The client returned behaves like the one given; every call reaches it unchanged and returns or throws the same. The
 * library's async client, structured outputs and other services are not recorded. The Countly SDK must be initialized
 * for calls to be recorded.
 */
public final class CountlyOpenAI {

    static final String ADAPTER = "openai";
    static final String VERSION = readVersion();

    /**
     * The library interfaces the returned client is navigated through: each is handed out observed.
     */
    private static final Set<Class<?>> NAVIGATED = new HashSet<>(Arrays.asList(OpenAIClient.class, OpenAIClient.WithRawResponse.class, ChatService.class,
        ChatService.WithRawResponse.class, ChatCompletionService.class, ChatCompletionService.WithRawResponse.class, ResponseService.class,
        ResponseService.WithRawResponse.class));

    private CountlyOpenAI() {
    }

    /**
     * Returns the client with its model calls recorded. The endpoint class of the calls is "unknown", as the client
     * does not tell its base URL; give it with {@link #observe(OpenAIClient, String)}.
     *
     * @param client the client
     * @return the observed client, the same one when it already is observed, {@code null} for {@code null}
     */
    public static OpenAIClient observe(OpenAIClient client) {
        return observe(client, null);
    }

    /**
     * Returns the client with its model calls recorded under the endpoint class of its base URL. Only the host of the
     * URL is sent.
     *
     * @param client the client
     * @param baseUrl the base URL the client calls, such as "https://api.openai.com/v1"
     * @return the observed client, the same one when it already is observed, {@code null} for {@code null}
     */
    public static OpenAIClient observe(OpenAIClient client, String baseUrl) {
        if (client == null || isObserved(client)) {
            return client;
        }
        try {
            return proxy(OpenAIClient.class, client, new Navigator(client, baseUrl));
        } catch (RuntimeException e) {
            return client;
        }
    }

    /**
     * Whether an object is one this adapter handed out.
     *
     * @param value the object
     * @return {@code true} when it is observed already
     */
    private static boolean isObserved(Object value) {
        return Proxy.isProxyClass(value.getClass()) && Proxy.getInvocationHandler(value) instanceof Forwarder;
    }

    /**
     * Creates an object of a library interface that forwards to the library's own.
     *
     * @param type the interface
     * @param target the library's object
     * @param handler what decides about each call
     * @param <T> the interface type
     * @return the forwarding object
     */
    static <T> T proxy(Class<T> type, Object target, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }

    /**
     * The version of this artifact, written into its resources at build time.
     *
     * @return the version
     */
    private static String readVersion() {
        Properties properties = new Properties();
        try (InputStream in = CountlyOpenAI.class.getResourceAsStream("version.properties")) {
            if (in != null) {
                properties.load(in);
            }
        } catch (Exception ignored) {
            // the version is only a label of the events
        }
        return properties.getProperty("version", "unknown");
    }

    /**
     * Forwards every call to the library's object; the subclasses step in where a call is recorded.
     */
    abstract static class Forwarder implements InvocationHandler {
        final Object target;

        /**
         * Forwards to a library object.
         *
         * @param target the library's object
         */
        Forwarder(Object target) {
            this.target = target;
        }

        /**
         * Answers the methods of {@code Object} itself, and hands every other call to {@link #handle}.
         *
         * @param proxy the forwarding object
         * @param method the method called
         * @param args its arguments
         * @return what the call returns
         * @throws Throwable what the library's call throws
         */
        @Override
        public final Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                if ("equals".equals(method.getName())) {
                    return proxy == args[0];
                }
                if ("hashCode".equals(method.getName())) {
                    return System.identityHashCode(proxy);
                }
                return "Countly observed " + target;
            }
            return handle(method, args == null ? new Object[0] : args);
        }

        /**
         * Handles one call of a library method.
         *
         * @param method the method
         * @param args its arguments
         * @return what the call returns
         * @throws Throwable what the library's call throws
         */
        abstract Object handle(Method method, Object[] args) throws Throwable;

        /**
         * Makes the call on the library's object.
         *
         * @param method the method
         * @param args its arguments
         * @return what the library returned
         * @throws Throwable what the library threw, as it threw it
         */
        final Object forward(Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    /**
     * Forwards the calls of the client and its services, hands out the services on the way to the model calls
     * observed, and records the model calls.
     */
    static final class Navigator extends Forwarder {
        private final String baseUrl;

        /**
         * Forwards to a client or a service.
         *
         * @param target the library's client or service
         * @param baseUrl the base URL of the client, {@code null} when unknown
         */
        Navigator(Object target, String baseUrl) {
            super(target);
            this.baseUrl = baseUrl;
        }

        /**
         * Records chat completions and responses, observes the services handed out, and forwards the rest.
         *
         * @param method the method
         * @param args its arguments
         * @return what the call returns
         * @throws Throwable what the library's call throws
         */
        @Override
        Object handle(Method method, Object[] args) throws Throwable {
            String name = method.getName();
            boolean create = "create".equals(name);
            boolean streaming = "createStreaming".equals(name);
            if ((create || streaming) && (target instanceof ChatCompletionService || target instanceof ChatCompletionService.WithRawResponse)) {
                if (args.length > 0 && args[0] instanceof ChatCompletionCreateParams) {
                    return record(method, args, start -> new ChatCall(start, Json.tree(Json.body(() -> ((ChatCompletionCreateParams) args[0])._body())), baseUrl, streaming));
                }
                return forward(method, args);
            }
            if ((create || streaming) && (target instanceof ResponseService || target instanceof ResponseService.WithRawResponse)) {
                if (args.length == 0 || args[0] instanceof ResponseCreateParams || args[0] instanceof RequestOptions) {
                    Object params = args.length > 0 && args[0] instanceof ResponseCreateParams ? Json.body(() -> ((ResponseCreateParams) args[0])._body()) : null;
                    return record(method, args, start -> new ResponsesCall(start, Json.tree(params), baseUrl, streaming));
                }
                return forward(method, args);
            }
            Object result = forward(method, args);
            Class<?> type = method.getReturnType();
            if (result != null && NAVIGATED.contains(type) && !isObserved(result)) {
                try {
                    return proxy(type, result, new Navigator(result, baseUrl));
                } catch (RuntimeException e) {
                    return result;
                }
            }
            return result;
        }

        /**
         * Starts the record of a model call that is about to be made.
         *
         * @param observe makes the observed call from its start
         * @return the observed call, {@code null} when it is not recorded
         */
        private static ObservedCall start(Function<AiStartedCall, ObservedCall> observe) {
            try {
                AiStartedCall start = AiAdapterCalls.start(ADAPTER, VERSION, null, null);
                ObservedCall call = start == null ? null : observe.apply(start);
                if (call != null) {
                    call.keep(null);
                }
                return call;
            } catch (RuntimeException | LinkageError | StackOverflowError e) {
                AiAdapterCalls.warn(ADAPTER, "a call is not recorded: " + e);
                return null;
            }
        }

        /**
         * Makes a model call and records it: a raw answer when it is parsed or closed, a stream when it ends or is
         * closed, any other answer at once.
         *
         * @param method the method
         * @param args its arguments
         * @param observe makes the observed call from its start
         * @return what the library returned, or the observed form of a raw answer or a stream
         * @throws Throwable what the library threw
         */
        private Object record(Method method, Object[] args, Function<AiStartedCall, ObservedCall> observe) throws Throwable {
            ObservedCall call = start(observe);
            if (call == null) {
                return forward(method, args);
            }
            Object result;
            try {
                result = forward(method, args);
            } catch (Throwable error) {
                call.end(error);
                throw error;
            }
            try {
                if (result instanceof HttpResponseFor) {
                    return Observed.rawResponse((HttpResponseFor<?>) result, call);
                }
                if (call.stream) {
                    return Observed.stream(result, call);
                }
            } catch (RuntimeException e) {
                call.end(null);
                return result;
            }
            call.answered(result);
            return result;
        }
    }
}
