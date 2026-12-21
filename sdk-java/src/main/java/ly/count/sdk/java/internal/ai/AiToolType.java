package ly.count.sdk.java.internal.ai;

/**
 * The kind of a tool call.
 */
public enum AiToolType {
    /** A function the app gave the model. */
    FUNCTION_CALL("function_call"),
    /** A tool of an MCP server. */
    MCP_TOOL_CALL("mcp_tool_call"),
    /** A search or a lookup, such as web search or file search. */
    RETRIEVAL("retrieval"),
    /** Code the model ran. */
    CODE_INTERPRETER("code_interpreter");

    final String wireValue;

    AiToolType(String wireValue) {
        this.wireValue = wireValue;
    }
}
