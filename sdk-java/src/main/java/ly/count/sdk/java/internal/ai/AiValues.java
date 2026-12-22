package ly.count.sdk.java.internal.ai;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Value rules of AI observability: names, endpoint classes, token parts, cut text and previews. The same rules as the
 * other Countly SDKs, so a call reads the same on the dashboard whichever SDK recorded it.
 */
final class AiValues {

    static final String UNKNOWN = "unknown";
    static final String NOT_REPORTED = "not_reported";
    static final String TRUNCATION_MARKER = "\u2026";
    static final String NAME_COMMA = "\uff0c";

    private static final Map<String, String> FINISH_REASONS = new HashMap<>();
    private static final String[][] MODEL_VENDORS = {
        { "openai", "gpt-", "o1", "o3", "o4", "chatgpt", "davinci", "babbage", "text-embedding", "text-davinci" },
        { "anthropic", "claude" },
        { "google", "gemini", "palm", "text-bison" },
        { "cohere", "command", "cohere", "rerank" },
        { "mistral", "mistral", "mixtral", "magistral", "ministral", "codestral" },
        { "meta", "llama", "meta-llama" },
        { "deepseek", "deepseek" },
        { "xai", "grok" },
        { "alibaba", "qwen", "qwq" },
    };
    private static final Set<String> MODEL_ID_PREFIXES = new HashSet<>(Arrays.asList(
        "openai", "azure", "azure_ai", "anthropic", "bedrock", "google", "gemini", "googleai", "google_vertexai", "vertex_ai", "vertexai", "models",
        "cohere", "mistral", "mistralai", "meta", "deepseek", "xai", "alibaba", "accounts", "us", "eu", "apac", "global"));
    private static final String[] REGIONS_WITH_OTHER_PRICES = { "jp.", "au.", "in.", "ca.", "us-gov." };
    private static final Set<String> VENDOR_HOSTS = new HashSet<>(Arrays.asList(
        "api.openai.com", "api.anthropic.com", "generativelanguage.googleapis.com", "api.cohere.com", "api.cohere.ai", "api.mistral.ai",
        "api.deepseek.com", "api.x.ai", "api.groq.com", "api.perplexity.ai", "api.voyageai.com", "api.together.xyz", "api.fireworks.ai"));
    private static final String[] VENDOR_SUFFIXES = {
        ".openai.com", ".anthropic.com", ".googleapis.com", ".cohere.com", ".cohere.ai", ".mistral.ai", ".deepseek.com", ".x.ai", ".groq.com" };
    private static final String[] AZURE_SUFFIXES = { ".openai.azure.com", ".cognitiveservices.azure.com", ".services.ai.azure.com" };
    private static final String[] LOCAL_SUFFIXES = { ".localhost", ".local", ".internal" };
    private static final Set<String> LOCAL_HOSTS = new HashSet<>(Arrays.asList("0.0.0.0", "::", "::1", "0:0:0:0:0:0:0:1"));
    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern IPV6_UNIQUE_LOCAL = Pattern.compile("^f[cd][0-9a-f]{2}:");
    private static final Pattern IPV6_LINK_LOCAL = Pattern.compile("^fe[89ab][0-9a-f]:");
    private static final Pattern MODEL_PREFIX_END = Pattern.compile("[./]");
    private static final Pattern MODEL_VERSION_SUFFIX = Pattern.compile("-v\\d+:\\d+$");
    private static final Pattern MODEL_TAG_SUFFIX = Pattern.compile(":\\d+$");
    private static final String SCHEME_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789+-.";
    static final List<String> INPUT_PARTS = Collections.unmodifiableList(Arrays.asList("cache_read", "cache_write", "input_audio", "input_image"));
    static final List<String> OUTPUT_PARTS = Collections.unmodifiableList(Arrays.asList("reasoning", "output_audio", "output_image"));

