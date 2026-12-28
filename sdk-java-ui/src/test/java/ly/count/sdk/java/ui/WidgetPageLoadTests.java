package ly.count.sdk.java.ui;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javafx.animation.PauseTransition;
import javafx.scene.Scene;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;
import ly.count.sdk.java.internal.CountlyFeedbackWidget;
import ly.count.sdk.java.internal.FeedbackWidgetType;
import ly.count.sdk.java.internal.ModuleFeedback;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Which widget pages stay on screen and which are given up on, with the presenter driving the real
 * engine against real HTTP answers.
 */
@RunWith(JUnit4.class)
public class WidgetPageLoadTests {

    private static final String HTML = "text/html; charset=utf-8";
    private static final String RESIZE_ME = "{\"p\":{\"x\":0,\"y\":0,\"w\":400,\"h\":300},\"l\":{\"x\":0,\"y\":0,\"w\":400,\"h\":300}}";

    /** Off every screen, so a run on a desktop does not open cards over it. */
    private static final WidgetSurface SURFACE = new WidgetSurface(-4000, 0, 900, 700);

    private static final CountDownLatch TESTS_ARE_OVER = new CountDownLatch(1);
    private static HttpServer server;
    private static ExecutorService serverThreads;
    private static String base;
    private static Duration originalTimeout;

