package ly.count.sdk.java.internal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Takes every request of the SDK as a Countly server does, keeps it decoded and answers it. The requests of the request
 * queue and the direct ones are kept apart: only the first tell how many requests remain.
 */
final class StandInServer {
    private static final String PATH = "path";
    //the parameter that tells what a request is, and its short name; the first one that a request has counts
    private static final String[][] KINDS = {
        { "begin_session", "begin" }, { "end_session", "end" }, { "session_id", "update" }, { "old_device_id", "merge" },
        { "user_details", "user" }, { "crash", "crash" }, { "country_code", "location" }, { "keys", "enrollment" },
        { "sdk_logs", "logs" }, { "ct_results", "connection test" }
    };

    /** The requests of the request queue that arrived, decoded, in their order. */
    final List<Map<String, String>> queued = new CopyOnWriteArrayList<>();
    /** The direct requests that arrived, decoded, in their order. */
    final List<Map<String, String>> direct = new CopyOnWriteArrayList<>();
    /** The connections the SDK opened, also those that ended without an answer. */
    final AtomicInteger attempts = new AtomicInteger();
    final AtomicBoolean reachable = new AtomicBoolean(true);
    final AtomicReference<String> settings = new AtomicReference<>(new ServerConfigBuilder().build());
    final AtomicBoolean holdsTheQueue = new AtomicBoolean(false);
    /** The requests whose answer {@link #release()} brings. */
    final AtomicInteger waitingInTheQueue = new AtomicInteger();
    final AtomicInteger waitingDirect = new AtomicInteger();
    private final AtomicReference<String> held = new AtomicReference<>("");
    private final AtomicReference<CountDownLatch> gate = new AtomicReference<>(new CountDownLatch(0));
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final HttpServer http;

    /** Starts on a free port that only this computer can reach. */
    StandInServer() throws IOException {
        http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        http.createContext("/", this::handle);
        http.setExecutor(threads);
        http.start();
    }

    /** The address of the server. */
    String url() {
        return "http://" + http.getAddress().getAddress().getHostAddress() + ":" + http.getAddress().getPort();
    }

    /** Ends the server. */
    void stop() {
        release();
        http.stop(0);
        threads.shutdownNow();
    }

    /** Forgets what arrived so far. */
    void forget() {
        queued.clear();
        direct.clear();
    }

    /** Keeps the requests of the queue with this short name on their way from now on: they arrive, but the answer waits. */
    void holdAnswersOfTheQueue(String name) {
        holdsTheQueue.set(true);
        holdDirectAnswers(name);
    }

    /** Keeps the direct requests with this short name on their way from now on: they arrive, but the answer waits. */
    void holdDirectAnswers(String name) {
        gate.set(new CountDownLatch(1));
        held.set(name);
    }

    /** Answers the requests that wait, and the later ones at once. Returns when none waits any more. */
    void release() {
        held.set("");
        gate.get().countDown();
        holdsTheQueue.set(false);
        while (waitingInTheQueue.get() + waitingDirect.get() > 0) {
            LockSupport.parkNanos(1_000_000);
        }
    }

    /** The short names of the requests of the request queue, in their order. */
    List<String> sent() {
        List<String> names = new ArrayList<>();
        for (Map<String, String> request : queued) {
            names.add(describe(request));
        }
        return names;
    }

    /** The short names of the direct requests, in their order. */
    List<String> asked() {
        List<String> names = new ArrayList<>();
        for (Map<String, String> request : direct) {
            names.add(describeDirect(request));
        }
        return names;
    }

    /** The first request of the queue whose short name begins with the given one, empty when there is none. */
    Map<String, String> first(String name) {
        for (Map<String, String> request : queued) {
            if (describe(request).startsWith(name)) {
                return request;
            }
        }
        return Collections.emptyMap();
    }

    /** The last request of the queue whose short name begins with the given one, empty when there is none. */
    Map<String, String> last(String name) {
        Map<String, String> last = Collections.emptyMap();
        for (Map<String, String> request : queued) {
            if (describe(request).startsWith(name)) {
                last = request;
            }
        }
        return last;
    }

    /** The last direct request with the short name, empty when there is none. */
    Map<String, String> lastDirect(String name) {
        Map<String, String> last = Collections.emptyMap();
        for (Map<String, String> request : direct) {
            if (describeDirect(request).equals(name)) {
                last = request;
            }
        }
        return last;
    }

    /** The counters of the last health check that arrived, with no counts when there was none. */
    JSONObject healthCheck() {
        return new JSONObject(lastDirect("health check").getOrDefault("hc", "{\"lc\":{}}"));
    }

    /** The value of a parameter in each request of the queue, in their order. */
    List<String> allValuesOf(String param) {
        List<String> values = new ArrayList<>();
        for (Map<String, String> request : queued) {
            values.add(String.valueOf(request.get(param)));
        }
        return values;
    }

    /** The different values of a parameter in the requests of the queue. */
    List<String> valuesOf(String param) {
        return new ArrayList<>(new TreeSet<>(allValuesOf(param)));
    }

