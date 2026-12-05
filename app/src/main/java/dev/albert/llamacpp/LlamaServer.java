package dev.albert.llamacpp;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Owns the upstream llama-server process.
 *
 * <p>The APK ships llama-server as {@code libllamaserver.so}. Android extracts native
 * libraries to {@code nativeLibraryDir}, which is the only app-writable location from
 * which an app may execute a binary. We never modify llama.cpp itself: this class only
 * builds argv, starts the process, reads its log, and polls its /health endpoint.</p>
 */
final class LlamaServer {

    private static final String TAG = "LlamaServer";
    private static final String BINARY = "libllamaserver.so";
    private static final String BINARY_DOTPROD = "libllamaserver_v82.so";
    private static final long LOAD_TIMEOUT_MS = 20L * 60L * 1000L;
    private static final int MAX_LOG_CHARS = 200_000;

    enum State {IDLE, STARTING, RUNNING, STOPPING, ERROR}

    interface Listener {
        void onState(State state, String detail);

        void onLog(String line);
    }

    static final class Config {
        final String modelPath;
        final int port;
        final int threads;
        final int context;

        Config(String modelPath, int port, int threads, int context) {
            this.modelPath = modelPath;
            this.port = port;
            this.threads = threads;
            this.context = context;
        }
    }

    private static volatile LlamaServer instance;
    private static volatile boolean orphanScanDone;

    static LlamaServer get() {
        LlamaServer local = instance;
        if (local == null) {
            synchronized (LlamaServer.class) {
                local = instance;
                if (local == null) {
                    local = new LlamaServer();
                    instance = local;
                }
            }
        }
        return local;
    }

    private final Object lock = new Object();
    private final Object logLock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final StringBuilder log = new StringBuilder();

    private Process process;
    private State state = State.IDLE;
    private String detail = "";
    private String endpoint;
    private String modelName = "";
    private int port = 8080;
    private long startedAt;
    private volatile boolean stopping;
    private Thread readerThread;
    private Thread healthThread;
    private BufferedWriter logWriter;
    private File logFile;

    private LlamaServer() {
    }

    /**
     * If Android killed the app process but its child llama-server survived, the port
     * stays occupied and a fresh launch cannot bind it. Scan /proc for our binary and
     * reap only processes that belong to this app's UID and nativeLibraryDir.
     */
    void cleanupOrphans(Context context) {
        if (orphanScanDone) {
            return;
        }
        orphanScanDone = true;
        if (isActive()) {
            return;
        }
        String needle = context.getApplicationInfo().nativeLibraryDir + "/libllamaserver";
        File[] entries = new File("/proc").listFiles();
        if (entries == null) {
            return;
        }
        for (File entry : entries) {
            String name = entry.getName();
            if (!name.matches("\\d+")) {
                continue;
            }
            int pid;
            try {
                pid = Integer.parseInt(name);
            } catch (NumberFormatException e) {
                continue;
            }
            if (pid == android.os.Process.myPid()) {
                continue;
            }
            String cmdline = readCmdline(new File(entry, "cmdline"));
            if (cmdline != null && cmdline.contains(needle)) {
                try {
                    android.os.Process.killProcess(pid);
                    Log.i(TAG, "Killed orphaned llama-server pid " + pid);
                } catch (RuntimeException ignored) {
                    // Not ours, or already gone.
                }
            }
        }
    }

