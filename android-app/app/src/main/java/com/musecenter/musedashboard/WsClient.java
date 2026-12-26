package com.musecenter.musedashboard;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal blocking WebSocket client (RFC 6455) over TLS, hand-written frames,
 * Java 8 / Android API 30+, no third-party libraries.
 *
 * <p>Supports direct TCP, HTTP CONNECT proxies and SOCKS5 proxies (with
 * optional user/password), client masking, fragmented messages, and
 * ping/pong. Proxy strings use the same shape as the rest of the app
 * ({@code scheme://[user:pass@]host:port}); a bare {@code host:port} is
 * treated as an HTTP proxy. Supported schemes: http, socks, socks5.
 *
 * <p>Inbound frames are read on a daemon reader thread into a queue so that
 * receive deadlines never rely on {@code SO_TIMEOUT} on an {@link SSLSocket}
 * (a read timeout mid-record can corrupt TLS state on some providers).
 * Timeouts during connect / proxy negotiation / upgrade use SO_TIMEOUT and
 * abort the whole connection, which is safe.
 */
public final class WsClient {

    /** Receive deadline expired; the connection is still usable. */
    public static final class Timeout extends IOException {
        Timeout(String msg) { super(msg); }
    }

    /** Upgrade refused by the gateway; carries the HTTP status for retry logic. */
    public static final class UpgradeRejected extends IOException {
        public final int code;
        UpgradeRejected(int code, String msg) { super(msg); this.code = code; }
    }

    private static final int MAX_MESSAGE_BYTES = 16 * 1024 * 1024;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Object EOF = new Object();

    private final Socket socket;
    private final OutputStream out;
    private final LinkedBlockingQueue<Object> inbox = new LinkedBlockingQueue<Object>();
    private final Object sendLock = new Object();
    private volatile boolean closed;

    private WsClient(Socket socket, InputStream in) {
        this.socket = socket;
        try {
            this.out = socket.getOutputStream();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Thread reader = new Thread(new Runnable() {
            @Override public void run() { readLoop(in); }
        }, "ws-reader");
        reader.setDaemon(true);
        reader.start();
    }

    // ------------------------------------------------------------ connecting

    /**
     * Connects to a ws:// or wss:// URL and performs the upgrade handshake.
     *
     * @param proxy     proxy string or null/empty for a direct connection
     * @param headers   extra upgrade headers (may be null); Host, Upgrade,
     *                  Connection, Sec-WebSocket-Key/Version are added here
     * @param timeoutMs budget for TCP + proxy + TLS + upgrade combined
     */
    public static WsClient connect(String url, String proxy,
                                   Map<String, String> headers, int timeoutMs)
            throws IOException {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            // Do not echo the URL: it may carry auth tokens in the query.
            throw new IOException("bad WebSocket URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        boolean tls = "wss".equals(scheme) || "https".equals(scheme);
        if (!tls && !"ws".equals(scheme) && !"http".equals(scheme)) {
            throw new IOException("unsupported WebSocket scheme: " + scheme);
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            throw new IOException("WebSocket URL missing host");
        }
        int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) path = "/";
        if (uri.getRawQuery() != null) path = path + "?" + uri.getRawQuery();

        long deadline = System.currentTimeMillis() + timeoutMs;
        Socket socket = connectTcp(host, port, proxy, remaining(deadline));
        try {
            if (tls) {
                socket = wrapTls(socket, host, port, remaining(deadline));
            }
            socket.setSoTimeout(Math.max(1, remaining(deadline)));
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            byte[] keyBytes = new byte[16];
            RNG.nextBytes(keyBytes);
            String key = Base64.getEncoder().encodeToString(keyBytes);

            StringBuilder req = new StringBuilder();
            req.append("GET ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader(host, port, tls)).append("\r\n");
            req.append("Upgrade: websocket\r\n");
            req.append("Connection: Upgrade\r\n");
            req.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
            req.append("Sec-WebSocket-Version: 13\r\n");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
                }
            }
            req.append("\r\n");
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();

            String statusLine = readHeaderBlock(in);
            if (!statusLine.startsWith("HTTP/1.1 101") && !statusLine.startsWith("HTTP/1.0 101")) {
                int code = -1;
                String[] parts = firstLine(statusLine).split(" ", 3);
                if (parts.length >= 2) {
                    try { code = Integer.parseInt(parts[1]); } catch (NumberFormatException ignored) {}
                }
                // Best-effort short body read for the real refusal reason.
                // Never echoes the request URL/query (it carries auth tokens).
                String detail = "";
                try {
                    socket.setSoTimeout(1200);
                    byte[] buf = new byte[1024];
                    int n = in.read(buf);
                    if (n > 0) {
                        detail = new String(buf, 0, n, StandardCharsets.UTF_8)
                                .replaceAll("[\\r\\n]+", " ").trim();
                        if (detail.length() > 160) detail = detail.substring(0, 160);
                    }
                } catch (IOException ignored) {}
                throw new UpgradeRejected(code,
                        "WebSocket upgrade rejected: " + firstLine(statusLine)
                        + (detail.isEmpty() ? "" : " · " + detail));
            }
            String accept = headerValue(statusLine, "sec-websocket-accept");
            String expected = Base64.getEncoder().encodeToString(sha1(
                    (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                            .getBytes(StandardCharsets.US_ASCII)));
            if (accept == null || !expected.equals(accept.trim())) {
                throw new IOException("WebSocket upgrade: bad Sec-WebSocket-Accept");
            }
            socket.setSoTimeout(0); // reader thread owns reads from here
            return new WsClient(socket, in);
        } catch (IOException | RuntimeException e) {
            try { socket.close(); } catch (IOException ignored) {}
            throw e;
        }
    }

    /**
     * Opens a plain TCP connection to host:port, via the given proxy if any.
     * For SOCKS5 the hostname is sent to the proxy (remote DNS). Also used by
     * MuseNativeChat for its HTTPS requests so both share proxy behaviour.
     */
    static Socket connectTcp(String host, int port, String proxy, int timeoutMs)
            throws IOException {
        ProxySpec spec = ProxySpec.parse(proxy);
        Socket socket = new Socket();
        try {
            socket.setTcpNoDelay(true);
            if (spec == null) {
                socket.connect(new InetSocketAddress(host, port), timeoutMs);
            } else {
                socket.connect(new InetSocketAddress(spec.host, spec.port), timeoutMs);
                socket.setSoTimeout(Math.max(1, timeoutMs));
                if (spec.socks) {
                    socks5Connect(socket, spec, host, port);
                } else {
                    httpConnect(socket, spec, host, port);
                }
            }
            return socket;
        } catch (IOException | RuntimeException e) {
            try { socket.close(); } catch (IOException ignored) {}
            throw e;
        }
    }

    /** Wraps a connected socket in TLS with SNI and hostname verification. */
    static Socket wrapTls(Socket plain, String host, int port, int timeoutMs)
            throws IOException {
        plain.setSoTimeout(Math.max(1, timeoutMs));
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket(plain, host, port, true);
        SSLParameters params = ssl.getSSLParameters();
        params.setServerNames(java.util.Collections.singletonList(new SNIHostName(host)));
        params.setEndpointIdentificationAlgorithm("HTTPS");
        ssl.setSSLParameters(params);
        ssl.startHandshake();
        return ssl;
    }

    private static void httpConnect(Socket socket, ProxySpec spec, String host, int port)
            throws IOException {
        String target = hostHeader(host, port, port == 443);
        StringBuilder req = new StringBuilder();
        req.append("CONNECT ").append(target).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(target).append("\r\n");
        req.append("Proxy-Connection: keep-alive\r\n");
        if (spec.user != null) {
            String creds = spec.user + ":" + (spec.pass == null ? "" : spec.pass);
            req.append("Proxy-Authorization: Basic ")
               .append(Base64.getEncoder().encodeToString(
                       creds.getBytes(StandardCharsets.UTF_8)))
               .append("\r\n");
        }
        req.append("\r\n");
        OutputStream out = socket.getOutputStream();
        out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
        String head = readHeaderBlock(socket.getInputStream());
        String line = firstLine(head);
        // "HTTP/1.1 200 ..."
        String[] parts = line.split(" ", 3);
        int code = -1;
        if (parts.length >= 2) {
            try { code = Integer.parseInt(parts[1]); } catch (NumberFormatException ignored) {}
        }
        if (code != 200) {
            throw new IOException("HTTP proxy CONNECT failed: " + line);
        }
    }

    private static void socks5Connect(Socket socket, ProxySpec spec, String host, int port)
            throws IOException {
        InputStream in = socket.getInputStream();
        OutputStream out = socket.getOutputStream();
        boolean auth = spec.user != null;
        out.write(auth ? new byte[]{5, 2, 0, 2} : new byte[]{5, 1, 0});
        out.flush();
        byte[] greeting = readFully(in, 2);
        if (greeting[0] != 5 || greeting[1] == (byte) 0xFF) {
            throw new IOException("SOCKS5 proxy refused authentication methods");
        }
        if (greeting[1] == 2) {
            if (!auth) throw new IOException("SOCKS5 proxy requires username/password");
            byte[] user = spec.user.getBytes(StandardCharsets.UTF_8);
            byte[] pass = (spec.pass == null ? "" : spec.pass).getBytes(StandardCharsets.UTF_8);
            if (user.length > 255 || pass.length > 255) {
                throw new IOException("SOCKS5 credentials too long");
            }
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            buf.write(1);
            buf.write(user.length);
            buf.write(user);
            buf.write(pass.length);
            buf.write(pass);
            out.write(buf.toByteArray());
            out.flush();
            byte[] resp = readFully(in, 2);
            if (resp[1] != 0) {
                throw new IOException("SOCKS5 username/password rejected");
            }
        } else if (greeting[1] != 0) {
            throw new IOException("SOCKS5 proxy picked unsupported auth method");
        }
        byte[] hostBytes = host.getBytes(StandardCharsets.UTF_8);
        if (hostBytes.length > 255) throw new IOException("hostname too long for SOCKS5");
        ByteArrayOutputStream req = new ByteArrayOutputStream();
        req.write(new byte[]{5, 1, 0, 3});
        req.write(hostBytes.length);
        req.write(hostBytes);
        req.write((port >>> 8) & 0xFF);
        req.write(port & 0xFF);
        out.write(req.toByteArray());
        out.flush();
        byte[] head = readFully(in, 4);
        if (head[0] != 5 || head[1] != 0) {
            throw new IOException("SOCKS5 CONNECT failed, reply code " + (head[1] & 0xFF));
        }
        int addrLen;
        switch (head[3] & 0xFF) {
            case 1: addrLen = 4; break;
            case 3: addrLen = readFully(in, 1)[0] & 0xFF; break;
            case 4: addrLen = 16; break;
            default: throw new IOException("SOCKS5 reply has unknown address type");
        }
        readFully(in, addrLen + 2); // bound address + port
    }

    // --------------------------------------------------------------- sending

    public void sendBinary(byte[] payload) throws IOException {
        sendFrame(0x2, payload);
    }

    private void sendFrame(int opcode, byte[] payload) throws IOException {
        if (closed) throw new IOException("WebSocket closed");
        synchronized (sendLock) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(payload.length + 14);
            buf.write(0x80 | opcode);
            byte[] mask = new byte[4];
            RNG.nextBytes(mask);
            long len = payload.length;
            if (len < 126) {
                buf.write(0x80 | (int) len);
            } else if (len <= 0xFFFF) {
                buf.write(0x80 | 126);
                buf.write((int) (len >>> 8) & 0xFF);
                buf.write((int) len & 0xFF);
            } else {
                buf.write(0x80 | 127);
                for (int i = 7; i >= 0; i--) {
                    buf.write((int) (len >>> (8 * i)) & 0xFF);
                }
            }
            buf.write(mask);
            for (int i = 0; i < payload.length; i++) {
                buf.write(payload[i] ^ mask[i & 3]);
            }
            out.write(buf.toByteArray());
            out.flush();
        }
    }

    // ------------------------------------------------------------- receiving

    /**
     * Returns the next complete binary message, waiting until
     * {@code deadlineMillis} (epoch millis). Text messages are skipped
     * (the Noise gateway speaks binary only). Ping is answered with pong
     * by the reader thread.
     *
     * @throws Timeout if the deadline passes with no message; still usable
     * @throws IOException on close frame, EOF, or protocol error
     */
    public byte[] recvBinary(long deadlineMillis) throws IOException {
        while (true) {
            long wait = deadlineMillis - System.currentTimeMillis();
            if (wait <= 0) throw new Timeout("WebSocket receive timeout");
            Object item;
            try {
                item = inbox.poll(wait, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while waiting for WebSocket message", e);
            }
            if (item == null) throw new Timeout("WebSocket receive timeout");
            if (item == EOF) throw new IOException("WebSocket connection closed");
            if (item instanceof IOException) throw (IOException) item;
            return (byte[]) item;
        }
    }

    private void readLoop(InputStream in) {
        ByteArrayOutputStream fragments = null;
        try {
            while (!closed) {
                int b0 = in.read();
                if (b0 < 0) throw new EOFException("WebSocket EOF");
                int b1 = readByte(in);
                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                if (len == 126) {
                    len = (readByte(in) << 8) | readByte(in);
                } else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) {
                        len = (len << 8) | readByte(in);
                    }
                }
                if (len < 0 || len > MAX_MESSAGE_BYTES) {
                    throw new IOException("WebSocket frame too large: " + len);
                }
                byte[] mask = masked ? readFully(in, 4) : null;
                byte[] payload = readFully(in, (int) len);
                if (mask != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i & 3];
                    }
                }
                switch (opcode) {
                    case 0x9: // ping -> pong, same payload
                        try { sendFrame(0xA, payload); } catch (IOException ignored) {}
                        break;
                    case 0xA: // pong
                        break;
                    case 0x8: { // close
                        int code = payload.length >= 2
                                ? ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF) : -1;
                        try { sendFrame(0x8, new byte[0]); } catch (IOException ignored) {}
                        throw new IOException("WebSocket closed by peer"
                                + (code >= 0 ? " (code " + code + ")" : ""));
                    }
                    case 0x0: // continuation
                        if (fragments == null) {
                            throw new IOException("WebSocket continuation without start");
                        }
                        fragments.write(payload);
                        if (fragments.size() > MAX_MESSAGE_BYTES) {
                            throw new IOException("WebSocket message too large");
                        }
                        if (fin) {
                            inbox.offer(fragments.toByteArray());
                            fragments = null;
                        }
                        break;
                    case 0x1: // text: not used by the Noise gateway, skip
                    case 0x2: // binary
                        if (fin) {
                            if (opcode == 0x2) inbox.offer(payload);
                        } else {
                            fragments = new ByteArrayOutputStream();
                            fragments.write(payload);
                        }
                        break;
                    default:
                        throw new IOException("WebSocket unknown opcode " + opcode);
                }
            }
        } catch (IOException e) {
            inbox.offer(closed ? EOF : e);
        } finally {
            inbox.offer(EOF);
        }
    }

    public void close() {
        closed = true;
        try { sendFrameQuietly(); } catch (Exception ignored) {}
        try { socket.close(); } catch (IOException ignored) {}
    }

    private void sendFrameQuietly() {
        // Best-effort close frame; the socket close that follows is what counts.
        synchronized (sendLock) {
            try {
                byte[] mask = new byte[4];
                RNG.nextBytes(mask);
                out.write(new byte[]{(byte) 0x88, (byte) 0x80,
                        mask[0], mask[1], mask[2], mask[3]});
                out.flush();
            } catch (IOException ignored) {}
        }
    }

    // --------------------------------------------------------------- helpers

    static final class ProxySpec {
        final boolean socks;
        final String host;
        final int port;
        final String user;
        final String pass;

        private ProxySpec(boolean socks, String host, int port, String user, String pass) {
            this.socks = socks;
            this.host = host;
            this.port = port;
            this.user = user;
            this.pass = pass;
        }

        static ProxySpec parse(String proxy) throws IOException {
            if (proxy == null || proxy.trim().isEmpty()) return null;
            String p = proxy.trim();
            boolean socks = false;
            String rest = p;
            int schemeEnd = p.indexOf("://");
            if (schemeEnd > 0) {
                String scheme = p.substring(0, schemeEnd).toLowerCase(Locale.US);
                if ("socks".equals(scheme) || "socks5".equals(scheme)
                        || "socks5h".equals(scheme)) {
                    socks = true;
                } else if (!"http".equals(scheme)) {
                    throw new IOException("unsupported proxy scheme: " + scheme);
                }
                rest = p.substring(schemeEnd + 3);
            }
            int slash = rest.indexOf('/');
            if (slash >= 0) rest = rest.substring(0, slash);
            String user = null;
            String pass = null;
            int at = rest.lastIndexOf('@');
            if (at >= 0) {
                String userInfo = rest.substring(0, at);
                rest = rest.substring(at + 1);
                int colon = userInfo.indexOf(':');
                if (colon >= 0) {
                    user = percentDecode(userInfo.substring(0, colon));
                    pass = percentDecode(userInfo.substring(colon + 1));
                } else {
                    user = percentDecode(userInfo);
                }
            }
            String host;
            int port;
            if (rest.startsWith("[")) { // IPv6 literal
                int close = rest.indexOf(']');
                if (close < 0 || close + 1 >= rest.length() || rest.charAt(close + 1) != ':') {
                    throw new IOException("bad proxy address");
                }
                host = rest.substring(1, close);
                port = parsePort(rest.substring(close + 2));
            } else {
                int colon = rest.lastIndexOf(':');
                if (colon <= 0) throw new IOException("proxy address missing port");
                host = rest.substring(0, colon);
                port = parsePort(rest.substring(colon + 1));
            }
            if (host.isEmpty()) throw new IOException("proxy address missing host");
            return new ProxySpec(socks, host, port, user, pass);
        }

        private static int parsePort(String s) throws IOException {
            try {
                int port = Integer.parseInt(s.trim());
                if (port <= 0 || port > 65535) throw new NumberFormatException();
                return port;
            } catch (NumberFormatException e) {
                throw new IOException("bad proxy port");
            }
        }
    }

    static String percentDecode(String s) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    buf.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            buf.write(bytes, 0, bytes.length);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int remaining(long deadline) throws IOException {
        long left = deadline - System.currentTimeMillis();
        if (left <= 0) throw new Timeout("connect timeout");
        return (int) Math.min(left, Integer.MAX_VALUE);
    }

    private static String hostHeader(String host, int port, boolean tls) {
        String h = host.contains(":") ? "[" + host + "]" : host;
        boolean defaultPort = tls ? port == 443 : port == 80;
        return defaultPort ? h : h + ":" + port;
    }

    /** Reads until CRLFCRLF byte-by-byte so no frame bytes are swallowed. */
    static String readHeaderBlock(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int b = in.read();
            if (b < 0) throw new EOFException("connection closed during handshake");
            buf.write(b);
            if (buf.size() > 65536) throw new IOException("HTTP header block too large");
            if ((matched == 0 || matched == 2) && b == '\r') matched++;
            else if ((matched == 1 || matched == 3) && b == '\n') matched++;
            else matched = (b == '\r') ? 1 : 0;
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    static String firstLine(String head) {
        int idx = head.indexOf("\r\n");
        return (idx >= 0 ? head.substring(0, idx) : head).trim();
    }

    static String headerValue(String head, String nameLower) {
        Map<String, String> map = parseHeaders(head);
        return map.get(nameLower);
    }

    static Map<String, String> parseHeaders(String head) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        String[] lines = head.split("\r\n");
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                map.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.US),
                        lines[i].substring(colon + 1).trim());
            }
        }
        return map;
    }

    static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new EOFException("unexpected EOF");
            off += r;
        }
        return buf;
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("WebSocket EOF");
        return b;
    }

    private static byte[] sha1(byte[] data) throws IOException {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (Exception e) {
            throw new IOException("SHA-1 unavailable", e);
        }
    }
}
