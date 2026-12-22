package ly.count.sdk.java.internal.ai;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * The value rules of AI observability, with the same cases as the other Countly SDKs.
 */
@RunWith(JUnit4.class)
public class AiValuesTests {

    /**
     * Finish reasons map to the shared table ignoring case and hyphens; an unknown one is "other" and kept raw.
     */
    @Test
    public void finishReasons_mapToTheTable_ignoringCaseAndHyphens() {
        String[][] cases = {
            { "stop", "stop", null }, { "end_turn", "stop", null }, { "stop_sequence", "stop", null }, { "COMPLETE", "stop", null },
            { "STOP", "stop", null }, { "length", "length", null }, { "MAX_TOKENS", "length", null }, { "tool_calls", "tool_calls", null },
            { "tool-calls", "tool_calls", null }, { "tool_use", "tool_calls", null }, { "function_call", "tool_calls", null },
            { "TOOL_CALL", "tool_calls", null }, { "content-filter", "content_filter", null }, { "SAFETY", "content_filter", null },
            { "RECITATION", "content_filter", null }, { "BLOCKLIST", "content_filter", null }, { "PROHIBITED_CONTENT", "content_filter", null },
            { "SPII", "content_filter", null }, { "ERROR", "error", null }, { "MALFORMED_FUNCTION_CALL", "error", null },
            { "FINISH_REASON_UNSPECIFIED", "other", "FINISH_REASON_UNSPECIFIED" }, { "pause_turn", "other", "pause_turn" },
            { null, "not_reported", null }, { "", "not_reported", null },
        };
        for (String[] c : cases) {
            Assert.assertArrayEquals(c[0], new String[] { c[1], c[2] }, AiValues.normalizeFinishReason(c[0]));
        }
    }

    /**
     * Provider IDs are cut to their lower case root.
     */
    @Test
    public void providerIds_areReducedToTheirLowerCaseRoot() {
        Assert.assertEquals("openai", AiValues.normalizeProvider("openai.responses"));
        Assert.assertEquals("openai", AiValues.normalizeProvider("OpenAI/chat"));
        Assert.assertEquals("anthropic", AiValues.normalizeProvider(" anthropic "));
        Assert.assertEquals("google", AiValues.normalizeProvider("google.generative-ai"));
        Assert.assertNull(AiValues.normalizeProvider(""));
        Assert.assertNull(AiValues.normalizeProvider(null));
    }

    /**
     * The vendor is read from the start of the model name, after a path or vendor prefix.
     */
    @Test
    public void theVendor_isReadFromTheModelName() {
        String[][] cases = {
            { "gpt-4o-mini", "openai" }, { "o3-mini", "openai" }, { "openai/gpt-4.1", "openai" }, { "text-embedding-3-small", "openai" },
            { "claude-sonnet-4-5", "anthropic" }, { "us.anthropic.claude-3-5-sonnet-20240620-v1:0", "anthropic" },
            { "models/gemini-2.5-flash", "google" }, { "gemini/gemini-2.5-flash", "google" }, { "command-r-plus", "cohere" }, { "mistral-large-latest", "mistral" },
            { "Meta-Llama-3.1-8B-Instruct", "meta" }, { "deepseek-chat", "deepseek" }, { "grok-3", "xai" }, { "qwen2.5-72b", "alibaba" },
            { "my-fine-tune", null }, { null, null },
        };
        for (String[] c : cases) {
            Assert.assertEquals(c[0], c[1], AiValues.providerFromModel(c[0]));
        }
    }

    /**
     * A Bedrock name is read without its region or its ARN: these regions have the vendor's own prices.
     */
    @Test
    public void aBedrockName_isReadWithoutItsRegionOrArn() {
        String[] prefixes = {
            "us.", "eu.", "apac.", "global.",
            "arn:aws:bedrock:us-east-1:123456789012:inference-profile/us.",
            "bedrock/arn:aws:bedrock:eu-west-1:123456789012:inference-profile/eu.",
            "arn:aws:bedrock:us-east-1::foundation-model/",
        };
        for (String prefix : prefixes) {
            String model = prefix + "anthropic.claude-sonnet-4-5-20250929-v1:0";
            Assert.assertEquals(prefix, "claude-sonnet-4-5-20250929", AiValues.normalizeModelKey(model));
            Assert.assertEquals(prefix, "anthropic", AiValues.providerFromModel(model));
            Assert.assertSame(prefix, AiCost.PRICES.get("claude-sonnet-4-5"), AiCost.findPrice(model, Collections.emptyMap()));
        }
    }

    /**
     * A Bedrock region with higher prices names only the vendor: the call has no price until the developer sets one.
     */
    @Test
    public void aBedrockRegionWithHigherPrices_namesOnlyTheVendor() {
        String[] prefixes = {
            "jp.", "au.", "in.", "ca.", "us-gov.", "bedrock/jp.",
            "arn:aws-us-gov:bedrock:us-gov-west-1:123456789012:inference-profile/us-gov.",
        };
        for (String prefix : prefixes) {
            String model = prefix + "anthropic.claude-sonnet-4-5-20250929-v1:0";
            Assert.assertEquals(prefix, "anthropic", AiValues.providerFromModel(model));
            Assert.assertEquals(prefix, "unpriced_model", cost(model, new AiUsage().setInput(5).setOutput(5)).priced);
        }
    }

    /**
     * An ARN that names no model has no vendor and no price.
     */
    @Test
    public void anArnThatNamesNoModel_isUnknown() {
        String[] models = {
            "arn:aws:bedrock:us-east-1:123456789012:application-inference-profile/a1b2c3d4e5f6",
            "arn:aws:sagemaker:us-east-1:123456789012:endpoint",
        };
        for (String model : models) {
            Assert.assertNull(model, AiValues.providerFromModel(model));
            Assert.assertNull(model, AiCost.findPrice(model, Collections.emptyMap()));
        }
    }

