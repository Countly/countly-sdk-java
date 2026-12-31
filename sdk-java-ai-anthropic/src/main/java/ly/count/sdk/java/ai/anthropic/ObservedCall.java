package ly.count.sdk.java.ai.anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;
import ly.count.sdk.java.internal.ai.AiInteraction;
import ly.count.sdk.java.internal.ai.AiOpenCalls;
import ly.count.sdk.java.internal.ai.AiRequestConfig;
import ly.count.sdk.java.internal.ai.AiStartedCall;
import ly.count.sdk.java.internal.ai.AiStatus;

/**
 * One call of the library: it times the call, collects the answer or the stream, and records it once. A failure while
 * recording only drops the record; the app always gets what the library returned or threw.
 * <p>
 * The app reads an answer on one thread while another one can stop the SDK or change the user. So a lock guards the state, and
 * the outcome is settled before the call is recorded: whichever thread comes first records it, with that outcome. The lock is
 * never held then, because the SDK takes its own one first. The call must not refer to the object that the app reads the answer
 * from, or the SDK never learns that the app dropped it.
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
    private AiStatus status = null;
    private String error = null;
    private boolean stated = false;
    private boolean over = false;
    private boolean done = false;
    private Long endedAt = null;
    // set within AiStartedCall.inOnePiece
    private boolean recorded = false;
    private volatile CompletableFuture<?> future = null;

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
     * @param result the JSON of the answer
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
        synchronized (lock) {
            if (firstOutputAt == 0) {
                firstOutputAt = System.nanoTime();
            }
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
     * States the outcome that the answer names. It holds when nothing else is heard of the call. An error without a text
     * keeps the text that was stated before.
     *
     * @param status the outcome
     * @param error the error message, {@code null} for none
     */
    final void state(AiStatus status, String error) {
        synchronized (lock) {
            this.stated = true;
            this.status = status;
            this.error = error == null && status == AiStatus.ERROR ? this.error : error;
        }
    }

    /**
     * Says that nothing can follow in the stream that belongs to the call.
     */
    final void over() {
        synchronized (lock) {
            over = true;
        }
    }

    /**
     * Reads one item of a stream, never throwing, and records the call when it was the last one. A stream that breaks can end
     * with an item that has only an error.
     *
     * @param item the item
     */
    final void onItem(Object item) {
        JsonNode read = Json.tree(item);
        boolean last;
        synchronized (lock) {
            if (done) {
                return;
            }
            lastReadAt = System.nanoTime();
            lastReadTime = System.currentTimeMillis();
            try {
                JsonNode broken = Json.stated(read, "error");
                if (broken != null) {
                    state(AiStatus.ERROR, Json.errorText(broken));
                    over();
                } else {
                    collectItem(read);
                }
            } catch (RuntimeException | LinkageError | StackOverflowError ignored) {
                // an item that cannot be read still reaches the app
            }
            last = over;
            if (last) {
                settle(AiStatus.INCOMPLETE);
            }
        }
        if (last) {
            record();
        }
    }

    /**
     * Records a call that got a complete answer: a success, unless the answer states something else. The outcome of a call
     * whose answer can't be read is not known.
     *
     * @param answer the answer, {@code null} when it can't be read
     */
    final void answered(Object answer) {
        JsonNode read = Json.tree(answer);
        synchronized (lock) {
            if (done) {
                return;
            }
            AiStatus otherwise = null;
            try {
                if (read != null) {
                    collectResult(read);
                    otherwise = AiStatus.SUCCESS;
                }
            } catch (RuntimeException | LinkageError | StackOverflowError ignored) {
                // the app has the answer, only the record lacks it
            }
            settle(otherwise);
        }
        record();
    }

    /**
     * Records a call when the library completes its answer, on a thread of the library.
     *
     * @param answer the library's future
     */
    final void follow(CompletableFuture<?> answer) {
        future = answer;
        answer.whenComplete((result, failure) -> {
            if (failure == null) {
                answered(result);
            } else {
                end(failure);
            }
        });
    }

    /**
     * Records a call that is over: with the outcome that its stream stated, as an error when a failure ended it, and else as
     * incomplete. A call that the app cancels or leaves makes no error. The text of the provider wins over the one of the
     * library.
     *
     * @param failure what the library threw, {@code null} when it threw nothing
     */
    final void end(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        boolean failed = cause != null && !(cause instanceof CancellationException) && !(cause instanceof InterruptedException)
            && !Thread.currentThread().isInterrupted();
        synchronized (lock) {
            if (done) {
                return;
            }
            if (failed && !(status == AiStatus.ERROR && error != null)) {
                state(AiStatus.ERROR, Json.failureText(cause));
            }
            settle(AiStatus.INCOMPLETE);
        }
        record();
    }

    /**
     * Settles the outcome of a call whose answer the app leaves. This comes before the library closes the answer: closing can
     * end the stream for the thread that reads it, which would look like an end of its own.
     *
     * @return whether the caller has to {@link #record} the call after the library closed the answer
     */
    final boolean leave() {
        synchronized (lock) {
            if (done) {
                return false;
            }
            settle(AiStatus.INCOMPLETE);
            return true;
        }
    }

    /**
     * Has the SDK record the call when it stops, when its user changes or when the app dropped the answer, and drop it when
     * the consent for events is removed.
     *
     * @param readByApp the object the app reads the answer from, {@code null} while the library waits for the answer
     */
    final void keep(Object readByApp) {
        start.inOnePiece(() -> {
            if (!recorded) {
                start.keep(this, readByApp);
            }
        });
    }

    /**
     * Ends a call that is not recorded yet, and records it with what is known of it unless the consent for events was removed.
     * The app did not read a dropped answer any more, so its call ended with the last item that was read.
     *
     * @param dropped whether the app dropped the answer
     */
    @Override
    public final void finishOpen(boolean dropped) {
        CompletableFuture<?> answer = future;
        if (answer != null && answer.isDone()) {
            // the library's thread did not come to the outcome yet
            follow(answer);
        }
        synchronized (lock) {
            if (!done) {
                settle(AiStatus.INCOMPLETE);
                if (dropped) {
                    ended = lastReadAt;
                    endedAt = lastReadTime;
                }
            }
        }
        record();
    }

    /**
     * Ends the call, with the lock held. Whoever does it records the call after leaving the lock.
     *
     * @param otherwise the outcome when the answer stated none, {@code null} when it is not known
     */
    private void settle(AiStatus otherwise) {
        status = stated ? status : otherwise;
        ended = System.nanoTime();
        done = true;
    }

    /**
     * Records a call that is settled, unless another thread did. Nothing changes its state any more, so this needs no lock.
     */
    final void record() {
        try {
            start.inOnePiece(() -> {
                if (recorded) {
                    return;
                }
                recorded = true;
                start.forget(this);
                AiInteraction interaction = build(status, error);
                if (interaction != null) {
                    interaction.setEndedAt(endedAt);
                    start.recordInteraction(interaction);
                }
            });
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            AiAdapterCalls.warn(CountlyAnthropic.ADAPTER, "a call is not recorded: " + e);
        }
    }

    /**
     * Whether the outcome of the call is settled.
     *
     * @return {@code true} once it is
     */
    final boolean isDone() {
        synchronized (lock) {
            return done;
        }
    }

    /**
     * The vendor of the model: other vendors and gateways offer the same API.
     *
     * @param model the model that answered, {@code null} when it is not known
     * @return the vendor in its name, else in the name of the requested model, else the vendor of the library
     */
    final String provider(String model) {
        String answered = AiAdapterCalls.providerFromModel(model);
        String requested = answered != null ? answered : AiAdapterCalls.providerFromModel(Json.text(request, "model"));
        return requested != null ? requested : CountlyAnthropic.ADAPTER;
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
        JsonNode flag = Json.at(request, "stream");
        Boolean stated = flag != null && flag.isBoolean() ? flag.asBoolean() : null;
        return new AiRequestConfig().setTemperature(Json.number(request, "temperature")).setTopP(Json.number(request, "top_p")).setMaxTokens(maxTokens)
            .setFrequencyPenalty(Json.number(request, "frequency_penalty")).setPresencePenalty(Json.number(request, "presence_penalty"))
            .setStream(stream ? Boolean.TRUE : stated);
    }
}
