package ly.count.sdk.java.ai.openai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import ly.count.sdk.java.internal.ai.AiStatus;
import ly.count.sdk.java.internal.ai.AiToolCall;
import ly.count.sdk.java.internal.ai.AiUsage;

/**
 * One chat completion, with or without a stream.
 */
final class ChatCall extends ObservedCall {

    private String model;
    private String responseId;
    private String finishReason;
    private AiUsage usage;
    private final TextBuffer text = new TextBuffer();
    private final TextBuffer reasoning = new TextBuffer();
    private final List<Tool> tools = new ArrayList<>();
    private final Map<Long, Tool> openTools = new HashMap<>();

    /**
     * A tool call that is put together from its pieces.
     */
    private static final class Tool {
        private String id;
        private String name;
        private JsonNode object;
        private final StringBuilder text = new StringBuilder();
    }

    /**
     * Starts the timer of a chat completion.
     *
     * @param start the start of the call, with its user and its run
     * @param request the JSON of the request body
     * @param baseUrl the base URL of the client
     * @param stream whether the answer is streamed
     */
    ChatCall(AiStartedCall start, JsonNode request, String baseUrl, boolean stream) {
        super(start, request, baseUrl, stream);
    }

    /**
     * Reads the token counts of an answer or of the last chunk of a stream.
     *
     * @param node the usage object
     */
    private void readUsage(JsonNode node) {
        if (node == null) {
            return;
        }
        usage = new AiUsage().setInput(Json.whole(node, "prompt_tokens")).setOutput(Json.whole(node, "completion_tokens"))
            .setCacheRead(Json.whole(node, "prompt_tokens_details", "cached_tokens"))
            .setCacheWrite(Json.whole(node, "prompt_tokens_details", "cache_write_tokens"))
            .setInputAudio(Json.whole(node, "prompt_tokens_details", "audio_tokens")).setInputImage(Json.whole(node, "prompt_tokens_details", "image_tokens"))
            .setReasoning(Json.whole(node, "completion_tokens_details", "reasoning_tokens"))
            .setOutputAudio(Json.whole(node, "completion_tokens_details", "audio_tokens"));
    }

    /**
     * The first choice of an answer or of a chunk: a chunk of a call with several choices can hold only another one.
     *
     * @param answer the JSON of the answer or the chunk
     * @return the choice, {@code null} when it is not there
     */
    private static JsonNode firstChoice(JsonNode answer) {
        for (JsonNode choice : Json.items(answer, "choices")) {
            if (Json.stated(choice, "index") == null) {
                return choice;
            }
        }
        return null;
    }

    /**
     * The reasoning text that OpenAI compatible servers add to a message or to a piece of one.
     *
     * @param message the JSON of the message
     * @return the text, {@code null} for none
     */
    private static String reasoningOf(JsonNode message) {
        String text = Json.text(message, "reasoning_content");
        return text != null ? text : Json.text(message, "reasoning");
    }

    /**
     * Reads a whole tool call, or a piece of the one that has this index in the stream. A piece with another ID starts a new
     * call: some servers stream every call under index 0.
     *
     * @param piece the JSON of the call
     * @param index its index
     */
    private void readTool(JsonNode piece, long index) {
        String id = Json.text(piece, "id");
        Tool tool = openTools.get(index);
        if (tool == null || (id != null && tool.id != null && !id.equals(tool.id))) {
            tool = new Tool();
            openTools.put(index, tool);
            tools.add(tool);
        }
        boolean custom = Json.at(piece, "custom") != null;
        JsonNode called = Json.at(piece, custom ? "custom" : "function");
        String name = Json.text(called, "name");
        JsonNode arguments = Json.at(called, custom ? "input" : "arguments");
        tool.id = id != null ? id : tool.id;
        tool.name = name != null ? name : tool.name;
        if (arguments != null && arguments.isTextual()) {
            tool.text.append(arguments.asText());
        } else if (arguments != null) {
            tool.object = arguments;
        }
    }

    /**
     * The tool calls that have a name, in the order they came.
     *
     * @return the tool calls
     */
    private List<AiToolCall> toolCalls() {
        List<AiToolCall> calls = new ArrayList<>();
        for (Tool tool : tools) {
            if (tool.name != null) {
                Object arguments = tool.object != null && tool.text.length() == 0 ? Json.arguments(tool.object) : AiAdapterCalls.jsonArguments(tool.text.toString());
                calls.add(new AiToolCall(tool.name).setCallId(tool.id).setArguments(arguments));
            }
        }
        return calls;
    }

    /**
     * Reads a complete chat completion: its model, finish reason, text, reasoning, tool calls, usage and error.
     *
     * @param completion the JSON of the chat completion
     */
    @Override
    void collectResult(JsonNode completion) {
        model = Json.text(completion, "model");
        responseId = Json.text(completion, "id");
        JsonNode choice = firstChoice(completion);
        if (choice != null) {
            finishReason = Json.text(choice, "finish_reason");
            text.add(Json.text(choice, "message", "content"));
            reasoning.add(reasoningOf(Json.at(choice, "message")));
            long index = 0;
            for (JsonNode call : Json.items(choice, "message", "tool_calls")) {
                readTool(call, index++);
            }
        }
        readUsage(Json.at(completion, "usage"));
        // a gateway to other providers puts their errors into an answer with the status 200
        JsonNode error = Json.stated(completion, "error") != null ? Json.stated(completion, "error") : Json.stated(choice, "error");
        if (error != null) {
            state(AiStatus.ERROR, Json.errorText(error));
        }
    }

    /**
     * Reads one chunk of a stream; tool calls are put together from their pieces.
     *
     * @param chunk the JSON of the chunk
     */
    @Override
    void collectItem(JsonNode chunk) {
        String chunkModel = Json.text(chunk, "model");
        model = chunkModel != null ? chunkModel : model;
        String chunkId = Json.text(chunk, "id");
        responseId = chunkId != null ? chunkId : responseId;
        JsonNode choice = firstChoice(chunk);
        if (choice != null) {
            String content = Json.text(choice, "delta", "content");
            String thought = reasoningOf(Json.at(choice, "delta"));
            if (content != null || thought != null) {
                firstOutput();
                text.add(content);
                reasoning.add(thought);
            }
            for (JsonNode call : Json.items(choice, "delta", "tool_calls")) {
                firstOutput();
                Long index = Json.whole(call, "index");
                readTool(call, index == null ? 0 : index);
            }
            String reason = Json.text(choice, "finish_reason");
            if (reason != null) {
                finishReason = reason;
                JsonNode error = Json.stated(choice, "error");
                state(error != null ? AiStatus.ERROR : AiStatus.SUCCESS, Json.errorText(error));
            }
        }
        readUsage(Json.at(chunk, "usage"));
    }

    /**
     * Builds the interaction of the chat completion.
     *
     * @param status the outcome
     * @param error the error message, {@code null} for none
     * @return the interaction
     */
    @Override
    AiInteraction build(AiStatus status, String error) {
        String requested = Json.text(request, "model");
        return new AiInteraction().setModel(model != null ? model : requested).setModelRequested(requested).setProvider(provider(model)).setApiBaseUrl(baseUrl)
            .setStatus(status).setFinishReason(finishReason).setError(error).setUsage(usage).setLatencyMs(latencyMs()).setTimeToFirstTokenMs(ttftMs())
            .setResponseId(responseId).setRequestConfig(requestConfig("max_completion_tokens", "max_tokens")).setTools(toolCalls())
            .setTextInput(Json.promptText(Json.at(request, "messages"))).setTextOutput(text.text()).setTextReasoning(reasoning.text());
    }
}
