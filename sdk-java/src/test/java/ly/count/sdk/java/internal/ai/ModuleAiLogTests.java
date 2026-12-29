package ly.count.sdk.java.internal.ai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestAccess;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * AI observability: what the calls of the app and the options of the configuration leave in the log.
 */
@RunWith(JUnit4.class)
public class ModuleAiLogTests {

    // what a user or a model wrote, and what a tool was given
    private static final List<String> TEXTS = Arrays.asList("asked text", "answered text", "reasoned text", "error text", "comment text", "argument text");

    // the lines that the AI classes log at the info level
    private final List<String> lines = new CopyOnWriteArrayList<>();

    /**
     * Starts each test without stored state.
     */
    @Before
    public void setUp() {
        AiTestAccess.cleanState();
    }

    /**
     * Stops the SDK and removes what it stored.
     */
    @After
    public void tearDown() {
        Countly.instance().halt();
    }

    /**
     * Every call the app can make leaves one line at the info level, which names the method and says what the call is about.
     * No line quotes a text or an argument, because the server can ask for the log.
     */
    @Test
    public void everyCall_leavesOneLineThatQuotesNoText() {
        init(AiTestAccess.eventsConfig(1000));

        assertLine("recordInteraction", () -> ai().recordInteraction(interactionWithTexts()),
            "model=gpt-4o", "provider=azure", "status=SUCCESS", "runId=run-1", "threadId=thread-1", "latencyMs=12", "usageProvided=true", "toolCount=1");
        assertLine("recordToolCalls", () -> ai().recordToolCalls(new AiToolRun("run-3", interactionWithTexts().tools).setThreadId("thread-1")),
            "runId=run-3", "threadId=thread-1", "toolCount=1");
        assertLine("recordFeedback", () -> ai().recordFeedback(new AiFeedback("event-1", AiRating.THUMBS_UP).setRunId("run-1")),
            "promptId=event-1", "runId=run-1", "rating=thumbs_up", "commentProvided=false");
        assertLine("recordFeedback", () -> ai().recordFeedback(new AiFeedback("run-2", "4 stars").setScore(4.0).setCategory("other").setComment("comment text")),
            "promptId=run-2", "rating=4 stars", "score=4.0", "category=other", "commentProvided=true");
        assertLine("recordInteraction", () -> ai().recordInteraction(null), "interaction:[null]");
        assertLine("recordToolCalls", () -> ai().recordToolCalls(null), "run:[null]");
        assertLine("recordFeedback", () -> ai().recordFeedback(null), "feedback:[null]");
    }