    static {
        String[][] reasons = {
            { "stop", "stop" }, { "end_turn", "stop" }, { "stop_sequence", "stop" }, { "complete", "stop" },
            { "length", "length" }, { "max_tokens", "length" },
            { "tool_calls", "tool_calls" }, { "tool_call", "tool_calls" }, { "tool_use", "tool_calls" }, { "function_call", "tool_calls" },
            { "content_filter", "content_filter" }, { "safety", "content_filter" }, { "recitation", "content_filter" },
            { "blocklist", "content_filter" }, { "prohibited_content", "content_filter" }, { "spii", "content_filter" },
            { "error", "error" }, { "malformed_function_call", "error" },
        };
        for (String[] reason : reasons) {
            FINISH_REASONS.put(reason[0], reason[1]);
        }
    }

    private AiValues() {
    }

    /**
     * The normalized finish reason, and the provider's own reason when it maps to "other".
     *
     * @param raw the provider's reason
     * @return the normalized reason and the raw one, which is {@code null} unless the reason is "other"
     */
    @Nonnull
    static String[] normalizeFinishReason(@Nullable String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new String[] { NOT_REPORTED, null };
        }
        String mapped = FINISH_REASONS.get(raw.trim().replace("-", "_").toLowerCase(Locale.ROOT));
        if (mapped != null) {
            return new String[] { mapped, null };
        }
        return new String[] { "other", raw };
    }

    /**
     * The lower case root of a provider ID, up to its first "." or "/".
     *
     * @param provider the provider ID
     * @return the root, {@code null} for no ID
     */
    @Nullable
    static String normalizeProvider(@Nullable String provider) {
        if (provider == null) {
            return null;
        }
        String root = provider.trim().split("\\.", -1)[0].split("/", -1)[0].toLowerCase(Locale.ROOT);
        return root.isEmpty() ? null : root;
    }

    /**
     * A model ID without its vendor and region prefixes or a version suffix, in lower case. Of an ARN only the part
     * after its last "/" is read. The Bedrock regions whose prices are higher keep their prefix, so that no price is
     * found for them.
     *
     * @param model the model ID
     * @return the key to look the price up with
     */
    @Nonnull
    static String normalizeModelKey(@Nonnull String model) {
        String key = model.trim().toLowerCase(Locale.ROOT);
        Matcher prefixEnd = MODEL_PREFIX_END.matcher(key);
        int start = 0;
        while (true) {
            if (key.startsWith("arn:", start)) {
                start = Math.max(start, key.lastIndexOf('/') + 1);
            }
            if (!prefixEnd.find(start) || !MODEL_ID_PREFIXES.contains(key.substring(start, prefixEnd.start()))) {
                break;
            }
            start = prefixEnd.end();
        }
        key = MODEL_VERSION_SUFFIX.matcher(key.substring(start)).replaceFirst("");
        return MODEL_TAG_SUFFIX.matcher(key).replaceFirst("");
    }

    /**
     * The vendor a model name starts with.
     *
     * @param name the lower case model name
     * @return the vendor, {@code null} when it names none
     */
    @Nullable
    private static String vendorOf(@Nonnull String name) {
        for (String[] vendor : MODEL_VENDORS) {
            for (int i = 1; i < vendor.length; i++) {
                if (name.startsWith(vendor[i])) {
                    return vendor[0];
                }
            }
        }
        return null;
    }

    /**
     * The vendor that the start of a model name names.
     *
     * @param model the model name
     * @return the vendor, {@code null} when it names none
     */
    @Nullable
    static String providerFromModel(@Nullable String model) {
        if (model == null || model.trim().isEmpty()) {
            return null;
        }
        String[] parts = model.trim().toLowerCase(Locale.ROOT).split("/", -1);
        String vendor = vendorOf(parts[parts.length - 1]);
        if (vendor != null) {
            return vendor;
        }
        String name = normalizeModelKey(model);
        for (String region : REGIONS_WITH_OTHER_PRICES) {
            if (name.startsWith(region)) {
                name = normalizeModelKey(name.substring(region.length()));
                break;
            }
        }
        return vendorOf(name);
    }

    /**
     * The class of an endpoint and its host name, read from the base URL that a client calls.
     *
     * @param baseUrl the base URL
     * @return the class ("vendor_direct", "azure_openai", "gateway", "local_infra" or "unknown") and the host, which
     *     is {@code null} for "unknown"
     */
    @Nonnull
    static String[] classifyApiHost(@Nullable String baseUrl) {
        String host = baseUrl == null ? null : hostOf(baseUrl);
        if (host == null) {
            return new String[] { UNKNOWN, null };
        }
        if (isLocal(host)) {
            return new String[] { "local_infra", host };
        }
        if (endsWithAny(host, AZURE_SUFFIXES)) {
            return new String[] { "azure_openai", host };
        }
        if (isVendor(host)) {
            return new String[] { "vendor_direct", host };
        }
        return new String[] { "gateway", host };
    }

    /**
     * The host name of a URL, also of one written without a scheme.
     *
     * @param baseUrl the URL
     * @return the host in lower case, {@code null} when it has none or cannot be read
     */
    @Nullable
    static String hostOf(@Nonnull String baseUrl) {
        String raw = baseUrl.trim();
        if (raw.isEmpty()) {
            return null;
        }
        try {
            String host = urlHost(raw);
            if (host == null) {
                int start = 0;
                while (start < raw.length() && raw.charAt(start) == '/') {
                    start++;
                }
                host = urlHost("http://" + raw.substring(start));
            }
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The host of a URL with a scheme and an authority: without credentials, port and IPv6 brackets.
     *
     * @param url the URL
     * @return the host, {@code null} when the URL has no authority
     * @throws IllegalArgumentException for an authority with unbalanced IPv6 brackets
     */
    @Nullable
    private static String urlHost(@Nonnull String url) {
        String rest = url;
        int colon = url.indexOf(':');
        if (colon > 0 && Character.isLetter(url.charAt(0)) && url.charAt(0) < 128) {
            boolean scheme = true;
            for (int i = 0; i < colon; i++) {
                if (SCHEME_CHARS.indexOf(url.charAt(i)) < 0) {
                    scheme = false;
                    break;
                }
            }
            if (scheme) {
                rest = url.substring(colon + 1);
            }
        }
        if (!rest.startsWith("//")) {
            return null;
        }
        int end = rest.length();
        for (char delimiter : new char[] { '/', '?', '#' }) {
            int at = rest.indexOf(delimiter, 2);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        String netloc = rest.substring(2, end);
        boolean open = netloc.indexOf('[') >= 0;
        boolean close = netloc.indexOf(']') >= 0;
        if (open != close) {
            throw new IllegalArgumentException("Invalid IPv6 URL");
        }
        String hostInfo = netloc.substring(netloc.lastIndexOf('@') + 1);
        String host;
        if (hostInfo.startsWith("[")) {
            int bracket = hostInfo.indexOf(']');
            host = bracket < 0 ? hostInfo.substring(1) : hostInfo.substring(1, bracket);
        } else {
            int port = hostInfo.indexOf(':');
            host = port < 0 ? hostInfo : hostInfo.substring(0, port);
        }
        return host.isEmpty() ? null : host;
    }

    /**
     * Whether a host is on this machine or a private network.
     *
     * @param host the host, lower case
     * @return {@code true} for a local host
     */
    private static boolean isLocal(@Nonnull String host) {
        if ("localhost".equals(host) || endsWithAny(host, LOCAL_SUFFIXES) || LOCAL_HOSTS.contains(host)) {
            return true;
        }
        Matcher v4 = IPV4.matcher(host);
        if (v4.matches()) {
            int a = Integer.parseInt(v4.group(1));
            int b = Integer.parseInt(v4.group(2));
            return a == 127 || a == 10 || a == 192 && b == 168 || a == 172 && b >= 16 && b <= 31 || a == 169 && b == 254;
        }
        return IPV6_UNIQUE_LOCAL.matcher(host).find() || IPV6_LINK_LOCAL.matcher(host).find();
    }

    /**
     * Whether a host belongs to a model vendor.
     *
     * @param host the host, lower case
     * @return {@code true} for a vendor's own endpoint
     */
    private static boolean isVendor(@Nonnull String host) {
        if (VENDOR_HOSTS.contains(host)) {
            return true;
        }
        if (host.endsWith(".amazonaws.com")) {
            return host.startsWith("bedrock") || host.contains(".sagemaker.");
        }
        return endsWithAny(host, VENDOR_SUFFIXES);
    }

    /**
     * Whether a text ends with one of the suffixes.
     *
     * @param text the text
     * @param suffixes the suffixes
     * @return {@code true} when one matches
     */
    private static boolean endsWithAny(@Nonnull String text, @Nonnull String[] suffixes) {
        for (String suffix : suffixes) {
            if (text.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Cuts a text to the value size limit, without splitting a character written as two UTF-16 units, the way the
     * SDK cuts other values.
     *
     * @param value the text
     * @param limit the limit, at least 1
     * @return the text, cut when it is longer than the limit
     */
    @Nonnull
    static String truncate(@Nonnull String value, int limit) {
        if (value.length() <= limit) {
            return value;
        }
        int end = limit;
        if (Character.isHighSurrogate(value.charAt(end - 1)) && Character.isLowSurrogate(value.charAt(end))) {
            end = end == 1 ? 2 : end - 1;
        }
        return value.substring(0, end);
    }

    /**
     * Cuts a text to at most the cap in characters, the marker included, counting each character once, emoji too.
     *
     * @param text the text
     * @param cap the most characters
     * @return the cut text, whether it was cut and the length before the cut
     */
    @Nonnull
    static Cut cutText(@Nonnull String text, int cap) {
        int length = text.codePointCount(0, text.length());
        if (length <= cap) {
            return new Cut(text, false, length);
        }
        if (cap <= 1) {
            return new Cut(cap == 1 ? TRUNCATION_MARKER : "", true, length);
        }
        return new Cut(text.substring(0, text.offsetByCodePoints(0, cap - 1)) + TRUNCATION_MARKER, true, length);
    }

    /**
     * The preview of a prompt or an answer: a JSON object or array without its surrounding spaces, any other text as it
     * is, cut to the cap.
     *
     * @param value the text
     * @param cap the most characters
     * @return the preview, {@code null} when there is no text
     */
    @Nullable
    static Cut preview(@Nullable String value, int cap) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        String trimmed = value.trim();
        return cutText(AiJson.isContainer(trimmed) ? trimmed : value, cap);
    }

    /**
     * The text of chat messages for a preview: the text of the user and assistant messages, one per line.
     *
     * @param messages each message as its role and its text
     * @return the text, {@code null} when there is none
     */
    @Nullable
    static String messagesText(@Nonnull List<String[]> messages) {
        StringBuilder out = new StringBuilder();
        for (String[] message : messages) {
            if (message == null || message.length < 2 || message[1] == null || message[1].isEmpty()) {
                continue;
            }
            if (!"user".equals(message[0]) && !"assistant".equals(message[0])) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(message[1]);
        }
        String joined = out.toString().trim();
        return joined.isEmpty() ? null : joined;
    }

    /**
     * A tool argument value as text: a string as it is, any other value as JSON.
     *
     * @param value the value
     * @return the text, {@code null} when JSON cannot hold the value
     */
    @Nullable
    static String paramText(@Nullable Object value) {
        if (value instanceof String) {
            return (String) value;
        }
        return AiJson.write(value);
    }

    /**
     * Joins names with commas, after replacing a comma inside a name, because the server splits at commas.
     *
     * @param names the names
     * @return the joined names
     */
    @Nonnull
    static String joinNames(@Nonnull Iterable<String> names) {
        StringBuilder out = new StringBuilder();
        for (String name : names) {
            if (out.length() > 0) {
                out.append(',');
            }
            out.append(name.replace(",", NAME_COMMA));
        }
        return out.toString();
    }

    /**
     * The names in their first order, each once.
     *
     * @param names the names
     * @return the distinct names
     */
    @Nonnull
    static Set<String> uniqueNames(@Nonnull List<String> names) {
        return new LinkedHashSet<>(names);
    }

    /**
     * A count as the contract allows it: a finite number of at least 0.
     *
     * @param value the value
     * @return the value as a long for a whole number type, as a double otherwise, {@code null} when it is not a count
     */
    @Nullable
    static Number count(@Nullable Number value) {
        Number number = plain(value);
        if (number == null || number.doubleValue() < 0) {
            return null;
        }
        return number;
    }

    /**
     * A number in one of the types a segmentation value can have: a whole number as an integer or a long, a fraction
     * as a double.
     *
     * @param value the value
     * @return the value, {@code null} when it is not a finite number
     */
    @Nullable
    static Number plain(@Nullable Number value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Integer || value instanceof Long) {
            return value;
        }
        if (value instanceof Short || value instanceof Byte) {
            return value.intValue();
        }
        if (value instanceof BigInteger && ((BigInteger) value).bitLength() < 64) {
            return value.longValue();
        }
        double number = value.doubleValue();
        if (Double.isNaN(number) || Double.isInfinite(number)) {
            return null;
        }
        return value instanceof Double ? value : (Number) (value instanceof Float ? Double.parseDouble(value.toString()) : number);
    }

    /**
     * Whether a number is a whole number type.
     *
     * @param value the number
     * @return {@code true} for an integer or a long
     */
    static boolean isWhole(@Nonnull Number value) {
        return value instanceof Integer || value instanceof Long;
    }

    /**
     * The smaller of two counts, in the type of the one returned.
     *
     * @param a a count
     * @param b a count
     * @return the smaller one
     */
    @Nonnull
    private static Number min(@Nonnull Number a, @Nonnull Number b) {
        return a.doubleValue() <= b.doubleValue() ? a : b;
    }

    /**
     * The difference of two counts: a long when both are whole numbers, a double otherwise.
     *
     * @param a a count
     * @param b a count
     * @return a minus b
     */
    @Nonnull
    static Number minus(@Nonnull Number a, @Nonnull Number b) {
        if (isWhole(a) && isWhole(b)) {
            return a.longValue() - b.longValue();
        }
        return a.doubleValue() - b.doubleValue();
    }

    /**
     * The sum of two counts: a long when both are whole numbers and a long can hold it, a double otherwise.
     *
     * @param a a count
     * @param b a count
     * @return a plus b
     */
    @Nonnull
    static Number plus(@Nonnull Number a, @Nonnull Number b) {
        long sum = a.longValue() + b.longValue();
        if (isWhole(a) && isWhole(b) && sum >= 0) {
            return sum;
        }
        return a.doubleValue() + b.doubleValue();
    }

    /**
     * Splits reported token counts into parts that never add up to more than their total: each part is cut to what
     * the earlier ones left. When only one total was reported, the parts of the other one are left out.
     *
     * @param usage the counts, {@code null} for none
     * @return the split counts
     */
    @Nonnull
    static UsageSplit splitUsage(@Nullable AiUsage usage) {
        if (usage == null) {
            return new UsageSplit(false);
        }
        Number totalIn = count(usage.input);
        Number totalOut = count(usage.output);
        if (totalIn == null && totalOut == null) {
            return new UsageSplit(false);
        }
        UsageSplit split = new UsageSplit(true);
        if (totalIn != null) {
            Number[] in = take(totalIn, INPUT_PARTS, usage, split.parts);
            split.input = totalIn;
            split.fresh = in[0];
            split.clamped = in[1].doubleValue() > totalIn.doubleValue();
        }
        if (totalOut != null) {
            Number[] out = take(totalOut, OUTPUT_PARTS, usage, split.parts);
            split.output = totalOut;
            split.outputText = out[0];
            split.clamped = split.clamped || out[1].doubleValue() > totalOut.doubleValue();
        }
        return split;
    }

    /**
     * Takes the parts of one total in order, each cut to what is left.
     *
     * @param total the total
     * @param names the part names, in order
     * @param usage the counts
     * @param parts the parts taken, by name
     * @return what is left of the total, and the sum of the parts as given
     */
    @Nonnull
    private static Number[] take(@Nonnull Number total, @Nonnull List<String> names, @Nonnull AiUsage usage, @Nonnull Map<String, Number> parts) {
        Number left = total;
        Number claimed = 0;
        for (String name : names) {
            Number value = count(part(usage, name));
            if (value == null) {
                continue;
            }
            claimed = plus(claimed, value);
            Number taken = min(value, left);
            parts.put(name, taken);
            left = minus(left, taken);
        }
        return new Number[] { left, claimed };
    }

    /**
     * One part of the token counts by its name.
     *
     * @param usage the counts
     * @param name the name of the part
     * @return the count, {@code null} when it was not reported
     */
    @Nullable
    private static Number part(@Nonnull AiUsage usage, @Nonnull String name) {
        switch (name) {
            case "cache_read":
                return usage.cacheRead;
            case "cache_write":
                return usage.cacheWrite;
            case "input_audio":
                return usage.inputAudio;
            case "input_image":
                return usage.inputImage;
            case "reasoning":
                return usage.reasoning;
            case "output_audio":
                return usage.outputAudio;
            default:
                return usage.outputImage;
        }
    }

    /**
     * A text cut to a cap: the text, whether it was cut, and its full length in characters.
     */
    static final class Cut {
        final String text;
        final boolean truncated;
        final int length;

        /**
         * Keeps the result of a cut.
         *
         * @param text the text after the cut
         * @param truncated whether it was cut
         * @param length the length before the cut, in characters
         */
        Cut(String text, boolean truncated, int length) {
            this.text = text;
            this.truncated = truncated;
            this.length = length;
        }
    }

    /**
     * Token counts split into parts that never overlap. A total that was not reported is {@code null}, and its parts
     * are left out.
     */
    static final class UsageSplit {
        final boolean reported;
        Number input;
        Number output;
        final Map<String, Number> parts = new LinkedHashMap<>();
        Number fresh = 0;
        Number outputText = 0;
        boolean clamped = false;

        /**
         * Creates an empty split.
         *
         * @param reported whether the provider reported any usage
         */
        UsageSplit(boolean reported) {
            this.reported = reported;
        }

        /**
         * The count of one part after the cut.
         *
         * @param name the name of the part
         * @return the count, 0 when it was not reported
         */
        @Nonnull
        Number part(@Nonnull String name) {
            Number value = parts.get(name);
            return value == null ? Integer.valueOf(0) : value;
        }

        /**
         * The usage fields of an interaction event, or none when the provider reported no usage.
         *
         * @return the fields in their order
         */
        @Nonnull
        Map<String, Object> fields() {
            Map<String, Object> fields = new LinkedHashMap<>();
            if (!reported) {
                return fields;
            }
            if (input != null) {
                fields.put("usage_input", input);
                fields.put("usage_input_fresh", fresh);
                putParts(fields, INPUT_PARTS);
            }
            if (output != null) {
                fields.put("usage_output", output);
                putParts(fields, OUTPUT_PARTS);
                if (outputText.doubleValue() != output.doubleValue()) {
                    fields.put("usage_output_text", outputText);
                }
            }
            Number total = plain(plus(input == null ? Integer.valueOf(0) : input, output == null ? Integer.valueOf(0) : output));
            if (total != null) {
                fields.put("usage_total", total);
            }
            return fields;
        }

        /**
         * Adds the parts of one total that were reported.
         *
         * @param fields the fields to add to
         * @param names the names of the parts, in order
         */
        private void putParts(@Nonnull Map<String, Object> fields, @Nonnull List<String> names) {
            for (String name : names) {
                if (parts.containsKey(name)) {
                    fields.put("usage_" + name, parts.get(name));
                }
            }
        }
    }
}
