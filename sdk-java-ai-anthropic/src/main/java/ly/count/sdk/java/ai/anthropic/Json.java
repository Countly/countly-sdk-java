package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.ObjectMappers;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;

/**
 * Reads the library's requests and answers as the JSON the API exchanges, so the adapter follows the API's field
 * names rather than the library's classes.
 */
final class Json {

    private Json() {
    }

    /**
     * The JSON of a library object, as the library writes it.
     *
     * @param value a request body, an answer or a stream item
     * @return the JSON, {@code null} when the value cannot be written
     */
    static JsonNode tree(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return ObjectMappers.jsonMapper().valueToTree(value);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            return null;
        }
    }

    /**
     * The JSON body of a request.
     *
     * @param params the library's request, of any service
     * @return the JSON, {@code null} when it cannot be read
     */
    static JsonNode request(Object params) {
        try {
            return tree(params.getClass().getMethod("_body").invoke(params));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Follows a path of object fields and array positions.
     *
     * @param node the start
     * @param path field names, or positions as integers
     * @return the node at the end, {@code null} when a step is missing or JSON null
     */
    static JsonNode at(JsonNode node, Object... path) {
        JsonNode current = node;
        for (Object step : path) {
            if (current == null) {
                return null;
            }
            current = step instanceof Integer ? current.get((Integer) step) : current.get((String) step);
        }
        return current == null || current.isNull() || current.isMissingNode() ? null : current;
    }

    /**
     * A text value.
     *
     * @param node the start
     * @param path field names, or positions as integers
     * @return the text, {@code null} when it is not text
     */
    static String text(JsonNode node, Object... path) {
        JsonNode value = at(node, path);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    /**
     * A whole number.
     *
     * @param node the start
     * @param path field names, or positions as integers
     * @return the number, {@code null} when it is not a whole number
     */
    static Long whole(JsonNode node, Object... path) {
        JsonNode value = at(node, path);
        return value != null && value.isIntegralNumber() ? value.asLong() : null;
    }

    /**
     * A number.
     *
     * @param node the start
     * @param path field names, or positions as integers
     * @return the number, {@code null} when it is not a number
     */
    static Number number(JsonNode node, Object... path) {
        JsonNode value = at(node, path);
        if (value == null || !value.isNumber()) {
            return null;
        }
        return value.isIntegralNumber() ? (Number) value.asLong() : (Number) value.asDouble();
    }

    /**
     * The items of an array.
     *
     * @param node the start
     * @param path field names, or positions as integers
     * @return the items, empty when it is not an array
     */
    static List<JsonNode> items(JsonNode node, Object... path) {
        List<JsonNode> items = new ArrayList<>();
        JsonNode value = at(node, path);
        if (value != null && value.isArray()) {
            value.forEach(items::add);
        }
        return items;
    }

    /**
     * Tool arguments: JSON text as a map, a JSON object as a map, any other value as it is.
     *
     * @param value the arguments
     * @return the arguments for the SDK
     */
    static Object arguments(JsonNode value) {
        if (value == null) {
            return null;
        }
        if (value.isTextual()) {
            return AiAdapterCalls.jsonArguments(value.asText());
        }
        return AiAdapterCalls.jsonArguments(value.toString());
    }

    /**
     * The text of a message content: the text itself, or the text parts of a list, one space apart.
     *
     * @param content the content
     * @return the text, {@code null} when there is none
     */
    static String contentText(JsonNode content) {
        if (content == null) {
            return null;
        }
        if (content.isTextual()) {
            return content.asText();
        }
        StringBuilder out = new StringBuilder();
        for (JsonNode part : items(content)) {
            String type = text(part, "type");
            String text = text(part, "text");
            if (("text".equals(type) || "input_text".equals(type) || "output_text".equals(type)) && text != null && !text.isEmpty()) {
                if (out.length() > 0) {
                    out.append(' ');
                }
                out.append(text);
            }
        }
        return out.toString();
    }

    /**
     * The preview text of a prompt: text as it is, or the user and assistant messages of a list.
     *
     * @param input the prompt or the messages
     * @return the text, {@code null} when there is none
     */
    static String promptText(JsonNode input) {
        if (input == null) {
            return null;
        }
        if (input.isTextual()) {
            return input.asText();
        }
        List<String[]> messages = new ArrayList<>();
        for (JsonNode message : items(input)) {
            messages.add(new String[] { text(message, "role"), contentText(at(message, "content")) });
        }
        return AiAdapterCalls.messagesText(messages);
    }
}
