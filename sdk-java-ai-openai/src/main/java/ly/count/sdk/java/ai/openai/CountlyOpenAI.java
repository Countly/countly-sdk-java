package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientAsync;
import com.openai.services.blocking.ChatService;
import com.openai.services.blocking.ResponseService;
import com.openai.services.blocking.chat.ChatCompletionService;
import java.io.InputStream;
import java.util.Properties;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;

/**
 * Records the model calls of an OpenAI client as Countly AI events: chat completions and responses in every form, with and
 * without streams, with a class for the answer, of the beta service and through {@code withRawResponse()}.
 * <pre>{@code
 * OpenAIClient client = CountlyOpenAI.observe(OpenAIOkHttpClient.fromEnv());
 * }</pre>
 * An async client works the same way. The client returned behaves like the one given; every call reaches it unchanged and
 * returns or throws the same. The library's other services are not recorded. The Countly SDK must be initialized for calls
 * to be recorded.
 */
public final class CountlyOpenAI {

    static final String ADAPTER = "openai";
    static final String VERSION = readVersion();
    private static final String LIBRARY = "com.openai.";

    private CountlyOpenAI() {
    }

    /**
     * Returns the client with its model calls recorded, under the endpoint class of the client's base URL. Only the host of
     * the URL is sent.
     *
     * @param client the client
     * @return the observed client, the same one when it already is observed, {@code null} for {@code null}
     */
    public static OpenAIClient observe(OpenAIClient client) {
        return observe(OpenAIClient.class, client, null);
    }

    /**
     * Returns the client with its model calls recorded under the endpoint class of another base URL than the client's own,
     * for an app that calls the API through a server of its own. It holds until the client gets another base URL.
     *
     * @param client the client
     * @param baseUrl the base URL to record, such as "https://api.openai.com/v1", {@code null} for the client's own
     * @return the observed client, the same one when it already is observed, {@code null} for {@code null}
     */
    public static OpenAIClient observe(OpenAIClient client, String baseUrl) {
        return observe(OpenAIClient.class, client, baseUrl);
    }

    /**
     * Returns the async client with its model calls recorded, under the endpoint class of the client's base URL. Only the host of
     * the URL is sent.
     *
     * @param client the client
     * @return the observed client, the same one when it already is observed, {@code null} for {@code null}
     */
    public static OpenAIClientAsync observe(OpenAIClientAsync client) {
        return observe(OpenAIClientAsync.class, client, null);
    }

    /**
     * Returns the async client with its model calls recorded under the endpoint class of another base URL than the client's own,
     * for an app that calls the API through a server of its own. It holds until the client gets another base URL.
     *
     * @param client the client
     * @param baseUrl the base URL to record, such as "https://api.openai.com/v1", {@code null} for the client's own
     * @return the observed client, the same one when it already is observed, {@code null} for {@code null}
     */
    public static OpenAIClientAsync observe(OpenAIClientAsync client, String baseUrl) {
        return observe(OpenAIClientAsync.class, client, baseUrl);
    }

    /**
     * Returns a client with its model calls recorded.
     *
     * @param type the interface of the client
     * @param client the client
     * @param baseUrl the base URL to record, {@code null} for the client's own
     * @param <T> the interface of the client
     * @return the observed client, or the client as it is when it can't be observed
     */
    private static <T> T observe(Class<T> type, T client, String baseUrl) {
        if (client == null || Forwarder.isObserved(client)) {
            return client;
        }
        try {
            return Forwarder.proxy(type, navigator(type, client, baseUrl != null ? baseUrl : Navigator.readBaseUrl(type, client)));
        } catch (RuntimeException | LinkageError e) {
            AiAdapterCalls.warn(ADAPTER, "the client can't be observed: " + e);
            return client;
        }
    }

    /**
     * What stands in for a client or a service of the library.
     *
     * @param type its interface
     * @param target the library's client or service
     * @param baseUrl the base URL of the client, {@code null} when unknown
     * @return the navigator, {@code null} when the target does not lead to a model call
     */
    static Navigator navigator(Class<?> type, Object target, String baseUrl) {
        String name = Navigator.serviceName(type);
        if ((LIBRARY + "client.OpenAIClient").equals(name) || (LIBRARY + "services.blocking.ChatService").equals(name)
            || (LIBRARY + "services.blocking.BetaService").equals(name)) {
            return new Navigator(target, baseUrl, null);
        }
        if ((LIBRARY + "services.blocking.chat.ChatCompletionService").equals(name)) {
            return new Navigator(target, baseUrl, ChatCall::new);
        }
        if ((LIBRARY + "services.blocking.ResponseService").equals(name) || (LIBRARY + "services.blocking.beta.ResponseService").equals(name)) {
            return new Navigator(target, baseUrl, ResponsesCall::new);
        }
        return null;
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
}
