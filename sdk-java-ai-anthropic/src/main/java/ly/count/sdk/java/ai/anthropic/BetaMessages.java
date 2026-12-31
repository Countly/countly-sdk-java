package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.ClientOptions;
import com.anthropic.core.RequestOptions;
import com.anthropic.helpers.BetaToolRunner;
import com.anthropic.models.beta.messages.ThreadCreateParams;
import com.anthropic.models.beta.messages.ToolRunnerCreateParams;
import com.anthropic.services.blocking.beta.MessageService;
import java.lang.reflect.Method;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;

/**
 * Stands in for the beta message service. The helpers that it hands out, the tool runner and the message thread, make a call
 * for each turn: they get the observed service, so each turn is recorded.
 */
final class BetaMessages extends Navigator {

    /**
     * Stands in for the beta message service.
     *
     * @param target the library's service
     * @param baseUrl the base URL of the client, {@code null} when unknown
     */
    BetaMessages(Object target, String baseUrl) {
        super(target, baseUrl, MessagesCall::new);
    }

    /**
     * Makes the helpers with the observed service, and handles every other call like the other services.
     *
     * @param self the service that the app has
     * @param method the method
     * @param args its arguments
     * @return what the call returns
     * @throws Throwable what the library's call throws
     */
    @Override
    Object handle(Object self, Method method, Object[] args) throws Throwable {
        if (args.length == 2 && args[0] instanceof ToolRunnerCreateParams) {
            BetaToolRunner runner = toolRunner((MessageService) self, (ToolRunnerCreateParams) args[0], (RequestOptions) args[1]);
            return runner == null ? forward(method, args) : runner;
        }
        if (args.length == 2 && args[0] instanceof ThreadCreateParams) {
            // The library looks at a service of its own to say that an API has no threads, so it gets its own one here.
            forward(method, args);
        }
        return super.handle(self, method, args);
    }

    /**
     * Makes the library's tool runner for the observed service.
     *
     * @param self the observed service
     * @param params what to run
     * @param options the options of the requests
     * @return the tool runner, {@code null} when it can't be made
     */
    private BetaToolRunner toolRunner(MessageService self, ToolRunnerCreateParams params, RequestOptions options) {
        try {
            ClientOptions[] client = new ClientOptions[1];
            ((MessageService) target).withOptions(builder -> client[0] = builder.build());
            return new BetaToolRunner(self, client[0], params, options, null);
        } catch (RuntimeException | LinkageError e) {
            AiAdapterCalls.warn(CountlyAnthropic.ADAPTER, "the calls of a tool runner are not recorded: " + e);
            return null;
        }
    }
}
