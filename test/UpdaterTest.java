package de.flink.update;

public class UpdaterTest {
    public static void main(String[] args) {
        if (!"2.1".equals(Updater.newer("3 2.1\n", 2))) throw new AssertionError("newer");
        if (Updater.newer("2 2.0", 2) != null) throw new AssertionError("same");
        if (Updater.newer("<html>Not Found", 2) != null) throw new AssertionError("garbage");
        if (Updater.newer("99999999999 9", 2) != null) throw new AssertionError("overflow");
        System.out.println("UpdaterTest OK");
    }
}
