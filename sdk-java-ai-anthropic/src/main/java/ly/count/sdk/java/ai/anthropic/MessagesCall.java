package ly.count.sdk.java.ai.anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import ly.count.sdk.java.internal.ai.AiStatus;
import ly.count.sdk.java.internal.ai.AiToolCall;
import ly.count.sdk.java.internal.ai.AiUsage;

/**
 * One message call, with or without a stream.
 */
final class MessagesCall extends ObservedCall {

    private String model;
    private String messageId;
    private String stopReason;
    private final Map<String, Long> usage = new HashMap<>();
    private Long thinkingTokens;
    private final TextBuffer text = new TextBuffer();
    private final TextBuffer thinking = new TextBuffer();
    private final Map<Long, Object[]> tools = new TreeMap<>();

    /**
     * Starts the timer of a message call.
     *
     * @param start the start of the call, with its user and its run
     * @param request the JSON of the request body
     * @param baseUrl the base URL of the client
     * @param stream whether the answer is streamed
     */
    MessagesCall(AiStartedCall start, JsonNode request, String baseUrl, boolean stream) {
        super(start, request, baseUrl, stream);
    }

    /**
     * Reads the token counts of the input.
     *
     * @param node the usage object of a message or of a stream event
     */
    private void readInputUsage(JsonNode node) {
        for (String name : new String[] { "input_tokens", "cache_read_input_tokens", "cache_creation_input_tokens" }) {
            Long value = Json.whole(node, name);
            if (value != null) {
                usage.put(name, value);
            }
        }
    }

    /**
     * Reads the token counts of the input and of the output.
     *
     * @param node the usage object of a message or of a stream event
     */
    private void readUsage(JsonNode node) {
        readInputUsage(node);
        Long output = Json.whole(node, "output_tokens");
        if (output != null) {
            usage.put("output_tokens", output);
        }
        thinkingTokens = Json.whole(node, "output_tokens_details", "thinking_tokens");
    }

    /**
     * Reads a complete message: its model, stop reason, usage, text, thinking and tool calls.
     *
     * @param message the JSON of the message
     */
    @Override
    void collectResult(JsonNode message) {
        String messageModel = Json.text(message, "model");
        model = messageModel != null ? messageModel : model;
        String id = Json.text(message, "id");
        messageId = id != null ? id : messageId;
        String reason = Json.text(message, "stop_reason");
        stopReason = reason != null ? reason : stopReason;
        readUsage(Json.at(message, "usage"));
        long index = 0;
        for (JsonNode block : Json.items(message, "content")) {
            String type = Json.text(block, "type");
            if ("text".equals(type)) {
                text.add(Json.text(block, "text"));
            } else if ("thinking".equals(type)) {
                thinking.add(Json.text(block, "thinking"));
            } else if ("tool_use".equals(type)) {
                tools.put(index, new Object[] { Json.text(block, "name"), Json.text(block, "id"), Json.arguments(Json.at(block, "input")) });
            }
            index++;
        }
    }

    /**
     * Reads one stream event; the input of a tool call is put together from its pieces.
     *
     * @param event the JSON of the event
     */
    @Override
    void collectItem(JsonNode event) {
        String type = Json.text(event, "type");
        if ("message_start".equals(type)) {
            model = Json.text(event, "message", "model");
            messageId = Json.text(event, "message", "id");
            // the output count is a placeholder here, the real one comes with message_delta
            readInputUsage(Json.at(event, "message", "usage"));
        } else if ("content_block_start".equals(type)) {
            if ("tool_use".equals(Json.text(event, "content_block", "type"))) {
                firstOutput();
                Long index = Json.whole(event, "index");
                tools.put(index == null ? 0L : index, new Object[] { Json.text(event, "content_block", "name"), Json.text(event, "content_block", "id"), new StringBuilder() });
            }
        } else if ("content_block_delta".equals(type)) {
            firstOutput();
            String deltaType = Json.text(event, "delta", "type");
            if ("text_delta".equals(deltaType)) {
                text.add(Json.text(event, "delta", "text"));
            } else if ("thinking_delta".equals(deltaType)) {
                thinking.add(Json.text(event, "delta", "thinking"));
            } else if ("input_json_delta".equals(deltaType)) {
                Long index = Json.whole(event, "index");
                Object[] tool = tools.get(index == null ? 0L : index);
                String piece = Json.text(event, "delta", "partial_json");
                if (tool != null && tool[2] instanceof StringBuilder && piece != null) {
                    ((StringBuilder) tool[2]).append(piece);
                }
            }
        } else if ("message_delta".equals(type)) {
            String reason = Json.text(event, "delta", "stop_reason");
            if (reason != null) {
                stopReason = reason;
                state(AiStatus.SUCCESS, null);
            }
            readUsage(Json.at(event, "usage"));
        } else if ("message_stop".equals(type)) {
            state(AiStatus.SUCCESS, null);
            over();
        }
    }

    /**
     * Builds the interaction of the message call: the input count holds the cache reads and writes too.
     *
     * @param status the outcome
     * @param error the error message, {@code null} for none
     * @return the interaction
     */
    @Override
    AiInteraction build(AiStatus status, String error) {
        String requested = Json.text(request, "model");
        AiUsage counts = null;
        if (usage.containsKey("input_tokens") || usage.containsKey("output_tokens")) {
            Long fresh = usage.get("input_tokens");
            Long cacheRead = usage.get("cache_read_input_tokens");
            Long cacheWrite = usage.get("cache_creation_input_tokens");
            Long input = fresh == null ? null : Long.valueOf(fresh + (cacheRead == null ? 0 : cacheRead) + (cacheWrite == null ? 0 : cacheWrite));
            counts = new AiUsage().setInput(input).setOutput(usage.get("output_tokens")).setReasoning(thinkingTokens).setCacheRead(cacheRead).setCacheWrite(cacheWrite);
        }
        List<AiToolCall> calls = new ArrayList<>();
        for (Object[] entry : tools.values()) {
            String name = (String) entry[0];
            if (name == null || name.isEmpty()) {
                continue;
            }
            Object arguments = entry[2] instanceof StringBuilder ? AiAdapterCalls.jsonArguments(entry[2].toString()) : entry[2];
            calls.add(new AiToolCall(name).setCallId((String) entry[1]).setArguments(arguments));
        }
        return new AiInteraction().setModel(model != null ? model : requested).setModelRequested(requested).setProvider(provider(model)).setApiBaseUrl(baseUrl)
            .setStatus(status).setFinishReason(stopReason).setError(error).setUsage(counts).setLatencyMs(latencyMs()).setTimeToFirstTokenMs(ttftMs())
            .setResponseId(messageId).setRequestConfig(requestConfig("max_tokens")).setTools(calls).setTextInput(Json.promptText(Json.at(request, "messages")))
            .setTextOutput(text.text()).setTextReasoning(thinking.text());
    }
}