    /** The short names of the events of all requests, in their order. */
    List<String> eventNames() {
        List<String> names = new ArrayList<>();
        for (Map<String, String> request : queued) {
            names.addAll(eventNames(request));
        }
        return names;
    }

    /** The log lines of the SDK that arrived, as one text. */
    String logLines() {
        StringBuilder lines = new StringBuilder();
        for (Map<String, String> request : queued) {
            lines.append(request.get("sdk_logs")).append('\n');
        }
        return lines.toString();
    }

    /** Keeps a request and answers it, unless the server can not be reached. */
    private void handle(HttpExchange exchange) throws IOException {
        attempts.incrementAndGet();
        if (!reachable.get()) {
            exchange.close();
            return;
        }

        String body = new String(GzipStandInRequest.readAll(exchange.getRequestBody()), StandardCharsets.UTF_8);
        Map<String, String> request = decode(body.isEmpty() ? String.valueOf(exchange.getRequestURI().getRawQuery()) : body);
        request.put(PATH, exchange.getRequestURI().getPath());
        boolean ofTheQueue = request.containsKey("rr");
        (ofTheQueue ? queued : direct).add(request);
        if (held.get().equals(ofTheQueue ? describe(request) : describeDirect(request))) {
            waitForTheRelease(ofTheQueue ? waitingInTheQueue : waitingDirect);
        }

        byte[] answer = answerTo(ofTheQueue ? "" : describeDirect(request)).getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, answer.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(answer);
        }
    }

    /** Counts a request as waiting until {@link #release()}. */
    private void waitForTheRelease(AtomicInteger waiting) {
        waiting.incrementAndGet();
        try {
            gate.get().await(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            waiting.decrementAndGet();
        }
    }

    /** The answer to a direct request with the short name, or a success. */
    private String answerTo(String name) {
        switch (name) {
            case "settings":
                return settings.get();
            case "remote config":
                return "{\"color\":\"red\"}";
            case "feedback widgets":
                return "{\"result\":[]}";
            default:
                return "{\"result\":\"Success\"}";
        }
    }

    /** The parameters of a request, decoded. */
    static SortedMap<String, String> decode(String params) {
        SortedMap<String, String> decoded = new TreeMap<>();
        for (String param : params.split("&")) {
            int end = param.indexOf('=');
            if (end > 0) {
                decoded.put(param.substring(0, end), Utils.urldecode(param.substring(end + 1)));
            }
        }
        return decoded;
    }

    /** The short name of a request of the queue. */
    static String describe(Map<String, String> request) {
        if (request.containsKey("events")) {
            return "events" + eventNames(request);
        }
        if (request.containsKey("consent")) {
            return "consent of " + featuresWithConsent(new JSONObject(request.get("consent")));
        }
        for (String[] kind : KINDS) {
            if (request.containsKey(kind[0])) {
                return kind[1];
            }
        }
        if (request.containsKey("location")) {
            return request.get("location").isEmpty() ? "location erased" : "location";
        }
        return request.toString();
    }

    /** The features that have consent in a consent state: "all" of the ones it names, "none", or their names. */
    private static String featuresWithConsent(JSONObject state) {
        TreeSet<String> given = new TreeSet<>(state.keySet());
        given.removeIf(feature -> !state.getBoolean(feature));
        if (given.isEmpty()) {
            return "none";
        }
        return given.size() == state.length() ? "all" : String.join(", ", given);
    }

    /** The short name of a direct request. A connection test asks each path without any parameter. */
    private static String describeDirect(Map<String, String> request) {
        if (request.containsKey("hc")) {
            return "health check";
        }
        Map<String, String> methods = new ConcurrentHashMap<>();
        methods.put("sc", "settings");
        methods.put("rc", "remote config");
        methods.put("queue", "content");
        methods.put("feedback", "feedback widgets");
        boolean ofAnApp = request.containsKey("app_key");
        return ofAnApp ? methods.getOrDefault(request.get("method"), request.toString()) : "probe of " + request.get(PATH);
    }

    /** The events of a request, none for a request without. */
    static List<JSONObject> eventsIn(Map<String, String> request) {
        List<JSONObject> events = new ArrayList<>();
        JSONArray array = new JSONArray(request.getOrDefault("events", "[]"));
        for (int i = 0; i < array.length(); i++) {
            events.add(array.getJSONObject(i));
        }
        return events;
    }

    /** The short names of the events of a request: its key, or for a view "+" with its name, or "-" for its end. */
    private static List<String> eventNames(Map<String, String> request) {
        List<String> names = new ArrayList<>();
        for (JSONObject event : eventsIn(request)) {
            JSONObject segmentation = event.optJSONObject("segmentation");
            if (ModuleViews.KEY_VIEW_EVENT.equals(event.getString("key"))) {
                String start = segmentation.has("start") ? " start" : "";
                names.add(segmentation.has("visit") ? "+" + segmentation.getString("name") + start : "-" + segmentation.getString("name"));
            } else {
                names.add(event.getString("key"));
            }
        }
        return names;
    }
}
