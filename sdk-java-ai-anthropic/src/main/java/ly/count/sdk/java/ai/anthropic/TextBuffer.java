package ly.count.sdk.java.ai.anthropic;

/**
 * Collects streamed text up to the longest preview the SDK can send.
 */
final class TextBuffer {
    private static final int MAX_COLLECTED_TEXT = 8192;
    private final StringBuilder collected = new StringBuilder();

    /**
     * Adds a piece of text, while the buffer is below its size.
     *
     * @param piece the text, {@code null} for none
     */
    void add(String piece) {
        if (piece != null && !piece.isEmpty() && collected.length() < MAX_COLLECTED_TEXT) {
            collected.append(piece);
        }
    }

    /**
     * The collected text.
     *
     * @return the text, {@code null} when there is none
     */
    String text() {
        return collected.length() == 0 ? null : collected.toString();
    }
}
