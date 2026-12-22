package de.flink.tv;

import java.net.URI;
import java.net.http.*;

public class ServerTest {
    static String got = "";
    static Server server;

    static HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .header("X-Token", token).header("X-Pair", "1").method(method, HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        server = new Server(0, "secret", new Server.Api() {
            public byte[] page() { return "page".getBytes(); }
            public String state() { return "{}"; }
            public void command(String n, String a) { got = n + "|" + a; }
            public void codeChanged(String c) { }
        });
        check(call("GET", "/", "", "").body().equals("page"), "page");
        check(call("GET", "/state", "wrong", "").statusCode() == 401, "auth");
        check(call("POST", "/cmd", "", "close\n1").statusCode() == 401 && got.isEmpty(), "cmd auth");
        String code = server.code();
        check(call("POST", "/pair", "", code.equals("000000") ? "000001" : "000000").statusCode() == 403, "bad code");
        check(!server.code().equals(code), "code rotates");
        check(call("POST", "/pair", "", server.code()).body().equals("secret"), "pair");
        for (int i = 0; i < 5; i++) call("POST", "/pair", "", "x");
        check(call("POST", "/pair", "", server.code()).statusCode() == 403, "lockout");
        call("POST", "/cmd", "secret", "text\nÄpfel & Birnen");
        check(got.equals("text|Äpfel & Birnen"), got);
        check(Server.toUrl("golem.de").equals("https://golem.de"), "domain");
        check(Server.toUrl("http://a.b/c").equals("http://a.b/c"), "url");
        check(Server.toUrl("wetter morgen").equals("https://www.google.com/search?q=wetter+morgen"), "search");
        check(Server.toUrl("javascript:alert(1)").startsWith("https://www.google.com/search"), "no js urls");
        System.out.println("ServerTest OK");
        server.close();
        System.exit(0);
    }
}