    /**
     * A text or a name that is longer than its limit is cut, and the line about it says only how long it is: the lines can
     * reach the server.
     */
    @Test
    public void aTextThatIsCut_isNotQuoted() {
        List<String> all = new CopyOnWriteArrayList<>();
        Config config = AiTestAccess.eventsConfig(1000).setLogListener((message, level) -> all.add(message));
        config.ai.setObservabilityLevel(2);
        Countly.instance().init(config);
        String text = "my card is 4111 " + String.join("", Collections.nCopies(300, "x"));
        AiToolCall tool = new AiToolCall("search").setError(text).setArguments(Collections.singletonMap(text, 1));

        ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setError(text).setProviderMetadata(Collections.singletonMap(text, text)).setTools(Collections.singletonList(tool)));
        ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_DOWN).setComment(text));

        int cuts = 0;
        for (String line : all) {
            Assert.assertFalse(line, line.contains("my card is 4111"));
            cuts += line.contains("of [" + text.length() + "] characters is longer than") ? 1 : 0;
        }
        Assert.assertEquals(6, cuts);
    }

    /**
     * In backend mode the line names the device ID that was given for the call.
     */
    @Test
    public void backendMode_namesTheDeviceIdOfACall() {
        init(new Config(AiTestAccess.SERVER_URL, AiTestAccess.SERVER_APP_KEY, AiTestAccess.storage()).enableBackendMode().disableHealthCheck()
            .disableSdkBehaviorSettingsUpdates().enableFeatures(Config.Feature.Events));

        assertLine("recordInteraction", () -> ai().recordInteraction(interactionWithTexts().setDeviceId("user-1")), "deviceId=user-1");
        assertLine("recordToolCalls", () -> ai().recordToolCalls(new AiToolRun("run-3", interactionWithTexts().tools).setDeviceId("user-2")), "deviceId=user-2");
        assertLine("recordFeedback", () -> ai().recordFeedback(new AiFeedback("run-3", AiRating.THUMBS_DOWN).setDeviceId("user-3")), "deviceId=user-3");
    }

    /**
     * Backend mode has queues of its own. No line about them quotes a text, also when the request queue is full and drops the
     * oldest request. Only the lines about a request that is being sent show it as it is.
     */
    @Test
    public void backendMode_quotesNoTextOfAQueuedEvent() {
        List<String> quoting = new CopyOnWriteArrayList<>();
        List<String> drops = new CopyOnWriteArrayList<>();
        Config config = new Config("http://127.0.0.1:1", AiTestAccess.SERVER_APP_KEY, AiTestAccess.storage()).enableBackendMode().disableHealthCheck()
            .disableSdkBehaviorSettingsUpdates().enableFeatures(Config.Feature.Events).setEventQueueSizeToSend(1).setRequestQueueMaxSize(1);
        config.setLogListener((message, level) -> {
            if (message.contains("request queue is full")) {
                drops.add(message);
            }
            // a request holds its values URL encoded
            String decoded = message.replace('+', ' ').replace("%20", " ");
            if (TEXTS.stream().anyMatch(decoded::contains) && !message.startsWith("[Networking]") && !message.startsWith("[network]")) {
                quoting.add(message);
            }
        });
        config.ai.setObservabilityLevel(2);
        Countly.instance().init(config);

        for (int i = 0; i < 2; i++) {
            Assert.assertNotNull(ai().recordInteraction(interactionWithTexts()));
            ai().recordFeedback(new AiFeedback("run-2", AiRating.THUMBS_DOWN).setComment("comment text"));
        }

        Assert.assertEquals(Collections.emptyList(), quoting);
        Assert.assertFalse(drops.isEmpty());
    }

    /**
     * The options are logged when the SDK starts, and code of the app only as given or not.
     */
    @Test
    public void theOptions_areLoggedAtTheStart() {
        Config config = AiTestAccess.eventsConfig(1000);
        config.ai.setObservabilityLevel(1).ai.setTextPreviewLength(50).ai.setEnvironment("staging").ai.setSource("chat").ai.setTags("beta", "server")
            .ai.setRunIdProvider(() -> "run-1");

        List<String> logged = linesOf(() -> init(config));

        Assert.assertEquals(logged.toString(), 1, logged.size());
        for (String detail : Arrays.asList("observabilityLevel:[1]", "textPreviewLength:[50]", "paramValueLength:[1024]", "environment:[staging]", "source:[chat]",
            "tagCount:[2]", "modelPriceCount:[0]", "runIdProviderProvided:[true]", "promptCallbackProvided:[false]", "deviceIdProviderProvided:[false]")) {
            Assert.assertTrue(detail + " is missing in " + logged, logged.get(0).contains(detail));
        }
    }

    /**
     * A list of the app that throws while it is counted for the log does not reach the app, and the call is recorded.
     */
    @Test
    public void aToolListThatThrowsWhileItIsCounted_doesNotLoseTheCall() {
        init(AiTestAccess.eventsConfig(1000));
        List<AiToolCall> broken = new ArrayList<AiToolCall>() {
            @Override
            public int size() {
                throw new IllegalStateException();
            }
        };

        assertLine("recordInteraction", () -> Assert.assertNotNull(ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTools(broken))), "toolCount=0");
    }

    /**
     * Starts the SDK and keeps the lines of its AI classes.
     *
     * @param config the configuration
     */
    private void init(Config config) {
        config.setLogListener((message, level) -> {
            if (level == Config.LoggingLevel.INFO && (message.startsWith("[Ai]") || message.startsWith("[ModuleAi]"))) {
                lines.add(message);
            }
        });
        Countly.instance().init(config);
    }

    /**
     * The AI interface.
     *
     * @return the interface of the running SDK
     */
    private static ModuleAi.Ai ai() {
        return Countly.instance().ai();
    }

    /**
     * A call with every text a call can carry.
     *
     * @return the call
     */
    private static AiInteraction interactionWithTexts() {
        return new AiInteraction()
            .setModel("gpt-4o")
            .setProvider("azure")
            .setStatus(AiStatus.SUCCESS)
            .setRunId("run-1")
            .setThreadId("thread-1")
            .setLatencyMs(12)
            .setUsage(new AiUsage().setInput(1).setOutput(2))
            .setTextInput("asked text")
            .setTextOutput("answered text")
            .setTextReasoning("reasoned text")
            .setError("error text")
            .setTools(Collections.singletonList(new AiToolCall("search").setArguments(Collections.singletonMap("customer", "argument text")).setError("error text")));
    }

    /**
     * The lines that are logged while something runs.
     *
     * @param call what runs
     * @return the lines
     */
    private List<String> linesOf(Runnable call) {
        lines.clear();
        call.run();
        return new ArrayList<>(lines);
    }

    /**
     * Runs a call and asserts its one line: it opens with the method, holds the details and quotes no text.
     *
     * @param method the method
     * @param call the call
     * @param details what the line holds
     */
    private void assertLine(String method, Runnable call, String... details) {
        List<String> logged = linesOf(call);
        Assert.assertEquals(method + " " + logged, 1, logged.size());
        String line = logged.get(0);
        Assert.assertTrue(line, line.startsWith("[Ai] " + method + ", "));
        for (String detail : details) {
            Assert.assertTrue(detail + " is missing in " + line, line.contains(detail));
        }
        for (String text : TEXTS) {
            Assert.assertFalse(text + " is quoted in " + line, line.contains(text));
        }
    }
}
