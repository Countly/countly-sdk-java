package ly.count.sdk.java.internal.ai;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Cost of a model call: the SDK's price table and the formula that bills each token once.
 */
final class AiCost {

    static final String PRICED = "priced";
    static final String PRICED_MODALITY_APPROX = "priced_modality_approx";
    static final String UNPRICED_MODEL = "unpriced_model";
    static final String NO_USAGE = "no_usage";
    private static final double PER_TOKEN = 1_000_000;
    /**
     * What may follow a name of the table: these versions and variants cost the same as the model they are named
     * after. One or two digits alone are no version but the next model: claude-opus-5-7 is not claude-opus-5. The
     * possessive groups read a name of any length in one pass and without recursion.
     */
    private static final Pattern VERSION_SUFFIX = Pattern.compile("(?:[-@](?:\\d\\d-\\d{4}|\\d\\d-\\d\\d|\\d{3,8}|v\\d++(?:[.:]\\d++)*+"
        + "|preview|exp|latest|codex|max|chat|search|api|audio|customtools)(?![^-@]))++");

    /**
     * US dollars per 1,000,000 tokens, from the LiteLLM model price list, the same table as the other Countly SDKs.
     */
    static final Map<String, Price> PRICES = new LinkedHashMap<>();

    static {
        price("gpt-4o", 2.5, 10.0, 1.25, null, null);
        price("gpt-4o-mini", 0.15, 0.6, 0.075, null, null);
        price("gpt-4.1", 2.0, 8.0, 0.5, null, null);
        price("gpt-4.1-mini", 0.4, 1.6, 0.1, null, null);
        price("gpt-4.1-nano", 0.1, 0.4, 0.025, null, null);
        price("gpt-4-turbo", 10.0, 30.0, null, null, null);
        price("gpt-5", 1.25, 10.0, 0.125, null, null);
        price("gpt-5-mini", 0.25, 2.0, 0.025, null, null);
        price("gpt-5-nano", 0.05, 0.4, 0.005, null, null);
        price("gpt-5-pro", 15.0, 120.0, null, null, null);
        price("gpt-5.1", 1.25, 10.0, 0.125, null, null);
        price("gpt-5.2", 1.75, 14.0, 0.175, null, null);
        price("gpt-5.2-pro", 21.0, 168.0, null, null, null);
        price("gpt-5.4", 2.5, 15.0, 0.25, null, null);
        price("gpt-5.4-mini", 0.75, 4.5, 0.075, null, null);
        price("gpt-5.4-nano", 0.2, 1.25, 0.02, null, null);
        price("gpt-5.4-pro", 30.0, 180.0, 3.0, null, null);
        price("gpt-5.5", 5.0, 30.0, 0.5, null, null);
        price("gpt-5.5-pro", 30.0, 180.0, 3.0, null, null);
        price("o1", 15.0, 60.0, 7.5, null, null);
        price("o3", 2.0, 8.0, 0.5, null, null);
        price("o3-mini", 1.1, 4.4, 0.55, null, null);
        price("o3-pro", 20.0, 80.0, null, null, null);
        price("o4-mini", 1.1, 4.4, 0.275, null, null);
        price("claude-3-haiku-20240307", 0.25, 1.25, 0.03, 0.3, null);
        price("claude-3-opus-20240229", 15.0, 75.0, 1.5, 18.75, null);
        price("claude-3-7-sonnet-20250219", 3.0, 15.0, 0.3, 3.75, null);
        price("claude-sonnet-4-20250514", 3.0, 15.0, 0.3, 3.75, null);
        price("claude-opus-4-20250514", 15.0, 75.0, 1.5, 18.75, null);
        price("claude-opus-4-1", 15.0, 75.0, 1.5, 18.75, null);
        price("claude-sonnet-4-5", 3.0, 15.0, 0.3, 3.75, null);
        price("claude-haiku-4-5", 1.0, 5.0, 0.1, 1.25, null);
        price("gemini-2.0-flash", 0.1, 0.4, 0.025, null, null);
        price("gemini-2.0-flash-lite", 0.075, 0.3, 0.018_75, null, null);
        price("gemini-2.5-pro", 1.25, 10.0, 0.125, null, null);
        price("gemini-2.5-flash", 0.3, 2.5, 0.03, null, 2.5);
        price("gemini-2.5-flash-lite", 0.1, 0.4, 0.01, null, 0.4);
        price("gemini-3-flash-preview", 0.5, 3.0, 0.05, null, 3.0);
        price("gemini-3-pro-preview", 2.0, 12.0, 0.2, null, null);
        price("gemini-3.1-flash-lite", 0.25, 1.5, 0.025, null, 1.5);
        price("gemini-3.1-flash-lite-preview", 0.25, 1.5, 0.025, null, 1.5);
        price("gemini-3.1-pro-preview", 2.0, 12.0, 0.2, null, null);
        price("gemini-3.5-flash", 1.5, 9.0, 0.15, null, 9.0);
        price("command-r-plus", 2.5, 10.0, null, null, null);
        price("command-r", 0.15, 0.6, null, null, null);
        price("command-r7b-12-2024", 0.0375, 0.15, null, null, null);
        price("command-a-03-2025", 2.5, 10.0, null, null, null);
    }

