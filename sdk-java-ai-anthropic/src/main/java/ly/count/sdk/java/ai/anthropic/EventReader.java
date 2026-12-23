package ly.count.sdk.java.ai.anthropic;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * Finds the events in the bytes of a server-sent event stream.
 */
final class EventReader {
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private StringBuilder data = null;
    private boolean afterCarriageReturn = false;

    /**
     * Reads the next bytes of the stream. A line ends with LF, CR or both, and the bytes can end between the two.
     *
     * @param bytes holds the bytes
     * @param from where they start
     * @param count how many there are
     * @param event gets the data of each event that they complete
     */
    void read(byte[] bytes, int from, int count, Consumer<String> event) {
        for (int i = from; i < from + count; i++) {
            byte next = bytes[i];
            boolean ended = afterCarriageReturn && next == '\n';
            afterCarriageReturn = next == '\r';
            if (next == '\r' || next == '\n') {
                if (!ended) {
                    endLine(event);
                }
            } else {
                line.write(next);
            }
        }
    }

    /**
     * Reads a whole line. Only the data of an event counts, and an empty line ends the event.
     *
     * @param event gets the data of the event that the line ends
     */
    private void endLine(Consumer<String> event) {
        String text = new String(line.toByteArray(), StandardCharsets.UTF_8);
        line.reset();
        if (text.startsWith("data:")) {
            String value = text.substring(text.startsWith("data: ") ? 6 : 5);
            data = data == null ? new StringBuilder(value) : data.append('\n').append(value);
        } else if (text.isEmpty() && data != null) {
            String whole = data.toString();
            data = null;
            event.accept(whole);
        }
    }
}
