package ly.count.sdk.java.ai.openai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import ly.count.sdk.java.internal.ai.AiStatus;
import ly.count.sdk.java.internal.ai.AiToolCall;
import ly.count.sdk.java.internal.ai.AiToolStatus;
import ly.count.sdk.java.internal.ai.AiToolType;
import ly.count.sdk.java.internal.ai.AiUsage;

/**
 * One response of the Responses API, with or without a stream. The last event of a stream holds the whole response. When the
 * app leaves the stream before that, the events that it read are what is known.
 */
final class ResponsesCall extends ObservedCall {

    private static final String CALL = "_call";
    private static final Map<String, Object[]> HOSTED_TOOLS = new HashMap<>();
    private static final Map<String, String> APP_TOOLS = new HashMap<>();

    static {
        HOSTED_TOOLS.put("web_search_call", new Object[] { "web_search", AiToolType.RETRIEVAL });
        HOSTED_TOOLS.put("file_search_call", new Object[] { "file_search", AiToolType.RETRIEVAL });
        HOSTED_TOOLS.put("code_interpreter_call", new Object[] { "code_interpreter", AiToolType.CODE_INTERPRETER });
        HOSTED_TOOLS.put("image_generation_call", new Object[] { "image_generation", AiToolType.FUNCTION_CALL });
        APP_TOOLS.put("computer_call", "computer");
        APP_TOOLS.put("local_shell_call", "shell");
        APP_TOOLS.put("shell_call", "shell");
        APP_TOOLS.put("apply_patch_call", "apply_patch");
    }

    private JsonNode response;
    private final Map<Long, JsonNode> items = new TreeMap<>();
    private TextBuffer text = new TextBuffer();
    private TextBuffer reasoning = new TextBuffer();

    /**
     * Starts the timer of a response.
     *
     * @param start the start of the call, with its user and its run
     * @param request the JSON of the request body
     * @param baseUrl the base URL of the client
     * @param stream whether the response is streamed
     */
    ResponsesCall(AiStartedCall start, JsonNode request, String baseUrl, boolean stream) {
        super(start, request, baseUrl, stream);
    }

    /**
     * Reads a complete response, or the last state of a streamed one.
     *
     * @param result the JSON of the response
     */
    @Override
    void collectResult(JsonNode result) {
        response = result;
        List<JsonNode> output = Json.items(result, "output");
        if (!output.isEmpty()) {
            collectOutput(output);
        }
        state(status(result), Json.errorText(Json.stated(result, "error")));
    }

    /**
     * Reads the whole output of a response, in place of what its stream had brought.
     *
     * @param output the output items
     */
    private void collectOutput(List<JsonNode> output) {
        items.clear();
        text = new TextBuffer();
        reasoning = new TextBuffer();
        for (JsonNode item : output) {
            items.put((long) items.size(), item);
            String type = Json.text(item, "type");
            if ("message".equals(type)) {
                for (JsonNode part : Json.items(item, "content")) {
                    if ("output_text".equals(Json.text(part, "type"))) {
                        text.add(Json.text(part, "text"));
                    }
                }
            } else if ("reasoning".equals(type)) {
                for (JsonNode part : Json.items(item, Json.stated(item, "summary") != null ? "summary" : "content")) {
                    reasoning.add(Json.text(part, "text"));
                }
            }
        }
    }

    /**
     * Reads one stream event: a delta marks the first output, a final event carries the response, an error event states the
     * error of the call. What the other events bring is kept for a stream that is left before its final event.
     *
     * @param event the JSON of the event
     */
    @Override
    void collectItem(JsonNode event) {
        String type = Json.text(event, "type");
        if (type == null) {
            return;
        }
        if (type.endsWith(".delta")) {
            firstOutput();
        }
        if ("response.completed".equals(type) || "response.incomplete".equals(type) || "response.failed".equals(type)) {
            collectResult(Json.at(event, "response"));
            over();
        } else if ("response.created".equals(type) || "response.in_progress".equals(type)) {
            response = Json.at(event, "response");
        } else if ("response.output_item.added".equals(type) || "response.output_item.done".equals(type)) {
            Long index = Json.whole(event, "output_index");
            items.put(index == null ? 0 : index, Json.at(event, "item"));
        } else if ("response.output_text.delta".equals(type)) {
            text.add(Json.text(event, "delta"));
        } else if ("response.reasoning_summary_text.delta".equals(type) || "response.reasoning_text.delta".equals(type)) {
            reasoning.add(Json.text(event, "delta"));
        } else if ("error".equals(type)) {
            state(AiStatus.ERROR, Json.errorText(event));
        }
    }

    /**
     * The outcome a response states.
     *
     * @param response the response
     * @return the outcome
     */
    private static AiStatus status(JsonNode response) {
        String status = Json.text(response, "status");
        if ("failed".equals(status) || Json.stated(response, "error") != null) {
            return AiStatus.ERROR;
        }
        if ("incomplete".equals(status) || "cancelled".equals(status) || "in_progress".equals(status) || "queued".equals(status)) {
            return AiStatus.INCOMPLETE;
        }
        return AiStatus.SUCCESS;
    }

