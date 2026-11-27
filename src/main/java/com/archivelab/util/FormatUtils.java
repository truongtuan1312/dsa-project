package com.archivelab.util;

public class FormatUtils {

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    public static String formatNanos(long nanos) {
        if (nanos < 1_000_000) return String.format("%.2f µs", nanos / 1000.0);
        if (nanos < 1_000_000_000) return String.format("%.2f ms", nanos / 1_000_000.0);
        return String.format("%.2f s", nanos / 1_000_000_000.0);
    }

    public static String formatRatio(double ratio) {
        double savings = (1.0 - ratio) * 100;
        if (savings >= 0) {
            return String.format("%.1f%% saved", savings);
        } else {
            return String.format("%.1f%% larger", -savings);
        }
    }
}
