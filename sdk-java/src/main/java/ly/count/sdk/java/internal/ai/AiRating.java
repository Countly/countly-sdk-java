package ly.count.sdk.java.internal.ai;

/**
 * A thumbs up or thumbs down rating of an answer. Any other rating is given as a label to {@link AiFeedback}.
 */
public enum AiRating {
    /** The answer was good. */
    THUMBS_UP("thumbs_up"),
    /** The answer was bad. */
    THUMBS_DOWN("thumbs_down");

    final String wireValue;

    AiRating(String wireValue) {
        this.wireValue = wireValue;
    }
}