    /**
     * The endpoint class and host come from the base URL, without credentials, port, path or query.
     */
    @Test
    public void theEndpointClassAndHost_areReadFromTheBaseUrl() {
        String[][] cases = {
            { "https://api.openai.com/v1", "vendor_direct", "api.openai.com" },
            { "https://api.anthropic.com", "vendor_direct", "api.anthropic.com" },
            { "https://us-central1-aiplatform.googleapis.com/v1", "vendor_direct", "us-central1-aiplatform.googleapis.com" },
            { "https://bedrock-runtime.us-east-1.amazonaws.com", "vendor_direct", "bedrock-runtime.us-east-1.amazonaws.com" },
            { "https://runtime.sagemaker.eu-west-1.amazonaws.com", "vendor_direct", "runtime.sagemaker.eu-west-1.amazonaws.com" },
            { "https://proxy.eu-west-1.amazonaws.com", "gateway", "proxy.eu-west-1.amazonaws.com" },
            { "https://my-res.openai.azure.com/openai", "azure_openai", "my-res.openai.azure.com" },
            { "https://x.cognitiveservices.azure.com", "azure_openai", "x.cognitiveservices.azure.com" },
            { "https://user:secret@ai-gateway.example.com:8443/v1?key=abc", "gateway", "ai-gateway.example.com" },
            { "http://localhost:11434/v1", "local_infra", "localhost" },
            { "localhost:11434/v1", "local_infra", "localhost" },
            { "api.openai.com/v1", "vendor_direct", "api.openai.com" },
            { "http://ollama.local", "local_infra", "ollama.local" },
            { "http://models.internal/v1", "local_infra", "models.internal" },
            { "http://10.1.2.3:8000", "local_infra", "10.1.2.3" },
            { "http://172.20.0.5", "local_infra", "172.20.0.5" },
            { "http://172.32.0.5", "gateway", "172.32.0.5" },
            { "http://192.168.0.7:8000", "local_infra", "192.168.0.7" },
            { "http://169.254.1.1", "local_infra", "169.254.1.1" },
            { "http://127.0.0.1:1234", "local_infra", "127.0.0.1" },
            { "http://[::1]:8000", "local_infra", "::1" },
            { "http://[fd12:3456::1]/v1", "local_infra", "fd12:3456::1" },
            { "http://[fe80::1]/v1", "local_infra", "fe80::1" },
            { "HTTPS://API.OPENAI.COM/v1", "vendor_direct", "api.openai.com" },
            { "http://[broken", "unknown", null },
            { null, "unknown", null },
            { "", "unknown", null },
        };
        for (String[] c : cases) {
            Assert.assertArrayEquals(c[0], new String[] { c[1], c[2] }, AiValues.classifyApiHost(c[0]));
        }
    }

    /**
     * Text is cut with a marker inside the cap, and an emoji counts as one character.
     */
    @Test
    public void text_isCutWithAMarkerInsideTheCap() {
        assertCut("hello", false, AiValues.cutText("hello", 5));
        assertCut("hell\u2026", true, AiValues.cutText("hello!", 5));
        assertCut("\u2026", true, AiValues.cutText("hello", 1));
        assertCut("ab\uD83D\uDE00\u2026", true, AiValues.cutText("ab\uD83D\uDE00cd", 4));
        assertCut("", false, AiValues.cutText("", 3));
        Assert.assertEquals(5, AiValues.cutText("ab\uD83D\uDE00cd", 4).length);
    }

    /**
     * A preview keeps text as it is and a JSON object or array without its surrounding spaces.
     */
    @Test
    public void previews_keepJsonWholeWhileItFits() {
        assertCut("  plain text  ", false, AiValues.preview("  plain text  ", 200));
        assertCut("{\"a\": [1, 2]}", false, AiValues.preview(" {\"a\": [1, 2]} ", 20));
        assertCut("{\"a\": \"\u2026", true, AiValues.preview("{\"a\": \"long value\"}", 8));
        Assert.assertNull(AiValues.preview(null, 200));
        Assert.assertNull(AiValues.preview("", 200));
    }

    /**
     * The text of chat messages keeps the user and assistant messages only.
     */
    @Test
    public void messagesText_keepsUserAndAssistantTextOnly() {
        List<String[]> messages = Arrays.asList(
            new String[] { "system", "secret system prompt" }, new String[] { "user", "Where is" }, new String[] { "user", "my order?" },
            new String[] { "tool", "tool output" }, new String[] { "assistant", "It is on the way." });
        Assert.assertEquals("Where is\nmy order?\nIt is on the way.", AiValues.messagesText(messages));
        Assert.assertNull(AiValues.messagesText(Collections.singletonList(new String[] { "system", "only system" })));
    }

