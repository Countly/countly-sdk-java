package ly.count.sdk.java.ai.openai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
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
 * One chat completion, with or without a stream.
 */
final class ChatCall extends ObservedCall {

    private String model;
    private String responseId;
    private String finishReason;
    private AiUsage usage;
    private final TextBuffer text = new TextBuffer();
    private final Map<Long, String[]> tools = new TreeMap<>();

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
            .setCacheRead(Json.whole(node, "prompt_tokens_details", "cached_tokens")).setInputAudio(Json.whole(node, "prompt_tokens_details", "audio_tokens"))
            .setReasoning(Json.whole(node, "completion_tokens_details", "reasoning_tokens"))
            .setOutputAudio(Json.whole(node, "completion_tokens_details", "audio_tokens"));
    }

    /**
     * Reads a complete chat completion: its model, finish reason, text, tool calls, usage and error.
     *
     * @param completion the JSON of the chat completion
     */
    @Override
    void collectResult(JsonNode completion) {
        model = Json.text(completion, "model");
        responseId = Json.text(completion, "id");
        JsonNode choice = Json.at(completion, "choices", 0);
        if (choice != null) {
            finishReason = Json.text(choice, "finish_reason");
            text.add(Json.text(choice, "message", "content"));
            long index = 0;
            for (JsonNode call : Json.items(choice, "message", "tool_calls")) {
                tools.put(index++, new String[] { Json.text(call, "function", "name"), Json.text(call, "id"), Json.text(call, "function", "arguments") });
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
        JsonNode choice = Json.at(chunk, "choices", 0);
        if (choice != null) {
            String content = Json.text(choice, "delta", "content");
            if (content != null && !content.isEmpty()) {
                firstOutput();
                text.add(content);
            }
            for (JsonNode call : Json.items(choice, "delta", "tool_calls")) {
                firstOutput();
                Long index = Json.whole(call, "index");
                String[] entry = tools.computeIfAbsent(index == null ? 0L : index, key -> new String[] { null, null, "" });
                String id = Json.text(call, "id");
                String name = Json.text(call, "function", "name");
                String arguments = Json.text(call, "function", "arguments");
                entry[1] = id != null ? id : entry[1];
                entry[0] = name != null ? name : entry[0];
                entry[2] = (entry[2] == null ? "" : entry[2]) + (arguments == null ? "" : arguments);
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
        List<AiToolCall> calls = new ArrayList<>();
        for (String[] entry : tools.values()) {
            if (entry[0] != null && !entry[0].isEmpty()) {
                calls.add(new AiToolCall(entry[0]).setCallId(entry[1]).setArguments(AiAdapterCalls.jsonArguments(entry[2])));
            }
        }
        return new AiInteraction().setModel(model != null ? model : requested).setModelRequested(requested).setProvider("openai").setApiBaseUrl(baseUrl)
            .setStatus(status).setFinishReason(finishReason).setError(error).setUsage(usage).setLatencyMs(latencyMs()).setTimeToFirstTokenMs(ttftMs())
            .setResponseId(responseId).setRequestConfig(requestConfig("max_completion_tokens", "max_tokens")).setTools(calls)
            .setTextInput(Json.promptText(Json.at(request, "messages"))).setTextOutput(text.text());
    }
}
