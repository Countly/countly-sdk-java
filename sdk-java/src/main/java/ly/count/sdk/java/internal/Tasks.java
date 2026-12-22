package ly.count.sdk.java.internal;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Encapsulation of {@link ExecutorService} for single thread case which returns the same
 * {@link Future} for {@link Task}s with the same id.
 */

public class Tasks {
    public static final Long ID_STRICT = 0L;
    public static final Long ID_LIST = -1L;
    final Log L;
    /**
     * Service which runs {@link Callable}s
     */
    private final ExecutorService executor;
    private volatile Long running = null;

    /**
     * Map of {@link Future}s for {@link Callable}s not yet resolved
     */
    private final Map<Long, Future> pending;

    /**
     * How many tasks were handed over and did not finish yet, their callbacks included. Guarded by {@link #pending}.
     */
    private int unfinished = 0;

    public static abstract class Task<T> implements Callable<T> {
        Long id;

        Task(Long id) {
            this.id = id;
        }

        abstract public T call() throws Exception;
    }

    public interface Callback<T> {
        void call(T param) throws Exception;
    }

    public Tasks(final String name, Log L) {
        this.L = L;
        executor = Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, name));
        pending = new HashMap<>();
    }

    /**
     * Runs {@link Task} supplied in a single thread executor in a way which omits duplicate tasks
     * which are scheduled to run prior to last one.
     * Example: tasks ABCD, adding task C, queue becomes ABDC.
     *
     * @param task task to run
     * @param <T> Callable result type
     * @return Future of task result
     */
    public <T> Future<T> run(final Task<T> task) {
        return run(task, null);
    }

    /**
     * Runs {@link Task} supplied in a single thread executor in a way which omits duplicate tasks
     * which are scheduled to run prior to last one.
     * Example: tasks ABCD, adding task C, queue becomes ABDC.
     *
     * @param task task to run
     * @param callback callback to call after task completion in executor thread
     * @param <T> Callable result type
     * @return Future of task result
     */
    <T> Future<T> run(final Task<T> task, final Callback<T> callback) {
        synchronized (pending) {
            //            L.d("pending " + pending.keySet() + ", running " + task.id);
            if (!task.id.equals(0L)) {
                @SuppressWarnings("unchecked")
                Future<T> existing = pending.get(task.id);

                // In case task with same id is already in queue and isn't running yet, return its future instead of adding another task
                if (existing != null) {
                    if (!existing.isDone() && !existing.isCancelled() && (running == null || !running.equals(task.id))) {
                        //                        L.d(task.id + " exists");
                        return existing;
                    }
                }
            }

            Future<T> future = executor.submit(new Task<T>(task.id) {
                @Override
                public T call() throws Exception {
                    try {
                        return runNow(task, callback);
                    } finally {
                        synchronized (pending) {
                            unfinished--;
                            pending.notifyAll();
                        }
                    }
                }
            });
            unfinished++;

            if (!task.id.equals(0L)) {
                pending.put(task.id, future);
            }

            return future;
        }
    }

    /**
     * Runs a task and then its callback on the calling thread, which is the one of the executor.
     *
     * @param task task to run
     * @param callback callback to call after the task, {@code null} for none
     * @param <T> Callable result type
     * @return the task's result
     * @throws Exception what the task or its callback threw
     */
    private <T> T runNow(Task<T> task, Callback<T> callback) throws Exception {
        running = task.id;
        T result;
        try {
            result = task.call();
        } finally {
            synchronized (pending) {
                if (!task.id.equals(0L)) {
                    pending.remove(task.id);
                }
                running = null;
            }
        }
        if (callback != null) {
            callback.call(result);
        }
        return result;
    }

    boolean isRunning() {
        return running != null;
    }

    /**
     * Waits until no task is left, those that a task or its callback adds included.
     *
     * @param timeoutMs how long to wait at most, in milliseconds
     * @return whether no task is left
     * @throws InterruptedException when the calling thread is interrupted while it waits
     */
    boolean awaitIdle(long timeoutMs) throws InterruptedException {
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        synchronized (pending) {
            while (unfinished > 0) {
                long leftMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
                if (leftMs <= 0) {
                    return false;
                }
                pending.wait(leftMs);
            }
            return true;
        }
    }

    /**
     * Shuts down without waiting for the running task, which is interrupted; tasks that did not start yet are dropped.
     */
    void shutdownNow() {
        executor.shutdownNow();
    }

    void shutdown() {
        if (!executor.isShutdown() && !executor.isTerminated()) {
            //            L.i("shutting down");
            executor.shutdown();
            try {
                // Wait a while for existing tasks to terminate
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    executor.shutdownNow(); // Cancel currently executing tasks
                    // Wait a while for tasks to respond to being cancelled
                    if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                        if (L != null) {
                            L.e("[Task] didn't shutdown gracefully");
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (L != null) {
                    L.w("[Task] Interrupted while waiting for the running tasks, they end on their own");
                }
            } catch (Throwable t) {
                if (L != null) {
                    L.e("[Task] Error while shutting down tasks " + t);
                }
            }
        }
    }

    void await() {
        try {
            executor.submit(() -> {
            }).get();
        } catch (InterruptedException | ExecutionException e) {
            if (L != null) {
                L.e("[Task] Interrupted while waiting for Tasks to finish running tasks " + e);
            }
        }
    }
}
