package ly.count.sdk.java.ai.anthropic;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.AnthropicClientImpl;
import com.anthropic.core.ClientOptions;
import com.anthropic.core.RequestOptions;
import com.anthropic.core.http.Headers;
import com.anthropic.core.http.HttpClient;
import com.anthropic.core.http.HttpRequest;
import com.anthropic.core.http.HttpResponse;
import com.anthropic.models.beta.messages.MessageCreateParams;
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
public class AnthropicBaseUrlTests {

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
        AnthropicClient client = CountlyAnthropic.observe(library("https://api.anthropic.com"));

        create(client);
        create(client.withOptions(options -> options.baseUrl("https://acme.services.ai.azure.com")));
        client.beta().withOptions(options -> options.baseUrl("http://localhost:8000")).messages().create(MessageCreateParams.builder().model("claude-sonnet-4-5").maxTokens(1024)
            .addUserMessage("Hi").build());
        client.messages().withOptions(options -> options.baseUrl("https://acme.services.ai.azure.com")).create(FakeAnthropic.message());
        create(client.withOptions(options -> options.maxRetries(1)));
        create(client);

        Assert.assertEquals(Arrays.asList("vendor_direct", "azure_openai", "local_infra", "azure_openai", "vendor_direct", "vendor_direct"),
            FakeAnthropic.calls("api_host_type"));
    }

    /**
     * Makes a message call.
     *
     * @param client the client
     */
    private static void create(AnthropicClient client) {
        client.messages().create(FakeAnthropic.message());
    }

    /**
     * A client of the library that calls no server.
     *
     * @param baseUrl its base URL
     * @return the client
     */
    private static AnthropicClient library(String baseUrl) {
        return new AnthropicClientImpl(ClientOptions.builder().baseUrl(baseUrl).httpClient(new Answering()).build());
    }

    /**
     * Answers every request with a message.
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
                    return new ByteArrayInputStream(FakeAnthropic.MESSAGE.getBytes(StandardCharsets.UTF_8));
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
