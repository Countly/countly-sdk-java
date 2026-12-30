package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import ly.count.sdk.java.internal.AiTestSdk;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

/**
 * Whose a run, a model call and a tool is: that is settled when it starts.
 */
public class LangChain4jUserTests {

    private final ThreadLocal<String> user = new ThreadLocal<>();
    private final List<String> asked = new CopyOnWriteArrayList<>();

    /**
     * An AI service with one method.
     */
    interface Assistant {
        /**
         * Answers a message.
         *
         * @param message the message
         * @return the answer
         */
        String chat(String message);
    }

    /**
     * The tools of the service.
     */
    static final class Tools {
        /**
         * Finds an order.
         *
         * @param orderId the order
         * @return its state
         */
        @Tool
        String look(String orderId) {
            return "shipped";
        }
    }

    /**
     * Stops the SDK.
     */
    @After
    public void tearDown() {
        AiTestSdk.stop();
    }

    /**
     * The device ID provider answers for the request that the app's thread serves. It is asked once, when the run starts,
     * and everything of the run is recorded for that user, although the app serves another one when the run ends.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aRun_belongsToTheUserWhoStartedIt() throws IOException {
        startWithUsers();
        CountlyLangChain4j countly = new CountlyLangChain4j();
        ChatModel model = new FakeLangChain4j(countly).model(() -> FakeLangChain4j.answer(null, FakeLangChain4j.request("call_1", "look", "A-7")), () -> {
            user.set("bob");
            return FakeLangChain4j.answer("It shipped.");
        });
        Assistant assistant = AiServices.builder(Assistant.class).chatModel(model).tools(new Tools()).registerListeners(countly.aiServiceListeners()).build();

        user.set("ada");
        Assert.assertEquals("It shipped.", assistant.chat("Where is A-7?"));

        Assert.assertEquals(Collections.singletonList("ada 4"), recorded());
        Assert.assertEquals(Collections.singletonList("ada"), asked);
    }

    /**
     * A model that is called on its own asks for its user when it starts, not when it answers.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aModelCalledOnItsOwn_asksForItsUserOnceWhenItStarts() throws IOException {
        startWithUsers();
        FakeLangChain4j library = new FakeLangChain4j(new CountlyLangChain4j());

        user.set("ada");
        FakeLangChain4j.Call call = library.call(null);
        user.set("bob");
        call.answered(FakeLangChain4j.answer("Hello"));

        Assert.assertEquals(Collections.singletonList("ada 1"), recorded());
        Assert.assertEquals(Collections.singletonList("ada"), asked);
    }

    /**
     * What the app gives for an invocation wins over what it gave the listener, and the chat memory names the conversation
     * only when nothing else does. This holds for the model calls and for a tool that no model asked for.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void theInvocationParameters_winOverTheListenerAndTheChatMemory() throws IOException {
        startWithUsers();
        FakeLangChain4j library = new FakeLangChain4j(new CountlyLangChain4j("service", "none", null));
        InvocationContext given = FakeLangChain4j.invocation("countly_device_id", "ada", "countly_thread_id", "chat-1");

        for (InvocationContext invocation : new InvocationContext[] { given, FakeLangChain4j.invocation(), inMemory("memory-1") }) {
            library.started(invocation);
            library.call(invocation).answered(FakeLangChain4j.answer("Hello"));
            library.ran(invocation, FakeLangChain4j.request("call_9", "look", "A-7"), null);
            library.completed(invocation);
        }
        FakeLangChain4j without = new FakeLangChain4j(new CountlyLangChain4j("eve", null, null));
        InvocationContext inMemory = without.started(inMemory("memory-1"));
        without.call(inMemory).answered(FakeLangChain4j.answer("Hello"));
        without.completed(inMemory);

        Assert.assertEquals(Arrays.asList("ada chat-1", "ada chat-1", "ada chat-1", "eve memory-1", "service none", "service none", "service none",
            "service none", "service none", "service none"), recordedWith("thread_id"));
        Assert.assertEquals(Collections.emptyList(), asked);
    }

    /**
     * A tool whose invocation started before the SDK did is recorded on its own, for the user and the conversation of the
     * invocation.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aToolWhoseRunWasNotSeen_readsItsInvocation() throws IOException {
        startWithUsers();
        FakeLangChain4j library = new FakeLangChain4j(new CountlyLangChain4j("service", null, null));

        InvocationContext given = FakeLangChain4j.invocation("countly_device_id", "ada", "countly_thread_id", "chat-1");
        library.ran(given, FakeLangChain4j.request("call_9", "look", "A-7"), null);
        library.ran(FakeLangChain4j.invocation(), FakeLangChain4j.request("call_9", "look", "A-7"), null);

        Assert.assertEquals(Arrays.asList("ada chat-1", "ada chat-1", "service null", "service null"), recordedWith("thread_id"));
    }

    /**
     * A single model call can name its user and its conversation in its listener attributes, on its own and inside the run
     * of somebody else.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aCallWithAUserOfItsOwn_keepsIt() throws IOException {
        startWithUsers();
        CountlyLangChain4j countly = new CountlyLangChain4j();
        FakeLangChain4j library = new FakeLangChain4j(countly);
        ChatModel model = library.model(() -> FakeLangChain4j.answer("one"), () -> FakeLangChain4j.answer("two"), () -> FakeLangChain4j.answer("three"));
        InvocationContext run = library.started(FakeLangChain4j.invocation("countly_device_id", "ada", "countly_thread_id", "chat-1"));

        model.chat(request(), ChatRequestOptions.builder().invocationId(run.invocationId()).addListenerAttribute("countly_device_id", "bob")
            .addListenerAttribute("countly_thread_id", "chat-2").build());
        model.chat(request(), ChatRequestOptions.builder().invocationId(run.invocationId()).build());
        library.completed(run);
        model.chat(request(), ChatRequestOptions.builder().addListenerAttribute("countly_device_id", "eve").build());

        Assert.assertEquals(Arrays.asList("ada chat-1", "bob chat-2", "eve null"), recordedWith("thread_id"));
        Assert.assertEquals(Collections.emptyList(), asked);
    }

    /**
     * A blank user of a single model call is none: the call belongs to the user of its run, and nobody is asked again.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aCallWithABlankUser_belongsToTheUserOfItsRun() throws IOException {
        startWithUsers();
        CountlyLangChain4j countly = new CountlyLangChain4j();
        FakeLangChain4j library = new FakeLangChain4j(countly);
        ChatModel model = library.model(() -> FakeLangChain4j.answer("one"));
        InvocationContext run = library.started(FakeLangChain4j.invocation("countly_device_id", "ada"));

        model.chat(request(), ChatRequestOptions.builder().invocationId(run.invocationId()).addListenerAttribute("countly_device_id", " ").build());
        library.completed(run);

        Assert.assertEquals(Collections.singletonList("ada 1"), recorded());
        Assert.assertEquals(Collections.emptyList(), asked);
    }

    /**
     * What starts while the SDK does not run is not recorded later: nobody settled whose it is.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void whatStartsBeforeTheSdk_isNotRecorded() throws IOException {
        AiTestSdk.stop();
        FakeLangChain4j library = new FakeLangChain4j(new CountlyLangChain4j());
        InvocationContext run = library.started(FakeLangChain4j.invocation());
        FakeLangChain4j.Call inside = library.call(run);
        FakeLangChain4j.Call alone = library.call(null);

        startWithUsers();
        inside.answered(FakeLangChain4j.answer("one"));
        alone.answered(FakeLangChain4j.answer("two"));
        library.completed(run);

        Assert.assertEquals(Collections.emptyList(), recorded());
        Assert.assertEquals(Collections.emptyList(), asked);
    }

    /**
     * Outside backend mode the SDK has one user. A device ID that is given all the same is reported once for a run, not for
     * each of its calls.
     *
     * @throws IOException when the SDK can't start
     */
    @Test
    public void aUserThatOnlyBackendModeReads_isReportedOncePerRun() throws IOException {
        List<String> warnings = new CopyOnWriteArrayList<>();
        AiTestSdk.start(config -> config.setLogListener((message, level) -> {
            if (message.contains("device_id is read only in backend mode")) {
                warnings.add(message);
            }
        }));
        FakeLangChain4j library = new FakeLangChain4j(new CountlyLangChain4j("ada", null, null));

        InvocationContext run = library.started(FakeLangChain4j.invocation());
        library.call(run).answered(FakeLangChain4j.answer("one"));
        library.call(run).answered(FakeLangChain4j.answer("two"));
        library.completed(run);

        Assert.assertEquals(2, AiTestSdk.events(FakeLangChain4j.INTERACTION).size());
        Assert.assertEquals(1, warnings.size());
    }