    private AiCost() {
    }

    /**
     * Adds a model to the price table.
     *
     * @param model the model key
     * @param input the input rate
     * @param output the output rate
     * @param cacheRead the cache read rate, {@code null} for the input rate
     * @param cacheWrite the cache write rate, {@code null} for the input rate
     * @param reasoning the reasoning rate, {@code null} when reasoning is billed as output
     */
    private static void price(@Nonnull String model, double input, double output, @Nullable Double cacheRead, @Nullable Double cacheWrite, @Nullable Double reasoning) {
        PRICES.put(model, new Price(input, output, cacheRead, cacheWrite, reasoning));
    }

    /**
     * Finds the price of a model under the name that matches the most of it, a developer's name before the table's.
     * A developer's name also matches every longer name, a name of the table only its versions: another variant can
     * cost many times more or less, so it has no price until the developer sets one. Names are compared as given and
     * without their vendor prefix, and only the part after the prefix counts for how much they match. The rates that a
     * developer's price leaves out come from the table.
     *
     * @param model the model name
     * @param overrides the developer prices
     * @return the price, {@code null} when the model has none
     */
    @Nullable
    static Price findPrice(@Nonnull String model, @Nonnull Map<String, AiModelPrice> overrides) {
        String name = AiValues.normalizeModelKey(model);
        String tableName = tableName(name);
        String typed = null;
        int bestPart = 0;
        int bestWhole = 0;
        for (String candidate : overrides.keySet()) {
            String own = AiValues.normalizeModelKey(candidate);
            int part = name.startsWith(own) ? own.length() : 0;
            int whole = model.startsWith(candidate) ? candidate.length() : 0;
            if (part > bestPart || part == bestPart && whole > bestWhole) {
                typed = candidate;
                bestPart = part;
                bestWhole = whole;
            }
        }
        if (typed == null || tableName != null && tableName.length() > bestPart) {
            return tableName == null ? null : PRICES.get(tableName);
        }
        String base = tableName(AiValues.normalizeModelKey(typed));
        if (base == null) {
            base = tableName;
        }
        return merge(base == null ? null : PRICES.get(base), overrides.get(typed));
    }

    /**
     * The table's name for a model: the longest one that nothing but a version follows.
     *
     * @param name the normalized model name
     * @return the name in the table, {@code null} when it has none for the model
     */
    @Nullable
    private static String tableName(@Nonnull String name) {
        if (PRICES.containsKey(name)) {
            return name;
        }
        String best = null;
        Matcher suffix = VERSION_SUFFIX.matcher(name);
        for (String key : PRICES.keySet()) {
            boolean longer = best == null || key.length() > best.length();
            if (longer && name.startsWith(key) && suffix.region(key.length(), name.length()).matches()) {
                best = key;
            }
        }
        return best;
    }

    /**
     * A table price with the rates a developer price gives.
     *
     * @param base the table price, {@code null} for none
     * @param patch the developer price
     * @return the merged price
     */
    @Nonnull
    private static Price merge(@Nullable Price base, @Nonnull AiModelPrice patch) {
        Price price = base != null ? base : new Price(0, 0, null, null, null);
        return new Price(
            patch.inputPerMillion != null ? patch.inputPerMillion : price.input,
            patch.outputPerMillion != null ? patch.outputPerMillion : price.output,
            patch.cacheReadPerMillion != null ? patch.cacheReadPerMillion : price.cacheRead,
            patch.cacheWritePerMillion != null ? patch.cacheWritePerMillion : price.cacheWrite,
            patch.reasoningPerMillion != null ? patch.reasoningPerMillion : price.reasoning);
    }