    @BeforeClass
    public static void startToolkitAndServer() throws IOException {
        FxTestToolkit.assumeToolkitAvailable();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverThreads = Executors.newCachedThreadPool();
        server.setExecutor(serverThreads);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        // An image that is on its way for as long as the tests run, which keeps the load of the page
        // that shows it from ending.
        server.createContext("/slow.png", exchange -> {
            try {
                TESTS_ARE_OVER.await(2, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.start();

        originalTimeout = JavaFxWidgetHost.loadTimeout;
        JavaFxWidgetHost.loadTimeout = Duration.seconds(5);
    }

    @AfterClass
    public static void stopServer() {
        if (server != null) {
            JavaFxWidgetHost.loadTimeout = originalTimeout;
            TESTS_ARE_OVER.countDown();
            server.stop(0);
            serverThreads.shutdownNow();
        }
    }

    /**
     * A page that navigates to its size signal while an image is still loading. Stopping that
     * navigation ends the load of the page too, so the engine never reports it as finished.
     */
    @Test
    public void aPageThatNavigatesToASignalWhileLoading_staysOnScreen() {
        String signal = "https://countly_action_event/?cly_widget_command=1&action=resize_me&resize_me="
            + URLEncoder.encode(RESIZE_ME, StandardCharsets.UTF_8);
        serve("/navigates", 200, widgetPage("window.location.href='" + signal + "';"));

        Presentation widget = present("/navigates");

        widget.assertStaysOnScreen();
        Assert.assertEquals("the page is told how much room it has, like any page that arrived", "900x700",
            widget.evaluate("window.toldSurface"));
        widget.dismiss();
    }

    /**
     * A page that posts its size as a message while an image is still loading, which is how the
     * survey templates do it. The card is on screen long before the load ends.
     */
    @Test
    public void aPageThatPostsItsSizeWhileLoading_staysOnScreen() {
        serve("/posts", 200, widgetPage("window.postMessage(JSON.stringify({cly_widget_command:1,"
            + "action:'resize_me',resize_me:" + RESIZE_ME + "}),'*');"));

        Presentation widget = present("/posts");

        widget.assertStaysOnScreen();
        widget.dismiss();
    }

    /**
     * The widget address of a playing campaign redirects to the content page, which is an empty
     * element until its script has drawn it and reports no size.
     */
    @Test
    public void aContentPageBehindARedirect_staysOnScreen() {
        server.createContext("/campaign", exchange -> {
            exchange.getResponseHeaders().add("Location", "/content-render");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        serve("/content-render", 200, "<!DOCTYPE html><html><head><title>Content</title>"
            + "<script>window.contentMessageConfig = {\"message\":{}};</script></head>"
            + "<body><div id=\"root\"></div></body></html>");

        Presentation widget = present("/campaign");

        widget.assertStaysOnScreen();
        widget.dismiss();
    }

    /**
     * What a server or a gateway answers when there is no widget page. The engine reports it as a
     * successful load, and the card has to go away exactly once.
     */
    @Test
    public void anErrorPage_closesTheWidgetOnce() {
        serve("/missing", 404, "Not found");
        serve("/gateway", 502, "<html><head><title>502 Bad Gateway</title></head><body>"
            + "<center><h1>502 Bad Gateway</h1></center></body></html>");

        for (String path : new String[] { "/missing", "/gateway" }) {
            Presentation widget = present(path);

            FxTestToolkit.waitUntil(path + " to be closed", () -> widget.closes.get() > 0);
            FxTestToolkit.waitUntil("the load deadline", widget.deadlinePassed::get);
            Assert.assertEquals(path, 1, widget.closes.get());
            Assert.assertFalse(path, widget.isVisible());
        }
    }

    /**
     * @param script what the page does shortly after it was parsed
     * @return a widget page with a card and an image that never arrives
     */
    private static String widgetPage(String script) {
        return "<html><head><title>test</title><script>window.addEventListener('message',function(ev){"
            + "if(ev.data&&ev.data.type==='resize'){window.toldSurface=ev.data.width+'x'+ev.data.height;}});"
            + "</script></head><body style='margin:0'><div id='widget-body' style='width:400px;height:300px'>"
            + "card<img src='/slow.png'></div><script>setTimeout(function(){" + script + "},100);</script>"
            + "</body></html>";
    }

    /**
     * @param path the path to answer
     * @param status the HTTP status to answer with
     * @param body the document
     */
    private static void serve(String path, int status, String body) {
        server.createContext(path, exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", HTML);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    /**
     * Shows a survey whose page is served at the given path, the way the SDK shows one.
     *
     * @param path the path of the widget page
     * @return the presentation, to ask what became of it
     */
    private static Presentation present(String path) {
        ModuleFeedback.Feedback feedback = mock(ModuleFeedback.Feedback.class);
        when(feedback.constructFeedbackWidgetUrl(any(), anyInt(), anyInt())).thenReturn(base + path);
        CountlyFeedbackWidget survey = new CountlyFeedbackWidget();
        survey.widgetId = path;
        survey.type = FeedbackWidgetType.survey;

        Presentation presentation = new Presentation();
        FxTestToolkit.onFx(() -> {
            presentation.webView = new WebView();
            presentation.stage = new Stage(StageStyle.UNDECORATED);
            presentation.stage.setScene(new Scene(presentation.webView, 1, 1));
            JavaFxWidgetHost host = new JavaFxWidgetHost(presentation.stage, presentation.webView, SURFACE);
            host.initialize();
            new FeedbackWidgetPresenter(host, feedback, presentation.closes::incrementAndGet).start(survey);

            // On the host's own clock and started after its deadline, so it cannot end before it.
            PauseTransition deadline = new PauseTransition(JavaFxWidgetHost.loadTimeout.add(Duration.millis(100)));
            deadline.setOnFinished(event -> presentation.deadlinePassed.set(true));
            deadline.play();
        });
        return presentation;
    }

    /** One widget on screen. */
    private static final class Presentation {

        final AtomicInteger closes = new AtomicInteger(0);
        final AtomicBoolean deadlinePassed = new AtomicBoolean(false);
        Stage stage;
        WebView webView;

        /**
         * Waits for the card to be seen, then for the time a page gets to load, and expects the card
         * to still be there.
         */
        void assertStaysOnScreen() {
            FxTestToolkit.waitUntil("the card to be seen or closed", () -> closes.get() > 0 || isVisible());
            Assert.assertEquals("closed before it was seen", 0, closes.get());
            FxTestToolkit.waitUntil("the load deadline", deadlinePassed::get);
            Assert.assertEquals("closed by the load deadline", 0, closes.get());
            Assert.assertTrue(isVisible());
        }

        /**
         * @return whether the card can be seen, which is later than when its window is shown
         */
        boolean isVisible() {
            AtomicBoolean visible = new AtomicBoolean(false);
            FxTestToolkit.onFx(() -> visible.set(stage.isShowing() && stage.getOpacity() > 0));
            return visible.get();
        }

        /**
         * @param script what to ask the page
         * @return its answer
         */
        Object evaluate(String script) {
            AtomicReference<Object> answer = new AtomicReference<>();
            FxTestToolkit.onFx(() -> answer.set(webView.getEngine().executeScript(script)));
            return answer.get();
        }

        void dismiss() {
            FxTestToolkit.onFx(stage::close);
        }
    }
}
