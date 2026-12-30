package ly.count.sdk.java.internal.ai;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.Countly;
import ly.count.sdk.java.internal.AiTestAccess;
import ly.count.sdk.java.internal.SDKCore;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * AI observability: the four AI events, their fields and values, how they are recorded in client and backend mode,
 * and what is ignored. The expected fields are the ones the other Countly SDKs send for the same calls.
 */
@RunWith(JUnit4.class)
public class ModuleAiTests {

    private static final String INTERACTION = "[CLY]_llm_interaction";
    private static final String TOOL_USED = "[CLY]_llm_tool_used";
    private static final String PARAM = "[CLY]_llm_tool_usage_parameter";
    private static final String FEEDBACK = "[CLY]_llm_interaction_feedback";
    private static final Set<String> AI_KEYS = new HashSet<>(Arrays.asList(INTERACTION, TOOL_USED, PARAM, FEEDBACK));
    private static final Set<String> ENVELOPE = new HashSet<>(Arrays.asList(
        "event_id", "run_id", "schema_version", "sdk_version", "sdk_core_version", "sdk_adapter", "environment", "source", "thread_id", "tags"));
    private static final String VERSION = AiTestAccess.SDK_VERSION;

    private final List<String> logLines = new ArrayList<>();

    /**
     * Starts each test without stored state and without log codes that other tests recorded while no SDK ran.
     */
    @Before
    public void setUp() {
        AiTestAccess.cleanState();
        Countly.instance().init(AiTestAccess.baseConfig());
        AiTestAccess.cleanState();
        logLines.clear();
    }

    /**
     * Stops the SDK and removes what it stored.
     */
    @After
    public void tearDown() {
        Countly.instance().halt();
    }

    /**
     * A model call becomes one interaction event with the contract fields, and the IDs it returns are the event's.
     */
    @Test
    public void aModelCall_becomesOneInteractionEvent_withTheContractFields() {
        Config config = config();
        config.ai.setSource("chat");
        init(config);

        AiPromptInfo info = ai().recordInteraction(sampleInteraction());

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(Collections.singletonList(INTERACTION), keys(events));
        Map<String, Object> segmentation = events.get(0).segmentation;
        Assert.assertEquals(new AiPromptInfo((String) segmentation.get("run_id"), (String) segmentation.get("event_id"), 0, "openai", "gpt-4o-mini-2024-07-18", "success",
            "support-chat-91c2"), info);
        Assert.assertNotEquals(UUID.fromString(info.getEventId()), UUID.fromString(info.getRunId()));
        assertFields(fields(
            "event_id", info.getEventId(), "run_id", info.getRunId(), "schema_version", 2, "sdk_version", VERSION, "sdk_core_version", VERSION,
            "sdk_adapter", "manual", "environment", "production", "source", "chat", "thread_id", "support-chat-91c2",
            "prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "generation_index", 0, "model", "gpt-4o-mini-2024-07-18",
            "provider", "openai", "api_host_type", "vendor_direct", "api_host", "api.openai.com", "status", "success", "finish_reason", "tool_calls",
            "usage_state", "reported", "cost_priced", "priced", "latency_total", 1840, "run_latency_total", 1840, "latency_ttft", 420,
            "usage_input", 1200, "usage_input_fresh", 176, "usage_cache_read", 1024, "usage_output", 310, "usage_total", 1510,
            "tools_requested", "search_orders", "tool_request_count", 1,
            "cost_input", 0.000_026_4, "cost_cache_read", 0.000_076_8, "cost_output", 0.000_186, "cost_total", 0.000_289_2, "cost_cache_saved", 0.000_076_8), segmentation);
        Assert.assertEquals(1, events.get(0).count);
        Assert.assertNull(events.get(0).peid);
        Assert.assertNull(events.get(0).sum);
    }