    /**
     * Starts the SDK in backend mode, with a provider that answers for the user of the thread that asks.
     *
     * @throws IOException when the SDK can't start
     */
    private void startWithUsers() throws IOException {
        AiTestSdk.start(config -> {
            config.enableBackendMode();
            config.ai.setObservabilityLevel(2);
            config.ai.setDeviceIdProvider(() -> {
                asked.add(user.get());
                return user.get();
            });
        });
    }

    /**
     * An invocation with a chat memory of its own.
     *
     * @param memoryId the ID of the memory
     * @return its context
     */
    private static InvocationContext inMemory(String memoryId) {
        return FakeLangChain4j.invocation().toBuilder().chatMemoryId(memoryId).build();
    }

    /**
     * A request of the app.
     *
     * @return the request
     */
    private static ChatRequest request() {
        return ChatRequest.builder().messages(UserMessage.from("Hi")).build();
    }

    /**
     * How many events each user has.
     *
     * @return the user and the count
     */
    private static List<String> recorded() {
        List<String> found = new ArrayList<>();
        AiTestSdk.backendEvents().forEach((device, events) -> found.add(device + " " + events.size()));
        return found;
    }

    /**
     * The user of each event with one of its fields, sorted: every user has a queue of its own.
     *
     * @param name the field
     * @return the user and the value
     */
    private static List<String> recordedWith(String name) {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> events : AiTestSdk.backendEvents().entrySet()) {
            for (Map<String, Object> event : events.getValue()) {
                found.add(events.getKey() + " " + event.get(name));
            }
        }
        Collections.sort(found);
        return found;
    }
}
