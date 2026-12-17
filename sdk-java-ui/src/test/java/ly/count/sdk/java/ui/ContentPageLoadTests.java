package ly.count.sdk.java.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * When a content block's page counts as arrived and when as failed, with no toolkit involved.
 * <p>
 * The content zone stays blocked until the block is reported closed, so every case checks the whole
 * list of outcomes: one, the right one, and nothing after it.
 */
@RunWith(JUnit4.class)
public class ContentPageLoadTests {

    private final List<String> outcomes = new ArrayList<>();
    private final AtomicBoolean contentPage = new AtomicBoolean(true);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicInteger pageChecks = new AtomicInteger();
    private ContentPageLoad load;

    @Before
    public void newLoad() {
        load = new ContentPageLoad(() -> {
            pageChecks.incrementAndGet();
            return contentPage.get();
        }, closed::get, new ContentPageLoad.Listener() {
            @Override
            public void onPageArrived() {
                outcomes.add("arrived");
            }

            @Override
            public void onPageFailed(String reason) {
                outcomes.add("failed: " + reason);
                // What the display does: the block is closed and the engine is sent to a blank page,
                // which then loads successfully too.
                closed.set(true);
            }
        });
    }

    /**
     * A 404 or a gateway error is a successful load of an error document. It has to fail the block,
     * once, whatever the engine and the deadline report afterwards.
     */
    @Test
    public void anErrorPageThatLoadsSuccessfully_failsTheBlockOnce() {
        contentPage.set(false);

        load.onLoadSucceeded();
        load.onLoadSucceeded();
        load.onLoadFailed();
        load.onDeadline();

        Assert.assertEquals(Collections.singletonList(
            "failed: the server answered with something that is not a content page"), outcomes);
    }

    /**
     * A content page arrives once, and is not judged again: what it navigates to later, to signal
     * the SDK, must not fail a block that is on screen.
     */
    @Test
    public void aContentPage_arrivesOnceAndIsNotJudgedAgain() {
        load.onLoadSucceeded();
        contentPage.set(false);
        load.onLoadSucceeded();
        load.onLoadFailed();
        load.onDeadline();

        Assert.assertEquals(Collections.singletonList("arrived"), outcomes);
        Assert.assertEquals(1, pageChecks.get());
    }

    /**
     * A page is judged only once it has loaded, however long that takes within the deadline.
     */
    @Test
    public void aPageStillLoading_isNotJudged() {
        Assert.assertEquals(0, pageChecks.get());
        Assert.assertEquals(Collections.emptyList(), outcomes);

        load.onLoadSucceeded();
        Assert.assertEquals(Collections.singletonList("arrived"), outcomes);
    }

    /**
     * Stopping a signalling navigation ends the load it interrupts, so a page that signals while it
     * is still loading never reports a finished load. The signal itself says the page is there, and
     * the deadline must not take it down.
     */
    @Test
    public void aPageThatSignalsWhileStillLoading_hasArrived() {
        load.onPageSignalled();
        load.onPageSignalled();
        load.onDeadline();
        load.onLoadSucceeded();

        Assert.assertEquals(Collections.singletonList("arrived"), outcomes);
    }

    /**
     * The signal can be the one that closes the block, and then there is nothing left to show.
     */
    @Test
    public void aPageWhoseSignalClosedTheBlock_doesNotArrive() {
        closed.set(true);
        load.onPageSignalled();

        Assert.assertEquals(Collections.emptyList(), outcomes);
    }

    /**
     * A refused connection fails the load itself, and a page that never answers runs into the
     * deadline. Both fail the block once, without looking at a document that is not there.
     */
    @Test
    public void aLoadThatFailsOrNeverEnds_failsTheBlockOnce() {
        load.onLoadFailed();
        load.onLoadSucceeded();
        load.onDeadline();

        List<String> refused = new ArrayList<>(outcomes);
        outcomes.clear();
        closed.set(false);
        newLoad();
        load.onDeadline();
        load.onLoadFailed();
        load.onLoadSucceeded();

        Assert.assertEquals(Arrays.asList("failed: the content page could not be loaded",
            "failed: the content page did not load in time, giving up"),
            Arrays.asList(refused.get(0), outcomes.get(0)));
        Assert.assertEquals(1, refused.size());
        Assert.assertEquals(1, outcomes.size());
        Assert.assertEquals(0, pageChecks.get());
    }

    /**
     * A block closed while its page was still loading is over: the page arriving afterwards must not
     * put it back on screen.
     */
    @Test
    public void aPageArrivingAfterTheBlockWasClosed_isIgnored() {
        closed.set(true);
        load.onLoadSucceeded();

        Assert.assertEquals(Collections.emptyList(), outcomes);
        Assert.assertEquals(0, pageChecks.get());
    }
}