    /**
     * Level 1 adds one tool event for each tool call, in order, under the interaction.
     */
    @Test
    public void level1_addsOneEventForEachToolCall() {
        Config config = config();
        config.ai.setObservabilityLevel(1);
        init(config);
        List<AiToolCall> tools = Arrays.asList(
            new AiToolCall("search_orders").setCallId("call_7Qx2").setArguments(map("q", 1)).setStatus(AiToolStatus.SUCCESS).setLatencyMs(95),
            new AiToolCall("refund").setType(AiToolType.MCP_TOOL_CALL),
            new AiToolCall("search_orders").setCallId("call_8"));

        AiPromptInfo info = ai().recordInteraction(sampleInteraction().setTools(tools));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, TOOL_USED, TOOL_USED), keys(events));
        Map<String, Object> parent = byKey(events, INTERACTION).get(0);
        Assert.assertEquals("search_orders,refund", parent.get("tools_requested"));
        Assert.assertEquals(3, parent.get("tool_request_count"));
        List<Map<String, Object>> rows = byKey(events, TOOL_USED);
        for (Map<String, Object> row : rows) {
            Assert.assertEquals(info.getRunId(), row.get("run_id"));
            Assert.assertEquals("support-chat-91c2", row.get("thread_id"));
            Assert.assertNotEquals(info.getEventId(), row.get("event_id"));
            Assert.assertNotNull(UUID.fromString((String) row.get("event_id")));
        }
        assertFields(fields("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "search_orders", "call_id", "call_7Qx2",
            "type", "function_call", "status", "success", "latency", 95), withoutEnvelope(rows.get(0)));
        assertFields(fields("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "refund", "type", "mcp_tool_call",
            "status", "unknown"), withoutEnvelope(rows.get(1)));
        assertFields(fields("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "search_orders", "call_id", "call_8",
            "type", "function_call", "status", "unknown"), withoutEnvelope(rows.get(2)));
    }

    /**
     * Level 2 adds the argument values, as JSON text cut to their cap, and the text previews.
     */
    @Test
    public void level2_addsArgumentValuesAndTextPreviews() {
        Config config = config();
        config.ai.setObservabilityLevel(2).ai.setTextPreviewLength(12).ai.setParamValueLength(8);
        init(config);
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("customer_id", "C-1042");
        arguments.put("filters", map("open", true));
        List<AiToolCall> tools = Arrays.asList(new AiToolCall("search_orders").setCallId("c1").setArguments(arguments),
            new AiToolCall("lookup").setArguments("plain-input"));

        AiPromptInfo info = ai().recordInteraction(sampleInteraction().setTools(tools).setTextInput("Where is my order?").setTextOutput("It ships today.")
            .setTextReasoning("Look it up"));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, TOOL_USED, PARAM, PARAM, PARAM), keys(events));
        Map<String, Object> parent = byKey(events, INTERACTION).get(0);
        Map<String, Object> texts = new LinkedHashMap<>();
        for (Map.Entry<String, Object> field : parent.entrySet()) {
            if (field.getKey().startsWith("text_")) {
                texts.put(field.getKey(), field.getValue());
            }
        }
        assertFields(fields("text_input_preview", "Where is my\u2026", "text_input_preview_state", "truncated", "text_output_preview", "It ships to\u2026",
            "text_output_preview_state", "truncated", "text_reasoning_preview", "Look it up", "text_reasoning_preview_state", "complete"), texts);
        List<Map<String, Object>> params = byKey(events, PARAM);
        assertFields(fields("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "search_orders", "call_id", "c1",
            "param_name", "customer_id", "param_value", "C-1042", "param_value_state", "complete"), withoutEnvelope(params.get(0)));
        assertFields(fields("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "search_orders", "call_id", "c1",
            "param_name", "filters", "param_value", "{\"open\"\u2026", "param_value_state", "truncated", "param_value_length", 13), withoutEnvelope(params.get(1)));
        assertFields(fields("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "lookup", "param_name", "input",
            "param_value", "plain-i\u2026", "param_value_state", "truncated", "param_value_length", 11), withoutEnvelope(params.get(2)));
    }

    /**
     * Levels 0 and 1 send no text and no argument values.
     */
    @Test
    public void levels0And1_sendNoText() {
        for (int level : new int[] { 0, 1 }) {
            Countly.instance().halt();
            Config config = config();
            config.ai.setObservabilityLevel(level);
            init(config);

            ai().recordInteraction(sampleInteraction().setTextInput("secret prompt").setTextOutput("secret answer"));

            List<AiTestAccess.Event> events = aiEvents();
            Assert.assertFalse(keys(events).contains(PARAM));
            for (String key : byKey(events, INTERACTION).get(0).keySet()) {
                Assert.assertFalse(key, key.startsWith("text_"));
            }
        }
    }

    /**
     * A typical level 2 call sends the same keys as the other SDKs: 45 for the interaction, 16 for a tool and an
     * argument, 12 for a rating.
     */
    @Test
    public void aTypicalLevel2Call_sendsTheSameKeysAsTheOtherSdks() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        init(config);

        AiPromptInfo info = ai().recordInteraction(new AiInteraction().setModel("gpt-4o-mini").setProvider("openai").setApiBaseUrl("https://api.openai.com/v1")
            .setStatus(AiStatus.SUCCESS).setFinishReason("stop").setUsage(new AiUsage().setInput(120).setOutput(40).setCacheRead(20).setReasoning(5))
            .setLatencyMs(812.0).setTimeToFirstTokenMs(210.0).setThreadId("t1").setAgentName("helper")
            .setRequestConfig(new AiRequestConfig().setTemperature(0.2).setMaxTokens(256).setStream(false))
            .setTools(Collections.singletonList(new AiToolCall("search").setArguments(map("q", "x")).setStatus(AiToolStatus.SUCCESS).setLatencyMs(40)))
            .setTextInput("hi").setTextOutput("hello"));
        ai().recordFeedback(new AiFeedback(info.getRunId(), AiRating.THUMBS_UP));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(new TreeSet<>(Arrays.asList("agent_name", "api_host", "api_host_type", "config_max_tokens", "config_stream", "config_temperature",
            "cost_cache_read", "cost_cache_saved", "cost_input", "cost_output", "cost_priced", "cost_total", "environment", "event_id", "finish_reason",
            "generation_index", "latency_total", "latency_ttft", "model", "parent_event_key", "prompt_id", "provider", "run_id", "run_latency_total",
            "schema_version", "sdk_adapter", "sdk_core_version", "sdk_version", "source", "status", "text_input_preview", "text_input_preview_state",
            "text_output_preview", "text_output_preview_state", "thread_id", "tool_request_count", "tools_requested", "usage_cache_read", "usage_input",
            "usage_input_fresh", "usage_output", "usage_output_text", "usage_reasoning", "usage_state", "usage_total")),
            new TreeSet<>(byKey(events, INTERACTION).get(0).keySet()));
        Assert.assertEquals(45, byKey(events, INTERACTION).get(0).size());
        Assert.assertEquals(new TreeSet<>(Arrays.asList("agent_name", "environment", "event_id", "latency", "parent_event_key", "prompt_id", "run_id",
            "schema_version", "sdk_adapter", "sdk_core_version", "sdk_version", "source", "status", "thread_id", "tool_name", "type")),
            new TreeSet<>(byKey(events, TOOL_USED).get(0).keySet()));
        Assert.assertEquals(new TreeSet<>(Arrays.asList("agent_name", "environment", "event_id", "param_name", "param_value", "param_value_state",
            "parent_event_key", "prompt_id", "run_id", "schema_version", "sdk_adapter", "sdk_core_version", "sdk_version", "source", "thread_id", "tool_name")),
            new TreeSet<>(byKey(events, PARAM).get(0).keySet()));
        Assert.assertEquals(new TreeSet<>(Arrays.asList("environment", "event_id", "parent_event_key", "prompt_id", "rating", "rating_kind", "run_id",
            "schema_version", "sdk_adapter", "sdk_core_version", "sdk_version", "source")), new TreeSet<>(byKey(events, FEEDBACK).get(0).keySet()));
    }

    /**
     * Values nobody measured are left out, and the markers say why: never a 0 in their place.
     */
    @Test
    public void valuesNobodyMeasured_areLeftOut_andTheMarkersSayWhy() {
        init(config());

        AiPromptInfo info = ai().recordInteraction(new AiInteraction().setModel("gpt-4o"));

        assertFields(fields("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "generation_index", 0, "model", "gpt-4o", "provider", "openai",
            "api_host_type", "unknown", "status", "unknown", "finish_reason", "not_reported", "usage_state", "not_reported", "cost_priced", "no_usage"),
            withoutEnvelope(byKey(aiEvents(), INTERACTION).get(0)));
    }

    /**
     * A model without a price sends no cost, and a developer price fills it in or changes the table's.
     */
    @Test
    public void aModelWithoutAPrice_sendsNoCost_andADeveloperPriceFillsIt() {
        Config config = config();
        config.ai.setModelPrice("acme-large", new AiModelPrice().setInputPerMillion(1.0).setOutputPerMillion(2.0))
            .ai.setModelPrice("gpt-4o", new AiModelPrice().setInputPerMillion(2.0));
        init(config);
        for (String model : new String[] { "acme-small", "acme-large-2", "gpt-4o-2024-11-20" }) {
            ai().recordInteraction(new AiInteraction().setModel(model).setUsage(new AiUsage().setInput(1000).setOutput(500)));
        }

        List<Map<String, Object>> rows = byKey(aiEvents(), INTERACTION);
        Assert.assertEquals(Arrays.asList("unknown", "unknown", "openai"), values(rows, "provider"));
        Assert.assertEquals(Arrays.asList("unpriced_model", "priced", "priced"), values(rows, "cost_priced"));
        assertFields(fields(), costs(rows.get(0)));
        assertNumber("usage_total", 1500, rows.get(0).get("usage_total"));
        assertFields(fields("cost_input", 0.001, "cost_output", 0.001, "cost_total", 0.002), costs(rows.get(1)));
        assertFields(fields("cost_input", 0.002, "cost_output", 0.005, "cost_total", 0.007), costs(rows.get(2)));
    }

    /**
     * A call with only an input count is priced for its input, and the output is left out, not sent as 0.
     */
    @Test
    public void aCallWithOnlyAnInputCount_isPricedForItsInput() {
        init(config());

        ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setInput(1000).setReasoning(7)));

        Map<String, Object> row = byKey(aiEvents(), INTERACTION).get(0);
        assertFields(fields("usage_state", "reported", "usage_input", 1000, "usage_input_fresh", 1000, "usage_total", 1000), usage(row));
        Assert.assertEquals("priced", row.get("cost_priced"));
        assertFields(fields("cost_input", 0.0025, "cost_total", 0.0025), costs(row));
        Assert.assertEquals(0, logCode("w700"));
    }

    /**
     * A call with only an output count has no cost, and the input is left out, not sent as 0.
     */
    @Test
    public void aCallWithOnlyAnOutputCount_hasNoCost() {
        init(config());

        ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setOutput(50).setCacheRead(9)));

        Map<String, Object> row = byKey(aiEvents(), INTERACTION).get(0);
        assertFields(fields("usage_state", "reported", "usage_output", 50, "usage_total", 50), usage(row));
        Assert.assertEquals("no_usage", row.get("cost_priced"));
        assertFields(fields(), costs(row));
    }

    /**
     * A price is copied when it is set: a later change of the object the app keeps reaches no call.
     */
    @Test
    public void aPrice_isCopiedWhenItIsSet() {
        AiModelPrice price = new AiModelPrice().setInputPerMillion(1.0).setOutputPerMillion(2.0);
        Config config = config();
        config.ai.setModelPrice("house-model", price);
        price.setCacheReadPerMillion(500.0);
        init(config);

        price.setInputPerMillion(1000.0).setOutputPerMillion(1000.0);
        ai().recordInteraction(new AiInteraction().setModel("house-model").setUsage(new AiUsage().setInput(1000).setOutput(500).setCacheRead(400)));

        assertFields(fields("cost_input", 0.0006, "cost_cache_read", 0.0004, "cost_output", 0.001, "cost_total", 0.002), costs(byKey(aiEvents(), INTERACTION).get(0)));
    }

    /**
     * Provider IDs, finish reasons, hosts and request settings are normalized; a metadata value JSON cannot hold is
     * left out with w206, and the metadata survives the stored queue as one JSON object.
     */
    @Test
    public void providerIdsReasonsHostsAndRequestSettings_areNormalized() {
        init(config());
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("system_fingerprint", "fp_1");
        metadata.put("bad", new Object());

        AiPromptInfo info = ai().recordInteraction(new AiInteraction().setModel("llama-3.1-8b").setModelRequested("llama3").setProvider("Meta.Local")
            .setApiHostType("local_infra").setStatus(AiStatus.INCOMPLETE).setFinishReason("pause_turn").setError("stream stopped").setLatencyMs(1200)
            .setRunLatencyMs(5000).setGenerationIndex(2).setParentRunId("run-0").setAgentName("support-agent").setWorkflowName("refunds").setStepCount(3)
            .setTraceId("t-1").setSpanId("s-1").setParentSpanId("p-1").setResponseId("resp-1").setResponseModel("llama-3.1-8b-q4")
            .setRequestConfig(new AiRequestConfig().setTemperature(0.2).setTopP(0.9).setMaxTokens(256).setFrequencyPenalty(-0.5).setPresencePenalty(0).setStream(true))
            .setProviderMetadata(metadata));

        assertFields(fields("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "generation_index", 2, "parent_prompt_id", "run-0",
            "model", "llama-3.1-8b", "provider", "meta", "api_host_type", "local_infra", "status", "incomplete", "finish_reason", "other",
            "finish_reason_raw", "pause_turn", "usage_state", "not_reported", "cost_priced", "no_usage",
            "provider_metadata", fields("system_fingerprint", "fp_1", "provider_id", "Meta.Local"), "latency_total", 1200, "run_latency_total", 5000,
            "agent_name", "support-agent", "workflow_name", "refunds", "step_count", 3, "trace_id", "t-1", "span_id", "s-1", "parent_span_id", "p-1",
            "response_id", "resp-1", "response_model", "llama-3.1-8b-q4", "model_requested", "llama3", "config_temperature", 0.2, "config_top_p", 0.9,
            "config_max_tokens", 256, "config_frequency_penalty", -0.5, "config_presence_penalty", 0, "config_stream", true, "error", "stream stopped"),
            withoutEnvelope(byKey(aiEvents(), INTERACTION).get(0)));
        Assert.assertEquals(1, logCode("w206"));
    }

    /**
     * Token parts larger than their total are cut, with a warning.
     */
    @Test
    public void tokenPartsLargerThanTheirTotal_areCut_withAWarning() {
        init(config());

        ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setInput(100).setOutput(10).setCacheRead(150)));

        Map<String, Object> segmentation = byKey(aiEvents(), INTERACTION).get(0);
        assertNumber("usage_cache_read", 100, segmentation.get("usage_cache_read"));
        assertNumber("usage_input_fresh", 0, segmentation.get("usage_input_fresh"));
        Assert.assertEquals(1, logCode("w700"));
    }

    /**
     * AI events need the events consent; nothing is recorded or returned until it is given.
     */
    @Test
    public void aiEvents_needTheEventsConsent() {
        Config config = config();
        config.setRequiresConsent(true).enableFeatures(Config.Feature.Views, Config.Feature.CrashReporting);
        init(config);

        Assert.assertNull(ai().recordInteraction(sampleInteraction()));
        ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP));
        Assert.assertEquals(Collections.emptyList(), aiEvents());

        Countly.onConsent(Config.Feature.Events);
        Assert.assertNotNull(ai().recordInteraction(sampleInteraction()));
        Assert.assertEquals(Collections.singletonList(INTERACTION), keys(aiEvents()));
    }

    /**
     * The server's custom event switch and event filter drop custom events, never the AI events.
     */
    @Test
    public void aiEvents_areNotDroppedByTheCustomEventSwitchOrTheEventFilter() {
        Config config = config();
        config.setSdkBehaviorSettings(AiTestAccess.customEventsOffAndFiltered(INTERACTION));
        init(config);

        Countly.instance().events().recordEvent("custom");
        ai().recordInteraction(sampleInteraction());

        Assert.assertEquals(Collections.singletonList(INTERACTION), AiTestAccess.storedKeys());
    }

    /**
     * A raw event with an AI key stays a custom event, as before: the custom event switch drops it.
     */
    @Test
    public void aRawEventWithAnAiKey_staysACustomEvent() {
        Config config = config();
        config.setSdkBehaviorSettings(AiTestAccess.customEventsOff());
        init(config);

        Countly.instance().events().recordEvent(INTERACTION, map("model", "gpt-4o"));

        Assert.assertEquals(Collections.emptyList(), AiTestAccess.storedKeys());
    }

    /**
     * AI events do not move the chain of previous custom event IDs.
     */
    @Test
    public void aiEvents_doNotMoveTheChainOfCustomEvents() {
        init(config());

        Countly.instance().events().recordEvent("first");
        ai().recordInteraction(sampleInteraction());
        Countly.instance().events().recordEvent("second");

        List<AiTestAccess.Event> events = AiTestAccess.storedEvents();
        Assert.assertEquals(Arrays.asList("first", INTERACTION, "second"), AiTestAccess.storedKeys());
        Assert.assertNull(events.get(1).peid);
        Assert.assertEquals(events.get(0).id, events.get(2).peid);
    }

    /**
     * The value size limit cuts the given text, while the SDK's own values, the previews and the argument values stay
     * whole, and neither the key length nor the segmentation count limit drops a field.
     */
    @Test
    public void limits_cutGivenText_butKeepOwnValuesPreviewsAndEveryField() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        config.setSdkBehaviorSettings(AiTestAccess.limits(10, 2, 5));
        init(config);
        StringBuilder longInput = new StringBuilder();
        for (int i = 0; i < 250; i++) {
            longInput.append('a');
        }

        ai().recordInteraction(sampleInteraction().setTextInput(longInput.toString()).setError("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx")
            .setTools(Collections.singletonList(new AiToolCall("search_orders_by_customer").setArguments(map("query", "yyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyy")))));

        List<AiTestAccess.Event> events = aiEvents();
        Map<String, Object> parent = byKey(events, INTERACTION).get(0);
        Assert.assertEquals("gpt-4o-min", parent.get("model"));
        Assert.assertEquals("xxxxxxxxxx", parent.get("error"));
        Assert.assertEquals("support-ch", parent.get("thread_id"));
        Assert.assertEquals("api.openai", parent.get("api_host"));
        Assert.assertEquals("search_ord", parent.get("tools_requested"));
        Assert.assertEquals(INTERACTION, parent.get("parent_event_key"));
        assertNumber("usage_input_fresh", 176, parent.get("usage_input_fresh"));
        assertFields(fields("cost_input", 0.000_026_4, "cost_cache_read", 0.000_076_8, "cost_output", 0.000_186, "cost_total", 0.000_289_2, "cost_cache_saved", 0.000_076_8),
            costs(parent));
        Assert.assertEquals(longInput.substring(0, 199) + "\u2026", parent.get("text_input_preview"));
        Assert.assertNotNull(UUID.fromString((String) parent.get("run_id")));
        Map<String, Object> param = byKey(events, PARAM).get(0);
        Assert.assertEquals("query", param.get("param_name"));
        Assert.assertEquals("yyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyy", param.get("param_value"));
        Assert.assertTrue(parent.size() > 2);
    }

    /**
     * While the server names no value size limit, the texts of an AI event are cut to 256 characters, as in the other
     * Countly SDKs: the error of a provider can hold a whole page. A limit of the server replaces that, a higher one too.
     * The names in the provider metadata are cut to 128 characters in the same way.
     */
    @Test
    public void withoutALimitOfTheServer_theTextsOfAnAiEventAreCutTo256Characters() {
        String text = String.join("", Collections.nCopies(1000, "x"));
        for (int limit : new int[] { 0, 300 }) {
            Countly.instance().halt();
            AiTestAccess.cleanState();
            Config config = config();
            config.ai.setObservabilityLevel(2);
            if (limit > 0) {
                config.setSdkBehaviorSettings(AiTestAccess.limits(limit, 100, 100));
            }
            init(config);

            ai().recordInteraction(sampleInteraction().setError(text).setAgentName(text).setTextOutput("The answer.").setProviderMetadata(map(text, text))
                .setTools(Collections.singletonList(new AiToolCall(text).setError(text).setArguments(map("query", text)))));
            ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_DOWN).setComment(text));

            String cut = text.substring(0, limit > 0 ? limit : 256);
            List<AiTestAccess.Event> events = aiEvents();
            Assert.assertEquals(cut, byKey(events, INTERACTION).get(0).get("error"));
            Assert.assertEquals(cut, byKey(events, INTERACTION).get(0).get("agent_name"));
            Assert.assertEquals(cut, byKey(events, INTERACTION).get(0).get("tools_requested"));
            Assert.assertEquals(cut, byKey(events, TOOL_USED).get(0).get("tool_name"));
            Assert.assertEquals(cut, byKey(events, TOOL_USED).get(0).get("error"));
            Assert.assertEquals(text, byKey(events, PARAM).get(0).get("param_value"));
            Assert.assertEquals(cut, byKey(events, FEEDBACK).get(0).get("comment"));
            Assert.assertEquals(map(text.substring(0, limit > 0 ? 100 : 128), cut), ((JSONObject) byKey(events, INTERACTION).get(0).get("provider_metadata")).toMap());
        }
    }

    /**
     * Provider metadata has the limits of a segmentation at every depth: names and texts are cut to them.
     */
    @Test
    public void theNamesAndTextsOfTheProviderMetadata_areCut() {
        Config config = config().setMaxKeyLength(4).setMaxValueSize(6);
        config.ai.setEnvironment("test");
        init(config);
        Map<String, Object> metadata = map(
            "short", "whole",
            "text", "longer than six",
            "list", Arrays.asList("first text", 7, map("nested", "second text")),
            "map", map("inner", map("deepest", "third text")));

        Assert.assertNotNull(ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(metadata)));

        assertMetadata("{\"shor\":\"whole\",\"text\":\"longer\",\"list\":[\"first \",7,{\"nest\":\"second\"}],\"map\":{\"inne\":{\"deep\":\"third \"}}}");
        Assert.assertEquals(4, logCode("w201"));
        Assert.assertEquals(4, logCode("w202"));
    }

    /**
     * Provider metadata holds no more values than a segmentation, nested ones included. A list that is too long is left out
     * whole and takes no place from the values beside it.
     */
    @Test
    public void aListThatIsTooLongForTheProviderMetadata_isLeftOut() {
        init(config());
        Map<String, Object> metadata = map("openai", map("logprobs", Collections.nCopies(100_000, 0.5), "service_tier", "default"), "region", "eu");

        Assert.assertNotNull(ai().recordInteraction(new AiInteraction().setProvider("OpenAI.Local").setProviderMetadata(metadata)));

        assertMetadata("{\"openai\":{\"service_tier\":\"default\"},\"region\":\"eu\",\"provider_id\":\"OpenAI.Local\"}");
        Assert.assertEquals(1, logCode("w203"));
    }

    /**
     * Each value of the provider metadata takes one of the places a segmentation has, a list or a map one more than its
     * content. The places go to the entries in the order of their names, and one warning tells that some are left out.
     */
    @Test
    public void thePlacesOfTheProviderMetadata_goByTheOrderOfTheNames() {
        Map<String, Object> given = map("d", null, "c", map("x", 1, "y", 2), "b", Arrays.asList(1, Collections.singletonList(2)), "a", 1);
        Map<Integer, String> expected = new LinkedHashMap<>();
        expected.put(1, "{\"a\":1}");
        expected.put(4, "{\"a\":1,\"c\":{\"x\":1,\"y\":2}}");
        expected.put(5, "{\"a\":1,\"b\":[1,[2]]}");
        expected.put(6, "{\"a\":1,\"b\":[1,[2]],\"c\":{}}");
        expected.put(7, "{\"a\":1,\"b\":[1,[2]],\"c\":{\"x\":1}}");
        expected.put(8, "{\"a\":1,\"b\":[1,[2]],\"c\":{\"x\":1,\"y\":2}}");
        expected.put(9, "{\"a\":1,\"b\":[1,[2]],\"c\":{\"x\":1,\"y\":2},\"d\":null}");

        for (Map.Entry<Integer, String> places : expected.entrySet()) {
            Countly.instance().halt();
            init(config().setMaxSegmentationValues(places.getKey()));

            Assert.assertNotNull(ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(given)));

            assertMetadata(places.getValue());
            Assert.assertEquals(places.getKey() < 9 ? 1 : 0, logCode("w203"));
        }
    }

    /**
     * The names decide who gets a place, also when the map of the app or of the JSON library has another order.
     */
    @Test
    public void theFirstNameInTheAlphabet_getsTheLastPlaceOfTheProviderMetadata() {
        init(config().setMaxSegmentationValues(1));

        ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(map("zone", 1, "usage", 1, "model", 1)));

        assertMetadata("{\"model\":1}");
    }

    /**
     * A number that is too long to be read back is left out of the provider metadata, and nothing else is.
     */
    @Test
    public void aNumberThatIsTooLongForTheProviderMetadata_isLeftOutAlone() {
        init(config());
        BigDecimal tooLong = new BigDecimal("0." + String.join("", Collections.nCopies(100, "1")));

        ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(map("score", tooLong, "nested", map("score", tooLong), "region", "eu")));

        assertMetadata("{\"region\":\"eu\"}");
        Assert.assertEquals(2, logCode("w206"));
    }

    /**
     * The IDs that join the events of a run are never cut by the value size limit: the server joins ratings and tool
     * calls to their model call by them.
     */
    @Test
    public void theIdsThatJoinEvents_areNeverCut() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        config.setSdkBehaviorSettings(AiTestAccess.limits(20, 100, 100));
        init(config);
        String runId = UUID.randomUUID().toString();
        String parentId = UUID.randomUUID().toString();
        List<AiToolCall> tools = Collections.singletonList(new AiToolCall("search").setArguments(map("q", "x")));

        AiPromptInfo info = ai().recordInteraction(sampleInteraction().setRunId(runId).setParentRunId(parentId).setTools(tools));
        ai().recordToolCalls(new AiToolRun(runId, tools));
        ai().recordFeedback(new AiFeedback(runId, AiRating.THUMBS_UP));
        ai().recordFeedback(new AiFeedback(info.getEventId(), AiRating.THUMBS_DOWN).setRunId(runId));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(runId, info.getRunId());
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, PARAM, TOOL_USED, PARAM, FEEDBACK, FEEDBACK), keys(events));
        List<Object> runIds = new ArrayList<>();
        List<Object> promptIds = new ArrayList<>();
        for (AiTestAccess.Event event : events) {
            runIds.add(event.segmentation.get("run_id"));
            promptIds.add(event.segmentation.get("prompt_id"));
        }
        Assert.assertEquals(Collections.nCopies(7, runId), runIds);
        Assert.assertEquals(Arrays.asList(info.getEventId(), info.getEventId(), info.getEventId(), runId, runId, runId, info.getEventId()), promptIds);
        Assert.assertEquals(parentId, byKey(events, INTERACTION).get(0).get("parent_prompt_id"));
    }

    /**
     * An ID from the run ID provider is not cut either.
     */
    @Test
    public void anIdOfTheRunIdProvider_isNeverCut() {
        String runId = UUID.randomUUID().toString();
        Config config = config();
        config.ai.setRunIdProvider(() -> runId);
        config.setSdkBehaviorSettings(AiTestAccess.limits(20, 100, 100));
        init(config);

        AiPromptInfo info = ai().recordInteraction(sampleInteraction());

        Assert.assertEquals(runId, info.getRunId());
        Assert.assertEquals(runId, byKey(aiEvents(), INTERACTION).get(0).get("run_id"));
    }

    /**
     * The error text of a tool can quote its arguments, so it is sent only at level 2. The status of the tool and the
     * error of the model call are sent below it too.
     */
    @Test
    public void theErrorTextOfATool_isSentOnlyAtLevel2() {
        List<AiToolCall> failed = Collections.singletonList(
            new AiToolCall("search_orders").setStatus(AiToolStatus.ERROR).setError("no order for customer C-1042").setLatencyMs(5));
        for (int level = 1; level <= 2; level++) {
            Countly.instance().halt();
            Config config = config();
            config.ai.setObservabilityLevel(level);
            init(config);

            ai().recordInteraction(sampleInteraction().setTools(failed).setStatus(AiStatus.ERROR).setError("model overloaded"));
            ai().recordToolCalls(new AiToolRun("run-9", failed));

            List<AiTestAccess.Event> events = aiEvents();
            List<Map<String, Object>> rows = byKey(events, TOOL_USED);
            Assert.assertEquals(Arrays.asList("error", "error"), values(rows, "status"));
            Assert.assertEquals(Collections.nCopies(2, level == 2 ? "no order for customer C-1042" : null), values(rows, "error"));
            Assert.assertEquals("model overloaded", byKey(events, INTERACTION).get(0).get("error"));
        }
    }

    /**
     * The model picks the arguments of a tool, so one tool call sends at most 100 argument events, and the rest is
     * left out with a warning.
     */
    @Test
    public void aToolCall_sendsAtMost100Arguments() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        init(config);
        Map<String, Object> arguments = new LinkedHashMap<>();
        List<Object> names = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            arguments.put("a" + i, 1);
            names.add("a" + i);
        }
        AiToolCall wide = new AiToolCall("wide").setArguments(arguments);

        ai().recordToolCalls(new AiToolRun("run-1", Arrays.asList(wide, wide, new AiToolCall("next").setArguments(map("q", "x")))));

        List<Object> expected = new ArrayList<>(names.subList(0, 100));
        expected.addAll(names.subList(0, 100));
        expected.add("q");
        Assert.assertEquals(expected, values(byKey(aiEvents(), PARAM), "param_name"));
        Assert.assertEquals(2, logCode("w203"));
    }

    /**
     * A lower limit for the values of a segmentation also limits the argument events, and exactly 100 arguments are
     * no reason for a warning.
     */
    @Test
    public void aLowerSegmentationLimit_alsoLimitsTheArguments() {
        for (int limit : new int[] { 3, 500 }) {
            Countly.instance().halt();
            Config config = config();
            config.ai.setObservabilityLevel(2);
            config.setSdkBehaviorSettings(AiTestAccess.limits(100, limit, 100));
            init(config);
            Map<String, Object> arguments = new LinkedHashMap<>();
            for (int i = 0; i < 100; i++) {
                arguments.put("a" + i, i);
            }

            ai().recordToolCalls(new AiToolRun("run-1", Collections.singletonList(new AiToolCall("wide").setArguments(arguments))));

            Assert.assertEquals(Math.min(limit, 100), byKey(aiEvents(), PARAM).size());
            Assert.assertEquals(limit < 100 ? 1 : 0, logCode("w203"));
        }
    }

    /**
     * What the app passes is copied when the call is recorded, nested values too: a later change by the app reaches no
     * event that waits, in client and in backend mode.
     */
    @Test
    public void whatTheAppPasses_isCopiedWhenTheCallIsRecorded() {
        for (boolean backend : new boolean[] { false, true }) {
            Countly.instance().halt();
            Config config = backend ? backendConfig() : config();
            config.ai.setObservabilityLevel(2);
            init(config);
            List<Object> parts = new ArrayList<>(Collections.singletonList("a"));
            JSONObject json = new JSONObject().put("list", new JSONArray().put("a"));
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("usage", map("parts", parts, "none", null));
            metadata.put("json", json);
            metadata.put("array", new JSONArray().put(json));
            List<Object> filters = new ArrayList<>(Collections.singletonList("open"));

            ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setDeviceId(backend ? "user-1" : null).setProviderMetadata(metadata)
                .setTools(Collections.singletonList(new AiToolCall("search").setArguments(map("filters", filters)))));
            parts.add("added later");
            json.put("later", true).getJSONArray("list").put("added later");
            metadata.put("later", true);
            filters.add("added later");

            JSONArray events = new JSONArray(backend ? AiTestAccess.sendBackendEventsAndReadRequest().get("events") : sentEvents());
            Assert.assertEquals(3, events.length());
            JSONObject sent = events.getJSONObject(0).getJSONObject("segmentation").getJSONObject("provider_metadata");
            JSONObject expected = new JSONObject("{\"usage\":{\"parts\":[\"a\"],\"none\":null},\"json\":{\"list\":[\"a\"]},\"array\":[{\"list\":[\"a\"]}]}");
            Assert.assertTrue("backend mode " + backend + ": " + sent, expected.similar(sent));
            Assert.assertEquals("[\"open\"]", events.getJSONObject(2).getJSONObject("segmentation").getString("param_value"));
        }
    }

    /**
     * Half of an emoji in any text of an event is sent as U+FFFD, and everything recorded is sent, in client and in
     * backend mode.
     */
    @Test
    public void halfACharacter_isReplaced_andEverythingRecordedIsSent() {
        for (boolean backend : new boolean[] { false, true }) {
            Countly.instance().halt();
            Config config = backend ? backendConfig() : config();
            config.ai.setObservabilityLevel(2);
            init(config);
            String device = backend ? "user-1" : null;

            ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP).setComment("half \uD83D").setDeviceId(device));
            ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTextOutput("both halves \uD83D\uDE00").setDeviceId(device)
                .setProviderMetadata(Collections.singletonMap("note", "\uD83D"))
                .setTools(Collections.singletonList(new AiToolCall("say").setArguments(map("text", "\uDE00 half")))));
            ai().recordFeedback(new AiFeedback("run-2", AiRating.THUMBS_UP).setComment("after").setDeviceId(device));
            if (!backend) {
                Assert.assertEquals(Arrays.asList(FEEDBACK, INTERACTION, TOOL_USED, PARAM, FEEDBACK), keys(aiEvents()));
            }

            JSONArray events = new JSONArray(backend ? AiTestAccess.sendBackendEventsAndReadRequest().get("events") : sentEvents());
            Assert.assertEquals(5, events.length());
            Assert.assertEquals("half \uFFFD", events.getJSONObject(0).getJSONObject("segmentation").getString("comment"));
            JSONObject interaction = events.getJSONObject(1).getJSONObject("segmentation");
            Assert.assertEquals("both halves \uD83D\uDE00", interaction.getString("text_output_preview"));
            Assert.assertEquals("\uFFFD", interaction.getJSONObject("provider_metadata").getString("note"));
            Assert.assertEquals("\uFFFD half", events.getJSONObject(3).getJSONObject("segmentation").getString("param_value"));
            Assert.assertEquals("after", events.getJSONObject(4).getJSONObject("segmentation").getString("comment"));
        }
    }

    /**
     * No prompt, answer or argument text loses its call: what is nested too deep or has too many digits is plain text.
     */
    @Test(timeout = 60_000)
    public void noPromptOrAnswer_canLoseItsCall() {
        String[] texts = {
            repeat("[", 100_000), repeat("[", 5000) + repeat("]", 5000), "[" + repeat("7", 3_000_000) + "]", "{\"a\": \"[[[\"" + repeat(", \"b\": {", 50_000),
        };
        for (String text : texts) {
            Countly.instance().halt();
            Config config = config();
            config.ai.setObservabilityLevel(2).ai.setTextPreviewLength(10);
            init(config);

            AiPromptInfo info = ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTextInput(text).setTextOutput(text)
                .setTools(Collections.singletonList(new AiToolCall("search").setArguments(map("q", text)))));

            List<AiTestAccess.Event> events = aiEvents();
            Map<String, Object> row = byKey(events, INTERACTION).get(0);
            Assert.assertEquals(info.getEventId(), row.get("event_id"));
            Assert.assertEquals(text.substring(0, 9) + "\u2026", row.get("text_input_preview"));
            Assert.assertEquals(text.substring(0, 9) + "\u2026", row.get("text_output_preview"));
            assertNumber("param_value_length", text.length(), byKey(events, PARAM).get(0).get("param_value_length"));
        }
    }

    /**
     * Values nested too deep or with too many digits are left out, and the call is recorded with the rest.
     */
    @Test(timeout = 60_000)
    public void valuesTooDeepOrTooLongToBeJson_areLeftOut_andTheCallIsRecorded() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        init(config);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("whole", nested(100));
        metadata.put("deep", nested(101));
        metadata.put("deeper", nested(100_000));
        metadata.put("digits", BigInteger.TEN.pow(100));
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("deep", nested(100_000));
        arguments.put("q", "x");

        AiPromptInfo info = ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setInput(BigInteger.TEN.pow(400)).setOutput(5))
            .setLatencyMs(BigInteger.TEN.pow(400)).setProviderMetadata(metadata).setTools(Collections.singletonList(new AiToolCall("search").setArguments(arguments))));

        List<AiTestAccess.Event> events = aiEvents();
        Map<String, Object> row = byKey(events, INTERACTION).get(0);
        Assert.assertEquals(info.getEventId(), row.get("event_id"));
        Assert.assertEquals(Collections.singleton("whole"), ((JSONObject) row.get("provider_metadata")).keySet());
        assertFields(fields("usage_state", "reported", "usage_output", 5, "usage_total", 5), usage(row));
        Assert.assertFalse(row.containsKey("latency_total"));
        Assert.assertEquals(Collections.singletonList("q"), values(byKey(events, PARAM), "param_name"));
        Assert.assertEquals(3, logCode("w206"));
        Assert.assertEquals(2, logCode("w750"));
    }

    /**
     * A call is sent once, also with nested provider metadata: the first flush empties the event queue, a second one adds
     * no request, and a restart brings no event back.
     */
    @Test
    public void aCallWithProviderMetadata_isSentOnce() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        init(config);
        ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(map("region", "eu", "usage", map("parts", Arrays.asList("a", 1))))
            .setTools(Collections.singletonList(new AiToolCall("search").setArguments(map("q", "x")))));
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, PARAM), AiTestAccess.storedKeys());

        AiTestAccess.sendEvents();
        Assert.assertEquals(Collections.emptyList(), AiTestAccess.storedKeys());
        Assert.assertEquals(Collections.singletonList(3), eventsPerRequest());
        AiTestAccess.sendEvents();
        Assert.assertEquals(Collections.singletonList(3), eventsPerRequest());

        Countly.instance().stop();
        init(config());
        Assert.assertEquals(Collections.emptyList(), AiTestAccess.storedKeys());
        AiTestAccess.sendEvents();
        Assert.assertEquals(Collections.singletonList(3), eventsPerRequest());
    }

    /**
     * A list or a map of the app that throws while it is read, as one that another thread changes does, loses only
     * itself: the rest of the call is recorded, and the app gets its IDs.
     */
    @Test
    public void whatThrowsWhileItIsRead_doesNotLoseTheCall() {
        Map<String, Object> badMap = new HashMap<String, Object>() {
            @Override
            public Set<Map.Entry<String, Object>> entrySet() {
                throw new ConcurrentModificationException();
            }
        };
        List<AiToolCall> badList = new ArrayList<AiToolCall>(Collections.singletonList(new AiToolCall("search"))) {
            @Override
            public Iterator<AiToolCall> iterator() {
                throw new ConcurrentModificationException();
            }
        };
        List<AiToolCall> tools = Arrays.asList(new AiToolCall("search").setArguments(badMap), new AiToolCall("next").setArguments(map("q", "x")));
        Config config = config();
        config.ai.setObservabilityLevel(2);
        init(config);

        AiPromptInfo info = ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(badMap).setTools(tools));
        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, TOOL_USED, PARAM), keys(events));
        Assert.assertEquals(events.get(0).segmentation.get("event_id"), info.getEventId());
        Assert.assertFalse(events.get(0).segmentation.containsKey("provider_metadata"));
        Assert.assertEquals("next", events.get(3).segmentation.get("tool_name"));
        Assert.assertEquals(2, logCode("w206"));

        Assert.assertNotNull(ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTools(badList)));
        events = aiEvents();
        Assert.assertEquals(5, events.size());
        Assert.assertFalse(events.get(4).segmentation.containsKey("tools_requested"));
        Assert.assertEquals(3, logCode("w206"));

        ai().recordToolCalls(new AiToolRun("run-1", tools));
        Assert.assertEquals(Arrays.asList(TOOL_USED, TOOL_USED, PARAM), keys(aiEvents()).subList(5, 8));
        Assert.assertEquals(4, logCode("w206"));
        ai().recordToolCalls(new AiToolRun("run-1", badList));
        Assert.assertEquals(8, aiEvents().size());
    }

    /**
     * A JSON null in place of the arguments of a tool means that there are none, not one argument that is null.
     */
    @Test
    public void aJsonNullInPlaceOfTheArguments_isNoArgument() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        init(config);

        ai().recordInteraction(sampleInteraction().setTools(Collections.singletonList(new AiToolCall("search").setArguments(JSONObject.NULL))));

        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED), keys(aiEvents()));
    }

    /**
     * The events of one call are stored with one write, however many there are. In backend mode they wait in memory, so
     * no file is written.
     */
    @Test
    public void theEventsOfOneCall_areStoredWithOneWrite() {
        List<AiToolCall> tools = Arrays.asList(new AiToolCall("search").setArguments(map("a", 1, "b", 2)), new AiToolCall("fetch").setArguments(map("c", 3)));
        for (boolean backend : new boolean[] { false, true }) {
            Countly.instance().halt();
            Config config = backend ? backendConfig() : config();
            config.ai.setObservabilityLevel(2);
            config.setLogListener((message, level) -> logLines.add(message));
            init(config);
            String device = backend ? "user-1" : null;
            List<Runnable> calls = Arrays.asList(
                () -> ai().recordInteraction(sampleInteraction().setTools(tools).setDeviceId(device)),
                () -> ai().recordToolCalls(new AiToolRun("run-1", tools).setDeviceId(device)),
                () -> ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP).setDeviceId(device)));
            int[] recorded = { 6, 11, 12 };

            for (int i = 0; i < calls.size(); i++) {
                logLines.clear();
                calls.get(i).run();
                Assert.assertEquals(backend ? 0 : 1, linesContaining("Writing EQ to json file"));
                Assert.assertEquals(recorded[i], backend ? AiTestAccess.backendEventKeys().get(device).size() : aiEvents().size());
            }
        }
    }

    /**
     * Two counts can each be a number while their sum or their cost is none. The event is recorded with the counts,
     * without that sum and without a price, in client and in backend mode.
     */
    @Test
    public void aSumOrACostThatNoNumberCanHold_isLeftOut() {
        for (boolean backend : new boolean[] { false, true }) {
            Countly.instance().halt();
            init(backend ? backendConfig() : config());

            ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setInput(1.7e308).setOutput(1.7e308)).setDeviceId(backend ? "user-1" : null));

            JSONArray events = new JSONArray(backend ? AiTestAccess.sendBackendEventsAndReadRequest().get("events") : sentEvents());
            Assert.assertEquals(1, events.length());
            JSONObject row = events.getJSONObject(0).getJSONObject("segmentation");
            Assert.assertEquals(1.7e308, row.getDouble("usage_input"), 0);
            Assert.assertEquals(1.7e308, row.getDouble("usage_output"), 0);
            Assert.assertFalse(row.has("usage_total"));
            Assert.assertEquals("unpriced_model", row.get("cost_priced"));
            Assert.assertEquals(Collections.emptyMap(), costs(row.toMap()));
        }
    }

    /**
     * An end time that names no date, one in nanoseconds for example, is replaced by the current time with a warning,
     * in client and in backend mode.
     */
    @Test
    public void anEndTimeThatIsNoDate_isReplacedByTheCurrentTime() {
        for (boolean backend : new boolean[] { false, true }) {
            for (long endedAt : new long[] { 1_767_225_600_000_000_000L, Long.MAX_VALUE, 253_402_300_800_000L }) {
                Countly.instance().halt();
                logLines.clear();
                Config config = backend ? backendConfig() : config();
                config.setLogListener((message, level) -> logLines.add(message));
                init(config);
                long earliest = System.currentTimeMillis();

                ai().recordInteraction(sampleInteraction().setEndedAt(endedAt).setDeviceId(backend ? "user-1" : null));

                Assert.assertEquals(1, linesContaining("ended_at is not a valid millisecond timestamp, the current time is used"));
                JSONArray events = new JSONArray(backend ? AiTestAccess.sendBackendEventsAndReadRequest().get("events") : sentEvents());
                long time = events.getJSONObject(0).getLong("timestamp");
                Assert.assertTrue(endedAt + " became " + time, time >= earliest && time <= System.currentTimeMillis() + 1000);
            }
        }
    }

    /**
     * Every event of one call gets the same time, and a given end time wins.
     */
    @Test
    public void everyEventOfOneCall_getsTheSameTime_andEndedAtWins() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        init(config);
        long ended = System.currentTimeMillis() - 3_600_000;

        ai().recordInteraction(sampleInteraction().setEndedAt(ended));
        ai().recordInteraction(sampleInteraction());

        List<AiTestAccess.Event> events = aiEvents();
        int[] moment = AiTestAccess.hourAndDow(ended);
        for (AiTestAccess.Event event : events.subList(0, 3)) {
            Assert.assertEquals(ended, event.timestamp);
            Assert.assertEquals(moment[0], event.hour);
            Assert.assertEquals(moment[1], event.dow);
        }
        Set<Long> second = new HashSet<>();
        for (AiTestAccess.Event event : events.subList(3, 6)) {
            second.add(event.timestamp);
        }
        Assert.assertEquals(1, second.size());
        Assert.assertTrue(second.iterator().next() > ended + 3_000_000);
    }

    /**
     * The run ID provider names runs that have no run ID, a failing provider or callback never reaches the app, and the
     * prompt callback gets the IDs of each recorded generation.
     */
    @Test
    public void theRunIdProvider_andThePromptCallback() {
        Iterator<Object> answers = Arrays.<Object>asList("turn-7", null, new IllegalStateException("app bug")).iterator();
        List<AiPromptInfo> seen = new ArrayList<>();
        Config config = config();
        config.ai.setRunIdProvider(() -> {
            Object answer = answers.next();
            if (answer instanceof RuntimeException) {
                throw (RuntimeException) answer;
            }
            return (String) answer;
        }).ai.setPromptCallback(info -> {
            seen.add(info);
            throw new IllegalStateException("app bug");
        });
        init(config);

        List<AiPromptInfo> infos = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            infos.add(ai().recordInteraction(sampleInteraction()));
        }
        infos.add(ai().recordInteraction(sampleInteraction().setRunId("given-run")));

        Assert.assertEquals("turn-7", infos.get(0).getRunId());
        Assert.assertNotNull(UUID.fromString(infos.get(1).getRunId()));
        Assert.assertNotNull(UUID.fromString(infos.get(2).getRunId()));
        Assert.assertEquals("given-run", infos.get(3).getRunId());
        Assert.assertEquals(infos, seen);
        List<Object> runIds = values(byKey(aiEvents(), INTERACTION), "run_id");
        for (int i = 0; i < infos.size(); i++) {
            Assert.assertEquals(infos.get(i).getRunId(), runIds.get(i));
        }
    }

    /**
     * The run ID provider is code of the app and runs inside the call: when it takes the consent away, the call is not
     * recorded, also when it gives it again. The call of an adapter starts after the provider, so what that changes does
     * not matter there.
     */
    @Test
    public void aRunIdProviderThatRemovesTheConsent_endsTheCallThatAsksIt() {
        AtomicInteger asked = new AtomicInteger();
        Config config = config().setRequiresConsent(true);
        config.ai.setRunIdProvider(() -> {
            if (asked.incrementAndGet() < 3) {
                Countly.onConsentRemoval(Config.Feature.Events);
                Countly.onConsent(Config.Feature.Events);
            }
            return "turn-1";
        });
        init(config);
        Countly.onConsent(Config.Feature.Events);

        Assert.assertNull(ai().recordInteraction(new AiInteraction().setModel("removed")));
        Assert.assertNotNull(AiAdapterCalls.start("openai", "9.9.9", null, null).recordInteraction(new AiInteraction().setModel("adapter")));
        Assert.assertNotNull(ai().recordInteraction(new AiInteraction().setModel("direct")));

        Assert.assertEquals(3, asked.get());
        Assert.assertEquals(Arrays.asList("adapter", "direct"), values(byKey(aiEvents(), INTERACTION), "model"));
    }

    /**
     * A call that is being recorded when the run ID provider changes the user is not recorded for the next one.
     */
    @Test
    public void aRunIdProviderThatChangesTheUser_endsTheCallThatAsksIt() {
        Config config = config().setCustomDeviceId("user-1");
        config.ai.setRunIdProvider(() -> {
            Countly.instance().deviceId().changeWithoutMerge("user-2");
            return "turn-1";
        });
        init(config);

        Assert.assertNull(ai().recordInteraction(new AiInteraction().setModel("first")));
        Assert.assertNotNull(ai().recordInteraction(new AiInteraction().setModel("second")));

        Assert.assertEquals(Collections.singletonList("second"), values(byKey(aiEvents(), INTERACTION), "model"));
    }

    /**
     * A rating names what it rates, a run or one generation, and its kind.
     */
    @Test
    public void feedback_namesWhatItRates_andItsKind() {
        Config config = config();
        config.ai.setEnvironment("staging").ai.setTags("team,support", "beta");
        init(config);

        ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_DOWN).setCategory("irrelevant_answer").setComment("Wrong order").setModel("gpt-4o")
            .setProvider("openai.chat").setThreadId("th-1").setAgentName("support-agent"));
        ai().recordFeedback(new AiFeedback("gen-2", "answer_relevancy").setRunId("run-1").setScore(0.8));
        ai().recordFeedback(new AiFeedback("run-1", "flagged").setCategory("harmful"));
        ai().recordFeedback(new AiFeedback("run-1", "flagged"));

        List<Map<String, Object>> rows = byKey(aiEvents(), FEEDBACK);
        Assert.assertEquals(Arrays.asList("run-1", "gen-2", "run-1", "run-1"), values(rows, "prompt_id"));
        Assert.assertEquals(Arrays.asList("run-1", "run-1", "run-1", "run-1"), values(rows, "run_id"));
        Assert.assertEquals(Arrays.asList("run", INTERACTION, "run", "run"), values(rows, "parent_event_key"));
        Assert.assertEquals(Arrays.asList("binary", "score", "category", "other"), values(rows, "rating_kind"));
        Map<String, Object> first = new LinkedHashMap<>(rows.get(0));
        first.remove("event_id");
        Map<String, Object> envelope = new LinkedHashMap<>();
        for (String key : ENVELOPE) {
            if (first.containsKey(key)) {
                envelope.put(key, first.get(key));
            }
        }
        assertFields(fields("run_id", "run-1", "schema_version", 2, "sdk_version", VERSION, "sdk_core_version", VERSION, "sdk_adapter", "manual",
            "environment", "staging", "source", "api", "thread_id", "th-1", "tags", "team\uff0csupport,beta"), envelope);
        assertFields(fields("prompt_id", "run-1", "parent_event_key", "run", "rating", "thumbs_down", "rating_kind", "binary", "category", "irrelevant_answer",
            "comment", "Wrong order", "model", "gpt-4o", "provider", "openai", "agent_name", "support-agent"), withoutEnvelope(rows.get(0)));
        assertNumber("score", 0.8, rows.get(1).get("score"));
    }

    /**
     * The tool calls of a run without a model call point at the run; level 0 records none.
     */
    @Test
    public void toolCallsOfARunWithoutAModelCall_pointAtTheRun() {
        init(config());
        ai().recordToolCalls(new AiToolRun("run-9", Collections.singletonList(new AiToolCall("fetch"))));
        Assert.assertEquals(Collections.emptyList(), aiEvents());

        Countly.instance().halt();
        Config config = config();
        config.ai.setObservabilityLevel(1);
        init(config);
        ai().recordToolCalls(new AiToolRun("run-9", Collections.singletonList(new AiToolCall("fetch").setStatus(AiToolStatus.ERROR).setError("timeout").setLatencyMs(30)))
            .setAgentName("router").setWorkflowName("wf").setTraceId("tr"));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(Collections.singletonList(TOOL_USED), keys(events));
        Map<String, Object> row = events.get(0).segmentation;
        Assert.assertEquals("run-9", row.get("run_id"));
        assertFields(fields("prompt_id", "run-9", "parent_event_key", "run", "tool_name", "fetch", "type", "function_call", "status", "error", "latency", 30,
            "agent_name", "router", "workflow_name", "wf", "trace_id", "tr"), withoutEnvelope(row));
    }

    /**
     * In backend mode each AI event goes under the device ID of its call, then the provider's, then one random ID of
     * the process, which is warned about once.
     */
    @Test
    public void backendMode_recordsEachAiEvent_forTheUserItBelongsTo() {
        AtomicReference<String> current = new AtomicReference<>(null);
        Config config = backendConfig();
        config.setLogListener((message, level) -> logLines.add(message));
        config.ai.setDeviceIdProvider(current::get);
        initBackend(config);

        Assert.assertNotNull(ai().recordInteraction(sampleInteraction().setDeviceId("user-1")));
        current.set("user-2");
        ai().recordInteraction(sampleInteraction());
        current.set(null);
        ai().recordFeedback(new AiFeedback("run-x", AiRating.THUMBS_UP));
        ai().recordInteraction(sampleInteraction());

        Map<String, List<String>> found = backendEvents();
        Assert.assertEquals(Collections.singletonList(INTERACTION), found.remove("user-1"));
        Assert.assertEquals(Collections.singletonList(INTERACTION), found.remove("user-2"));
        Assert.assertEquals(Collections.singleton(ModuleAi.PROCESS_DEVICE_ID), found.keySet());
        Assert.assertNotNull(UUID.fromString(ModuleAi.PROCESS_DEVICE_ID));
        Assert.assertEquals(Arrays.asList(FEEDBACK, INTERACTION), found.get(ModuleAi.PROCESS_DEVICE_ID));
        Assert.assertEquals(1, linesContaining("go under a random ID of this process"));
    }

    /**
     * Backend mode does not check consent, for AI events as for plain ones: the app knows what each of its users
     * agreed to.
     */
    @Test
    public void backendMode_leavesTheConsentOfItsUsersToTheApp() {
        initBackend(backendConfig().setRequiresConsent(true));

        Countly.instance().backendM().recordEvent("user-1", "purchase", 1, null, null, null, null);
        Assert.assertNotNull(ai().recordInteraction(sampleInteraction().setDeviceId("user-1")));

        Assert.assertEquals(Collections.singletonMap("user-1", Arrays.asList("purchase", INTERACTION)), backendEvents());
    }

    /**
     * In backend mode a failing provider falls back to the configured device ID, without a warning.
     */
    @Test
    public void backendMode_fallsBackToTheConfiguredDeviceId_withoutAWarning() {
        Config config = backendConfig();
        config.setLogListener((message, level) -> logLines.add(message));
        config.setCustomDeviceId("cfg-user");
        config.ai.setDeviceIdProvider(() -> {
            throw new IllegalStateException("no request");
        });
        initBackend(config);

        ai().recordInteraction(sampleInteraction());

        Assert.assertEquals(Collections.singletonMap("cfg-user", Collections.singletonList(INTERACTION)), backendEvents());
        Assert.assertEquals(0, linesContaining("go under a random ID of this process"));
        Assert.assertEquals(1, linesContaining("the device ID provider threw"));
    }

    /**
     * In backend mode an AI event is sent under its device ID, with its segmentation and the request parameters of
     * backend mode.
     */
    @Test
    public void backendMode_sendsTheEventUnderItsDeviceId() {
        initBackend(backendConfig());

        ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP).setDeviceId("user-7"));
        Map<String, String> request = AiTestAccess.sendBackendEventsAndReadRequest();

        Assert.assertEquals("user-7", request.get("device_id"));
        Assert.assertEquals("0", request.get("t"));
        JSONArray events = new JSONArray(request.get("events"));
        Assert.assertEquals(1, events.length());
        JSONObject event = events.getJSONObject(0);
        Assert.assertEquals(FEEDBACK, event.getString("key"));
        Assert.assertEquals(1, event.getInt("count"));
        Assert.assertFalse(event.has("sum"));
        Assert.assertEquals("binary", event.getJSONObject("segmentation").getString("rating_kind"));
    }

    /**
     * In backend mode nothing is recorded while the tracking switch is off. Backend mode applies no server settings,
     * so the test turns the switch off in the settings the SDK reads.
     */
    @Test
    public void backendMode_recordsNothing_whileTrackingIsOff() {
        Config config = backendConfig();
        config.setLogListener((message, level) -> logLines.add(message));
        initBackend(config);
        AiTestAccess.turnTrackingOff();

        Assert.assertNull(ai().recordInteraction(sampleInteraction().setDeviceId("user-1")));

        Assert.assertEquals(Collections.emptyMap(), backendEvents());
        Assert.assertEquals(1, linesContaining("tracking is turned off by the server"));
    }

    /**
     * In client mode nothing is recorded while the server turns tracking off.
     */
    @Test
    public void clientMode_recordsNothing_whileTheServerTurnsTrackingOff() {
        Config config = config();
        config.setSdkBehaviorSettings(AiTestAccess.trackingOff());
        init(config);

        Assert.assertNull(ai().recordInteraction(sampleInteraction()));

        Assert.assertEquals(Collections.emptyList(), aiEvents());
        Assert.assertEquals(1, logCode("w505"));
    }

    /**
     * Outside backend mode a given device ID is ignored with a warning; the events go out under the SDK's device ID,
     * with the provider metadata as one JSON object.
     */
    @Test
    public void aDeviceIdOutsideBackendMode_isIgnoredWithAWarning() {
        init(config());

        ai().recordInteraction(sampleInteraction().setDeviceId("someone-else").setProviderMetadata(Collections.singletonMap("tier", "default")));
        AiTestAccess.sendEvents();

        Map<String, String> request = AiTestAccess.storedRequests()[0];
        Assert.assertEquals(AiTestAccess.DEVICE_ID, request.get("device_id"));
        JSONObject event = new JSONArray(request.get("events")).getJSONObject(0);
        Assert.assertEquals(INTERACTION, event.getString("key"));
        Assert.assertEquals("default", event.getJSONObject("segmentation").getJSONObject("provider_metadata").getString("tier"));
        Assert.assertEquals(1, logCode("w700"));
    }

    /**
     * Calls without what they need are ignored, each with a warning.
     */
    @Test
    public void invalidCalls_areIgnored_withAWarning() {
        init(config());

        Assert.assertNull(ai().recordInteraction(null));
        ai().recordFeedback(new AiFeedback("", AiRating.THUMBS_UP));
        ai().recordFeedback(new AiFeedback("run-1", (AiRating) null));
        ai().recordToolCalls(new AiToolRun("", Collections.singletonList(new AiToolCall("x"))));
        ai().recordToolCalls(new AiToolRun("run-1", Collections.emptyList()));
        ai().recordToolCalls(null);
        ai().recordFeedback(null);

        Assert.assertEquals(Collections.emptyList(), aiEvents());
        Assert.assertEquals(7, logCode("w700"));
    }

    /**
     * Values that are not valid are left out, each with a warning, and the rest is recorded.
     */
    @Test
    public void invalidValues_areLeftOut_andTheRestIsRecorded() {
        init(config());

        ai().recordInteraction(new AiInteraction().setUsage(new AiUsage().setInput(-1).setOutput(Double.NaN)).setLatencyMs(-3)
            .setTools(Arrays.asList(new AiToolCall("ok"), null, new AiToolCall(" "))).setGenerationIndex(-1).setApiHostType("cloud").setEndedAt(-5L)
            .setRequestConfig(new AiRequestConfig().setTemperature(Double.POSITIVE_INFINITY)));
        ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP).setScore(Double.NaN));

        List<AiTestAccess.Event> events = aiEvents();
        Map<String, Object> segmentation = byKey(events, INTERACTION).get(0);
        assertFields(fields("prompt_id", segmentation.get("event_id"), "parent_event_key", INTERACTION, "generation_index", 0, "model", "unknown",
            "provider", "unknown", "api_host_type", "unknown", "status", "unknown", "finish_reason", "not_reported", "usage_state", "not_reported",
            "cost_priced", "no_usage", "tools_requested", "ok", "tool_request_count", 1), withoutEnvelope(segmentation));
        Map<String, Object> rating = byKey(events, FEEDBACK).get(0);
        Assert.assertEquals("binary", rating.get("rating_kind"));
        Assert.assertFalse(rating.containsKey("score"));
        Assert.assertEquals(2, logCode("w700"));
        Assert.assertEquals(7, logCode("w750"));
    }

    /**
     * Argument values JSON cannot hold are left out, and a tool type left empty is a function call, with a warning.
     */
    @Test
    public void argumentValuesJsonCannotHold_areLeftOut() {
        Config config = config();
        config.ai.setObservabilityLevel(2);
        init(config);
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("bad", new Object());
        arguments.put("good", 1);

        ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTools(Collections.singletonList(new AiToolCall("t").setType(null).setArguments(arguments))));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals("function_call", byKey(events, TOOL_USED).get(0).get("type"));
        List<Map<String, Object>> params = byKey(events, PARAM);
        Assert.assertEquals(1, params.size());
        Assert.assertEquals("good", params.get(0).get("param_name"));
        Assert.assertEquals("1", params.get(0).get("param_value"));
        Assert.assertEquals(1, logCode("w700"));
    }

    /**
     * Options that are not valid keep their defaults and are logged at init; a change of the configuration after init
     * does not reach the running SDK.
     */
    @Test
    public void invalidAiOptions_keepTheirDefaults_andWarnAtInit() {
        Config config = config();
        config.setLogListener((message, level) -> logLines.add(message));
        config.ai.setObservabilityLevel(3).ai.setTextPreviewLength(0).ai.setParamValueLength(9000).ai.setEnvironment("").ai.setSource(" ")
            .ai.setTags("ok", "", null).ai.setModelPrice("", new AiModelPrice().setInputPerMillion(1)).ai.setModelPrice("m", new AiModelPrice())
            .ai.setModelPrice("m", new AiModelPrice().setInputPerMillion(-1)).ai.setRunIdProvider(null).ai.setPromptCallback(null).ai.setDeviceIdProvider(null);
        init(config);
        config.ai.setObservabilityLevel(2);

        ai().recordInteraction(sampleInteraction().setTextInput("prompt").setTools(Collections.singletonList(new AiToolCall("t").setArguments(map("a", 1)))));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(Collections.singletonList(INTERACTION), keys(events));
        Map<String, Object> envelope = events.get(0).segmentation;
        Assert.assertEquals("production", envelope.get("environment"));
        Assert.assertEquals("api", envelope.get("source"));
        Assert.assertEquals("ok", envelope.get("tags"));
        int warnings = 0;
        for (String line : logLines) {
            if (line.startsWith("[ConfigAi] ")) {
                warnings++;
            }
        }
        Assert.assertEquals(12, warnings);
    }

    /**
     * The longest preview and argument value is 8192 characters.
     */
    @Test
    public void textCaps_areAtMost8192() {
        Config config = config();
        config.ai.setObservabilityLevel(2).ai.setParamValueLength(9000).ai.setTextPreviewLength(8192);
        init(config);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 9000; i++) {
            text.append('z');
        }

        ai().recordInteraction(sampleInteraction().setTextOutput(text.toString()).setTools(Collections.singletonList(new AiToolCall("t").setArguments(text.toString()))));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertEquals(8192, ((String) byKey(events, INTERACTION).get(0).get("text_output_preview")).length());
        Map<String, Object> param = byKey(events, PARAM).get(0);
        Assert.assertEquals(8192, ((String) param.get("param_value")).length());
        assertNumber("param_value_length", 9000, param.get("param_value_length"));
    }

    /**
     * Before init the interface ignores calls and returns nothing.
     */
    @Test
    public void beforeInit_callsAreIgnored() {
        Countly.instance().halt();

        ModuleAi.Ai ai = Countly.instance().ai();

        Assert.assertSame(SDKCore.dormantAi, ai);
        Assert.assertNull(ai.recordInteraction(sampleInteraction()));
        ai.recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP));
        ai.recordToolCalls(new AiToolRun("run-1", Collections.singletonList(new AiToolCall("t"))));
        Assert.assertNull(AiAdapterCalls.start("openai", "1.0.0", null, null));
    }

    /**
     * An interface taken before init records once the SDK runs.
     */
    @Test
    public void anInterfaceTakenBeforeInit_recordsOnceTheSdkRuns() {
        Countly.instance().halt();
        ModuleAi.Ai early = Countly.instance().ai();
        init(config());

        Assert.assertNotNull(early.recordInteraction(sampleInteraction()));

        Assert.assertEquals(Collections.singletonList(INTERACTION), keys(aiEvents()));
    }

    /**
     * A call that starts while the SDK still starts its modules, as on another thread, meets no half started module: it is
     * not recorded, like every call before the SDK runs.
     */
    @Test
    public void aCallThatStartsWhileTheSdkStarts_isNotRecorded() {
        Countly.instance().halt();
        List<Object> results = new ArrayList<>();
        Config config = config();
        config.setLogListener((message, level) -> {
            if (message.contains("[ModuleEvents] init")) {
                try {
                    results.add(AiAdapterCalls.start("openai", "1.0.0", null, null));
                    results.add(Countly.instance().ai().recordInteraction(sampleInteraction()));
                } catch (RuntimeException e) {
                    results.add(e);
                }
            }
        });

        init(config);

        Assert.assertEquals(Arrays.asList(null, null), results);
        Assert.assertNotNull(AiAdapterCalls.start("openai", "1.0.0", null, null));
        Assert.assertTrue(aiEvents().isEmpty());
    }

    /**
     * An adapter's calls carry its name and version; the core's version stays in sdk_core_version.
     */
    @Test
    public void adapterCalls_carryTheAdapterNameAndVersion() {
        Config config = config();
        config.ai.setObservabilityLevel(1);
        init(config);

        AiPromptInfo info = AiAdapterCalls.start("openai", "9.9.9", null, null).recordInteraction(sampleInteraction());
        AiAdapterCalls.start("langchain4j", "8.8.8", null, null).recordToolCalls(new AiToolRun("run-1", Collections.singletonList(new AiToolCall("t"))));

        List<AiTestAccess.Event> events = aiEvents();
        Assert.assertNotNull(info);
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, TOOL_USED), keys(events));
        for (int i = 0; i < 2; i++) {
            Assert.assertEquals("openai", events.get(i).segmentation.get("sdk_adapter"));
            Assert.assertEquals("9.9.9", events.get(i).segmentation.get("sdk_version"));
            Assert.assertEquals(VERSION, events.get(i).segmentation.get("sdk_core_version"));
        }
        Assert.assertEquals("langchain4j", events.get(2).segmentation.get("sdk_adapter"));
        Assert.assertEquals("8.8.8", events.get(2).segmentation.get("sdk_version"));
        Assert.assertEquals("{\"b\":1,\"a\":[1,2]}", AiValues.paramText(AiAdapterCalls.jsonArguments("{\"b\": 1, \"a\": [1, 2]}")));
        Assert.assertEquals("[1, 2]", AiAdapterCalls.jsonArguments("[1, 2]"));
        Assert.assertEquals("not json", AiAdapterCalls.jsonArguments("not json"));
        String deep = repeat("{\"a\":", 5000) + "1" + repeat("}", 5000);
        Assert.assertSame(deep, AiAdapterCalls.jsonArguments(deep));
        String digits = "{\"a\":" + repeat("7", 300) + "}";
        Assert.assertSame(digits, AiAdapterCalls.jsonArguments(digits));
    }

    /**
     * The configuration of an AI test: events enabled, a queue that holds every event of a test.
     *
     * @return the configuration
     */
    private static Config config() {
        return AiTestAccess.eventsConfig(1000);
    }

    /**
     * The configuration of a backend mode test.
     *
     * @return the configuration
     */
    private static Config backendConfig() {
        return new Config(AiTestAccess.SERVER_URL, AiTestAccess.SERVER_APP_KEY, AiTestAccess.storage()).enableBackendMode().disableHealthCheck()
            .disableSdkBehaviorSettingsUpdates().enableFeatures(Config.Feature.Events).setEventQueueSizeToSend(1000);
    }

    /**
     * Starts the SDK.
     *
     * @param config the configuration
     */
    private static void init(Config config) {
        Countly.instance().init(config);
    }

    /**
     * Starts the SDK in backend mode.
     *
     * @param config the configuration
     */
    private static void initBackend(Config config) {
        init(config);
        AiTestAccess.clearBackendRequests();
    }

    /**
     * The AI interface of the running SDK.
     *
     * @return the interface
     */
    private static ModuleAi.Ai ai() {
        return Countly.instance().ai();
    }

    /**
     * How often a log code was recorded since the SDK started.
     *
     * @param code the log code
     * @return the count
     */
    private static int logCode(String code) {
        return AiTestAccess.logCode(code);
    }

    /**
     * How many log lines contain a text.
     *
     * @param text the text
     * @return the count
     */
    private int linesContaining(String text) {
        int count = 0;
        for (String line : logLines) {
            if (line.contains(text)) {
                count++;
            }
        }
        return count;
    }

    /**
     * The AI events in the stored event queue, in order.
     *
     * @return the events
     */
    private static List<AiTestAccess.Event> aiEvents() {
        List<AiTestAccess.Event> events = new ArrayList<>();
        for (AiTestAccess.Event event : AiTestAccess.storedEvents()) {
            if (AI_KEYS.contains(event.key)) {
                events.add(event);
            }
        }
        return events;
    }

    /**
     * Moves the queued events into a request.
     *
     * @return the "events" parameter of the first stored request that has one
     */
    private static String sentEvents() {
        AiTestAccess.sendEvents();
        for (Map<String, String> request : AiTestAccess.storedRequests()) {
            if (request.containsKey("events")) {
                return request.get("events");
            }
        }
        throw new AssertionError("no request with events");
    }

    /**
     * Asserts the provider metadata of the one call that was recorded, as it is sent.
     *
     * @param expected the JSON object
     */
    private static void assertMetadata(String expected) {
        JSONArray events = new JSONArray(sentEvents());
        Assert.assertEquals(1, events.length());
        Assert.assertEquals(new JSONObject(expected).toMap(), events.getJSONObject(0).getJSONObject("segmentation").getJSONObject("provider_metadata").toMap());
    }

    /**
     * How many events each stored request has, for the requests with events.
     *
     * @return the counts, in the order of the requests
     */
    private static List<Integer> eventsPerRequest() {
        List<Integer> counts = new ArrayList<>();
        for (Map<String, String> request : AiTestAccess.storedRequests()) {
            if (request.containsKey("events")) {
                counts.add(new JSONArray(request.get("events")).length());
            }
        }
        return counts;
    }

    /**
     * The keys of events in their order, by device ID, from the queues of backend mode.
     *
     * @return the keys by device ID
     */
    private static Map<String, List<String>> backendEvents() {
        return AiTestAccess.backendEventKeys();
    }

    /**
     * The keys of events in their order.
     *
     * @param events the events
     * @return the keys
     */
    private static List<String> keys(List<AiTestAccess.Event> events) {
        List<String> keys = new ArrayList<>();
        for (AiTestAccess.Event event : events) {
            keys.add(event.key);
        }
        return keys;
    }

    /**
     * The segmentation of the events with a key, in order.
     *
     * @param events the events
     * @param key the key
     * @return the segmentation of each
     */
    private static List<Map<String, Object>> byKey(List<AiTestAccess.Event> events, String key) {
        List<Map<String, Object>> found = new ArrayList<>();
        for (AiTestAccess.Event event : events) {
            if (key.equals(event.key)) {
                found.add(event.segmentation);
            }
        }
        return found;
    }

    /**
     * One field of each segmentation.
     *
     * @param rows the segmentation of each event
     * @param name the field
     * @return the values
     */
    private static List<Object> values(List<Map<String, Object>> rows, String name) {
        List<Object> found = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            found.add(row.get(name));
        }
        return found;
    }

    /**
     * A segmentation without the fields every AI event carries.
     *
     * @param segmentation the segmentation
     * @return the other fields
     */
    private static Map<String, Object> withoutEnvelope(Map<String, Object> segmentation) {
        Map<String, Object> rest = new LinkedHashMap<>(segmentation);
        rest.keySet().removeAll(ENVELOPE);
        return rest;
    }

    /**
     * Lists inside lists.
     *
     * @param levels how many
     * @return the outer list
     */
    private static Object nested(int levels) {
        List<Object> value = Collections.emptyList();
        for (int i = 1; i < levels; i++) {
            value = Collections.singletonList(value);
        }
        return value;
    }

    /**
     * A text repeated.
     *
     * @param text the text
     * @param times how often
     * @return the repeated text
     */
    private static String repeat(String text, int times) {
        StringBuilder out = new StringBuilder(text.length() * times);
        for (int i = 0; i < times; i++) {
            out.append(text);
        }
        return out.toString();
    }

    /**
     * The token counts of an interaction and their marker.
     *
     * @param segmentation the segmentation
     * @return the usage fields
     */
    private static Map<String, Object> usage(Map<String, Object> segmentation) {
        Map<String, Object> found = new LinkedHashMap<>();
        for (Map.Entry<String, Object> field : segmentation.entrySet()) {
            if (field.getKey().startsWith("usage_")) {
                found.put(field.getKey(), field.getValue());
            }
        }
        return found;
    }

    /**
     * The cost parts of an interaction.
     *
     * @param segmentation the segmentation
     * @return the cost fields without the marker
     */
    private static Map<String, Object> costs(Map<String, Object> segmentation) {
        Map<String, Object> found = new LinkedHashMap<>();
        for (Map.Entry<String, Object> field : segmentation.entrySet()) {
            if (field.getKey().startsWith("cost_") && !"cost_priced".equals(field.getKey())) {
                found.put(field.getKey(), field.getValue());
            }
        }
        return found;
    }

    /**
     * A map of names and values, in their order.
     *
     * @param entries names and values, in pairs
     * @return the map
     */
    private static Map<String, Object> fields(Object... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            map.put((String) entries[i], entries[i + 1]);
        }
        return map;
    }

    /**
     * A map of names and values, in their order.
     *
     * @param entries names and values, in pairs
     * @return the map
     */
    private static Map<String, Object> map(Object... entries) {
        return fields(entries);
    }

    /**
     * The sample model call of the other SDKs' tests.
     *
     * @return the call
     */
    private static AiInteraction sampleInteraction() {
        return new AiInteraction().setModel("gpt-4o-mini-2024-07-18").setProvider("openai").setApiBaseUrl("https://api.openai.com/v1")
            .setStatus(AiStatus.SUCCESS).setFinishReason("tool_calls").setUsage(new AiUsage().setInput(1200).setOutput(310).setCacheRead(1024))
            .setLatencyMs(1840).setTimeToFirstTokenMs(420).setThreadId("support-chat-91c2")
            .setTools(Collections.singletonList(new AiToolCall("search_orders").setCallId("call_7Qx2").setArguments(map("customer_id", "C-1042"))));
    }

    /**
     * Asserts the exact set of fields and each value: numbers by value, costs within 1e-12, nested objects field by
     * field.
     *
     * @param expected the expected fields
     * @param actual the fields
     */
    @SuppressWarnings("unchecked")
    private static void assertFields(Map<String, Object> expected, Map<String, Object> actual) {
        Assert.assertEquals(new TreeSet<>(expected.keySet()), new TreeSet<>(actual.keySet()));
        for (Map.Entry<String, Object> field : expected.entrySet()) {
            Object value = actual.get(field.getKey());
            if (field.getValue() instanceof Number) {
                assertNumber(field.getKey(), (Number) field.getValue(), value);
            } else if (field.getValue() instanceof Map) {
                Assert.assertTrue(field.getKey() + " is a JSON object", value instanceof JSONObject);
                assertFields((Map<String, Object>) field.getValue(), ((JSONObject) value).toMap());
            } else {
                Assert.assertEquals(field.getKey(), field.getValue(), value);
            }
        }
    }

    /**
     * Asserts a number by its value; costs within 1e-12.
     *
     * @param name the field
     * @param expected the expected number
     * @param actual the value
     */
    private static void assertNumber(String name, Number expected, Object actual) {
        Assert.assertTrue(name + " is a number: " + actual, actual instanceof Number);
        if (name.startsWith("cost_")) {
            Assert.assertEquals(name, expected.doubleValue(), ((Number) actual).doubleValue(), 1e-12);
        } else {
            Assert.assertEquals(name + ": " + actual, 0, new BigDecimal(expected.toString()).compareTo(new BigDecimal(actual.toString())));
        }
    }
}
