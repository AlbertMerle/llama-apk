package dev.albert.llamacpp;

import android.content.Context;
import android.content.SharedPreferences;

/** Small, dependency-free settings store. */
final class Prefs {

    private static final String FILE = "settings";
    private static final String KEY_PORT = "port";
    private static final String KEY_THREADS = "threads";
    private static final String KEY_CONTEXT = "context";
    private static final String KEY_MODEL = "model_path";

    private final SharedPreferences sp;

    Prefs(Context context) {
        sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    int port() {
        return clamp(sp.getInt(KEY_PORT, 8080), 1024, 65535);
    }

    void setPort(int value) {
        sp.edit().putInt(KEY_PORT, value).apply();
    }

    int threads() {
        return clamp(sp.getInt(KEY_THREADS, defaultThreads()), 1, 16);
    }

    void setThreads(int value) {
        sp.edit().putInt(KEY_THREADS, value).apply();
    }

    int context() {
        return clamp(sp.getInt(KEY_CONTEXT, 4096), 256, 32768);
    }

    void setContext(int value) {
        sp.edit().putInt(KEY_CONTEXT, value).apply();
    }

    String modelPath() {
        return sp.getString(KEY_MODEL, null);
    }

    void setModelPath(String path) {
        sp.edit().putString(KEY_MODEL, path).apply();
    }

    static int defaultThreads() {
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(1, Math.min(4, cores - 1));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
