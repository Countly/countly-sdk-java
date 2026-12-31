package ly.count.sdk.java.ai.openai;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import com.openai.core.RequestOptions;
import com.openai.core.http.Headers;
import com.openai.core.http.HttpClient;
import com.openai.core.http.HttpRequest;
import com.openai.core.http.HttpResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * The endpoint class of a call follows the base URL that the client really calls.
 */
public class OpenAiBaseUrlTests {

    /**
     * Starts the SDK.
     *
     * @throws IOException when the SDK can't start
     */
    @Before
    public void setUp() throws IOException {
        AiTestSdk.start(config -> {
        });
    }

    /**
     * Stops the SDK.
     */
    @After
    public void tearDown() {
        AiTestSdk.stop();
    }

    /**
     * The adapter reads the base URL of the client, and of what the app makes of it with other options.
     */
    @Test
    public void theBaseUrlOfTheClient_givesTheEndpointClass() {
        OpenAIClient client = CountlyOpenAI.observe(library("https://api.openai.com/v1"));

        create(client);
        create(client.withOptions(options -> options.baseUrl("https://acme.openai.azure.com")));
        client.chat().withOptions(options -> options.baseUrl("http://localhost:8000/v1")).completions().create(FakeOpenAi.chat());
        client.chat().completions().withOptions(options -> options.baseUrl("https://acme.openai.azure.com")).create(FakeOpenAi.chat());
        create(client.withOptions(options -> options.maxRetries(1)));
        create(client);

        Assert.assertEquals(Arrays.asList("vendor_direct", "azure_openai", "local_infra", "azure_openai", "vendor_direct", "vendor_direct"),
            FakeOpenAi.calls("api_host_type"));
    }

    /**
     * An app that calls the API through a server of its own can name the API behind it. This holds until the client gets
     * another base URL.
     */
    @Test
    public void aBaseUrlOfTheApp_holdsUntilTheClientGetsAnotherOne() {
        OpenAIClient client = CountlyOpenAI.observe(library("http://localhost:8000/v1"), "https://acme.openai.azure.com");

        create(client);
        create(client.withOptions(options -> options.maxRetries(1)));
        create(client.withOptions(options -> options.baseUrl("https://api.openai.com/v1")));

        Assert.assertEquals(Arrays.asList("azure_openai", "azure_openai", "vendor_direct"), FakeOpenAi.calls("api_host_type"));
    }

    /**
     * Makes a chat completion.
     *
     * @param client the client
     */
    private static void create(OpenAIClient client) {
        client.chat().completions().create(FakeOpenAi.chat());
    }

    /**
     * A client of the library that calls no server.
     *
     * @param baseUrl its base URL
     * @return the client
     */
    private static OpenAIClient library(String baseUrl) {
        return new OpenAIClientImpl(ClientOptions.builder().apiKey("sk-test").baseUrl(baseUrl).httpClient(new Answering()).build());
    }

    /**
     * Answers every request with a chat completion.
     */
    private static final class Answering implements HttpClient {
        @Override
        public HttpResponse execute(HttpRequest request, RequestOptions options) {
            return new HttpResponse() {
                @Override
                public int statusCode() {
                    return 200;
                }

                @Override
                public Headers headers() {
                    return Headers.builder().put("content-type", "application/json").build();
                }

                @Override
                public InputStream body() {
                    return new ByteArrayInputStream(FakeOpenAi.COMPLETION.getBytes(StandardCharsets.UTF_8));
                }

                @Override
                public void close() {
                }
            };
        }

        @Override
        public CompletableFuture<HttpResponse> executeAsync(HttpRequest request, RequestOptions options) {
            return CompletableFuture.completedFuture(execute(request, options));
        }

        @Override
        public void close() {
        }
    }
}