    private static String readCmdline(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[4096];
            int read = in.read(buffer);
            if (read <= 0) {
                return null;
            }
            return new String(buffer, 0, read, StandardCharsets.UTF_8).replace('\0', ' ');
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    void addListener(Listener listener) {
        listeners.addIfAbsent(listener);
        main.post(() -> {
            // Read the state inside the runnable. Evaluating it here would replay a
            // stale IDLE snapshot to a service that has just started the server.
            if (listeners.contains(listener)) {
                listener.onState(getState(), getDetail());
            }
        });
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    State getState() {
        synchronized (lock) {
            return state;
        }
    }

    String getDetail() {
        synchronized (lock) {
            return detail;
        }
    }

    String getEndpoint() {
        synchronized (lock) {
            return endpoint;
        }
    }

    int getPort() {
        synchronized (lock) {
            return port;
        }
    }

    String getModelName() {
        synchronized (lock) {
            return modelName;
        }
    }

    boolean isActive() {
        State current = getState();
        if (current == State.STARTING || current == State.RUNNING || current == State.STOPPING) {
            return true;
        }
        return hasLiveProcess();
    }

    boolean hasLiveProcess() {
        synchronized (lock) {
            return process != null && process.isAlive();
        }
    }

    String getLog() {
        synchronized (logLock) {
            return log.toString();
        }
    }

    File getLogFile() {
        synchronized (logLock) {
            return logFile;
        }
    }

    void clearLog() {
        synchronized (logLock) {
            log.setLength(0);
        }
    }

    void start(Context context, Config config) throws IOException {
        synchronized (lock) {
            if (state == State.STARTING || state == State.RUNNING || state == State.STOPPING) {
                throw new IllegalStateException("llama-server is already active");
            }
            if (process != null && process.isAlive()) {
                throw new IllegalStateException("llama-server is already running");
            }
        }

        File binary = selectBinary(context);
        if (!binary.isFile()) {
            String message = context.getString(R.string.binary_missing);
            setState(State.ERROR, message);
            throw new IOException(message);
        }

        String model = config.modelPath;
        File modelFile = new File(model);
        if (!modelFile.isFile()) {
            String message = context.getString(R.string.model_missing);
            setState(State.ERROR, message);
            throw new IOException(message);
        }

        List<String> command = new ArrayList<>();
        command.add(binary.getAbsolutePath());
        command.add("--model");
        command.add(model);
        command.add("--host");
        command.add("127.0.0.1");
        command.add("--port");
        command.add(Integer.toString(config.port));
        // Hard requirement: always use the model's Jinja chat template.
        command.add("--jinja");
        // Same-origin only. The built-in UI is served by this server; arbitrary web
        // pages on the phone must not be able to read local inference responses.
        command.add("--cors-origins");
        command.add("localhost");
        command.add("--threads");
        command.add(Integer.toString(config.threads));
        command.add("--ctx-size");
        command.add(Integer.toString(config.context));
        command.add("--parallel");
        command.add("1");
        // Never offload. The APK is CPU-only, and this also guards against a future
        // build that happens to include a GPU backend.
        command.add("--n-gpu-layers");
        command.add("0");

        resetLog(context, command);
        appendLog(binary.getName().equals(BINARY_DOTPROD)
                ? "CPU: ARMv8.2 dotprod detected; using optimized build"
                : "CPU: using portable build");
        synchronized (lock) {
            port = config.port;
            modelName = modelFile.getName();
            endpoint = "http://127.0.0.1:" + config.port;
            startedAt = System.currentTimeMillis();
            stopping = false;
            state = State.STARTING;
            detail = context.getString(R.string.notification_starting);
        }
        notifyState();

        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(context.getFilesDir());
            builder.redirectErrorStream(true);
            builder.environment().put("LD_LIBRARY_PATH", context.getApplicationInfo().nativeLibraryDir);
            builder.environment().put("HOME", context.getFilesDir().getAbsolutePath());
            builder.environment().put("TMPDIR", context.getCacheDir().getAbsolutePath());
            process = builder.start();
        } catch (IOException | RuntimeException e) {
            synchronized (lock) {
                process = null;
                state = State.ERROR;
                detail = e.getMessage() == null ? e.toString() : e.getMessage();
                endpoint = null;
            }
            appendLog("Failed to launch llama-server: " + e);
            closeLog();
            notifyState();
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }

        appendLog("llama-server process started");
        readerThread = new Thread(this::readLoop, "llama-log");
        readerThread.setDaemon(true);
        readerThread.start();
        healthThread = new Thread(this::healthLoop, "llama-health");
        healthThread.setDaemon(true);
        healthThread.start();
    }

    /**
     * Synchronous hard shutdown used when the chat is ended or the app task is
     * swiped away. SIGTERM first, then SIGKILL, so the model memory is released
     * before the Android process goes away.
     */
    void shutdown() {
        Process current;
        synchronized (lock) {
            current = process;
            stopping = true;
            state = State.STOPPING;
            endpoint = null;
        }
        if (current != null) {
            current.destroy();
            try {
                if (!current.waitFor(150, TimeUnit.MILLISECONDS)) {
                    current.destroyForcibly();
                    current.waitFor(300, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                current.destroyForcibly();
            }
        }
        synchronized (lock) {
            process = null;
            // Keep stopping=true so a late reader thread cannot report a spurious error.
            state = State.IDLE;
            detail = "";
        }
        closeLog();
        notifyState();
    }

    void stop() {
        Process current;
        synchronized (lock) {
            current = process;
            if (current == null) {
                state = State.IDLE;
                detail = "";
                endpoint = null;
                stopping = false;
            } else {
                stopping = true;
                state = State.STOPPING;
                detail = "Stopping…";
            }
        }
        if (current == null) {
            closeLog();
            notifyState();
            return;
        }

        notifyState();
        current.destroy();
        Thread stopper = new Thread(() -> {
            try {
                if (!current.waitFor(4, TimeUnit.SECONDS)) {
                    current.destroyForcibly();
                    current.waitFor(2, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                current.destroyForcibly();
            }
            synchronized (lock) {
                if (process == current) {
                    process = null;
                }
                stopping = false;
                state = State.IDLE;
                detail = "";
                endpoint = null;
            }
            closeLog();
            notifyState();
        }, "llama-stop");
        stopper.setDaemon(true);
        stopper.start();
    }

    private static File selectBinary(Context context) {
        File dir = new File(context.getApplicationInfo().nativeLibraryDir);
        File optimized = new File(dir, BINARY_DOTPROD);
        if (optimized.isFile() && hasDotprod()) {
            return optimized;
        }
        return new File(dir, BINARY);
    }

    private static boolean hasDotprod() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Features") || line.startsWith("features")) {
                    if (line.toLowerCase(java.util.Locale.US).contains("asimddp")) {
                        return true;
                    }
                }
            }
        } catch (IOException | SecurityException ignored) {
            // Fall back to the portable build if /proc is not readable.
        }
        return false;
    }

    private void readLoop() {
        Process current = process;
        if (current == null) {
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                appendLog(line);
            }
        } catch (IOException e) {
            if (!stopping) {
                appendLog("Log reader stopped: " + e.getMessage());
            }
        }

        int exitCode = -1;
        try {
            exitCode = current.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        synchronized (lock) {
            // A stop or a quick restart may already have replaced/nulled the process.
            if (process != current) {
                return;
            }
            process = null;
            if (stopping || state == State.STOPPING) {
                return;
            }
            state = State.ERROR;
            detail = "llama-server exited with code " + exitCode;
            endpoint = null;
        }
        appendLog("llama-server exited with code " + exitCode);
        closeLog();
        notifyState();
    }

    private void healthLoop() {
        int lastShownSecond = -1;
        while (true) {
            State current;
            synchronized (lock) {
                current = state;
            }
            if (current != State.STARTING) {
                return;
            }

            int code = healthCode();
            if (code == HttpURLConnection.HTTP_OK) {
                String url;
                synchronized (lock) {
                    if (state != State.STARTING) {
                        return;
                    }
                    state = State.RUNNING;
                    detail = "Listening on " + endpoint;
                    url = endpoint;
                }
                appendLog("Server is ready at " + url);
                notifyState();
                return;
            }

            long elapsed = System.currentTimeMillis() - startedAt;
            if (elapsed > LOAD_TIMEOUT_MS) {
                Process currentProcess;
                synchronized (lock) {
                    if (state != State.STARTING) {
                        return;
                    }
                    state = State.ERROR;
                    detail = "Timed out waiting for the model to load";
                    endpoint = null;
                    currentProcess = process;
                }
                appendLog("Timed out waiting for /health");
                if (currentProcess != null) {
                    currentProcess.destroyForcibly();
                }
                notifyState();
                return;
            }

            int seconds = (int) (elapsed / 1000L);
            if (seconds != lastShownSecond) {
                lastShownSecond = seconds;
                synchronized (lock) {
                    if (state != State.STARTING) {
                        return;
                    }
                    detail = seconds < 2
                            ? "Starting llama-server…"
                            : "Loading model… " + seconds + "s";
                }
                notifyState();
            }

            try {
                Thread.sleep(350L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private int healthCode() {
        String base;
        synchronized (lock) {
            base = endpoint;
        }
        if (base == null) {
            return -1;
        }
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(base + "/health").openConnection();
            connection.setConnectTimeout(700);
            connection.setReadTimeout(700);
            connection.setUseCaches(false);
            connection.setRequestProperty("Connection", "close");
            return connection.getResponseCode();
        } catch (IOException e) {
            return -1;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private void resetLog(Context context, List<String> command) {
        closeLog();
        synchronized (logLock) {
            log.setLength(0);
            logFile = new File(context.getFilesDir(), "server.log");
            try {
                logWriter = new BufferedWriter(new OutputStreamWriter(
                        new FileOutputStream(logFile, false), StandardCharsets.UTF_8));
            } catch (IOException e) {
                Log.w(TAG, "Cannot open log file", e);
                logWriter = null;
            }
        }
        appendLog("$ " + shellJoin(command));
    }

    private void appendLog(String line) {
        synchronized (logLock) {
            if (log.length() > 0) {
                log.append('\n');
            }
            log.append(line);
            if (log.length() > MAX_LOG_CHARS) {
                int cut = log.indexOf("\n", log.length() - MAX_LOG_CHARS);
                log.delete(0, cut >= 0 ? cut + 1 : log.length() - MAX_LOG_CHARS);
            }
            if (logWriter != null) {
                try {
                    logWriter.write(line);
                    logWriter.newLine();
                    logWriter.flush();
                } catch (IOException e) {
                    Log.w(TAG, "Cannot write log", e);
                    logWriter = null;
                }
            }
        }
        main.post(() -> {
            for (Listener listener : listeners) {
                listener.onLog(line);
            }
        });
    }

    private void closeLog() {
        synchronized (logLock) {
            if (logWriter != null) {
                try {
                    logWriter.close();
                } catch (IOException ignored) {
                }
                logWriter = null;
            }
        }
    }

    private void notifyState() {
        State current;
        String currentDetail;
        synchronized (lock) {
            current = state;
            currentDetail = detail;
        }
        main.post(() -> {
            for (Listener listener : listeners) {
                listener.onState(current, currentDetail);
            }
        });
    }

    private void setState(State newState, String newDetail) {
        synchronized (lock) {
            state = newState;
            detail = newDetail;
            if (newState == State.IDLE || newState == State.ERROR) {
                endpoint = null;
            }
        }
        notifyState();
    }

    private static String shellJoin(List<String> command) {
        StringBuilder builder = new StringBuilder();
        for (String arg : command) {
            if (builder.length() > 0) {
                builder.append(' ');
            }
            if (arg.indexOf(' ') >= 0 || arg.indexOf('"') >= 0) {
                builder.append('"').append(arg.replace("\"", "\\\"")).append('"');
            } else {
                builder.append(arg);
            }
        }
        return builder.toString();
    }
}
