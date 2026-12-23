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
import ly.count.sdk.java.internal.ai.AiToolStatus;
import ly.count.sdk.java.internal.ai.AiToolType;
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
    private final Map<Long, Tool> tools = new TreeMap<>();
    private final Map<String, Outcome> outcomes = new HashMap<>();

    /**
     * A tool call that is put together from its block and the pieces of its input.
     */
    private static final class Tool {
        private JsonNode block;
        private final StringBuilder input = new StringBuilder();
    }

    /**
     * How a tool ended that ran on the server.
     */
    private static final class Outcome {
        private AiToolStatus status;
        private String error;
    }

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
     * Reads a content block: a whole one, or the start of a streamed one.
     *
     * @param block the JSON of the block
     * @param index its place in the message
     */
    private void readBlock(JsonNode block, long index) {
        String type = Json.text(block, "type");
        if ("text".equals(type)) {
            text.add(Json.text(block, "text"));
        } else if ("thinking".equals(type)) {
            thinking.add(Json.text(block, "thinking"));
        } else if (isToolUse(type)) {
            Tool tool = new Tool();
            tool.block = block;
            tools.put(index, tool);
        } else if (type != null && type.endsWith("_tool_result")) {
            outcomes.put(Json.text(block, "tool_use_id"), outcome(block));
        }
    }

    /**
     * Whether a content block is a tool call: of the app, of the server or of an MCP server.
     *
     * @param type the type of the block
     * @return {@code true} for a tool call
     */
    private static boolean isToolUse(String type) {
        return type != null && type.endsWith("tool_use");
    }

    /**
     * How a tool ended that ran on the server.
     *
     * @param result the block of its result
     * @return the outcome
     */
    private static Outcome outcome(JsonNode result) {
        JsonNode content = Json.at(result, "content");
        JsonNode failed = Json.at(result, "is_error");
        String type = Json.text(content, "type");
        Outcome outcome = new Outcome();
        outcome.status = (failed != null && failed.asBoolean()) || (type != null && type.endsWith("_error")) ? AiToolStatus.ERROR : AiToolStatus.SUCCESS;
        if (outcome.status == AiToolStatus.ERROR) {
            String text = Json.linesOf(content);
            String message = text != null ? text : Json.text(content, "error_message");
            outcome.error = message != null ? message : Json.text(content, "error_code");
        }
        return outcome;
    }

    /**
     * What kind of tool a content block calls. A tool of the server searches or reads something, unless its name says that it
     * runs code.
     *
     * @param block the block
     * @param name the name of the tool
     * @return the kind
     */
    private static AiToolType toolType(JsonNode block, String name) {
        String type = Json.text(block, "type");
        if ("mcp_tool_use".equals(type)) {
            return AiToolType.MCP_TOOL_CALL;
        }
        if (!"server_tool_use".equals(type)) {
            return AiToolType.FUNCTION_CALL;
        }
        return name.endsWith("code_execution") ? AiToolType.CODE_INTERPRETER : AiToolType.RETRIEVAL;
    }

    /**
     * The tool calls that have a name, each with its outcome when the same answer has it.
     *
     * @return the tool calls
     */
    private List<AiToolCall> toolCalls() {
        List<AiToolCall> calls = new ArrayList<>();
        for (Tool tool : tools.values()) {
            String name = Json.text(tool.block, "name");
            if (name == null) {
                continue;
            }
            String id = Json.text(tool.block, "id");
            Object arguments = tool.input.length() == 0 ? Json.arguments(Json.at(tool.block, "input")) : AiAdapterCalls.jsonArguments(tool.input.toString());
            AiToolCall call = new AiToolCall(name).setType(toolType(tool.block, name)).setCallId(id).setArguments(arguments);
            Outcome outcome = outcomes.get(id);
            calls.add(outcome == null ? call : call.setStatus(outcome.status).setError(outcome.error));
        }
        return calls;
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
            readBlock(block, index++);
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
            if (isToolUse(Json.text(event, "content_block", "type"))) {
                firstOutput();
            }
            Long index = Json.whole(event, "index");
            readBlock(Json.at(event, "content_block"), index == null ? 0 : index);
        } else if ("content_block_delta".equals(type)) {
            firstOutput();
            String deltaType = Json.text(event, "delta", "type");
            if ("text_delta".equals(deltaType)) {
                text.add(Json.text(event, "delta", "text"));
            } else if ("thinking_delta".equals(deltaType)) {
                thinking.add(Json.text(event, "delta", "thinking"));
            } else if ("input_json_delta".equals(deltaType)) {
                Long index = Json.whole(event, "index");
                Tool tool = tools.get(index == null ? 0L : index);
                String piece = Json.text(event, "delta", "partial_json");
                if (tool != null && piece != null) {
                    tool.input.append(piece);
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
        return new AiInteraction().setModel(model != null ? model : requested).setModelRequested(requested).setProvider(provider(model)).setApiBaseUrl(baseUrl)
            .setStatus(status).setFinishReason(stopReason).setError(error).setUsage(counts).setLatencyMs(latencyMs()).setTimeToFirstTokenMs(ttftMs())
            .setResponseId(messageId).setRequestConfig(requestConfig("max_tokens")).setTools(toolCalls()).setTextInput(Json.promptText(Json.at(request, "messages")))
            .setTextOutput(text.text()).setTextReasoning(thinking.text());
    }
}