    /**
     * Whether the app has to act before the model can go on: to run a call whose result is not in the same answer, or to
     * approve one.
     *
     * @param output the output items
     * @return {@code true} when the answer waits for the app
     */
    private static boolean waitsForTheApp(List<JsonNode> output) {
        Set<String> answered = new HashSet<>();
        for (JsonNode item : output) {
            String type = Json.text(item, "type");
            if (type != null && type.endsWith("_output")) {
                answered.add(Json.text(item, "call_id"));
            }
        }
        for (JsonNode item : output) {
            String type = Json.text(item, "type");
            boolean ranByTheApp = APP_TOOLS.containsKey(type) || "function_call".equals(type) || "custom_tool_call".equals(type)
                || (type != null && type.endsWith(CALL) && "client".equals(Json.text(item, "execution")));
            String callId = Json.text(item, "call_id");
            if ("mcp_approval_request".equals(type) || (ranByTheApp && (callId == null || !answered.contains(callId)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The finish reason a response implies.
     *
     * @param response the response
     * @param output its output items
     * @return the reason, {@code null} when it implies none
     */
    private static String finishReason(JsonNode response, List<JsonNode> output) {
        String status = Json.text(response, "status");
        if ("completed".equals(status)) {
            return waitsForTheApp(output) ? "tool_calls" : "stop";
        }
        if ("incomplete".equals(status)) {
            String reason = Json.text(response, "incomplete_details", "reason");
            return "max_output_tokens".equals(reason) ? "length" : reason;
        }
        return "failed".equals(status) ? "error" : null;
    }

    /**
     * The outcome of a tool that ran on the server. An MCP call has a status only in newer answers: without one it is over,
     * because the answer came after it.
     *
     * @param item the output item
     * @return the outcome, {@code null} while it is not known
     */
    private static AiToolStatus serverStatus(JsonNode item) {
        String status = Json.text(item, "status");
        if ("failed".equals(status) || "incomplete".equals(status) || Json.stated(item, "error") != null) {
            return AiToolStatus.ERROR;
        }
        boolean completed = "completed".equals(status) || (Json.at(item, "status") == null && "mcp_call".equals(Json.text(item, "type")));
        return completed ? AiToolStatus.SUCCESS : null;
    }

    /**
     * The arguments of a call that the app runs. Each kind of call has its own name for them.
     *
     * @param item the output item
     * @return the arguments, {@code null} for none
     */
    private static Object appArguments(JsonNode item) {
        for (String name : new String[] { "arguments", "input", "actions", "action", "operation" }) {
            JsonNode value = Json.at(item, name);
            if (value != null) {
                return Json.arguments(value);
            }
        }
        return null;
    }

    /**
     * The tool calls of the output items: every item whose type ends in "_call" is one, also of a type that this adapter does
     * not know.
     *
     * @param output the output items
     * @return the tool calls that have a name
     */
    private static List<AiToolCall> tools(List<JsonNode> output) {
        List<AiToolCall> tools = new ArrayList<>();
        for (JsonNode item : output) {
            String type = Json.text(item, "type");
            if (type == null || !type.endsWith(CALL)) {
                continue;
            }
            Object[] hosted = HOSTED_TOOLS.get(type);
            boolean server = hosted != null || "mcp_call".equals(type);
            String name;
            if ("mcp_call".equals(type) || "function_call".equals(type) || "custom_tool_call".equals(type)) {
                name = Json.text(item, "name");
            } else {
                name = hosted != null ? (String) hosted[0] : APP_TOOLS.getOrDefault(type, type.substring(0, type.length() - CALL.length()));
            }
            if (name == null || name.isEmpty()) {
                continue;
            }
            AiToolCall tool = new AiToolCall(name).setCallId(Json.text(item, server ? "id" : "call_id"));
            if (server) {
                tool.setType(hosted != null ? (AiToolType) hosted[1] : AiToolType.MCP_TOOL_CALL).setStatus(serverStatus(item)).setError(Json.errorText(Json.stated(item, "error")));
            }
            tools.add(hosted != null ? tool : tool.setArguments(appArguments(item)));
        }
        return tools;
    }

    /**
     * Builds the interaction of the response.
     *
     * @param status the outcome of the call
     * @param error the error message, {@code null} for none
     * @return the interaction
     */
    @Override
    AiInteraction build(AiStatus status, String error) {
        String requested = Json.text(request, "model");
        List<JsonNode> output = new ArrayList<>(items.values());
        JsonNode usage = Json.at(response, "usage");
        String model = Json.text(response, "model");
        return new AiInteraction().setModel(model != null ? model : requested).setModelRequested(requested).setProvider(provider(model)).setApiBaseUrl(baseUrl)
            .setStatus(status).setFinishReason(response != null ? finishReason(response, output) : null)
            .setError(error)
            .setUsage(usage == null ? null : new AiUsage().setInput(Json.whole(usage, "input_tokens")).setOutput(Json.whole(usage, "output_tokens"))
                .setCacheRead(Json.whole(usage, "input_tokens_details", "cached_tokens"))
                .setCacheWrite(Json.whole(usage, "input_tokens_details", "cache_write_tokens")).setReasoning(Json.whole(usage, "output_tokens_details", "reasoning_tokens")))
            .setLatencyMs(latencyMs()).setTimeToFirstTokenMs(ttftMs()).setResponseId(Json.text(response, "id"))
            .setRequestConfig(requestConfig("max_output_tokens")).setTools(tools(output)).setTextInput(Json.promptText(Json.at(request, "input")))
            .setTextOutput(text.text()).setTextReasoning(reasoning.text());
    }
}
