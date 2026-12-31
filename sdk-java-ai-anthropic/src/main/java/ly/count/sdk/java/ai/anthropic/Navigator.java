package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.ClientOptions;
import com.fasterxml.jackson.databind.JsonNode;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.util.function.Consumer;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiStartedCall;

/**
 * Stands in for a client or a service of the library: it hands out observed what leads to a model call, and records the model
 * calls. Every form of a call ends in one method that the library's service itself has, so that one is recorded.
 */
class Navigator extends Forwarder {
    private static final String RAW = "$WithRawResponse";
    private static final String ASYNC = "Async";
    final String baseUrl;
    private final CallFactory calls;

    /**
     * Makes the observed call of a request.
     */
    interface CallFactory {
        /**
         * Makes the observed call.
         *
         * @param start the start of the call, with its user and its run
         * @param request the JSON of the request body, {@code null} when it cannot be read
         * @param baseUrl the base URL of the client, {@code null} when unknown
         * @param stream whether the call streams its answer
         * @return the observed call
         */
        ObservedCall create(AiStartedCall start, JsonNode request, String baseUrl, boolean stream);
    }

    /**
     * Stands in for a client or a service.
     *
     * @param target the library's client or service
     * @param baseUrl the base URL of the client, {@code null} when unknown
     * @param calls makes the observed calls of a service, {@code null} when the target makes no model call itself
     */
    Navigator(Object target, String baseUrl, CallFactory calls) {
        super(target);
        this.baseUrl = baseUrl;
        this.calls = calls;
    }

    /**
     * The name of the service that an interface belongs to. The async service and the ones for raw answers make the same
     * calls.
     *
     * @param type the interface
     * @return the class name of the blocking service
     */
    static String serviceName(Class<?> type) {
        String name = type.getName();
        name = name.endsWith(RAW) ? name.substring(0, name.length() - RAW.length()) : name;
        name = name.endsWith(ASYNC) ? name.substring(0, name.length() - ASYNC.length()) : name;
        return name.replace(".services.async.", ".services.blocking.");
    }

    /**
     * Records the model calls, runs the library's code of the other forms of a call on the observed service, hands out
     * observed what leads to a model call, and forwards the rest.
     *
     * @param self the client or service that the app has
     * @param method the method
     * @param args its arguments
     * @return what the call returns
     * @throws Throwable what the library's call throws
     */
    @Override
    Object handle(Object self, Method method, Object[] args) throws Throwable {
        if (calls != null) {
            MethodHandle code = interfaceCode(self, method);
            if (code != null) {
                return code.invokeWithArguments(args);
            }
            if ("create".equals(method.getName())) {
                return record(method, args, false);
            }
            if ("createStreaming".equals(method.getName())) {
                return record(method, args, true);
            }
        }
        Object result = forward(method, args);
        String url = "withOptions".equals(method.getName()) ? changedBaseUrl(method, result) : baseUrl;
        return observed(method.getReturnType(), result, url);
    }

    /**
     * The base URL that a client or a service calls. The library shows it only to code that changes the options.
     *
     * @param type its interface
     * @param target the library's client or service
     * @return the URL, {@code null} when it can't be read
     */
    static String readBaseUrl(Class<?> type, Object target) {
        String[] url = new String[1];
        Consumer<ClientOptions.Builder> read = options -> url[0] = options.build().baseUrl();
        try {
            type.getMethod("withOptions", Consumer.class).invoke(target, read);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // the endpoint class is "unknown" then
        }
        return url[0];
    }

    /**
     * The base URL of a client or a service with other options. A URL that the app gave for the calls holds until these
     * options change the client's own one.
     *
     * @param withOptions the method that made it
     * @param result the client or service with the other options
     * @return the URL, {@code null} when it is unknown
     */
    private String changedBaseUrl(Method withOptions, Object result) {
        String url = readBaseUrl(withOptions.getReturnType(), result);
        return url == null || url.equals(readBaseUrl(withOptions.getDeclaringClass(), target)) ? baseUrl : url;
    }

    /**
     * The observed form of what the library handed out.
     *
     * @param type the type that the library's method returns
     * @param result what it returned
     * @param url the base URL of the calls, {@code null} when it is unknown
     * @return the observed form, or the result as it is when it leads to no model call
     */
    private static Object observed(Class<?> type, Object result, String url) {
        if (result == null || isObserved(result)) {
            return result;
        }
        try {
            Navigator next = CountlyAnthropic.navigator(type, result, url);
            return next == null ? result : proxy(type, next);
        } catch (RuntimeException | LinkageError e) {
            AiAdapterCalls.warn(CountlyAnthropic.ADAPTER, "the calls of a service can't be observed: " + e);
            return result;
        }
    }

    /**
     * Makes a model call and records it: a raw answer when it is read or closed, a stream when it ends or is closed, any
     * other answer as soon as it is there.
     *
     * @param method the method
     * @param args its arguments
     * @param stream whether the call streams its answer
     * @return what the library returned, or the observed form of it
     * @throws Throwable what the library threw
     */
    private Object record(Method method, Object[] args, boolean stream) throws Throwable {
        ObservedCall call = start(args, stream);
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
        return Observed.result(result, call, method.getDeclaringClass().getName().endsWith(RAW));
    }

    /**
     * Starts the record of a model call that is about to be made.
     *
     * @param args the arguments of the call, the request comes first
     * @param stream whether the call streams its answer
     * @return the observed call, {@code null} when it is not recorded
     */
    private ObservedCall start(Object[] args, boolean stream) {
        try {
            AiStartedCall start = AiAdapterCalls.start(CountlyAnthropic.ADAPTER, CountlyAnthropic.VERSION, null, null);
            if (start == null) {
                return null;
            }
            ObservedCall call = calls.create(start, args.length == 0 ? null : Json.request(args[0]), baseUrl, stream);
            call.keep(null);
            return call;
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            AiAdapterCalls.warn(CountlyAnthropic.ADAPTER, "a call is not recorded: " + e);
            return null;
        }
    }
}
