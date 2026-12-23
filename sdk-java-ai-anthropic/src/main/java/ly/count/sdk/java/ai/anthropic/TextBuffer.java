package ly.count.sdk.java.ai.anthropic;

/**
 * Collects streamed text until it is longer than the longest preview the SDK can send, so that a preview tells whether the
 * text went on. A preview has at most 8192 characters, and a character can take two {@code char} values.
 */
final class TextBuffer {
    private static final int LONGEST_PREVIEW = 2 * 8192;
    private final StringBuilder collected = new StringBuilder();

    /**
     * Adds a piece of text, unless there is more than a preview can hold already.
     *
     * @param piece the text, {@code null} for none
     */
    void add(String piece) {
        if (piece != null && !piece.isEmpty() && collected.length() <= LONGEST_PREVIEW) {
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
