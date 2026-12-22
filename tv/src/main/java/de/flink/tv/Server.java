package de.flink.tv;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.*;

/** Tiny keep-alive HTTP server for the phone remote. Plain Java so it can be tested on the desktop. */
final class Server {
    interface Api {
        byte[] page() throws Exception;
        String state() throws Exception;
        void command(String name, String arg) throws Exception;
        void codeChanged(String code);
    }

    private final ServerSocket socket;
    private final Api api;
    private final String token;
    private volatile String code = newCode();
    private int failures;
    private long lockedUntil;
    private final ExecutorService pool = Executors.newFixedThreadPool(8);

    Server(int port, String token, Api api) throws IOException {
        this.token = token;
        this.api = api;
        socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(port));
        new Thread(() -> {
            while (!socket.isClosed()) {
                try {
                    Socket s = socket.accept();
                    try { pool.execute(() -> serve(s)); }
                    catch (RejectedExecutionException e) { s.close(); }
                } catch (IOException e) { /* a single failed accept must not end the remote */ }
            }
        }).start();
    }

    String code() { return code; }
    int port() { return socket.getLocalPort(); }
    void close() {
        try { socket.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
    }

    private static String newCode() { return String.format(Locale.ROOT, "%06d", new SecureRandom().nextInt(1_000_000)); }

    private static boolean same(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0 || b.length() > 4096) throw new EOFException();
            if (c != '\r') b.append((char) c);
        }
        return b.toString();
    }

    private void serve(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(5000);
            sock.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            while (true) {
                String[] req = line(in).split(" ");
                if (req.length < 2) return;
                int length = 0;
                String auth = "", host = "";
                boolean pairHeader = false;
                int headers = 0;
                for (String h; !(h = line(in)).isEmpty(); ) {
                    if (++headers > 60) return;
                    String l = h.toLowerCase(Locale.ROOT);
                    if (l.startsWith("content-length:")) length = Integer.parseInt(l.substring(15).trim());
                    else if (l.startsWith("x-token:")) auth = h.substring(8).trim();
                    else if (l.startsWith("x-pair:")) pairHeader = true;
                    else if (l.startsWith("host:")) host = l.substring(5).trim();
                }
                if (length < 0 || length > 16384) return;
                // only plain IP addresses: blocks DNS rebinding from web pages
                if (!host.matches("(\\d{1,3}\\.){3}\\d{1,3}(:\\d+)?|localhost(:\\d+)?")) return;
                byte[] body = new byte[length];
                new DataInputStream(in).readFully(body);
                route(out, req[0], req[1], auth, pairHeader, new String(body, StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
            // idle timeout or a broken client: drop the connection
        }
    }

    private void route(OutputStream out, String method, String path, String auth, boolean pairHeader, String body) throws Exception {
        if (method.equals("GET") && path.equals("/")) {
            send(out, 200, "text/html", api.page());
        } else if (method.equals("POST") && path.equals("/pair") && pairHeader) {
            boolean ok = false;
            synchronized (this) {
                if (System.currentTimeMillis() >= lockedUntil) {
                    ok = same(body.trim(), code);
                    failures = ok ? 0 : failures + 1;
                    if (failures >= 5) {
                        lockedUntil = System.currentTimeMillis() + 5 * 60_000;
                        failures = 0;
                    }
                    code = newCode();
                    api.codeChanged(code);
                }
            }
            if (ok) send(out, 200, "text/plain", token.getBytes(StandardCharsets.UTF_8));
            else send(out, 403, "text/plain", new byte[0]);
        } else if (!same(auth, token)) {
            send(out, 401, "text/plain", new byte[0]);
        } else if (method.equals("GET") && path.equals("/state")) {
            send(out, 200, "application/json", api.state().getBytes(StandardCharsets.UTF_8));
        } else if (method.equals("POST") && path.equals("/cmd")) {
            int n = body.indexOf('\n');
            api.command(n < 0 ? body : body.substring(0, n), n < 0 ? "" : body.substring(n + 1));
            send(out, 204, "text/plain", new byte[0]);
        } else {
            send(out, 404, "text/plain", new byte[0]);
        }
    }

    private static void send(OutputStream out, int status, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + status + " OK\r\nContent-Type: " + type + "; charset=utf-8\r\nContent-Length: "
                + body.length + "\r\nCache-Control: no-store\r\nX-Frame-Options: DENY\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    /** Address-bar input: a web address is opened, everything else is searched. */
    static String toUrl(String s) {
        s = s.trim();
        if (s.regionMatches(true, 0, "http://", 0, 7) || s.regionMatches(true, 0, "https://", 0, 8)) return s;
        if (s.matches("(localhost|[^\\s/:]+\\.[^\\s/:]{2,})(:\\d+)?([/?#]\\S*)?")) return "https://" + s;
        try { return "https://www.google.com/search?q=" + URLEncoder.encode(s, "UTF-8"); }
        catch (UnsupportedEncodingException e) { throw new AssertionError(e); }
    }
}
