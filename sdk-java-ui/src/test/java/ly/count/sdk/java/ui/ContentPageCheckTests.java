package ly.count.sdk.java.ui;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import javafx.concurrent.Worker;
import javafx.scene.web.WebView;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Tells a content page from the error documents the engine reports as a successful load, against the
 * real engine and real HTTP answers.
 * <p>
 * The content pages here are the served HTML of the server's own pages, with the script that draws
 * them held back: the check runs when the page has loaded and drawn nothing yet, which is what a
 * slow but healthy page looks like.
 */
@RunWith(JUnit4.class)
public class ContentPageCheckTests {

    private static final String HTML = "text/html; charset=utf-8";
    private static final String SCRIPT = "<script type=\"module\" crossorigin src=\"/app.js\"></script>";

    private static HttpServer server;
    private static ExecutorService serverThreads;
    private static String base;

    @BeforeClass
    public static void startToolkitAndServer() throws IOException {
        FxTestToolkit.assumeToolkitAvailable();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverThreads = Executors.newCachedThreadPool();
        server.setExecutor(serverThreads);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        // Loads and draws nothing: the page has to be recognised by what the server sent.
        serve("/app.js", 200, "text/javascript", "window.scriptRan = true;");
        server.start();
    }

    @AfterClass
    public static void stopServer() {
        if (server != null) {
            server.stop(0);
            serverThreads.shutdownNow();
        }
    }

    /**
     * What a server, or the gateway in front of it, answers with when there is no content page. The
     * engine reports every one of these as a successful load.
     */
    @Test
    public void errorDocuments_areNotContentPages() {
        serve("/not-found", 404, HTML, "Content block not found");
        serve("/not-found-plain", 404, "text/plain; charset=utf-8", "Not found");
        serve("/not-found-empty", 404, HTML, "");
        serve("/bad-gateway", 502, HTML, "<html>\r\n<head><title>502 Bad Gateway</title></head>\r\n<body>\r\n"
            + "<center><h1>502 Bad Gateway</h1></center>\r\n<hr><center>nginx</center>\r\n</body>\r\n</html>");
        serve("/server-error", 500, HTML, "Internal server error");

        Map<String, Boolean> expected = new LinkedHashMap<>();
        for (String path : new String[] { "/not-found", "/not-found-plain", "/not-found-empty", "/bad-gateway", "/server-error" }) {
            expected.put(path, false);
        }
        Assert.assertEquals(expected, check(expected.keySet()));
    }

    /**
     * The pages the content queue hands out: both content pages and a hosted survey, none of which
     * has drawn anything yet.
     */
    @Test
    public void contentPagesThatHaveDrawnNothingYet_areContentPages() {
        serve("/content", 200, HTML, "<!DOCTYPE html><html><head><title>Content Builder</title>"
            + "<script>window.contentBuilderConfig = {\"widgetConfig\":{}};</script>" + SCRIPT
            + "</head><body><div id=\"app\"></div></body></html>");
        serve("/content-render", 200, HTML, "<!DOCTYPE html><html><head><title>Content</title>"
            + "<script>window.contentMessageConfig = {\"message\":{}};</script></head>"
            + "<body><div id=\"root\"></div>" + SCRIPT + "</body></html>");
        serve("/content-element-only", 200, HTML, "<html><body><div id=\"app\"></div></body></html>");
        serve("/content-config-only", 200, HTML, "<html><head><script>window.contentMessageConfig = {};</script>"
            + "</head><body><main></main></body></html>");
        serve("/survey", 200, HTML, "<html><body><div class=\"modal-content\" style=\"display:none\">"
            + "<div class=\"survey-widget-v2__padding\"></div></div></body></html>");

        Map<String, Boolean> expected = new LinkedHashMap<>();
        for (String path : new String[] { "/content", "/content-render", "/content-element-only", "/content-config-only", "/survey" }) {
            expected.put(path, true);
        }
        Assert.assertEquals(expected, check(expected.keySet()));
    }

    /**
     * @param path the path to answer
     * @param status the HTTP status to answer with
     * @param type the content type
     * @param body the document
     */
    private static void serve(String path, int status, String type, String body) {
        server.createContext(path, exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", type);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    /**
     * Loads each path and asks the check about it the moment the engine reports the load as
     * successful, which is when the display asks.
     *
     * @param paths the paths to load
     * @return what the check said about each, {@code null} for a load that did not succeed
     */
    private static Map<String, Boolean> check(Iterable<String> paths) {
        Map<String, Boolean> answers = new LinkedHashMap<>();
        for (String path : paths) {
            CountDownLatch ended = new CountDownLatch(1);
            AtomicReference<Boolean> answer = new AtomicReference<>();
            AtomicReference<WebView> view = new AtomicReference<>();
            FxTestToolkit.onFx(() -> {
                view.set(new WebView());
                FxSurfaces.configure(view.get().getEngine());
                view.get().getEngine().getLoadWorker().stateProperty().addListener((observable, old, state) -> {
                    if (state == Worker.State.SUCCEEDED) {
                        answer.set(FxSurfaces.looksLikeContentPage(view.get().getEngine()));
                        ended.countDown();
                    } else if (state == Worker.State.FAILED) {
                        ended.countDown();
                    }
                });
                view.get().getEngine().load(base + path);
            });
            FxTestToolkit.await(ended, "the load of " + path + " to end");
            answers.put(path, answer.get());
        }
        return answers;
    }
}
