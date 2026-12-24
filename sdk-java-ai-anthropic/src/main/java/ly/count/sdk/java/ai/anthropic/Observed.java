package ly.count.sdk.java.ai.anthropic;

import com.anthropic.core.http.AsyncStreamResponse;
import com.anthropic.core.http.HttpResponseFor;
import com.anthropic.core.http.StreamResponse;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.Spliterator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import ly.count.sdk.java.internal.ai.AiAdapterCalls;

/**
 * The observed forms of a stream and of a raw answer: they behave like the library's and record the call when it ends.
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
     * The observed form of what a model call returned: a raw answer records the call when the app reads or closes it, a
     * stream when it ends, fails or is closed. Any other answer is complete, so its call is recorded as soon as it is there.
     *
     * @param result what the library returned
     * @param call the observed call
     * @param raw whether the call asked for a raw answer
     * @return the observed form, or the result as it is
     */
    static Object result(Object result, ObservedCall call, boolean raw) {
        try {
            if (result instanceof HttpResponseFor) {
                RawForwarder answer = new RawForwarder((HttpResponseFor<?>) result, call);
                call.keep(answer);
                return Forwarder.proxy(HttpResponseFor.class, answer);
            }
            if (result instanceof StreamResponse) {
                StreamForwarder stream = new StreamForwarder((StreamResponse<?>) result, call);
                call.keep(stream);
                return Forwarder.proxy(StreamResponse.class, stream);
            }
            if (result instanceof AsyncStreamResponse) {
                AsyncStreamForwarder stream = new AsyncStreamForwarder((AsyncStreamResponse<?>) result, call);
                call.keep(stream);
                return Forwarder.proxy(AsyncStreamResponse.class, stream);
            }
            if (result instanceof CompletableFuture) {
                return raw ? rawFuture((CompletableFuture<?>) result, call) : answerFuture((CompletableFuture<?>) result, call);
            }
        } catch (RuntimeException | LinkageError e) {
            AiAdapterCalls.warn(CountlyAnthropic.ADAPTER, "an answer can't be observed: " + e);
            call.answered(null);
            return result;
        }
        call.answered(result);
        return result;
    }

    /**
     * Records the call when the library completes its answer. The app gets the library's own future: cancelling it ends the
     * request.
     *
     * @param future the library's future of a complete answer
     * @param call the observed call
     * @return the same future
     */
    private static CompletableFuture<?> answerFuture(CompletableFuture<?> future, ObservedCall call) {
        call.follow(future);
        return future;
    }

    /**
     * The future of an observed raw answer. It ends like the library's future, and cancelling it cancels that one.
     *
     * @param future the library's future of a raw answer
     * @param call the observed call
     * @return the future of the observed raw answer
     */
    private static CompletableFuture<?> rawFuture(CompletableFuture<?> future, ObservedCall call) {
        CompletableFuture<Object> observed = sameKind(future);
        future.whenComplete((answer, failure) -> {
            if (failure != null) {
                call.end(failure);
                observed.completeExceptionally(failure);
            } else if (!observed.complete(result(answer, call, true))) {
                call.end(null);
                ((HttpResponseFor<?>) answer).close();
            }
        });
        observed.whenComplete((answer, failure) -> {
            if (observed.isCancelled()) {
                future.cancel(true);
            }
        });
        return observed;
    }

    /**
     * A new future of the same kind: the futures of the library can pass a cancel on to their request, from every future
     * that an app derives. Java 8 has no way to ask for one.
     *
     * @param future the library's future
     * @return an incomplete future
     */
    @SuppressWarnings("unchecked")
    private static CompletableFuture<Object> sameKind(CompletableFuture<?> future) {
        try {
            return (CompletableFuture<Object>) CompletableFuture.class.getMethod("newIncompleteFuture").invoke(future);
        } catch (ReflectiveOperationException e) {
            return new CompletableFuture<>();
        }
    }

    /**
     * Forwards the calls of a stream and observes its items.
     */
    static final class StreamForwarder extends Forwarder {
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
         * Hands out the items observed, records a stream that the app closes, and forwards the rest. The stream of some
         * versions of the library is an {@link Iterable} too.
         *
         * @param self the object that the app has
         * @param method the method
         * @param args its arguments
         * @return what the call returns
         * @throws Throwable what the library's call throws
         */
        @Override
        @SuppressWarnings("unchecked")
        Object handle(Object self, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("close".equals(name) && args.length == 0) {
                close(call, ((StreamResponse<?>) target)::close);
                return null;
            }
            if ("stream".equals(name) && args.length == 0) {
                return items();
            }
            if ("iterator".equals(name) && args.length == 0) {
                return items().iterator();
            }
            if ("spliterator".equals(name) && args.length == 0) {
                return items().spliterator();
            }
            if ("forEach".equals(name) && args.length == 1) {
                items().forEachOrdered((Consumer<Object>) args[0]);
                return null;
            }
            return pass(self, method, args);
        }

        /**
         * The items of the stream, observed.
         *
         * @return the items
         */
        private Stream<?> items() {
            Stream<?> inner = ((StreamResponse<?>) target).stream();
            return StreamSupport.stream(new ObservedItems<>(inner.spliterator(), this), false).onClose(() -> Observed.close(call, inner::close));
        }
    }

    /**
     * Forwards the calls of an async stream and observes the handler that gets its items.
     */
    static final class AsyncStreamForwarder extends Forwarder {
        private final ObservedCall call;

        /**
         * Forwards to an async stream of the library.
         *
         * @param target the library's stream
         * @param call the observed call
         */
        AsyncStreamForwarder(AsyncStreamResponse<?> target, ObservedCall call) {
            super(target);
            this.call = call;
        }

        /**
         * Observes the handler that the app gives, records a stream that the app closes, and forwards the rest. The library
         * has the handler as long as the stream runs, also when the app keeps nothing.
         *
         * @param self the stream that the app has
         * @param method the method
         * @param args its arguments
         * @return what the call returns
         * @throws Throwable what the library's call throws
         */
        @Override
        Object handle(Object self, Method method, Object[] args) throws Throwable {
            if ("subscribe".equals(method.getName()) && args.length > 0 && args[0] instanceof AsyncStreamResponse.Handler) {
                HandlerForwarder handler = new HandlerForwarder(args[0], call);
                Object[] given = args.clone();
                given[0] = proxy(AsyncStreamResponse.Handler.class, handler);
                forward(method, given);
                call.keep(handler);
                return self;
            }
            if ("close".equals(method.getName()) && args.length == 0) {
                close(call, ((AsyncStreamResponse<?>) target)::close);
                return null;
            }
            return pass(self, method, args);
        }
    }

    /**
     * Forwards the items of an async stream to the app's handler, after reading them.
     */
    static final class HandlerForwarder extends Forwarder {
        private final ObservedCall call;

        /**
         * Forwards to a handler.
         *
         * @param target the app's handler
         * @param call the observed call
         */
        HandlerForwarder(Object target, ObservedCall call) {
            super(target);
            this.call = call;
        }

        /**
         * Reads each item and the end of the stream before the app gets it. A failure in the app's own code is no error of
         * the call.
         *
         * @param self the handler that the library has
         * @param method the method
         * @param args its arguments
         * @return what the handler returns
         * @throws Throwable what the handler throws
         */
        @Override
        Object handle(Object self, Method method, Object[] args) throws Throwable {
            if ("onComplete".equals(method.getName())) {
                call.end(args[0] instanceof Optional ? (Throwable) ((Optional<?>) args[0]).orElse(null) : null);
                return forward(method, args);
            }
            call.onItem(args[0]);
            try {
                return forward(method, args);
            } catch (Throwable e) {
                call.end(null);
                throw e;
            }
        }
    }

    /**
     * Forwards the calls of a raw answer and records the call from what the app reads of it.
     */
    static final class RawForwarder extends Forwarder {
        private final ObservedCall call;
        private final AtomicReference<Object> stream = new AtomicReference<>();
        private final AtomicReference<InputStream> body = new AtomicReference<>();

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
         * Records the call when the answer is parsed, read or closed, and forwards every call. What the library's interface
         * itself does with an answer, such as reading its body into memory, it does with the observed one. An answer that
         * the app closes unread stays unread: its server can still be writing it, and the app would wait for that.
         *
         * @param self the object that the app has
         * @param method the method
         * @param args its arguments
         * @return what the call returns
         * @throws Throwable what the library's call throws
         */
        @Override
        Object handle(Object self, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("parse".equals(name) && args.length == 0) {
                return parse(method, args);
            }
            if ("body".equals(name) && args.length == 0) {
                return body((InputStream) forward(method, args));
            }
            if ("close".equals(name) && args.length == 0) {
                close(call, ((HttpResponseFor<?>) target)::close);
                return null;
            }
            return pass(self, method, args);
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
                stream.compareAndSet(null, Observed.result(parsed, call, true));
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
