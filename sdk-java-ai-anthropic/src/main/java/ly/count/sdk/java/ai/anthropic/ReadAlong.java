package ly.count.sdk.java.ai.anthropic;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;

/**
 * The body of a raw answer, which the app reads itself. It shows what the app reads to the call: the events of a stream one
 * by one, any other answer once its JSON is complete. A JSON parser stops there, and does not read on to the end of the body.
 */
final class ReadAlong extends InputStream {
    private final InputStream body;
    private final Object answer;
    private final ObservedCall call;
    private final EventReader events = new EventReader();
    private final ByteArrayOutputStream json = new ByteArrayOutputStream();
    private int depth = 0;
    private boolean inText = false;
    private boolean escaped = false;

    /**
     * Reads along with the app.
     *
     * @param body the library's body
     * @param answer the raw answer it belongs to, which stays in use as long as the app has the body
     * @param call the observed call
     */
    ReadAlong(InputStream body, Object answer, ObservedCall call) {
        this.body = body;
        this.answer = answer;
        this.call = call;
    }

    /**
     * Reads the next byte.
     *
     * @return the byte, -1 at the end
     * @throws IOException when the body can't be read
     */
    @Override
    public int read() throws IOException {
        byte[] next = new byte[1];
        return read(next, 0, 1) < 0 ? -1 : next[0] & 0xFF;
    }

    /**
     * Reads the next bytes.
     *
     * @param bytes gets the bytes
     * @param from where to put them
     * @param count how many fit
     * @return how many there are, -1 at the end
     * @throws IOException when the body can't be read
     */
    @Override
    public int read(byte[] bytes, int from, int count) throws IOException {
        int read;
        try {
            read = body.read(bytes, from, count);
        } catch (IOException | RuntimeException e) {
            call.end(e);
            throw e;
        }
        if (!call.isDone()) {
            try {
                show(bytes, from, read);
            } catch (RuntimeException | LinkageError | StackOverflowError ignored) {
                // what cannot be read along still reaches the app
            }
        }
        return read;
    }

    /**
     * The library's estimate of the bytes that can be read without waiting.
     *
     * @return the estimate
     * @throws IOException when the body is closed
     */
    @Override
    public int available() throws IOException {
        return body.available();
    }

    /**
     * Closes the body and records a call that is not complete yet.
     *
     * @throws IOException when the body can't be closed
     */
    @Override
    public void close() throws IOException {
        boolean left = call.leave();
        try {
            body.close();
        } finally {
            if (left) {
                call.record(null);
            }
        }
    }

    /**
     * Shows the next bytes to the call.
     *
     * @param bytes holds the bytes
     * @param from where they start
     * @param count how many there are, -1 at the end of the body
     */
    private void show(byte[] bytes, int from, int count) {
        if (count < 0) {
            if (call.stream) {
                call.end(null);
            } else {
                call.answered(null);
            }
        } else if (call.stream) {
            events.read(bytes, from, count, this::showEvent);
        } else {
            for (int i = from; i < from + count; i++) {
                json.write(bytes[i]);
                if (endsJson(bytes[i])) {
                    call.answered(object(new String(json.toByteArray(), StandardCharsets.UTF_8)));
                    return;
                }
            }
        }
    }

    /**
     * Shows one event of a stream to the call.
     *
     * @param data the data of the event
     */
    private void showEvent(String data) {
        if (data.startsWith("[DONE]")) {
            call.end(null);
            return;
        }
        Object event = object(data);
        if (event != null) {
            call.onItem(event);
        }
    }

    /**
     * Follows the brackets of the JSON.
     *
     * @param next the next byte
     * @return whether the byte closes the outermost bracket
     */
    private boolean endsJson(byte next) {
        if (inText) {
            inText = escaped || next != '"';
            escaped = !escaped && next == '\\';
            return false;
        }
        inText = next == '"';
        if (next == '{' || next == '[') {
            depth++;
        } else if (next == '}' || next == ']') {
            depth--;
            return depth == 0;
        }
        return false;
    }

    /**
     * Reads a JSON object.
     *
     * @param text the text
     * @return the object, {@code null} when the text is something else
     */
    private static Object object(String text) {
        Object read = AiAdapterCalls.jsonArguments(text);
        return text.equals(read) ? null : read;
    }
}
