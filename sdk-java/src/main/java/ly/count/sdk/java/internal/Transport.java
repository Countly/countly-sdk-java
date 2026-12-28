package ly.count.sdk.java.internal;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.function.LongConsumer;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import ly.count.sdk.java.PredefinedUserPropertyKeys;
import org.json.JSONObject;

/**
 * Class managing all networking operations.
 * Contract:
 * <ul>
 *     <li>Instantiated once.</li>
 *     <li>Doesn't have any queues, sends one request at a time (guaranteed to have maximum one {@link #send(Request)} unresolved call at a time).</li>
 *     <li>Returns a {@link Future} which resolves to either success or a failure.</li>
 *     <li>Doesn't do any storage or configuration-related operations, doesn't call modules, etc.</li>
 * </ul>
 */

//class Network extends ModuleBase { - may be

public class Transport implements X509TrustManager {
    /**
     * The response code handed to the module that owns a request when an attempt to send it ended
     * before any response arrived.
     */
    static final int NO_RESPONSE_CODE = -1;

    private Log L = null;
    private static final String PARAMETER_TAMPERING_DIGEST = "SHA-256";
    private static final String CHECKSUM = "checksum256";
    static final String REQUEST_COMPRESSION_MARKER = "content_encoding=gzip";
    private InternalConfig config;

    private SSLContext sslContext;          // ssl context to use if pinning is enabled
    private List<byte[]> keyPins = null;    // list of parsed key pins
    private List<byte[]> certPins = null;   // list of parsed cert pins
    private X509TrustManager defaultTrustManager = null;    // default TrustManager to call along with Network one

    /**
     * Set for the last requests before the SDK stops, which follow one another without the cool-down between requests.
     */
    volatile boolean closing = false;

    public Transport() {
        super();
    }

