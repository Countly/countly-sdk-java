package ly.count.sdk.java.internal.ai;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * JSON text of AI values: tool argument values and previews. The order of object keys is kept, so the text matches
 * what the other Countly SDKs send for the same value.
 */
final class AiJson {

    private static final int MAX_LEVELS = 100;
    private static final int MAX_DIGITS = 100;
    private static final BigInteger TOO_LONG = BigInteger.TEN.pow(MAX_DIGITS);

    private AiJson() {
    }

    /**
     * Writes a value as compact JSON text: no spaces, keys in their order, other alphabets as they are, a fraction as
     * the shortest text that reads back the same.
     *
     * @param value a string, number, boolean, map, collection, array or {@code null}
     * @return the text, {@code null} when JSON cannot hold the value: a non-finite number, one of more than 100
     *     digits, more than 100 levels, another type, or a container that throws while it is read
     */
    @Nullable
    static String write(@Nullable Object value) {
        StringBuilder out = new StringBuilder();
        try {
            return write(value, out, new IdentityHashMap<>()) ? out.toString() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * A copy of a value as JSON holds it, which a later change of the value does not reach: an object as a
     * {@link JSONObject}, an array as a {@link JSONArray} and an empty value as {@link JSONObject#NULL}.
     *
     * @param value the value
     * @return the copy, {@code null} when JSON cannot hold the value, or holds it as text that is not read back, like a
     *     fraction with more than 100 digits
     */
    @Nullable
    static Object copy(@Nullable Object value) {
        String text = write(value);
        try {
            return text == null ? null : jsonValue(parse(text));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * A value that was read from JSON text, in the types of the JSON library.
     *
     * @param value the value
     * @return the value to put into a JSON object or array
     */
    @Nonnull
    private static Object jsonValue(@Nullable Object value) {
        if (value instanceof Map) {
            JSONObject object = new JSONObject();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                object.put((String) entry.getKey(), jsonValue(entry.getValue()));
            }
            return object;
        }
        if (value instanceof List) {
            JSONArray array = new JSONArray();
            for (Object item : (List<?>) value) {
                array.put(jsonValue(item));
            }
            return array;
        }
        return value == null ? JSONObject.NULL : value;
    }

    /**
     * Counts what a value is made of.
     *
     * @param value a value from {@link #copy(Object)}
     * @return how many values that is, itself and nested ones included, so 1 for a value that holds no others
     */
    static int countOfValues(@Nullable Object value) {
        int count = 1;
        if (value instanceof JSONArray) {
            for (Object item : (JSONArray) value) {
                count += countOfValues(item);
            }
        } else if (value instanceof JSONObject) {
            for (String name : ((JSONObject) value).keySet()) {
                count += countOfValues(((JSONObject) value).get(name));
            }
        }
        return count;
    }

    /**
     * Writes one value into the text.
     *
     * @param value the value
     * @param out the text so far
     * @param open the containers being written, to refuse one that holds itself and too many levels
     * @return {@code false} when JSON cannot hold the value
     */
    private static boolean write(@Nullable Object value, @Nonnull StringBuilder out, @Nonnull Map<Object, Boolean> open) {
        if (value == null || value == JSONObject.NULL) {
            out.append("null");
        } else if (value instanceof String || value instanceof Character) {
            quote(value.toString(), out);
        } else if (value instanceof Boolean) {
            out.append(value);
        } else if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            out.append(value);
        } else if (value instanceof BigInteger || value instanceof BigDecimal) {
            BigInteger digits = value instanceof BigDecimal ? ((BigDecimal) value).unscaledValue() : (BigInteger) value;
            if (digits.abs().compareTo(TOO_LONG) >= 0 || Double.isInfinite(((Number) value).doubleValue())) {
                return false;
            }
            out.append(value);
        } else if (value instanceof Double || value instanceof Float) {
            double number = value instanceof Float ? Double.parseDouble(value.toString()) : (Double) value;
            if (Double.isNaN(number) || Double.isInfinite(number)) {
                return false;
            }
            out.append(fraction(number));
        } else if (value instanceof Map || value instanceof JSONObject || value instanceof Collection || value instanceof JSONArray || value.getClass().isArray()) {
            return writeContainer(value, out, open);
        } else {
            return false;
        }
        return true;
    }

    /**
     * Writes a container, unless it holds itself or is nested too deep.
     *
     * @param container a map, a collection, an array or a JSON object or array
     * @param out the text so far
     * @param open the containers being written
     * @return {@code false} when JSON cannot hold the container
     */
    private static boolean writeContainer(@Nonnull Object container, @Nonnull StringBuilder out, @Nonnull Map<Object, Boolean> open) {
        if (open.size() >= MAX_LEVELS || open.put(container, Boolean.TRUE) != null) {
            return false;
        }
        boolean written;
        if (container instanceof Map) {
            written = writeObject((Map<?, ?>) container, out, open);
        } else if (container instanceof JSONObject) {
            JSONObject object = (JSONObject) container;
            Map<String, Object> map = new LinkedHashMap<>();
            for (String key : object.keySet()) {
                map.put(key, object.opt(key));
            }
            written = writeObject(map, out, open);
        } else if (container.getClass().isArray()) {
            List<Object> items = new ArrayList<>();
            for (int i = 0; i < Array.getLength(container); i++) {
                items.add(Array.get(container, i));
            }
            written = writeArray(items, out, open);
        } else {
            written = writeArray((Iterable<?>) container, out, open);
        }
        open.remove(container);
        return written;
    }

    /**
     * Writes a map as a JSON object, each key as text.
     *
     * @param map the map
     * @param out the text so far
     * @param open the containers being written
     * @return {@code false} when JSON cannot hold a value of the map
     */
    private static boolean writeObject(@Nonnull Map<?, ?> map, @Nonnull StringBuilder out, @Nonnull Map<Object, Boolean> open) {
        out.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            quote(String.valueOf(entry.getKey()), out);
            out.append(':');
            if (!write(entry.getValue(), out, open)) {
                return false;
            }
        }
        out.append('}');
        return true;
    }

    /**
     * Writes items as a JSON array.
     *
     * @param items the items
     * @param out the text so far
     * @param open the containers being written
     * @return {@code false} when JSON cannot hold an item
     */
    private static boolean writeArray(@Nonnull Iterable<?> items, @Nonnull StringBuilder out, @Nonnull Map<Object, Boolean> open) {
        out.append('[');
        boolean first = true;
        for (Object item : items) {
            if (!first) {
                out.append(',');
            }
            first = false;
            if (!write(item, out, open)) {
                return false;
            }
        }
        out.append(']');
        return true;
    }

    /**
     * Writes text as a JSON string: quotes, backslashes and control characters escaped, other characters as they are.
     *
     * @param text the text
     * @param out the text so far
     */
    private static void quote(@Nonnull String text, @Nonnull StringBuilder out) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                case '\b':
                    out.append("\\b");
                    break;
                case '\f':
                    out.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                    break;
            }
        }
        out.append('"');
    }

    /**
     * Writes a finite fraction the way the other SDKs do: plain digits with at least one decimal between 1e-4 and
     * 1e16, else an exponent with a sign and at least two digits.
     *
     * @param number the number, finite
     * @return the text
     */
    @Nonnull
    static String fraction(double number) {
        if (number == 0) {
            return 1 / number < 0 ? "-0.0" : "0.0";
        }
        BigDecimal exact = new BigDecimal(Double.toString(Math.abs(number))).stripTrailingZeros();
        String digits = exact.unscaledValue().toString();
        int exponent = digits.length() - 1 - exact.scale();
        String sign = number < 0 ? "-" : "";
        if (exponent >= -4 && exponent < 16) {
            String plain = exact.toPlainString();
            return sign + (plain.indexOf('.') < 0 ? plain + ".0" : plain);
        }
        String mantissa = digits.length() == 1 ? digits : digits.charAt(0) + "." + digits.substring(1);
        return sign + mantissa + "e" + (exponent < 0 ? "-" : "+") + String.format(Locale.ROOT, "%02d", Math.abs(exponent));
    }

    /**
     * Reads JSON text that an end user or a model may have written, keeping the order of object keys: an object as a
     * map, an array as a list, a whole number as a long (or a big integer), any other number as a double.
     *
     * @param text the text
     * @return the value, {@code null} for JSON null
     * @throws IllegalArgumentException when the text is not JSON, and when it is nested deeper than 100 levels or
     *     holds a number of more than 100 digits: reading it could exhaust the stack or block the app
     */
    @Nullable
    static Object parse(@Nonnull String text) {
        Reader reader = new Reader(text);
        reader.skipSpace();
        return reader.atEnd(reader.value());
    }

    /**
     * Whether a text is a JSON object or array.
     *
     * @param text the text, already trimmed
     * @return {@code true} for an object or an array
     */
    static boolean isContainer(@Nonnull String text) {
        if (text.isEmpty() || text.charAt(0) != '{' && text.charAt(0) != '[') {
            return false;
        }
        try {
            Object value = parse(text);
            return value instanceof Map || value instanceof List;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Reads one JSON text from start to end.
     */
    private static final class Reader {
        private final String text;
        int pos = 0;
        int level = 0;

        /**
         * Starts reading a text.
         *
         * @param text the text
         */
        Reader(String text) {
            this.text = text;
        }

        /**
         * Checks that only spaces follow a value.
         *
         * @param value the value read
         * @return the value
         * @throws IllegalArgumentException when other text follows
         */
        Object atEnd(Object value) {
            skipSpace();
            if (pos != text.length()) {
                throw new IllegalArgumentException("Unexpected text after the JSON value at " + pos);
            }
            return value;
        }

        /**
         * Moves past spaces, tabs and line breaks.
         */
        void skipSpace() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                pos++;
            }
        }

        /**
         * Reads the value that starts here.
         *
         * @return the value
         */
        Object value() {
            if (pos >= text.length()) {
                throw error("a value");
            }
            char c = text.charAt(pos);
            switch (c) {
                case '{':
                case '[':
                    return container(c);
                case '"':
                    return string();
                case 't':
                    return word("true", Boolean.TRUE);
                case 'f':
                    return word("false", Boolean.FALSE);
                case 'n':
                    return word("null", null);
                case 'N':
                    return word("NaN", Double.NaN);
                case 'I':
                    return word("Infinity", Double.POSITIVE_INFINITY);
                default:
                    if (c == '-' && text.startsWith("-Infinity", pos)) {
                        return word("-Infinity", Double.NEGATIVE_INFINITY);
                    }
                    return number(pos);
            }
        }

        /**
         * Reads the object or array that starts here.
         *
         * @param opening its first character
         * @return the object or array
         */
        Object container(char opening) {
            if (level == MAX_LEVELS) {
                throw error("no more than " + MAX_LEVELS + " levels");
            }
            level++;
            Object container = opening == '{' ? object() : array();
            level--;
            return container;
        }

        /**
         * Reads an object; a key given twice keeps its last value.
         *
         * @return the object
         */
        Map<String, Object> object() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++;
            skipSpace();
            if (peek('}')) {
                pos++;
                return map;
            }
            boolean more = true;
            while (more) {
                skipSpace();
                if (!peek('"')) {
                    throw error("a key");
                }
                String key = string();
                skipSpace();
                expect(':');
                skipSpace();
                map.remove(key);
                map.put(key, value());
                skipSpace();
                more = nextItem();
            }
            expect('}');
            return map;
        }

        /**
         * Reads an array.
         *
         * @return the items
         */
        List<Object> array() {
            List<Object> items = new ArrayList<>();
            pos++;
            skipSpace();
            if (peek(']')) {
                pos++;
                return items;
            }
            boolean more = true;
            while (more) {
                skipSpace();
                items.add(value());
                skipSpace();
                more = nextItem();
            }
            expect(']');
            return items;
        }

        /**
         * Reads a string.
         *
         * @return the text of the string
         */
        String string() {
            StringBuilder out = new StringBuilder();
            pos++;
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c < 0x20) {
                    throw error("no control character in a string");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (pos >= text.length()) {
                    break;
                }
                char escape = text.charAt(pos++);
                switch (escape) {
                    case '"':
                    case '\\':
                    case '/':
                        out.append(escape);
                        break;
                    case 'b':
                        out.append('\b');
                        break;
                    case 'f':
                        out.append('\f');
                        break;
                    case 'n':
                        out.append('\n');
                        break;
                    case 'r':
                        out.append('\r');
                        break;
                    case 't':
                        out.append('\t');
                        break;
                    case 'u':
                        if (pos + 4 > text.length()) {
                            throw error("four hex digits");
                        }
                        try {
                            out.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                        } catch (NumberFormatException e) {
                            throw (IllegalArgumentException) error("four hex digits").initCause(e);
                        }
                        pos += 4;
                        break;
                    default:
                        throw error("a valid escape");
                }
            }
            throw error("the end of the string");
        }

        /**
         * Reads a number.
         *
         * @param start where the number starts
         * @return a long or big integer for a whole number, else a double
         */
        Number number(int start) {
            if (peek('-')) {
                pos++;
            }
            int digits = 1;
            if (peek('0')) {
                pos++;
            } else {
                digits = digits();
            }
            boolean fraction = false;
            if (peek('.')) {
                fraction = true;
                pos++;
                digits += digits();
            }
            if (peek('e') || peek('E')) {
                fraction = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                digits += digits();
            }
            if (digits > MAX_DIGITS) {
                throw error("no more than " + MAX_DIGITS + " digits in a number");
            }
            String literal = text.substring(start, pos);
            if (fraction) {
                return Double.parseDouble(literal);
            }
            BigInteger whole = new BigInteger(literal);
            return whole.bitLength() < 64 ? (Number) whole.longValue() : whole;
        }

        /**
         * Reads a fixed word.
         *
         * @param word the word
         * @param value what it stands for
         * @return the value
         */
        Object word(String word, Object value) {
            if (!text.startsWith(word, pos)) {
                throw error(word);
            }
            pos += word.length();
            return value;
        }

        /**
         * Moves past the comma between two items of an object or an array.
         *
         * @return {@code true} when another item follows
         */
        boolean nextItem() {
            if (peek(',')) {
                pos++;
                return true;
            }
            return false;
        }

        /**
         * Whether the next character is the given one.
         *
         * @param c the character
         * @return {@code true} when it is
         */
        boolean peek(char c) {
            return pos < text.length() && text.charAt(pos) == c;
        }

        /**
         * Moves past the digits that start here, at least one.
         *
         * @return how many there are
         */
        int digits() {
            int start = pos;
            while (pos < text.length() && text.charAt(pos) >= '0' && text.charAt(pos) <= '9') {
                pos++;
            }
            if (pos == start) {
                throw error("a digit");
            }
            return pos - start;
        }

        /**
         * Moves past the given character, which must come next.
         *
         * @param c the character
         */
        void expect(char c) {
            if (!peek(c)) {
                throw error("'" + c + "'");
            }
            pos++;
        }

        /**
         * The error for text that is not JSON.
         *
         * @param expected what was expected
         * @return the error
         */
        IllegalArgumentException error(String expected) {
            return new IllegalArgumentException("Expected " + expected + " at " + pos);
        }
    }
}
