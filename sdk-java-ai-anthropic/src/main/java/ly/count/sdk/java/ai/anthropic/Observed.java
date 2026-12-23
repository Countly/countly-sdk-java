package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.http.HttpResponseFor;
import com.anthropic.core.http.StreamResponse;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.Spliterator;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * The observed forms of a stream and of a raw answer: they behave like the library's and record the call when it
 * ends.
 */
final class Observed {

    private Observed() {
    }

    /**
     * Closes an answer for the app and records its call: its outcome is settled before the library closes the answer, and it
     * is recorded when the answer is closed.
     *
     * @param call the observed call
     * @param close closes the answer
     */
    private static void close(ObservedCall call, Runnable close) {
        boolean left = call.leave();
        try {
            close.run();
        } finally {
            if (left) {
                call.record(null);
            }
        }
    }

    /**
     * A stream that records the call when it ends, fails or is closed before its end.
     *
     * @param result the library's stream
     * @param call the observed call
     * @return the observed stream, or the result as it is when it is not a stream
     */
    static Object stream(Object result, ObservedCall call) {
        if (!(result instanceof StreamResponse)) {
            call.answered(result);
            return result;
        }
        StreamForwarder observed = new StreamForwarder((StreamResponse<?>) result, call);
        call.keep(observed);
        return CountlyAnthropic.proxy(StreamResponse.class, result, observed);
    }

    /**
     * A raw answer that records the call with its real usage when the app parses it, reads its body or closes it. The answer
     * is parsed for the call when the app closes it unread.
     *
     * @param result the library's raw answer
     * @param call the observed call
     * @return the observed raw answer
     */
    static Object rawResponse(HttpResponseFor<?> result, ObservedCall call) {
        RawForwarder observed = new RawForwarder(result, call);
        call.keep(observed);
        return CountlyAnthropic.proxy(HttpResponseFor.class, result, observed);
    }

    /**
     * Forwards the calls of a stream and observes its items.
     */
    static final class StreamForwarder extends CountlyAnthropic.Forwarder {
        private final ObservedCall call;

        /**
         * Forwards to a library stream.
         *
         * @param target the library's stream
         * @param call the observed call
         */
        StreamForwarder(StreamResponse<?> target, ObservedCall call) {
            super(target);
            this.call = call;
        }

        /**
         * Hands out the items observed, records a stream that the app closes, and forwards the rest.
         *
         * @param method the method
         * @param args its arguments
         * @return what the call returns
         * @throws Throwable what the library's call throws
         */
        @Override
        Object handle(Method method, Object[] args) throws Throwable {
            if ("stream".equals(method.getName()) && args.length == 0) {
                Stream<?> inner = (Stream<?>) forward(method, args);
                return StreamSupport.stream(new ObservedItems<>(inner.spliterator(), this), false).onClose(() -> Observed.close(call, inner::close));
            }
            if ("close".equals(method.getName()) && args.length == 0) {
                close(call, ((StreamResponse<?>) target)::close);
                return null;
            }
            return forward(method, args);
        }
    }

    /**
     * Forwards the calls of a raw answer and records the call from what the app reads of it.
     */
    static final class RawForwarder extends CountlyAnthropic.Forwarder {
        private final ObservedCall call;
        private final AtomicReference<Object> stream = new AtomicReference<>();
        private final AtomicReference<InputStream> body = new AtomicReference<>();
        private volatile boolean readByApp = false;

        /**
         * Forwards to a library raw answer.
         *
         * @param target the library's raw answer
         * @param call the observed call
         */
        RawForwarder(HttpResponseFor<?> target, ObservedCall call) {
            super(target);
            this.call = call;
        }

        /**
         * Records the call when the answer is parsed, read or closed, and forwards every call.
         *
         * @param method the method
         * @param args its arguments
         * @return what the call returns
         * @throws Throwable what the library's call throws
         */
        @Override
        Object handle(Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("parse".equals(name) && args.length == 0) {
                readByApp = true;
                return parse(method, args);
            }
            if ("body".equals(name) && args.length == 0) {
                readByApp = true;
                return body((InputStream) forward(method, args));
            }
            if ("close".equals(name) && args.length == 0) {
                if (!readByApp && !call.stream && !call.isDone()) {
                    readAnswer();
                }
                close(call, ((HttpResponseFor<?>) target)::close);
                return null;
            }
            return forward(method, args);
        }

        /**
         * Parses an answer that the app closes unread, because its tokens are spent all the same. The app sees no failure of
         * this, so it is no error of the call.
         */
        private void readAnswer() {
            try {
                call.answered(((HttpResponseFor<?>) target).parse());
            } catch (RuntimeException e) {
                call.answered(null);
            }
        }

        /**
         * Observes the body, once: each body of an answer reads the same bytes on.
         *
         * @param read the library's body
         * @return the observed body
         */
        private InputStream body(InputStream read) {
            ReadAlong observed = new ReadAlong(read, this, call);
            if (body.compareAndSet(null, observed)) {
                call.keep(observed);
            }
            return body.get();
        }

        /**
         * Parses the answer through the library, which keeps the result, and records the call: a complete answer at
         * once, a stream when it ends.
         *
         * @param method the parse method
         * @param args no arguments
         * @return the parsed answer, or the observed stream
         * @throws Throwable what parsing throws
         */
        private Object parse(Method method, Object[] args) throws Throwable {
            Object parsed;
            try {
                parsed = forward(method, args);
            } catch (Throwable error) {
                call.end(error);
                throw error;
            }
            if (!call.stream) {
                if (!call.isDone()) {
                    call.answered(parsed);
                }
                return parsed;
            }
            if (stream.get() == null) {
                stream.compareAndSet(null, Observed.stream(parsed, call));
            }
            return stream.get();
        }
    }

    /**
     * The items of a stream: each is read before the app gets it, and the call is recorded when the stream ends or fails. A
     * failure in the app's own code is no error of the call.
     *
     * @param <T> the item type
     */
    static final class ObservedItems<T> implements Spliterator<T> {
        private final Spliterator<T> inner;
        private final StreamForwarder response;

        /**
         * Observes the items of a stream.
         *
         * @param inner the library's items
         * @param response the stream they belong to: whoever has the items has the stream
         */
        ObservedItems(Spliterator<T> inner, StreamForwarder response) {
            this.inner = inner;
            this.response = response;
        }

        /**
         * Hands the next item to the app after reading it.
         *
         * @param action the app's code for the item
         * @return {@code false} at the end of the stream
         */
        @Override
        public boolean tryAdvance(Consumer<? super T> action) {
            boolean[] inApp = { false };
            boolean advanced;
            try {
                advanced = inner.tryAdvance(item -> {
                    response.call.onItem(item);
                    inApp[0] = true;
                    action.accept(item);
                    inApp[0] = false;
                });
            } catch (RuntimeException | Error e) {
                response.call.end(inApp[0] ? null : e);
                throw e;
            }
            if (!advanced) {
                response.call.end(null);
            }
            return advanced;
        }

        /**
         * A stream of server events cannot be split.
         *
         * @return {@code null}
         */
        @Override
        public Spliterator<T> trySplit() {
            return null;
        }

        /**
         * The library's estimate of the items left.
         *
         * @return the estimate
         */
        @Override
        public long estimateSize() {
            return inner.estimateSize();
        }

        /**
         * The library's characteristics, without the size ones, as the end is observed.
         *
         * @return the characteristics
         */
        @Override
        public int characteristics() {
            return inner.characteristics() & ~(Spliterator.SIZED | Spliterator.SUBSIZED);
        }
    }
}
