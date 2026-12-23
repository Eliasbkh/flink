package de.flink.remote;

public class FinderTest {
    public static void main(String[] args) throws Exception {
        java.net.ServerSocket s = new java.net.ServerSocket(0);
        new Thread(() -> {
            for (String body : new String[]{"<html>\n<title>Flink Remote</title>", "<html>\n<title>Router</title>"})
                try (java.net.Socket c = s.accept()) {
                    c.getInputStream().read(new byte[4096]);
                    c.getOutputStream().write(("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n" + body).getBytes());
                } catch (Exception e) { throw new RuntimeException(e); }
        }).start();
        String url = "http://127.0.0.1:" + s.getLocalPort() + "/";
        if (!Finder.isFlink(url, 1000)) throw new AssertionError("TV not recognised");
        if (Finder.isFlink(url, 1000)) throw new AssertionError("router mistaken for TV");
        System.out.println("FinderTest OK");
    }
}
