package ly.count.sdk.java.ai.anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.concurrent.CancellationException;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiOpenCalls;
import ly.count.sdk.java.internal.ai.AiRequestConfig;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import ly.count.sdk.java.internal.ai.AiStatus;

/**
 * One call of the library: it times the call, collects the answer or the stream, and records it once. A failure while
 * recording only drops the record; the app always gets what the library returned or threw.
 * <p>
 * The app reads an answer on one thread while another one can stop the SDK or change the user. So the state is guarded by a
 * lock, and the lock is never held while the call is recorded: the prompt callback of the app runs then. The call must not
 * refer to the object that the app reads the answer from, or the SDK never learns that the app dropped it.
 */
abstract class ObservedCall implements AiOpenCalls {

    final JsonNode request;
    final String baseUrl;
    final boolean stream;
    private final AiStartedCall start;
    private final Object lock = new Object();
    private final long started = System.nanoTime();
    private long firstOutputAt = 0;
    private long lastReadAt = started;
    private long lastReadTime = System.currentTimeMillis();
    private long ended = started;
    private boolean done = false;

    /**
     * Starts the timer of a call that is about to be made.
     *
     * @param start the start of the call, with its user and its run
     * @param request the JSON of the request body, {@code null} when it cannot be read
     * @param baseUrl the base URL of the client, {@code null} when unknown
     * @param stream whether the call streams its answer
     */
    ObservedCall(AiStartedCall start, JsonNode request, String baseUrl, boolean stream) {
        this.start = start;
        this.request = request;
        this.baseUrl = baseUrl;
        this.stream = stream;
    }

    /**
     * Reads a complete answer.
     *
     * @param result the JSON of the answer, {@code null} when it can't be read
     */
    abstract void collectResult(JsonNode result);

    /**
     * Reads one item of a stream.
     *
     * @param item the JSON of the item, {@code null} when it can't be read
     */
    abstract void collectItem(JsonNode item);

    /**
     * Builds the interaction to record.
     *
     * @param status the outcome
     * @param error the error message, {@code null} for none
     * @return the interaction, {@code null} when there is nothing to record
     */
    abstract AiInteraction build(AiStatus status, String error);

    /**
     * Marks the moment the first output of a stream arrived, once.
     */
    final void firstOutput() {
        if (firstOutputAt == 0) {
            firstOutputAt = System.nanoTime();
        }
    }

    /**
     * The milliseconds from the start of the call to its end.
     *
     * @return the duration
     */
    final double latencyMs() {
        return (ended - started) / 1_000_000.0;
    }

    /**
     * The milliseconds to the first output of a stream.
     *
     * @return the duration, {@code null} when no output arrived
     */
    final Double ttftMs() {
        return firstOutputAt == 0 ? null : (firstOutputAt - started) / 1_000_000.0;
    }

    /**
     * Reads one stream item without ever throwing.
     *
     * @param item the item
     */
    final void onItem(Object item) {
        JsonNode read = Json.tree(item);
        synchronized (lock) {
            if (done) {
                return;
            }
            lastReadAt = System.nanoTime();
            lastReadTime = System.currentTimeMillis();
            try {
                collectItem(read);
            } catch (RuntimeException ignored) {
                // an item that cannot be read still reaches the app
            }
        }
    }

    /**
     * Records a call that returned an answer.
     *
     * @param result the answer
     */
    final void returned(Object result) {
        JsonNode read = Json.tree(result);
        synchronized (lock) {
            if (done) {
                return;
            }
            try {
                collectResult(read);
            } catch (RuntimeException ignored) {
                // an answer that cannot be read is still a successful call
            }
            end(System.nanoTime());
        }
        record(AiStatus.SUCCESS, null, null);
    }

    /**
     * Records a call that threw: an error, or incomplete when it was cancelled or interrupted.
     *
     * @param error what the call threw
     */
    final void failed(Throwable error) {
        if (error instanceof CancellationException || error instanceof InterruptedException || Thread.currentThread().isInterrupted()) {
            finish(AiStatus.INCOMPLETE, null);
            return;
        }
        String message = error.getMessage();
        finish(AiStatus.ERROR, message != null && !message.isEmpty() ? message : error.getClass().getSimpleName());
    }

    /**
     * Records the call once; later calls do nothing.
     *
     * @param status the outcome
     * @param error the error message, {@code null} for none
     */
    final void finish(AiStatus status, String error) {
        synchronized (lock) {
            if (done) {
                return;
            }
            end(System.nanoTime());
        }
        record(status, error, null);
    }

    /**
     * Has the SDK record the call when it stops, when its user changes or when the app dropped the answer.
     *
     * @param readByApp the object the app reads the answer from, {@code null} while the library waits for the answer
     */
    final void keep(Object readByApp) {
        start.keep(this, readByApp);
    }

    /**
     * Records a call that is still open. The app did not read a dropped answer any more, so its call ended with the last
     * item that was read.
     *
     * @param dropped whether the app dropped the answer
     */
    @Override
    public final void finishOpen(boolean dropped) {
        synchronized (lock) {
            if (done) {
                return;
            }
            end(dropped ? lastReadAt : System.nanoTime());
        }
        record(AiStatus.INCOMPLETE, null, dropped ? lastReadTime : null);
    }

    /**
     * Marks the call as done, with the lock held. Whoever does it records the call after leaving the lock.
     *
     * @param at when the call ended
     */
    private void end(long at) {
        done = true;
        ended = at;
    }

    /**
     * Records a call that is done. Nothing changes its state any more, so this needs no lock.
     *
     * @param status the outcome
     * @param error the error message, {@code null} for none
     * @param endedAt when the call ended, {@code null} for now
     */
    private void record(AiStatus status, String error, Long endedAt) {
        start.forget(this);
        try {
            AiInteraction interaction = build(status, error);
            if (interaction != null) {
                interaction.setEndedAt(endedAt);
                start.recordInteraction(interaction);
            }
        } catch (RuntimeException ignored) {
            // recording never reaches the app
        }
    }

    /**
     * Whether the call was recorded.
     *
     * @return {@code true} once recorded
     */
    final boolean isDone() {
        synchronized (lock) {
            return done;
        }
    }

    /**
     * The settings of the call, read from its request body.
     *
     * @param maxTokensNames the names the API gives the output token limit, in order
     * @return the settings
     */
    final AiRequestConfig requestConfig(String... maxTokensNames) {
        Number maxTokens = null;
        for (String name : maxTokensNames) {
            maxTokens = Json.number(request, name);
            if (maxTokens != null) {
                break;
            }
        }
        JsonNode streamFlag = Json.at(request, "stream");
        Boolean streamed = stream ? Boolean.TRUE : null;
        if (streamFlag != null && streamFlag.isBoolean()) {
            streamed = streamFlag.asBoolean();
        }
        return new AiRequestConfig().setTemperature(Json.number(request, "temperature")).setTopP(Json.number(request, "top_p")).setMaxTokens(maxTokens)
            .setFrequencyPenalty(Json.number(request, "frequency_penalty")).setPresencePenalty(Json.number(request, "presence_penalty"))
            .setStream(streamed);
    }
}
