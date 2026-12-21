package ly.count.sdk.java.internal.ai;

/**
 * The outcome of a model call.
 */
public enum AiStatus {
    /** The call returned an answer. */
    SUCCESS("success"),
    /** The call failed. */
    ERROR("error"),
    /** The call started but never ended, such as a stream the app stopped reading. */
    INCOMPLETE("incomplete");

    final String wireValue;

    AiStatus(String wireValue) {
        this.wireValue = wireValue;
    }
}
