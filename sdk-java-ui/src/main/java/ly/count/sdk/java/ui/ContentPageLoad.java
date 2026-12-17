package ly.count.sdk.java.ui;

import java.util.function.BooleanSupplier;

/**
 * Decides, once per content block, whether its page arrived or failed.
 * <p>
 * The engine reports a load in several steps, and more than one of them can end it: the page
 * arriving, the page signalling before its load is over, the load failing, or nothing happening
 * until the deadline. Only the first one counts, because the content zone waits for exactly one
 * close and everything the engine reports afterwards (a cancelled signalling navigation, the blank
 * page a closed block is sent to) is not about the block any more.
 * <p>
 * Holds no toolkit types, so the decision can be tested without a window. Every method is called on
 * the JavaFX application thread.
 */
final class ContentPageLoad {

    /** What the display does with the decision. Exactly one of these is called, at most once. */
    interface Listener {

        /** The content page is there and can be shown. */
        void onPageArrived();

        /**
         * There is no content page to show.
         *
         * @param reason what went wrong, for the log
         */
        void onPageFailed(String reason);
    }

    private final BooleanSupplier isContentPage;
    private final BooleanSupplier isClosed;
    private final Listener listener;
    private boolean settled;

    /**
     * @param isContentPage asks whether the document the engine holds is a content page
     * @param isClosed whether the block was already closed, by the page or by the user
     * @param listener told about the one outcome
     */
    ContentPageLoad(BooleanSupplier isContentPage, BooleanSupplier isClosed, Listener listener) {
        this.isContentPage = isContentPage;
        this.isClosed = isClosed;
        this.listener = listener;
    }

    /**
     * The engine finished loading a document, which is not yet the content page: it reports the
     * error document of a 404 or a gateway the same way.
     */
    void onLoadSucceeded() {
        if (settled || isClosed.getAsBoolean()) {
            return;
        }
        if (!isContentPage.getAsBoolean()) {
            fail("the server answered with something that is not a content page");
            return;
        }
        arrive();
    }

    /**
     * The page sent the SDK a signal by navigating to it. Stopping that navigation also ends a load
     * that is still running, so such a page never reports a finished one: the signal is what says it
     * is there.
     */
    void onPageSignalled() {
        arrive();
    }

    /**
     * The engine could not load the page at all.
     */
    void onLoadFailed() {
        fail("the content page could not be loaded");
    }

    /**
     * The time a page gets to load is over.
     */
    void onDeadline() {
        fail("the content page did not load in time, giving up");
    }

    private void arrive() {
        if (settled || isClosed.getAsBoolean()) {
            return;
        }
        settled = true;
        listener.onPageArrived();
    }

    private void fail(String reason) {
        if (settled) {
            return;
        }
        settled = true;
        listener.onPageFailed(reason);
    }
}