    /**
     * Tool argument values are sent as JSON text, keys in their order, other alphabets as they are.
     */
    @Test
    public void toolArgumentValues_areSentAsJsonText() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("b", Arrays.asList(1, "x"));
        nested.put("a", true);
        Assert.assertEquals("C-1042", AiValues.paramText("C-1042"));
        Assert.assertEquals("42", AiValues.paramText(42));
        Assert.assertEquals("true", AiValues.paramText(true));
        Assert.assertEquals("null", AiValues.paramText(null));
        Assert.assertEquals("{\"b\":[1,\"x\"],\"a\":true}", AiValues.paramText(nested));
        Assert.assertEquals("\u00e7ok", AiValues.paramText("\u00e7ok"));
        Assert.assertEquals("[\"\u00e7ok\\n\\\"q\\\"\\u0001\"]", AiValues.paramText(Collections.singletonList("\u00e7ok\n\"q\"\u0001")));
        Assert.assertNull(AiValues.paramText(new Object()));
        Assert.assertNull(AiValues.paramText(Double.NaN));
        Assert.assertNull(AiValues.paramText(Collections.singletonMap("x", Double.POSITIVE_INFINITY)));
    }

    /**
     * Fractions are written as the other SDKs write them: plain between 1e-4 and 1e16, else with an exponent.
     */
    @Test
    public void fractions_areWrittenLikeTheOtherSdks() {
        Assert.assertEquals("1.5", AiJson.fraction(1.5));
        Assert.assertEquals("100.0", AiJson.fraction(100.0));
        Assert.assertEquals("0.0001", AiJson.fraction(0.0001));
        Assert.assertEquals("1e-05", AiJson.fraction(0.000_01));
        Assert.assertEquals("12345678.0", AiJson.fraction(12_345_678.0));
        Assert.assertEquals("1e+16", AiJson.fraction(1e16));
        Assert.assertEquals("1.5e+16", AiJson.fraction(1.5e16));
        Assert.assertEquals("-0.5", AiJson.fraction(-0.5));
        Assert.assertEquals("0.0", AiJson.fraction(0.0));
        Assert.assertEquals("0.1", AiJson.write(0.1f));
    }

    /**
     * JSON text is read with its key order, whole numbers as longs, and refused when it is not JSON.
     */
    @Test
    public void json_isReadWithItsKeyOrder() {
        Object parsed = AiJson.parse(" {\"z\": 1, \"a\": [1.0, \"t\\u00e7\", null, false], \"m\": {\"k\": -0}} ");
        Assert.assertEquals("{\"z\":1,\"a\":[1.0,\"t\u00e7\",null,false],\"m\":{\"k\":0}}", AiJson.write(parsed));
        Assert.assertEquals(Arrays.asList("z", "a", "m"), Arrays.asList(((Map<?, ?>) parsed).keySet().toArray()));
        Assert.assertEquals(1L, ((Map<?, ?>) parsed).get("z"));
        for (String broken : new String[] { "{", "{\"a\":}", "[1,]", "01", "\"x", "{} x", "tru" }) {
            try {
                AiJson.parse(broken);
                Assert.fail(broken + " is not JSON");
            } catch (IllegalArgumentException expected) {
                Assert.assertNotNull(expected.getMessage());
            }
        }
        Assert.assertTrue(AiJson.isContainer("[1]"));
        Assert.assertFalse(AiJson.isContainer("[1"));
        Assert.assertFalse(AiJson.isContainer("1"));
    }

    /**
     * An end user or a model can write any text, so JSON is read up to 100 levels and numbers of 100 digits: more
     * than that could exhaust the stack or block the app.
     */
    @Test(timeout = 30_000)
    public void json_isReadUpTo100Levels_andNumbersOf100Digits() {
        Object[][] cases = {
            { repeat("[", 100) + repeat("]", 100), true },
            { repeat("[", 101) + repeat("]", 101), false },
            { repeat("{\"a\":", 101) + "1" + repeat("}", 101), false },
            { "[" + repeat("\"[{\",", 500) + "1]", true },
            { "[" + repeat("\"\\\"[[\",", 500) + "1]", true },
            { "[" + repeat("[],", 500) + "1]", true },
            { "[" + repeat("7", 100) + "]", true },
            { "[" + repeat("7", 101) + "]", false },
            { "[-0." + repeat("7", 100) + "]", false },
            { "[" + repeat("7", 3_000_000) + "]", false },
            { "[\"" + repeat("7", 5000) + "\"]", true },
            { repeat("[", 100_000), false },
            { "not json", false },
        };
        for (Object[] c : cases) {
            String text = (String) c[0];
            Assert.assertEquals(text.substring(0, Math.min(12, text.length())), c[1], AiJson.isContainer(text));
        }
    }

    /**
     * A value the app nested deeper than 100 levels, one that holds itself and a number of more than 100 digits have
     * no text; nothing is thrown.
     */
    @Test(timeout = 30_000)
    public void valuesTooDeepOrTooLongToBeJson_haveNoText() {
        Assert.assertEquals(repeat("[", 100) + repeat("]", 100), AiValues.paramText(nested(100)));
        Assert.assertEquals(repeat("[", 100) + repeat("]", 100), AiValues.paramText(new JSONArray(repeat("[", 100) + repeat("]", 100))));
        Assert.assertNull(AiValues.paramText(nested(101)));
        Assert.assertNull(AiValues.paramText(nested(100_000)));
        JSONObject deep = new JSONObject();
        for (int i = 0; i < 100_000; i++) {
            deep = new JSONObject().put("a", deep);
        }
        Assert.assertNull(AiValues.paramText(deep));
        JSONObject itself = new JSONObject();
        itself.put("a", itself).put("b", itself);
        Assert.assertNull(AiValues.paramText(itself));
        List<Object> list = new ArrayList<>();
        list.add(list);
        list.add(list);
        Assert.assertNull(AiValues.paramText(list));
        BigInteger digits100 = new BigInteger(repeat("7", 100));
        Assert.assertEquals(repeat("7", 100), AiValues.paramText(digits100));
        Assert.assertNull(AiValues.paramText(digits100.multiply(BigInteger.TEN)));
        Assert.assertNull(AiValues.paramText(new BigDecimal("0." + repeat("7", 101))));
        Assert.assertNull(AiValues.paramText(BigInteger.ONE.shiftLeft(30_000_000)));
    }

    /**
     * A copy has the values of the original in the types of the JSON library, and one JSON cannot hold has no copy.
     */
    @Test
    public void aCopy_holdsTheSameValues() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("text", "a");
        value.put("whole", 5);
        value.put("fraction", 0.1f);
        value.put("yes", true);
        value.put("none", null);
        value.put("list", new Object[] { 1L, new int[] { 2, 3 }, Collections.emptyMap() });
        JSONObject expected = new JSONObject("{\"text\":\"a\",\"whole\":5,\"fraction\":0.1,\"yes\":true,\"none\":null,\"list\":[1,[2,3],{}]}");
        Object copy = AiJson.copy(value);
        Assert.assertTrue(copy + " is like " + expected, expected.similar(copy));
        Assert.assertSame(JSONObject.NULL, AiJson.copy(null));
        Assert.assertNull(AiJson.copy(new Object()));
        Assert.assertNull(AiJson.copy(new BigDecimal("1e400")));
        Assert.assertNull(AiJson.copy(Collections.singletonList(Double.NaN)));
    }

    /**
     * A map of the app that throws while it is read, as one that another thread changes does, has no text.
     */
    @Test
    public void aMapThatThrowsWhileItIsRead_hasNoText() {
        Map<String, Object> changing = new HashMap<String, Object>() {
            @Override
            public Set<Entry<String, Object>> entrySet() {
                throw new ConcurrentModificationException();
            }
        };
        Assert.assertNull(AiValues.paramText(changing));
        Assert.assertNull(AiValues.paramText(Collections.singletonList(changing)));
    }

    /**
     * A JSON object with an empty value keeps it, and the same list twice is no list that holds itself.
     */
    @Test
    public void jsonObjects_areWrittenWithTheirEmptyValues() {
        List<Object> twice = Arrays.asList(1, 2);
        Assert.assertEquals("{\"a\":null}", AiValues.paramText(new JSONObject().put("a", JSONObject.NULL)));
        Assert.assertEquals("[null,{\"b\":[1.5,true]}]", AiValues.paramText(new JSONArray().put(JSONObject.NULL).put(new JSONObject().put("b", new JSONArray().put(1.5).put(true)))));
        Assert.assertEquals("[[1,2],[1,2]]", AiValues.paramText(Arrays.asList(twice, twice)));
    }

    /**
     * A model name with many prefixes is read at once.
     */
    @Test(timeout = 30_000)
    public void aNameWithManyPrefixes_isReadAtOnce() {
        Assert.assertEquals("gpt-4o", AiValues.normalizeModelKey(repeat("us.", 1_500_000) + "gpt-4o"));
        Assert.assertEquals("gpt-4o", AiValues.normalizeModelKey(repeat("arn:x/", 400_000) + "gpt-4o"));
    }

    /**
     * A number no double can hold is not a number, and a sum of counts never turns negative.
     */
    @Test
    public void aNumberNoDoubleCanHold_isNotANumber() {
        Assert.assertNull(AiValues.plain(BigInteger.TEN.pow(400)));
        Assert.assertEquals(1e300, AiValues.plain(BigInteger.TEN.pow(300)).doubleValue(), 1e285);
        Assert.assertNull(AiValues.count(new BigDecimal("1e400")));
        Map<String, Object> counts = AiValues.splitUsage(new AiUsage().setInput(Long.MAX_VALUE).setOutput(Long.MAX_VALUE)).fields();
        Assert.assertEquals(2.0 * Long.MAX_VALUE, ((Number) counts.get("usage_total")).doubleValue(), 0);
    }

    /**
     * Names with commas keep the list readable, as the server splits at commas.
     */
    @Test
    public void namesWithCommas_keepTheListReadable() {
        Assert.assertEquals("search\uff0corders,refund", AiValues.joinNames(Arrays.asList("search,orders", "refund")));
        Assert.assertEquals(new LinkedHashSet<>(Arrays.asList("b", "a")), AiValues.uniqueNames(Arrays.asList("b", "a", "b")));
    }

    /**
     * Token parts never add up to more than their total; each part is cut to what the earlier ones left.
     */
    @Test
    public void usageParts_neverAddUpToMoreThanTheirTotal() {
        AiValues.UsageSplit split = AiValues.splitUsage(new AiUsage().setInput(100).setOutput(10).setCacheRead(80).setCacheWrite(30).setReasoning(4).setOutputAudio(9));
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("usage_input", 100);
        expected.put("usage_input_fresh", 0L);
        expected.put("usage_cache_read", 80);
        expected.put("usage_cache_write", 20L);
        expected.put("usage_output", 10);
        expected.put("usage_reasoning", 4);
        expected.put("usage_output_audio", 6L);
        expected.put("usage_output_text", 0L);
        expected.put("usage_total", 110L);
        Assert.assertEquals(expected, split.fields());
        Assert.assertTrue(split.clamped);

        AiValues.UsageSplit whole = AiValues.splitUsage(new AiUsage().setInput(10).setOutput(5).setCacheRead(0));
        Map<String, Object> wholeExpected = new LinkedHashMap<>();
        wholeExpected.put("usage_input", 10);
        wholeExpected.put("usage_input_fresh", 10L);
        wholeExpected.put("usage_cache_read", 0);
        wholeExpected.put("usage_output", 5);
        wholeExpected.put("usage_total", 15L);
        Assert.assertEquals(wholeExpected, whole.fields());
        Assert.assertFalse(whole.clamped);
        Assert.assertFalse(AiValues.splitUsage(new AiUsage().setInput(Double.POSITIVE_INFINITY).setOutput(-1)).reported);
    }

    /**
     * Model keys lose their vendor and region prefixes and version suffixes.
     */
    @Test
    public void modelKeys_loseVendorAndRegionPrefixesAndVersionSuffixes() {
        Assert.assertEquals("gpt-4o-mini-2024-07-18", AiValues.normalizeModelKey("gpt-4o-mini-2024-07-18"));
        Assert.assertEquals("gpt-4o", AiValues.normalizeModelKey("openai/gpt-4o"));
        Assert.assertEquals("claude-3-5-sonnet-20240620", AiValues.normalizeModelKey("us.anthropic.claude-3-5-sonnet-20240620-v1:0"));
        Assert.assertEquals("gemini-2.5-flash", AiValues.normalizeModelKey("models/gemini-2.5-flash"));
        Assert.assertEquals("gemini-2.5-flash", AiValues.normalizeModelKey("gemini/gemini-2.5-flash"));
        Assert.assertEquals("gpt-4o", AiValues.normalizeModelKey("Azure/GPT-4o"));
        Assert.assertEquals("llama3", AiValues.normalizeModelKey("llama3:8"));
    }

    /**
     * The price table holds the 134 models of the other SDKs, and the longest matching key wins.
     */
    @Test
    public void theLongestMatchingPriceWins_andDeveloperPricesMerge() {
        Assert.assertEquals(134, AiCost.PRICES.size());
        Assert.assertEquals(0.15, AiCost.findPrice("gpt-4o-mini-2024-07-18", Collections.emptyMap()).input, 0);
        Assert.assertEquals(2.5, AiCost.findPrice("gpt-4o-2024-11-20", Collections.emptyMap()).input, 0);
        Assert.assertNull(AiCost.findPrice("unknown-model", Collections.emptyMap()));
        Map<String, AiModelPrice> contract = new HashMap<>();
        contract.put("gpt-4o", new AiModelPrice().setInputPerMillion(2.0));
        AiCost.Price merged = AiCost.findPrice("gpt-4o-2024-11-20", contract);
        Assert.assertEquals(2.0, merged.input, 0);
        Assert.assertEquals(10.0, merged.output, 0);
        Assert.assertEquals(1.25, merged.cacheRead, 0);
        Map<String, AiModelPrice> custom = Collections.singletonMap("my-model", new AiModelPrice().setOutputPerMillion(4.0));
        AiCost.Price own = AiCost.findPrice("my-model-v2", custom);
        Assert.assertEquals(0, own.input, 0);
        Assert.assertEquals(4.0, own.output, 0);
    }

    /**
     * A dated, numbered or named version of a model costs what the model costs.
     */
    @Test
    public void aVersionOfAModel_hasThePriceOfTheModel() {
        Object[][] cases = {
            { "gpt-4o-2024-08-06", 2.5, 10.0 }, { "gemini-2.5-flash-preview-05-20", 0.3, 2.5 }, { "claude-sonnet-4-5@20250929", 3.0, 15.0 },
            { "us.anthropic.claude-sonnet-4-5-20250929-v1:0", 3.0, 15.0 }, { "claude-sonnet-4-5-v2.1", 3.0, 15.0 }, { "o1-preview", 15.0, 60.0 },
            { "gpt-5-codex", 1.25, 10.0 }, { "gpt-5.1-codex-max", 1.25, 10.0 }, { "gpt-5-chat-latest", 1.25, 10.0 },
            { "gpt-5-search-api-2025-10-14", 1.25, 10.0 }, { "gpt-4o-audio-preview", 2.5, 10.0 }, { "gemini-3.1-pro-preview-customtools", 2.0, 12.0 },
            { "gemini-2.0-flash-exp", 0.1, 0.4 }, { "gemini-2.0-flash-001", 0.1, 0.4 }, { "command-r-08-2024", 0.15, 0.6 },
            { "OpenAI/GPT-4o-Mini-2024-07-18", 0.15, 0.6 },
        };
        for (Object[] c : cases) {
            assertRates((String) c[0], Collections.emptyMap(), (Double) c[1], (Double) c[2]);
        }
    }

    /**
     * Another variant can cost many times more or less, so it has no price until the developer sets one.
     */
    @Test
    public void aVariantWithoutAPriceOfItsOwn_isNotPricedAsItsShorterName() {
        String[] models = {
            "o1-mini", "gpt-4o-prod", "gpt-4o-", "gpt-4o2", "gpt-5-32k", "gpt-4.1-2", "gpt-4.1-10", "gpt-4o-2024-08", "gpt-4o-123456789",
            "claude-opus-4-1-2", "claude-sonnet-4-5-6@20250929", "openai/", "",
        };
        for (String model : models) {
            Assert.assertNull(model, AiCost.findPrice(model, Collections.emptyMap()));
            Assert.assertEquals(model, "unpriced_model", cost(model, new AiUsage().setInput(5).setOutput(5)).priced);
        }
    }

    /**
     * The first gpt-4o costs twice as much as the ones after it, and its cached input has no discount.
     */
    @Test
    public void theFirstGpt4o_hasItsOwnPrice() {
        AiUsage usage = new AiUsage().setInput(1_000_000).setOutput(1_000_000).setCacheRead(400_000);
        for (String model : new String[] { "gpt-4o-2024-05-13", "azure/gpt-4o-2024-05-13" }) {
            assertCosts(cost(model, usage), "cost_input", 3.0, "cost_cache_read", 2.0, "cost_output", 15.0, "cost_total", 20.0);
        }
    }

    /**
     * The current models have the prices of the shared list, a rate the vendor does not have is left out.
     */
    @Test
    public void aCurrentModel_hasItsListedPrice() {
        Object[][] cases = {
            { "gpt-6.2-sol", 2.0, 10.0, 0.1, 2.5, null },
            { "gpt-5.6", 5.0, 30.0, 0.5, 6.25, null },
            { "o1-pro", 150.0, 600.0, null, null, null },
            { "gpt-4-0613", 30.0, 60.0, null, null, null },
            { "gpt-4-0125-preview", 10.0, 30.0, null, null, null },
            { "claude-opus-5-6", 4.0, 20.0, 0.2, 5.0, null },
            { "claude-opus-5-6-20261201", 4.0, 20.0, 0.2, 5.0, null },
            { "us.anthropic.claude-haiku-5-5-v1:0", 0.1, 0.5, 0.01, 0.125, null },
            { "gemini-4-carbon", 4.0, 20.0, 0.2, null, 20.0 },
            { "gemini/gemini-3.8-flash", 0.75, 3.75, 0.075, null, 3.75 },
            { "command-r-plus-08-2024", 2.5, 10.0, null, null, null },
        };
        for (Object[] c : cases) {
            AiCost.Price price = AiCost.findPrice((String) c[0], Collections.emptyMap());
            Assert.assertNotNull((String) c[0], price);
            Object[] rates = { price.input, price.output, price.cacheRead, price.cacheWrite, price.reasoning };
            Assert.assertArrayEquals((String) c[0], Arrays.copyOfRange(c, 1, c.length), rates);
        }
    }

    /**
     * A model that is not listed yet has no price, not the one of the model before it.
     */
    @Test
    public void aModelThatIsNotListedYet_isNotPricedAsTheOneBeforeIt() {
        String[] models = {
            "claude-opus-5-7", "claude-fable-5-3", "gpt-5.7", "gpt-6-sol-2", "gpt-4-32k", "jp.anthropic.claude-opus-5-6-v1:0",
        };
        for (String model : models) {
            Assert.assertNull(model, AiCost.findPrice(model, Collections.emptyMap()));
        }
    }

    /**
     * Cached input costs the input rate where the vendor gives no discount.
     */
    @Test
    public void cachedInput_costsTheInputRate_whereTheVendorGivesNoDiscount() {
        AiUsage usage = new AiUsage().setInput(1_000_000).setOutput(0).setCacheRead(1_000_000);
        for (String model : new String[] { "gpt-5.4-pro", "gpt-5.5-pro" }) {
            assertCosts(cost(model, usage), "cost_input", 0.0, "cost_cache_read", 30.0, "cost_output", 0.0, "cost_total", 30.0);
        }
    }

    /**
     * A name with many versions is read at once, however long it is: it can come from a user of the app or from a
     * model server.
     */
    @Test(timeout = 30_000)
    public void aNameWithManyVersions_isReadAtOnce() {
        for (String version : new String[] { "-2024-08-06", "-08-06", "-12345678", "-v1", "-v1.2:3", "-preview" }) {
            String name = "gpt-4o" + repeat(version, 20_000);
            assertRates(name, Collections.emptyMap(), 2.5, 10.0);
            Assert.assertNull(version, AiCost.findPrice(name + "X", Collections.emptyMap()));
        }
        assertRates("gpt-4o-v1" + repeat(".1", 50_000), Collections.emptyMap(), 2.5, 10.0);
        Assert.assertNull(AiCost.findPrice("gpt-4o-v1" + repeat(".1", 50_000) + ".", Collections.emptyMap()));
    }

    /**
     * Every name in the price table is the one its models are looked up with.
     */
    @Test
    public void everyNameInThePriceTable_isAlreadyNormalized() {
        for (String name : AiCost.PRICES.keySet()) {
            Assert.assertEquals(name, AiValues.normalizeModelKey(name));
        }
    }

    /**
     * The name that matches the most of a model decides, a developer's before the table's, and the first one given
     * wins between two that match the same.
     */
    @Test
    public void theMostExactName_decidesBetweenDeveloperPricesAndTheTable() {
        Object[][] cases = {
            { "gpt-5.3-2026-02-10", 7.0, 8.0, "gpt-5.3", 7.0, 8.0 },
            { "gpt-4o-prod", 7.0, 8.0, "gpt-4o", 7.0, 8.0 },
            { "gpt-5-mini", 0.25, 2.0, "gpt-5", 7.0, 8.0 },
            { "gpt-5-mini-2025-08-07", 0.25, 2.0, "gpt-5", 7.0, 8.0 },
            { "openai/gpt-5-mini-2025-08-07", 0.25, 2.0, "openai/gpt-5", 7.0, 8.0 },
            { "gpt-5-mini-2025-08-07", 7.0, 8.0, "gpt-5-mini-2025", 7.0, 8.0 },
            { "gpt-4o-2024-08-06", 7.0, 8.0, "gpt-4o", 1.0, 2.0, "gpt-4o-2024", 3.0, 4.0, "gpt-4o-2024-08-06", 7.0, 8.0 },
            { "gpt-5.3", 7.0, 8.0, "openai/gpt-5.3", 7.0, 8.0 },
            { "gpt-5.3-2026-02-10", 7.0, 8.0, "OpenAI/GPT-5.3", 7.0, 8.0 },
            { "azure/gpt-5.3", 7.0, 8.0, "openai/gpt-5.3", 1.0, 2.0, "azure/gpt-5.3", 7.0, 8.0 },
            { "azure/gpt-5.3-2026-02-10", 7.0, 8.0, "openai/gpt-5.3", 1.0, 2.0, "azure/gpt-5.3", 7.0, 8.0 },
            { "gpt-5.3", 1.0, 2.0, "openai/gpt-5.3", 1.0, 2.0, "azure/gpt-5.3", 7.0, 8.0 },
            { "My-Model-2", 7.0, 8.0, "My-Model", 7.0, 8.0 },
            { "openai/house-model", 7.0, 8.0, "openai/", 7.0, 8.0 },
            { "gpt-4o-2024-08-06", 2.5, 10.0, "openai/", 7.0, 8.0 },
        };
        for (Object[] c : cases) {
            Map<String, AiModelPrice> prices = new LinkedHashMap<>();
            for (int i = 3; i < c.length; i += 3) {
                prices.put((String) c[i], new AiModelPrice().setInputPerMillion((Double) c[i + 1]).setOutputPerMillion((Double) c[i + 2]));
            }
            assertRates((String) c[0], prices, (Double) c[1], (Double) c[2]);
        }
        Assert.assertNull(AiCost.findPrice("other-model", Collections.singletonMap("openai/", new AiModelPrice().setInputPerMillion(7))));
    }

    /**
     * The rates a developer price leaves out come from the table, also when its name is dated, prefixed or capitalized.
     */
    @Test
    public void theRatesADeveloperPriceLeavesOut_comeFromTheTable() {
        String[][] cases = {
            { "openai/gpt-4o", "openai/gpt-4o" }, { "openai/gpt-4o", "gpt-4o-2024-11-20" }, { "gpt-4o-2024-08-06", "gpt-4o-2024-08-06" },
            { "GPT-4o", "gpt-4o" }, { "GPT-4o", "GPT-4o" }, { "gpt-4o", "gpt-4o-prod" }, { "gpt-4o-", "gpt-4o-2024-11-20" },
        };
        for (String[] c : cases) {
            Map<String, AiModelPrice> prices = Collections.singletonMap(c[0], new AiModelPrice().setOutputPerMillion(8));
            assertCosts(AiCost.calculate(c[1], AiValues.splitUsage(new AiUsage().setInput(1_000_000).setOutput(1_000_000)), prices),
                "cost_input", 2.5, "cost_output", 8.0, "cost_total", 10.5);
        }
    }

    /**
     * A rate a developer price leaves out is 0 only for a model that the table does not know.
     */
    @Test
    public void aRateLeftOut_is0OnlyForAModelTheTableDoesNotKnow() {
        Map<String, AiModelPrice> prices = Collections.singletonMap("gpt-5.3", new AiModelPrice().setOutputPerMillion(8));
        assertCosts(AiCost.calculate("gpt-5.3-2026-02-10", AiValues.splitUsage(new AiUsage().setInput(1_000_000).setOutput(1_000_000)), prices),
            "cost_input", 0.0, "cost_output", 8.0, "cost_total", 8.0);
    }

    /**
     * A reasoning rate of 0 bills the reasoning tokens at 0 instead of as output, also when it replaces the table's.
     */
    @Test
    public void aReasoningRateOf0_billsReasoningAt0() {
        AiValues.UsageSplit split = AiValues.splitUsage(new AiUsage().setInput(1_000_000).setOutput(1_000_000).setReasoning(400_000));

        Map<String, AiModelPrice> free = Collections.singletonMap("m", new AiModelPrice().setInputPerMillion(1).setOutputPerMillion(2).setReasoningPerMillion(0));
        assertCosts(AiCost.calculate("m", split, free), "cost_input", 1.0, "cost_output", 1.2, "cost_total", 2.2);
        Map<String, AiModelPrice> tableRateReplaced = Collections.singletonMap("gemini-2.5-flash", new AiModelPrice().setReasoningPerMillion(0));
        assertCosts(AiCost.calculate("gemini-2.5-flash", split, tableRateReplaced), "cost_input", 0.3, "cost_output", 1.5, "cost_total", 1.8);
    }

    /**
     * An output count nobody reported is left out with its parts and its cost, and the input is priced.
     */
    @Test
    public void aMissingOutputCount_leavesItsPartsAndItsCostOut_andPricesTheInput() {
        AiValues.UsageSplit split = AiValues.splitUsage(new AiUsage().setInput(1000).setCacheRead(400).setReasoning(7).setOutputAudio(3));

        assertCounts(split, "usage_input", 1000, "usage_input_fresh", 600, "usage_cache_read", 400, "usage_total", 1000);
        Assert.assertTrue(split.reported);
        Assert.assertFalse(split.clamped);
        AiCost.Result cost = AiCost.calculate("gpt-4o", split, Collections.emptyMap());
        Assert.assertEquals("priced", cost.priced);
        assertCosts(cost, "cost_input", 0.0015, "cost_cache_read", 0.0005, "cost_total", 0.002, "cost_cache_saved", 0.0005);
    }

    /**
     * Without an input count there is no cost, and the input's parts are left out.
     */
    @Test
    public void aMissingInputCount_leavesTheCallWithoutACost() {
        AiValues.UsageSplit split = AiValues.splitUsage(new AiUsage().setOutput(50).setReasoning(20).setCacheRead(5).setInputAudio(4));

        assertCounts(split, "usage_output", 50, "usage_reasoning", 20, "usage_output_text", 30, "usage_total", 50);
        Assert.assertTrue(split.reported);
        Assert.assertFalse(split.clamped);
        for (String model : new String[] { "gpt-4o", "no-such-model" }) {
            AiCost.Result cost = AiCost.calculate(model, split, Collections.emptyMap());
            Assert.assertEquals(model, "no_usage", cost.priced);
            Assert.assertTrue(model, cost.fields().isEmpty());
        }
    }

    /**
     * A reported count of 0 is a count.
     */
    @Test
    public void aReportedCountOf0_isACount() {
        AiValues.UsageSplit split = AiValues.splitUsage(new AiUsage().setInput(10).setOutput(0));

        assertCounts(split, "usage_input", 10, "usage_input_fresh", 10, "usage_output", 0, "usage_total", 10);
        assertCosts(AiCost.calculate("gpt-4o", split, Collections.emptyMap()), "cost_input", 0.000_025, "cost_output", 0.0, "cost_total", 0.000_025);
    }

    /**
     * Every token is billed in exactly one cost part.
     */
    @Test
    public void costParts_billEachTokenOnce() {
        assertCosts(cost("gpt-4o-mini-2024-07-18", new AiUsage().setInput(1200).setOutput(310).setCacheRead(1024)),
            "cost_input", 0.000_026_4, "cost_output", 0.000_186, "cost_cache_read", 0.000_076_8, "cost_cache_saved", 0.000_076_8, "cost_total", 0.000_289_2);
    }

    /**
     * Cache writes are a part of the input, not an extra.
     */
    @Test
    public void cacheWrites_areAPartOfTheInput() {
        assertCosts(cost("claude-sonnet-4-5", new AiUsage().setInput(10_000).setOutput(1_000).setCacheWrite(8_000)),
            "cost_input", 0.006, "cost_output", 0.015, "cost_cache_write", 0.03, "cost_total", 0.051);
    }

    /**
     * Reasoning has its own rate only where the model has one.
     */
    @Test
    public void reasoning_hasItsOwnRateOnlyWhereTheModelHasOne() {
        assertCosts(cost("gemini-2.5-flash", new AiUsage().setInput(1000).setOutput(1000).setReasoning(600)),
            "cost_input", 0.0003, "cost_output", 0.001, "cost_reason", 0.0015, "cost_total", 0.0028);
        Assert.assertFalse(cost("o3-mini", new AiUsage().setInput(1000).setOutput(1000).setReasoning(600)).fields().containsKey("cost_reason"));
    }

    /**
     * Audio and image input tokens have no rate of their own, so they are billed at the text rate, and the fresh input
     * count still leaves them out.
     */
    @Test
    public void audioAndImageInput_isBilledAtTheTextRate() {
        AiUsage usage = new AiUsage().setInput(100).setOutput(5).setCacheRead(20).setInputAudio(30).setInputImage(10);
        Assert.assertEquals("priced_modality_approx", cost("gpt-4o", usage).priced);
        assertCosts(cost("gpt-4o", usage), "cost_input", 0.0002, "cost_output", 0.00005, "cost_cache_read", 0.000025, "cost_total", 0.000275, "cost_cache_saved", 0.000025);
        Assert.assertEquals(40, AiValues.splitUsage(usage).fresh.intValue());
    }

    /**
     * The cost marker says why a cost is missing.
     */
    @Test
    public void theCostMarker_saysWhyACostIsMissing() {
        Assert.assertEquals("no_usage", cost("gpt-4o", new AiUsage()).priced);
        Assert.assertEquals("unpriced_model", cost(null, new AiUsage().setInput(5).setOutput(5)).priced);
        Assert.assertEquals("unpriced_model", cost("my-model", new AiUsage().setInput(5).setOutput(5)).priced);
        Assert.assertEquals("priced_modality_approx", cost("gpt-4o", new AiUsage().setInput(50).setOutput(5).setInputAudio(20)).priced);
        Assert.assertTrue(cost("gpt-4o", new AiUsage()).fields().isEmpty());
    }

    /**
     * Asserts the input and output rate a model is priced with.
     *
     * @param model the model
     * @param prices the developer prices
     * @param input the expected input rate
     * @param output the expected output rate
     */
    private static void assertRates(String model, Map<String, AiModelPrice> prices, double input, double output) {
        String name = model.length() > 60 ? model.substring(0, 60) : model;
        AiCost.Price price = AiCost.findPrice(model, prices);
        Assert.assertNotNull(name + " has a price", price);
        Assert.assertEquals(name, input, price.input, 0);
        Assert.assertEquals(name, output, price.output, 0);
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
     * Prices a call with the SDK's table only.
     *
     * @param model the model
     * @param usage the token counts
     * @return the cost
     */
    private static AiCost.Result cost(String model, AiUsage usage) {
        return AiCost.calculate(model, AiValues.splitUsage(usage), Collections.emptyMap());
    }

    /**
     * Asserts the exact set of usage fields and their values.
     *
     * @param split the split counts
     * @param expected names and values, in pairs
     */
    private static void assertCounts(AiValues.UsageSplit split, Object... expected) {
        Map<String, Object> counts = new LinkedHashMap<>();
        for (int i = 0; i < expected.length; i += 2) {
            counts.put((String) expected[i], ((Integer) expected[i + 1]).longValue());
        }
        Map<String, Object> actual = new LinkedHashMap<>();
        for (Map.Entry<String, Object> field : split.fields().entrySet()) {
            actual.put(field.getKey(), ((Number) field.getValue()).longValue());
        }
        Assert.assertEquals(counts, actual);
    }

    /**
     * Asserts the exact set of cost fields and their values.
     *
     * @param result the cost
     * @param expected names and values, in pairs
     */
    private static void assertCosts(AiCost.Result result, Object... expected) {
        Map<String, Object> fields = result.fields();
        Assert.assertEquals(expected.length / 2, fields.size());
        for (int i = 0; i < expected.length; i += 2) {
            Assert.assertEquals((String) expected[i], (Double) expected[i + 1], (Double) fields.get(expected[i]), 1e-12);
        }
    }

    /**
     * Asserts a cut text and whether it was cut.
     *
     * @param text the expected text
     * @param truncated whether it should be cut
     * @param cut the result
     */
    private static void assertCut(String text, boolean truncated, AiValues.Cut cut) {
        Assert.assertEquals(text, cut.text);
        Assert.assertEquals(truncated, cut.truncated);
    }
}