    /**
     * Prices a call from its split token counts: every token is billed in exactly one cost part.
     *
     * @param model the model name, {@code null} when unknown
     * @param usage the split counts
     * @param overrides the developer prices
     * @return the cost and the marker that says whether and how it was priced
     */
    @Nonnull
    static Result calculate(@Nullable String model, @Nonnull AiValues.UsageSplit usage, @Nonnull Map<String, AiModelPrice> overrides) {
        if (!usage.reported) {
            return new Result(NO_USAGE);
        }
        Price price = model != null ? findPrice(model, overrides) : null;
        if (price == null) {
            return new Result(UNPRICED_MODEL);
        }
        double cacheReadRate = price.cacheRead != null ? price.cacheRead : price.input;
        double cacheWriteRate = price.cacheWrite != null ? price.cacheWrite : price.input;
        boolean ownReasoningRate = price.reasoning != null && price.reasoning != 0;
        double reasoning = ownReasoningRate ? usage.part("reasoning").doubleValue() : 0;
        double cacheRead = usage.part("cache_read").doubleValue();
        // the table has no audio or image rates, so those input tokens are billed at the text rate
        double textRateInput = usage.fresh.doubleValue() + usage.part("input_audio").doubleValue() + usage.part("input_image").doubleValue();
        Result result = new Result(PRICED);
        result.parts.put("cost_input", textRateInput * price.input / PER_TOKEN);
        result.parts.put("cost_cache_read", cacheRead * cacheReadRate / PER_TOKEN);
        result.parts.put("cost_cache_write", usage.part("cache_write").doubleValue() * cacheWriteRate / PER_TOKEN);
        result.parts.put("cost_output", Math.max(usage.output.doubleValue() - reasoning, 0) * price.output / PER_TOKEN);
        result.parts.put("cost_reason", reasoning * (ownReasoningRate ? price.reasoning : 0) / PER_TOKEN);
        result.parts.put("cost_cache_saved", cacheRead * Math.max(price.input - cacheReadRate, 0) / PER_TOKEN);
        double total = 0;
        for (Map.Entry<String, Double> part : result.parts.entrySet()) {
            if (!"cost_cache_saved".equals(part.getKey())) {
                total += part.getValue();
            }
        }
        result.parts.put("cost_total", total);
        double modality = 0;
        for (String name : new String[] { "input_audio", "input_image", "output_audio", "output_image" }) {
            modality += usage.part(name).doubleValue();
        }
        if (modality > 0) {
            result.priced = PRICED_MODALITY_APPROX;
        }
        return result;
    }

    /**
     * The rates of one model in US dollars per 1,000,000 tokens.
     */
    static final class Price {
        final double input;
        final double output;
        final Double cacheRead;
        final Double cacheWrite;
        final Double reasoning;

        /**
         * Keeps the rates of a model.
         *
         * @param input the input rate
         * @param output the output rate
         * @param cacheRead the cache read rate, {@code null} for the input rate
         * @param cacheWrite the cache write rate, {@code null} for the input rate
         * @param reasoning the reasoning rate, {@code null} when reasoning is billed as output
         */
        Price(double input, double output, @Nullable Double cacheRead, @Nullable Double cacheWrite, @Nullable Double reasoning) {
            this.input = input;
            this.output = output;
            this.cacheRead = cacheRead;
            this.cacheWrite = cacheWrite;
            this.reasoning = reasoning;
        }
    }

    /**
     * The cost parts of one call in US dollars, and the marker that says whether and how it was priced.
     */
    static final class Result {
        String priced;
        final Map<String, Double> parts = new LinkedHashMap<>();

        /**
         * Creates a result with no cost parts yet.
         *
         * @param priced the marker
         */
        Result(@Nonnull String priced) {
            this.priced = priced;
        }

        /**
         * The cost fields of an interaction event: none unless the call was priced, and the optional parts only when
         * above 0.
         *
         * @return the fields in their order
         */
        @Nonnull
        Map<String, Object> fields() {
            Map<String, Object> fields = new LinkedHashMap<>();
            if (!PRICED.equals(priced) && !PRICED_MODALITY_APPROX.equals(priced)) {
                return fields;
            }
            fields.put("cost_input", parts.get("cost_input"));
            fields.put("cost_output", parts.get("cost_output"));
            for (String name : new String[] { "cost_cache_read", "cost_cache_write", "cost_reason", "cost_cache_saved" }) {
                if (parts.get(name) > 0) {
                    fields.put(name, parts.get(name));
                }
            }
            fields.put("cost_total", parts.get("cost_total"));
            return fields;
        }
    }
}
