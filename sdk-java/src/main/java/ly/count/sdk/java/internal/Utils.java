package ly.count.sdk.java.internal;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Utility class
 */

public class Utils {
    public static final String UTF8 = "UTF-8";
    public static final String CRLF = "\r\n";
    public static final char[] BASE_16 = "0123456789ABCDEF".toCharArray();
    static final int REQUEST_COMPRESSION_MIN_BYTES = 1024;
    // the server refuses a compressed body that is larger than this once decoded
    static final int REQUEST_COMPRESSION_MAX_BYTES = 1024 * 1024;

    /**
     * Joins objects with a separator
     *
     * @param objects objects to join
     * @param separator separator to use
     * @return resulting string
     */
    public static <T> String join(Collection<T> objects, String separator) {
        StringBuilder sb = new StringBuilder();
        Iterator<T> iter = objects.iterator();
        while (iter.hasNext()) {
            sb.append(iter.next());
            if (iter.hasNext()) {
                sb.append(separator);
            }
        }
        return sb.toString();
    }

    /**
     * URLDecoder wrapper to remove try-catch
     *
     * @param str string to decode
     * @return url-decoded {@code str}, empty string if decoding failed
     */
    public static String urldecode(String str) {
        try {
            return URLDecoder.decode(str, UTF8);
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Get fields declared by class and its superclasses filtering test-related which
     * contain $ in their name
     *
     * @param cls class to check
     * @param goUp whether to return parent class fields as well
     * @return list of declared fields
     */
    public static List<Field> reflectiveGetDeclaredFields(Class<?> cls, boolean goUp) {
        return reflectiveGetDeclaredFields(new ArrayList<>(), cls, goUp);
    }

    public static List<Field> reflectiveGetDeclaredFields(List<Field> list, Class<?> cls, boolean goUp) {
        List<Field> curr = new ArrayList<>(Arrays.asList(cls.getDeclaredFields()));
        for (int i = 0; i < curr.size(); i++) {
            if (curr.get(i).getName().contains("$")) {
                curr.remove(i);
                i--;
            }
        }
        list.addAll(curr);
        if (goUp && cls.getSuperclass() != null) {
            reflectiveGetDeclaredFields(list, cls.getSuperclass(), goUp);
        }
        return list;
    }

    /**
     * StringUtils.isEmpty replacement.
     *
     * @param str string to check
     * @return true if null or empty string, false otherwise
     */
    public static boolean isEmptyOrNull(String str) {
        return str == null || str.isEmpty();
    }

    /**
     * StringUtils.isNotEmpty replacement.
     *
     * @param str string to check
     * @return false if null or empty string, true otherwise
     */
    public static boolean isNotEmpty(String str) {
        return !isEmptyOrNull(str);
    }

    public static boolean isNotEqual(Object a, Object b) {
        return !isEqual(a, b);
    }

    public static boolean isEqual(Object a, Object b) {
        if (a == null || b == null || a == b) {
            return a == b;
        }
        return a.equals(b);
    }

    public static boolean contains(String string, String part) {
        if (string == null) {
            return false;
        } else if (part == null) {
            return false;
        } else {
            return string.contains(part);
        }
    }

    /**
     * URLEncoder wrapper to remove try-catch
     * this class is for the test purposes
     *
     * @param str string to encode
     * @param encoding encoding to use (for testing)
     * @return url-encoded {@code str}
     */
    protected static String urlencode(final String str, Log L, final String encoding) {
        try {
            return URLEncoder.encode(wholeCharacters(str), encoding);
        } catch (UnsupportedEncodingException e) {
            if (L != null) {
                L.e("[Utils] urlencode, No " + encoding + " encoding?" + e);
            }
            return "";
        }
    }

    /**
     * Text that UTF-8 can hold. An emoji, like many other characters, is two chars in Java; one of them without the
     * other, as a cut in the middle leaves it, becomes U+FFFD.
     *
     * @param text the text
     * @return the text, the same instance when it has no half of a character
     */
    @Nonnull
    static String wholeCharacters(@Nonnull final String text) {
        StringBuilder fixed = null;
        int i = 0;
        while (i < text.length()) {
            // a char that is one half by itself comes back as it is, a whole character as one number above the halves
            int character = text.codePointAt(i);
            if (character >= Character.MIN_SURROGATE && character <= Character.MAX_SURROGATE) {
                if (fixed == null) {
                    fixed = new StringBuilder(text);
                }
                fixed.setCharAt(i, '\uFFFD');
            }
            i += Character.charCount(character);
        }
        return fixed == null ? text : fixed.toString();
    }

    /**
     * URLEncoder wrapper to remove try-catch
     *
     * @param str string to encode
     * @return url-encoded {@code str}
     */
    public static String urlencode(final String str, Log L) {
        return urlencode(str, L, UTF8);
    }

    /**
     * Calculate digest (SHA-1, SHA-256, etc.) hash of the string provided
     *
     * @param digestName digest name like {@code "SHA-256"}, must be supported by Java, see {@link MessageDigest}
     * @param string string to hash
     * @return hash of the string or null in case of error
     */
    public static String digestHex(final String digestName, final String string, Log L) {
        try {
            MessageDigest digest = MessageDigest.getInstance(digestName);
            byte[] bytes = string.getBytes(StandardCharsets.UTF_8);
            digest.update(bytes, 0, bytes.length);
            return hex(digest.digest());
        } catch (Throwable e) {
            if (L != null) {
                L.e("[Utils] digestHex, Cannot calculate sha1" + " / " + e);
            }
            return null;
        }
    }

    /**
     * Compresses a request body with gzip, for sending it with the compression marker as the URL query.
     *
     * @param body the url encoded request body, checksum included
     * @param L logger
     * @return the gzip bytes, or an empty array when the body is smaller than
     * {@link #REQUEST_COMPRESSION_MIN_BYTES} or larger than {@link #REQUEST_COMPRESSION_MAX_BYTES},
     * compressing fails, or the result is not smaller than the body
     */
    static byte[] gzipRequestBody(String body, Log L) {
        byte[] plain = body.getBytes(StandardCharsets.UTF_8);
        if (plain.length < REQUEST_COMPRESSION_MIN_BYTES || plain.length > REQUEST_COMPRESSION_MAX_BYTES) {
            return new byte[0];
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(plain.length / 2);
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(plain);
        } catch (IOException e) {
            L.d("[Utils] gzipRequestBody, compressing failed, the body is sent uncompressed: [" + e + "]");
            return new byte[0];
        }

        byte[] compressed = out.toByteArray();
        return compressed.length < plain.length ? compressed : new byte[0];
    }

    /**
     * Get hexadecimal string representation of a byte array
     *
     * @param bytes array of bytes to convert
     * @return hex string of the byte array in lower case, if null or empty returns empty string
     */
    public static String hex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        char[] hexChars = new char[bytes.length * 2];
        for (int j = 0; j < bytes.length; j++) {
            int v = bytes[j] & 0xFF;
            hexChars[j * 2] = BASE_16[v >>> 4];
            hexChars[j * 2 + 1] = BASE_16[v & 0x0F];
        }
        return new String(hexChars).toLowerCase(Locale.ROOT);
    }

    /**
     * Read stream into a byte array
     *
     * @param stream input to read
     * @return stream contents or {@code null} in case of error
     */
    public static byte[] readStream(InputStream stream, Log L) {
        if (stream == null) {
            return null;
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            byte[] buffer = new byte[1024];
            int len;
            while ((len = stream.read(buffer)) != -1) {
                bytes.write(buffer, 0, len);
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            if (L != null) {
                L.e("[Utils] readStream, Couldn't read stream" + e);
            }
            return null;
        } finally {
            try {
                bytes.close();
                stream.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public static String trimKey(final int limit, final String key, Log logger) {
        String k = key;
        if (key.length() > limit) {
            logger.d("[Utils] RecordEventInternal : Max allowed key length is " + limit);
            k = key.substring(0, limit);
        }
        return k;
    }

    public static String trimValue(final int limit, final String fieldName, final String value, Log logger) {
        String v = value;
        if (value != null && value.length() > limit) {
            logger.d("[Utils] TrimValue : Max allowed '" + fieldName + "' length is " + limit + ". " + value + " will be truncated.");
            v = value.substring(0, limit);
        }

        return v;
    }

    public static String[] trimValues(final int limit, final String[] values, Log logger) {
        for (int i = 0; i < values.length; ++i) {
            if (values[i].length() > limit) {
                logger.d("[Utils] TrimKey : Max allowed value length is " + limit + ". " + values[i] + " will be truncated.");
                values[i] = values[i].substring(0, limit);
            }
        }

        return values;
    }

    public static Map<String, String> fixSegmentKeysAndValues(final int keyLength, final int valueLength, final Map<String, String> segments, Log logger) {
        if (segments == null || segments.isEmpty()) {
            return segments;
        }

        Map<String, String> segmentation = new ConcurrentHashMap<>();

        for (Map.Entry<String, String> entry : segments.entrySet()) {
            String k = entry.getKey();
            String v = entry.getValue();
            if (isEmptyOrNull(k) || v == null) {
                continue;
            }

            k = trimKey(keyLength, k, logger);
            v = trimValue(valueLength, k, v, logger);

            segmentation.put(k, v);
        }
        return segmentation;
    }

    /**
     * Given value is valid if it is one of the following types: <br>
     * Boolean, Integer, Long, String, Double, Float, BigDecimal, BigInteger <br>
     * and, for a number, if it is finite <br>
     * <br>
     * If value is null returns false
     *
     * @param value to check
     * @return true if value is valid, false otherwise
     */
    public static boolean isValidDataType(Object value) {
        if (value == null || !fitsJson(value)) {
            return false;
        }

        return
            value instanceof Boolean ||
                value instanceof Integer ||
                value instanceof Long ||
                value instanceof String ||
                value instanceof Double ||
                value instanceof BigDecimal ||
                value instanceof BigInteger ||
                value instanceof Float;
    }

    /**
     * Whether JSON can hold a value. A number that is not finite and an entry of a map without a key cannot be sent,
     * neither alone nor in a map, a collection or an array, however deep.
     *
     * @param value the value, {@code null} for none
     * @return {@code false} when it is or holds something that cannot be sent
     */
    static boolean fitsJson(@Nullable final Object value) {
        if (isNotFinite(value)) {
            return false;
        }
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            return map.keySet().stream().allMatch(Objects::nonNull) && map.values().stream().allMatch(Utils::fitsJson);
        }
        Collection<?> items = itemsOf(value);
        return items == null || items.stream().allMatch(Utils::fitsJson);
    }

    /**
     * A value without what JSON cannot hold, see {@link #fitsJson(Object)}. Everything next to that stays, and the given
     * maps, collections and arrays are not changed.
     *
     * @param value the value, {@code null} for none
     * @return the value itself when all of it can be sent, else a copy without the rest, {@code null} for a number that is
     *     not finite
     */
    @Nullable
    static Object fitForJson(@Nullable final Object value) {
        if (fitsJson(value)) {
            return value;
        }
        if (isNotFinite(value)) {
            return null;
        }
        if (value instanceof Map) {
            Map<Object, Object> kept = new LinkedHashMap<>((Map<?, ?>) value);
            kept.keySet().removeIf(Objects::isNull);
            kept.values().removeIf(Utils::isNotFinite);
            kept.replaceAll((name, item) -> fitForJson(item));
            return kept;
        }
        List<Object> kept = new ArrayList<>(itemsOf(value));
        kept.removeIf(Utils::isNotFinite);
        kept.replaceAll(Utils::fitForJson);
        return value instanceof Object[] ? kept.toArray() : kept;
    }

    /**
     * The items of a collection or an array.
     *
     * @param value the value
     * @return the items, {@code null} for any other value
     */
    @Nullable
    private static Collection<?> itemsOf(@Nullable final Object value) {
        if (value instanceof Collection) {
            return (Collection<?>) value;
        }
        if (value instanceof Object[]) {
            return Arrays.asList((Object[]) value);
        }
        if (value instanceof double[]) {
            return Arrays.stream((double[]) value).boxed().collect(Collectors.toList());
        }
        if (value instanceof float[]) {
            List<Object> items = new ArrayList<>();
            for (float item : (float[]) value) {
                items.add(item);
            }
            return items;
        }
        return null;
    }

    /**
     * Read file content using UTF-8 encoding into a string and
     * append lines to a "StringBuilder" and return it
     * If file doesn't exist, return empty string
     *
     * @param file to read
     * @param logger to log errors
     * @return file contents or empty string
     * @throws IOException if file exists but couldn't be read
     */
    public static String readFileContent(File file, Log logger) throws IOException {
        StringBuilder fileContent = new StringBuilder();

        if (!file.exists()) {
            logger.v("[Utils] readFileContent : File doesn't exist: " + file.getAbsolutePath() + ". returning empty string");
            return fileContent.toString();
        }

        if (!file.canRead()) {
            logger.v("[Utils] readFileContent : File exists but can't be read: " + file.getAbsolutePath() + ". returning empty string");
            return fileContent.toString();
        }

        try (BufferedReader reader = Files.newBufferedReader(file.toPath())) {
            String line;
            while ((line = reader.readLine()) != null) {
                fileContent.append(line);
            }
        }

        return fileContent.toString();
    }

    public static class Base64 {
        public static String encode(byte[] bytes) {
            return java.util.Base64.getEncoder().encodeToString(bytes);
        }

        public static String encode(String string) {
            return encode(string.getBytes(StandardCharsets.UTF_8));
        }

        public static byte[] decode(String string, Log L) {
            byte[] res = null;
            try {
                res = java.util.Base64.getDecoder().decode(string);
            } catch (IllegalArgumentException e) {
                //should not get here
                if (L != null) {
                    L.e("[Utils] [Base64] decode, Error while decoding base64 string, " + e);
                }
            }
            return res;
        }

        public static String decodeToString(String string, Log L) {
            byte[] result = decode(string, L);
            if (result == null) {
                return null;
            }
            return new String(decode(string, L), StandardCharsets.UTF_8);
        }
    }

    /**
     * Check whether given string is a valid URL or not
     *
     * @param url to validate
     * @return true if it is a valid url by RFC2396
     */
    public static boolean isValidURL(String url) {
        try {
            new java.net.URL(url).toURI();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Creates a crypto-safe SHA-256 hashed random value
     *
     * @return returns a random string value
     */
    public static String safeRandomVal() {
        long timestamp = System.currentTimeMillis();
        SecureRandom random = new SecureRandom();
        byte[] value = new byte[6];
        random.nextBytes(value);
        String b64Value = Utils.Base64.encode(value);
        return b64Value + timestamp;
    }

    /**
     * Removes what cannot be sent from segments: an entry without a key, a value that is no string, number, boolean or
     * list of them, and such an item of a list. A list or an array is replaced with a new list of its valid items, so that
     * a later change of the given one has no effect, and is removed when it has none.
     *
     * @param segments to check, changed in place
     * @param L logger
     */
    public static void removeInvalidDataFromSegments(Map<String, Object> segments, Log L) {

        if (segments == null || segments.isEmpty()) {
            return;
        }

        for (String key : new ArrayList<>(segments.keySet())) {
            Object value = segments.get(key);
            if (key != null && isSendable(value)) {
                continue;
            }

            List<Object> items = key == null ? Collections.emptyList() : listItems(value);
            List<Object> validItems = items.stream().filter(Utils::isSendable).collect(Collectors.toList());
            if (validItems.isEmpty() || validItems.size() < items.size()) {
                L.w("[Utils] removeInvalidDataFromSegments, In segmentation Data type '" + value + "' of item '" + key + "' isn't valid.");
                L.recordLogCode("w206");
            }

            if (validItems.isEmpty()) {
                segments.remove(key);
            } else {
                segments.put(key, validItems);
            }
        }
    }

    /**
     * The items of a list or an array.
     *
     * @param value any value
     * @return the items in a new list, an empty one when the value is no list and no array
     */
    private static List<Object> listItems(Object value) {
        if (value instanceof Collection) {
            return new ArrayList<>((Collection<?>) value);
        }

        List<Object> items = new ArrayList<>();
        if (value != null && value.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(value); i++) {
                items.add(Array.get(value, i));
            }
        }
        return items;
    }

    /**
     * Whether a value can be sent in a segmentation, on its own or as an item of a list.
     *
     * @param value the value
     * @return true if it is of a valid type and, as a number, finite
     */
    private static boolean isSendable(Object value) {
        return isValidDataType(value) && !isNotFinite(value);
    }

    /**
     * Whether a value is a number that JSON does not have. One of them breaks the whole request it is in.
     *
     * @param value any value
     * @return true for NaN and infinity
     */
    static boolean isNotFinite(@Nullable Object value) {
        return value instanceof Double && !Double.isFinite((Double) value) || value instanceof Float && !Float.isFinite((Float) value);
    }
}
