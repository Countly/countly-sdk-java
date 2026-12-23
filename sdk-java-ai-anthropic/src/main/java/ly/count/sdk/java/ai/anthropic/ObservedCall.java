package ly.count.sdk.java.ai.anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiRequestConfig;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import ly.count.sdk.java.internal.ai.AiStatus;

/**
 * One call of the library: it times the call, collects the answer or the stream, and records it once. A failure while
 * recording only drops the record; the app always gets what the library returned or threw.
 */
abstract class ObservedCall {

    final JsonNode request;
    final String baseUrl;
    final boolean stream;
    private final AiStartedCall start;
    private final long started = System.nanoTime();
    private volatile long firstOutputAt = 0;
    private final AtomicBoolean done = new AtomicBoolean(false);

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
     * @param result the answer
     */
    abstract void collectResult(Object result);

    /**
     * Reads one item of a stream.
     *
     * @param item the item
     */
    abstract void collectItem(Object item);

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
     * The milliseconds since the call started.
     *
     * @return the duration
     */
    final double latencyMs() {
        return (System.nanoTime() - started) / 1_000_000.0;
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
        try {
            collectItem(item);
        } catch (RuntimeException e) {
            return;
        }
    }

    /**
     * Records a call that returned an answer.
     *
     * @param result the answer
     */
    final void returned(Object result) {
        try {
            collectResult(result);
        } catch (RuntimeException ignored) {
            // an answer that cannot be read is still a successful call
        }
        finish(AiStatus.SUCCESS, null);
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
        if (!done.compareAndSet(false, true)) {
            return;
        }
        try {
            AiInteraction interaction = build(status, error);
            if (interaction != null) {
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
        return done.get();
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
