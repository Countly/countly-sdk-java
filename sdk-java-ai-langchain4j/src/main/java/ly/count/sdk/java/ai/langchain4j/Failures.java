package ly.count.sdk.java.ai.langchain4j;

import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.exception.HttpException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;

/**
 * Says why something failed.
 */
final class Failures {

    private static final int MOST_CAUSES = 20;

    private Failures() {
    }

    /**
     * Whether the app stopped a call itself: it cancelled the call or interrupted the thread that waits for the answer. That
     * is no error of the model.
     *
     * @param error what the call failed with
     * @return {@code true} when it did
     */
    static boolean isStop(Throwable error) {
        for (Throwable level : levels(error)) {
            if (level instanceof InterruptedException || level instanceof CancellationException) {
                return true;
            }
        }
        return Thread.currentThread().isInterrupted();
    }

    /**
     * The text of an error: the one that the provider sent, else the message of the error with the cause that explains it.
     * Many errors of a connection only say that a request failed, or nothing at all.
     *
     * @param error the error
     * @return the text
     */
    static String textOf(Throwable error) {
        List<Throwable> levels = levels(error);
        String reason = null;
        for (Throwable level : levels) {
            String sent = sentText(messageOf(level));
            if (sent != null) {
                return sent;
            }
            reason = reason == null && level != error ? messageOf(level) : reason;
        }
        String text = nameOf(error);
        reason = reason == null && levels.size() > 1 ? nameOf(levels.get(1)) : reason;
        return reason == null || text.contains(reason) ? text : text + ": " + reason;
    }

    /**
     * The text of what a failed tool returned.
     *
     * @param contents the parts of its result
     * @return the text parts, one per line, {@code null} when there are none
     */
    static String textOf(List<Content> contents) {
        List<String> lines = new ArrayList<>();
        for (Content content : contents) {
            if (content instanceof TextContent) {
                lines.add(((TextContent) content).text());
            }
        }
        return lines.isEmpty() ? null : String.join("\n", lines);
    }

    /**
     * An error and its causes.
     *
     * @param error the error
     * @return the errors, the outermost first
     */
    private static List<Throwable> levels(Throwable error) {
        List<Throwable> levels = new ArrayList<>();
        for (Throwable level = error; level != null && levels.size() < MOST_CAUSES; level = level.getCause()) {
            levels.add(level);
        }
        return levels;
    }

    /**
     * The text of a provider. The library gives the body of a failed answer as the message of the error.
     *
     * @param message the message, {@code null} for none
     * @return the text, {@code null} when the message holds none
     */
    private static String sentText(String message) {
        Object body = AiAdapterCalls.jsonArguments(message);
        if (!(body instanceof Map)) {
            return null;
        }
        Object error = ((Map<?, ?>) body).get("error");
        Object inner = error instanceof Map ? ((Map<?, ?>) error).get("message") : error;
        for (Object text : new Object[] { inner, ((Map<?, ?>) body).get("message") }) {
            if (text instanceof String && !((String) text).isEmpty()) {
                return (String) text;
            }
        }
        return null;
    }

    /**
     * What an error says of itself: its message, else its HTTP status, else the name of its class.
     *
     * @param error the error
     * @return the text
     */
    private static String nameOf(Throwable error) {
        String message = messageOf(error);
        if (message != null) {
            return message;
        }
        if (error instanceof HttpException) {
            return "HTTP " + ((HttpException) error).statusCode();
        }
        String name = error.getClass().getSimpleName();
        return name.isEmpty() ? error.getClass().getName() : name;
    }

    /**
     * The message of an error.
     *
     * @param error the error, which can be one of the app that can't give its message
     * @return the message, {@code null} when there is none
     */
    private static String messageOf(Throwable error) {
        try {
            String message = error.getMessage();
            return message == null || message.trim().isEmpty() ? null : message;
        } catch (RuntimeException | LinkageError | StackOverflowError ignored) {
            return null;
        }
    }
}