    /**
     * @param config configuration to use
     * @throws IllegalArgumentException if certificate exception happens
     * @see ModuleBase#init(InternalConfig)
     */
    public void init(InternalConfig config) throws IllegalArgumentException {
        // ssl config (cert & public key pinning)
        // sha1 signing
        // 301/302 handling, probably configurable (like allowFollowingRedirects) and with response
        //      validation because public WiFi APs return 30X to login page which returns 200
        // exponential back off - not sure where to have it: either some
        //      sleeping delay in Future thread or in Service thread, probably better having it here
        // network status callbacks - may be
        // APM stuff - later

        L = config.getLogger();
        L.i("[network] Server: " + config.getServerURL());
        this.config = config;

        try {
            setPins(config.getPublicKeyPins(), config.getCertificatePins());
        } catch (CertificateException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * For testing purposes
     */
    public HttpURLConnection openConnection(String url, String params, boolean usingGET) throws IOException {
        URL u;
        if (usingGET) {
            u = new URL(url + params);
        } else {
            u = new URL(url);
        }

        HttpURLConnection connection = (HttpURLConnection) u.openConnection();

        connection.setUseCaches(false);
        connection.setDoInput(true);
        connection.setDoOutput(!usingGET);
        connection.setRequestMethod(usingGET ? "GET" : "POST");

        return connection;
    }

    /**
     * Open connection for particular request: choose GET or POST, choose multipart or urlencoded if POST,
     * set SSL context, calculate and add checksum, load and send user picture if needed.
     *
     * @param request request to send
     * @return connection, not {@link HttpURLConnection} yet
     * @throws IOException from {@link HttpURLConnection} in case of error
     */
    HttpURLConnection connection(final Request request) throws IOException {
        String endpoint = request.params.remove(Request.ENDPOINT);

        if (!request.params.has("device_id") && config.getDeviceId() != null) {
            //fallback if request does not have any device id
            request.params.add("device_id", config.getDeviceId().id);
        }

        if (endpoint == null) {
            endpoint = "/i?";
        }

        URL serverUrl = config.getServerURL();
        String path = serverUrl.toString() + endpoint;
        byte[] maybePictureData = getPictureDataFromRequest(request);
        boolean usingGET = !config.isHTTPPostForced() && request.isGettable(serverUrl) && maybePictureData == null;

        if (usingGET && config.getParameterTamperingProtectionSalt() != null) {
            request.params.add(CHECKSUM, Utils.digestHex(PARAMETER_TAMPERING_DIGEST, request.params + config.getParameterTamperingProtectionSalt(), L));
        }

        byte[] compressedBody = new byte[0];
        if (!usingGET && maybePictureData == null) {
            if (config.getParameterTamperingProtectionSalt() != null) {
                request.params.add(CHECKSUM, Utils.digestHex(PARAMETER_TAMPERING_DIGEST, request.params + config.getParameterTamperingProtectionSalt(), L));
            }
            String markedPath = compressedRequestPath(path);
            if (markedPath != null && config.getConfigurationProvider().isRequestCompressionAllowed()) {
                String body = request.params.toString();
                compressedBody = Utils.gzipRequestBody(body, L);
                if (compressedBody.length > 0) {
                    path = markedPath;
                    L.d("[Transport] connection, the request body is sent gzip-compressed, [" + body.length() + "] -> [" + compressedBody.length + "] bytes");
                }
            }
        }

        HttpURLConnection connection = openConnection(path, request.params.toString(), usingGET);
        connection.setConnectTimeout(1000 * config.getNetworkConnectionTimeout());
        connection.setReadTimeout(1000 * config.getNetworkReadTimeout());

        usePinningSocketFactory(connection);

        if (config.getCustomNetworkRequestHeaders() != null) {
            //if there are custom header values, add them
            L.v("[Transport] connection, Adding [" + config.getCustomNetworkRequestHeaders().size() + "] custom header fields");
            addCustomRequestHeaders(connection);
        }

        if (!usingGET) {
            OutputStream output = null;
            PrintWriter writer = null;
            try {
                if (maybePictureData != null) {
                    String boundary = Long.toHexString(System.currentTimeMillis());

                    connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

                    output = connection.getOutputStream();
                    writer = new PrintWriter(new OutputStreamWriter(output, Utils.UTF8), true);

                    addMultipart(output, writer, boundary, "image/jpeg", "binaryFile", "image", maybePictureData);

                    StringBuilder salting = new StringBuilder();
                    Map<String, String> map = request.params.map();
                    for (String key : map.keySet()) {
                        String value = Utils.urldecode(map.get(key));
                        salting.append(key).append('=').append(value).append('&');
                        addMultipart(output, writer, boundary, "text/plain", key, value, null);
                    }

                    if (config.getParameterTamperingProtectionSalt() != null) {
                        addMultipart(output, writer, boundary, "text/plain", CHECKSUM, Utils.digestHex(PARAMETER_TAMPERING_DIGEST, salting.substring(0, salting.length() - 1) + config.getParameterTamperingProtectionSalt(), L), null);
                    }

                    writer.append("--").append(boundary).append("--").append(Utils.CRLF).flush();
                } else {
                    //picture data is "null". If it was sent, we send "null" to server to clear the image there
                    //we send a normal request in HTTP POST, its checksum was added above
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");

                    output = connection.getOutputStream();
                    if (compressedBody.length > 0) {
                        output.write(compressedBody);
                        output.flush();
                    } else {
                        writer = new PrintWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8), true);

                        writer.write(request.params.toString());
                        writer.flush();
                    }
                }
            } finally {
                if (writer != null) {
                    try {
                        writer.close();
                    } catch (Throwable ignored) {
                    }
                }
                if (output != null) {
                    try {
                        output.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        return connection;
    }

    /**
     * The URL a compressed request goes to: the request URL with the compression marker as its only
     * query. Endpoints end with an empty query, as in {@code /i?}, which the marker fills.
     *
     * @param url the URL the request goes to
     * @return the URL with the marker, or {@code null} when the URL already has a query, where the
     * marker could not be the only one
     */
    static String compressedRequestPath(@Nonnull String url) {
        int query = url.indexOf('?');
        if (query == -1) {
            return url + "?" + REQUEST_COMPRESSION_MARKER;
        }
        return query == url.length() - 1 ? url + REQUEST_COMPRESSION_MARKER : null;
    }

    /**
     * Tells whether a connection made by {@link #connection(Request)} sends its body gzip-compressed.
     *
     * @param connection the connection
     * @return {@code true} when its URL carries the compression marker as its query
     */
    static boolean isCompressedRequest(@Nullable HttpURLConnection connection) {
        return connection != null && REQUEST_COMPRESSION_MARKER.equals(connection.getURL().getQuery());
    }

    /**
     * Stops request compression when the connection sent a compressed body; called after its answer
     * was not accepted.
     *
     * @param connection the connection whose answer was not accepted
     */
    void blockCompressionIfCompressed(@Nullable HttpURLConnection connection) {
        if (isCompressedRequest(connection)) {
            config.getConfigurationProvider().blockRequestCompression();
        }
    }

    /**
     * Opens the GET of one connection test probe: a bare request, built as
     * {@link #openBareGetConnection(String, int)} builds it, that verifies the server against the
     * configured pins and carries the custom request headers, as every queued request does. Nothing
     * is sent before the response is read.
     *
     * @param url the probe URL
     * @param timeoutMs the connect and the read timeout, in milliseconds
     * @return the connection, not connected yet
     * @throws IOException when the connection cannot be opened
     */
    HttpURLConnection openProbeConnection(@Nonnull String url, int timeoutMs) throws IOException {
        HttpURLConnection connection = openBareGetConnection(url, timeoutMs);
        usePinningSocketFactory(connection);
        addCustomRequestHeaders(connection);
        return connection;
    }

    /**
     * Opens a GET that carries nothing but its URL, follows no redirect and uses no cache. The
     * redirect setting is made on this connection only, never through the default of every
     * connection.
     *
     * @param url the URL
     * @param timeoutMs the connect and the read timeout, in milliseconds
     * @return the connection, not connected yet
     * @throws IOException when the connection cannot be opened
     */
    static HttpURLConnection openBareGetConnection(@Nonnull String url, int timeoutMs) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod("GET");
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(timeoutMs);
        connection.setReadTimeout(timeoutMs);
        connection.setDoInput(true);
        connection.setDoOutput(false);
        return connection;
    }

    /**
     * Makes an HTTPS connection verify the server against the configured pins, when pins are
     * configured.
     *
     * @param connection the connection, not connected yet
     */
    private void usePinningSocketFactory(HttpURLConnection connection) {
        if (connection instanceof HttpsURLConnection && sslContext != null) {
            HttpsURLConnection https = (HttpsURLConnection) connection;
            https.setSSLSocketFactory(sslContext.getSocketFactory());
        }
    }

    /**
     * Adds the custom request headers of the configuration, skipping any with a {@code null} or
     * empty name or a {@code null} value.
     *
     * @param connection the connection, not connected yet
     */
    private void addCustomRequestHeaders(HttpURLConnection connection) {
        Map<String, String> headers = config.getCustomNetworkRequestHeaders();
        if (headers == null) {
            return;
        }

        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key != null && value != null && !key.isEmpty()) {
                connection.addRequestProperty(key, value);
            }
        }
    }

    void addMultipart(OutputStream output, PrintWriter writer, final String boundary, final String contentType, final String name, final String value, final byte[] file) throws IOException {
        writer.append("--").append(boundary).append(Utils.CRLF);
        if (file != null) {
            writer.append("Content-Disposition: form-data; name=\"").append(name).append("\"; filename=\"").append(value).append("\"").append(Utils.CRLF);
            writer.append("Content-Type: ").append(contentType).append(Utils.CRLF);
            writer.append(Utils.CRLF).flush();
            output.write(file);
            output.flush();
            writer.append(Utils.CRLF).flush();
        } else {
            writer.append("Content-Disposition: form-data; name=\"").append(name).append("\"").append(Utils.CRLF);
            writer.append(Utils.CRLF).append(value).append(Utils.CRLF).flush();
        }
    }

    /**
     * Returns valid picture information
     * If we have the bytes, give them
     * Otherwise load them from disk
     *
     * @param request picture path or base64 encoded byte array
     * @return picture data
     */
    byte[] getPictureDataFromRequest(Request request) {
        String maybeLocalPath = request.params.remove(PredefinedUserPropertyKeys.PICTURE_PATH);
        String maybePictureData = request.params.remove(ModuleUserProfile.PICTURE_BYTES);

        byte[] data = null;

        //first check for pure bytes
        if (!Utils.isEmptyOrNull(maybePictureData)) {
            data = Utils.Base64.decode(maybePictureData, L);
        } else if (!Utils.isEmptyOrNull(maybeLocalPath)) {
            //if no bytes, check for local path
            File file = new File(maybeLocalPath);
            try {
                data = Files.readAllBytes(file.toPath());
            } catch (IOException e) {
                L.e("[Transport] getPictureDataFromRequest, Error while reading picture, wont send from path:[ " + maybeLocalPath + "], " + e);
            }
        }

        return data;
    }

    String response(HttpURLConnection connection) {
        BufferedReader reader = null;
        try {
            InputStream responseInputStream;

            try {
                //assume there will be no error
                responseInputStream = connection.getInputStream();
            } catch (Exception ex) {
                //in case of exception, assume there was a error in the request
                //and change streams
                responseInputStream = connection.getErrorStream();
            }

            reader = new BufferedReader(new InputStreamReader(responseInputStream));
            StringBuilder total = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                total.append(line).append('\n');
            }
            return total.toString();
        } catch (IOException e) {
            L.w("[network] Error while reading server response " + e);
            return null;
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * Sends a request once and hands its response to the module that owns it. While the request
     * carries a batch of gathered log lines, the sending thread is marked as doing their transport
     * work, so nothing logged about the upload is gathered.
     *
     * @param request request to send
     * @return the task sending the request, resolving to whether the server accepted it
     */
    public Tasks.Task<Boolean> send(final Request request) {
        return send(request, null);
    }

    /**
     * Sends a request as {@link #send(Request)} does, and tells how long the server took to answer
     * it: from opening the connection, which sends the request, to reading the whole response.
     *
     * @param request request to send
     * @param responseTimeListener given the response time in milliseconds once a response was read,
     *     never called when none was; {@code null} for none
     * @return the task sending the request, resolving to whether the server accepted it
     */
    Tasks.Task<Boolean> send(final Request request, @Nullable final LongConsumer responseTimeListener) {
        return new Tasks.Task<Boolean>(request.storageId()) {
            @Override
            public Boolean call() {
                L.setOwnTransportWork(request.params.has(Log.keySdkLogs));
                try {
                    return send();
                } finally {
                    L.setOwnTransportWork(false);
                }
            }

            public Boolean send() {
                L.i("[network] [send] Sending request: " + request);

                HttpURLConnection connection = null;
                Class<? extends ModuleBase> requestOwner = null;
                try {
                    requestOwner = request.owner();
                    request.params.remove(Request.MODULE);

                    long sendStartNs = System.nanoTime();
                    connection = connection(request);
                    connection.connect();

                    int code = connection.getResponseCode();

                    String response = response(connection);
                    if (responseTimeListener != null) {
                        responseTimeListener.accept((System.nanoTime() - sendStartNs) / 1_000_000L);
                    }

                    try {
                        if (closing) {
                            L.d("[network] the SDK stops, the next request follows without a cool-down");
                        } else if (request.params.has(Params.PARAM_OLD_DEVICE_ID) || request.params.has("token_session")) {
                            if (config.getNetworkImportantRequestCooldown() > 0) {
                                Thread.sleep(config.getNetworkImportantRequestCooldown());
                            }
                        } else {
                            if (config.getNetworkRequestCooldown() > 0) {
                                Thread.sleep(config.getNetworkRequestCooldown());
                            }
                        }
                    } catch (InterruptedException ie) {
                        L.w("[network] Interrupted while waiting for did change request cooldown " + ie);
                    }

                    SDKCore.instance.onRequestCompleted(request, response, code, requestOwner);

                    Boolean accepted = processResponse(code, response, request.storageId());
                    if (!Boolean.TRUE.equals(accepted)) {
                        blockCompressionIfCompressed(connection);
                    }
                    return accepted;
                } catch (IOException e) {
                    L.d("[network] Error while sending request " + request + " " + e);
                    notifyOwnerOfAttemptWithoutResponse(request, requestOwner);
                    return false;
                } catch (Exception e) {
                    L.e("[network] Unexpected error while sending request " + request + " " + e);
                    return false;
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
        };
    }

    /**
     * Tells the module that owns a request that an attempt to send it ended before a response
     * arrived, with a {@code null} response and {@link #NO_RESPONSE_CODE}.
     *
     * @param request the request
     * @param requestOwner the module that owns it, {@code null} for none
     */
    private void notifyOwnerOfAttemptWithoutResponse(Request request, Class<? extends ModuleBase> requestOwner) {
        SDKCore core = SDKCore.instance;
        if (core == null || requestOwner == null) {
            return;
        }

        try {
            core.onRequestCompleted(request, null, NO_RESPONSE_CODE, requestOwner);
        } catch (Exception e) {
            L.e("[network] Failed to tell the owner of request [" + request.storageId() + "] that it got no response, [" + e + "]");
        }
    }

    /**
     * Whether a response means the server accepted the request: a 2xx code and a JSON object body
     * that has a {@code result}, the rule {@link #processResponse(int, String, Long)} applies.
     *
     * @param code the response code
     * @param response the response body, {@code null} when none arrived
     * @return {@code true} when the request was accepted
     */
    static boolean isSuccessfulResponse(int code, String response) {
        if (response == null) {
            return false;
        }

        try {
            return isSuccessfulResponse(code, new JSONObject(response));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Whether a parsed response means the server accepted the request.
     *
     * @param code the response code
     * @param response the parsed response body
     * @return {@code true} for a 2xx code with a {@code result}
     */
    private static boolean isSuccessfulResponse(int code, JSONObject response) {
        return code >= 200 && code < 300 && response.has("result");
    }

    /**
     * Whether the server accepted a queued request. An answer it did not accept is kept for the
     * health check, which reports the last one; a request without an answer changes nothing there.
     * A failed request is logged at debug level, as the health check reports it on its own.
     *
     * @param code the response code
     * @param response the response body, {@code null} when none could be read
     * @param requestId the storage ID of the request, for the log
     * @return {@code true} when the server accepted the request
     */
    Boolean processResponse(int code, String response, Long requestId) {
        L.i("[network] [processResponse] Code [" + code + "] response [" + response + "] for request[" + requestId + "]");

        if (response == null) {
            L.d("[network] Null response for request [" + requestId + "]");
            return false;
        }

        try {
            JSONObject jsonObject = new JSONObject(response);
            if (isSuccessfulResponse(code, jsonObject)) {
                L.d("[network] Success");
                return true;
            } else {
                L.d("[network] Fail: code :" + code + ", result: " + response);
                L.logFailedNetworkRequest(code, response);
                return false;
            }
        } catch (Exception e) {
            L.d("[network] Failed to parse response as JSON for request [" + requestId + "], response: [" + response + "], error: [" + e.getMessage() + "]");
            L.logFailedNetworkRequest(code, response);
            return false;
        }
    }

    private static String trimPem(String pem) {
        String body = pem.trim();

        final String beginPK = "-----BEGIN PUBLIC KEY-----";
        if (body.startsWith(beginPK)) {
            body = body.substring(body.indexOf(beginPK) + beginPK.length());
        }

        final String beginCert = "-----BEGIN CERTIFICATE-----";
        if (body.startsWith(beginCert)) {
            body = body.substring(body.indexOf(beginCert) + beginCert.length());
        }

        if (body.contains("-----END ")) {
            body = body.substring(0, body.indexOf("-----END"));
        }
        // All whitespace, not only "\n": keytool and Windows tools write the base64 body with
        // "\r\n" line ends, and a stray "\r" makes the decoder reject the whole pin.
        return body.replaceAll("\\s", "");
    }

    private void setPins(Set<String> keys, Set<String> certs) throws CertificateException {
        keyPins = new ArrayList<>();
        certPins = new ArrayList<>();

        if (keys != null) {
            for (String key : keys) {
                try {
                    byte[] data = Utils.readStream(Transport.class.getClassLoader().getResourceAsStream(key), L);
                    if (data != null) {
                        String string = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(data)).toString();
                        if (string.contains("--BEGIN")) {
                            data = Utils.Base64.decode(trimPem(string), L);
                        }
                    } else {
                        data = Utils.Base64.decode(trimPem(key), L);
                    }

                    if (data == null) {
                        // Base64.decode returns null for a malformed pin; passing that on made
                        // Countly.init() throw instead of reporting a bad pin.
                        L.e("[network] Public key pin is not valid base64, ignoring it: " + key);
                        continue;
                    }

                    try {
                        X509EncodedKeySpec spec = new X509EncodedKeySpec(data);
                        KeyFactory kf = KeyFactory.getInstance("RSA");
                        PublicKey k = kf.generatePublic(spec);

                        keyPins.add(k.getEncoded());
                    } catch (InvalidKeySpecException e) {
                        L.d("[network] Certificate in instead of public key it seems " + e);
                        CertificateFactory cf = CertificateFactory.getInstance("X.509");
                        Certificate cert = cf.generateCertificate(new ByteArrayInputStream(data));
                        keyPins.add(cert.getPublicKey().getEncoded());
                    }
                } catch (NoSuchAlgorithmException e) {
                    L.d("[network] Shouldn't happen " + key);
                }
            }
        }

        if (certs != null) {
            for (String cert : certs) {
                byte[] data = Utils.readStream(Transport.class.getClassLoader().getResourceAsStream(cert), L);
                if (data != null) {
                    String string = new String(data);
                    if (string.contains("--BEGIN")) {
                        data = Utils.Base64.decode(trimPem(string), L);
                    }
                } else {
                    data = Utils.Base64.decode(trimPem(cert), L);
                }

                if (data == null) {
                    L.e("[network] Certificate pin is not valid base64, ignoring it: " + cert);
                    continue;
                }

                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                Certificate certificate = cf.generateCertificate(new ByteArrayInputStream(data));
                certPins.add(certificate.getEncoded());
            }
        }

        try {
            TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance("X509");
            trustManagerFactory.init((KeyStore) null);

            for (TrustManager trustManager : trustManagerFactory.getTrustManagers()) {
                if (trustManager instanceof X509TrustManager) {
                    defaultTrustManager = (X509TrustManager) trustManager;
                }
            }

            if (!keyPins.isEmpty() || !certPins.isEmpty()) {
                sslContext = SSLContext.getInstance("TLS");
                sslContext.init(null, new TrustManager[] { this }, null);
            }
        } catch (Throwable t) {
            throw new CertificateException(t);
        }
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        if (defaultTrustManager != null) {
            defaultTrustManager.checkClientTrusted(chain, authType);
        }
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        if (keyPins.isEmpty() && certPins.isEmpty()) {
            return;
        }

        if (chain == null) {
            throw new IllegalArgumentException("PublicKeyManager: X509Certificate array is null");
        }

        if (chain.length == 0) {
            throw new IllegalArgumentException("PublicKeyManager: X509Certificate is empty");
        }

        if (authType == null) {
            throw new CertificateException("PublicKeyManager: AuthType is null");
        }

        if (authType.isEmpty()) {
            throw new CertificateException("PublicKeyManager: AuthType is empty");
        }

        // Perform standard SSL/TLS checks
        if (defaultTrustManager != null) {
            defaultTrustManager.checkServerTrusted(chain, authType);
        }

        byte[] serverPublicKey = chain[0].getPublicKey().getEncoded();

        for (byte[] key : keyPins) {
            if (Arrays.equals(key, serverPublicKey)) {
                return;
            }
        }

        byte[] serverCertificate = chain[0].getEncoded();
        for (byte[] key : certPins) {
            if (Arrays.equals(key, serverCertificate)) {
                return;
            }
        }

        throw new CertificateException("Neither certificate nor public key passed pinning validation");
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
    }
}
