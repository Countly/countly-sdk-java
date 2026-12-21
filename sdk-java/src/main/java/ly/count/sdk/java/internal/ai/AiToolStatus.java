package ly.count.sdk.java.internal.ai;

/**
 * The outcome of a tool call, when it was seen.
 */
public enum AiToolStatus {
    /** The tool returned a result. */
    SUCCESS("success"),
    /** The tool failed. */
    ERROR("error");

    final String wireValue;

    AiToolStatus(String wireValue) {
        this.wireValue = wireValue;
    }
}
