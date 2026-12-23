package de.flink.remote;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * Finds the TV by asking every address of the local /24 network directly. Network
 * announcements (mDNS) often get lost between routers, repeaters and Fire OS.
 */
final class Finder {
    static final int PORT = 8723;

    private Finder() { }

    /** Returns "http://ip:port/" of a TV, preferring the known one, or null. Blocks a few seconds at most. */
    static String find(String known) {
        if (known != null && isFlink(known, 1500)) return known;
        List<Callable<String>> probes = new ArrayList<>();
        for (String prefix : prefixes())
            for (int i = 1; i < 255; i++) {
                String url = "http://" + prefix + i + ":" + PORT + "/";
                probes.add(() -> {
                    if (isFlink(url, 700)) return url;
                    throw new IOException("no TV here");
                });
            }
        if (probes.isEmpty()) return null;
        ExecutorService pool = Executors.newFixedThreadPool(64);
        try {
            return pool.invokeAny(probes, 12, TimeUnit.SECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException e) {
            return null;
        } finally {
            pool.shutdownNow();
        }
    }

    static boolean isFlink(String url, int timeout) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeout);
            c.setReadTimeout(2000);
            c.setUseCaches(false);
            try (BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                for (int i = 0; i < 10; i++) {
                    String line = in.readLine();
                    if (line == null) break;
                    if (line.contains("<title>Flink Remote</title>")) return true;
                }
            } finally {
                c.disconnect();
            }
        } catch (IOException ignored) { }
        return false;
    }

    /** "192.168.0." for every private network this phone is in (not mobile data). */
    private static Set<String> prefixes() {
        Set<String> out = new LinkedHashSet<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint() || n.getName().startsWith("rmnet")) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        String ip = a.getHostAddress();
                        out.add(ip.substring(0, ip.lastIndexOf('.') + 1));
                    }
            }
        } catch (SocketException ignored) { }
        return out;
    }
}
