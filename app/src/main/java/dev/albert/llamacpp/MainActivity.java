package dev.albert.llamacpp;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.ArrayAdapter;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.albert.llamacpp.databinding.ActivityMainBinding;

public final class MainActivity extends AppCompatActivity {

    private static final int LOG_LIMIT = 120_000;

    private ActivityMainBinding binding;
    private Prefs prefs;
    private LlamaServer server;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<ModelStore.Model> models = new ArrayList<>();
    private final StringBuilder logBuffer = new StringBuilder();

    private ArrayAdapter<String> modelAdapter;
    private ModelStore.Model selectedModel;
    private AlertDialog importDialog;
    private LinearProgressIndicator importProgress;
    private android.widget.TextView importStatus;
    private android.widget.TextView importName;
    private boolean importing;
    private volatile boolean importCancelled;
    private boolean logRenderScheduled;
    private boolean pendingStartAfterPermission;
    private boolean chatOpenedForCurrentRun;
    private boolean chatOpenScheduled;
    private boolean chatLaunching;
    private boolean resumed;

    private final ActivityResultLauncher<String> notificationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (!granted) {
                    snackbar(R.string.notification_permission_hint);
                }
                if (pendingStartAfterPermission) {
                    pendingStartAfterPermission = false;
                    startServerService();
                }
            });

    private final ActivityResultLauncher<String[]> openModel =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    importModel(uri);
                }
            });

    private final LlamaServer.Listener serverListener = new LlamaServer.Listener() {
        @Override
        public void onState(LlamaServer.State state, String detail) {
            renderState(state, detail);
        }

        @Override
        public void onLog(String line) {
            appendLog(line);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(
                getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(false);
        controller.setAppearanceLightNavigationBars(false);
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainScroll, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        prefs = new Prefs(this);
        server = LlamaServer.get();
        server.cleanupOrphans(this);

        setupModels();
        setupSettings();
        setupActions();
        renderState(server.getState(), server.getDetail());
    }

    @Override
    protected void onStart() {
        super.onStart();
        server.addListener(serverListener);
        syncLog();
        renderState(server.getState(), server.getDetail());
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        renderState(server.getState(), server.getDetail());
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
        persistSettingsQuietly();
    }

    @Override
    protected void onStop() {
        server.removeListener(serverListener);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        importCancelled = true;
        dismissImportDialog();
        io.shutdownNow();
        server.removeListener(serverListener);
        if (isFinishing() && server.isActive()) {
            server.shutdown();
        }
        super.onDestroy();
    }

    private void setupModels() {
        modelAdapter = new ArrayAdapter<>(this, R.layout.item_dropdown, new ArrayList<>());
        binding.modelDropdown.setAdapter(modelAdapter);
        binding.modelDropdown.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < models.size()) {
                selectedModel = models.get(position);
                prefs.setModelPath(selectedModel.path());
                updateModelUi();
                renderState(server.getState(), server.getDetail());
            }
        });
        refreshModels(prefs.modelPath());
    }

    private void refreshModels(String selectPath) {
        models.clear();
        models.addAll(ModelStore.list(this));

        List<String> names = new ArrayList<>();
        for (ModelStore.Model model : models) {
            names.add(model.name());
        }
        modelAdapter.clear();
        modelAdapter.addAll(names);
        modelAdapter.notifyDataSetChanged();

        ModelStore.Model match = null;
        for (ModelStore.Model model : models) {
            if (model.path().equals(selectPath)) {
                match = model;
                break;
            }
        }
        if (match == null && !models.isEmpty()) {
            match = models.get(0);
        }
        selectedModel = match;

        if (match != null) {
            prefs.setModelPath(match.path());
            binding.modelDropdown.setText(match.name(), false);
        } else {
            prefs.setModelPath(null);
            binding.modelDropdown.setText("", false);
        }
        updateModelUi();
    }

    private void updateModelUi() {
        if (selectedModel != null) {
            binding.modelInfo.setText(getString(R.string.model_info,
                    selectedModel.name(), ModelStore.formatBytes(selectedModel.size())));
            binding.deleteModelButton.setVisibility(View.VISIBLE);
            binding.deleteModelButton.setEnabled(!server.isActive() && !importing);
        } else {
            binding.modelInfo.setText(R.string.model_empty);
            binding.deleteModelButton.setVisibility(View.GONE);
        }
    }

    private void setupSettings() {
        binding.portInput.setText(String.format(Locale.US, "%d", prefs.port()));
        binding.threadsInput.setText(String.format(Locale.US, "%d", prefs.threads()));
        binding.contextInput.setText(String.format(Locale.US, "%d", prefs.context()));
        binding.threadsLayout.setHelperText(getString(R.string.threads_helper,
                Runtime.getRuntime().availableProcessors()));

        binding.portInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!server.isActive()) {
                    binding.endpointText.setText(endpointForDisplay());
                    binding.statusPort.setText(getString(R.string.status_port, displayPort()));
                }
            }
        });
    }

    private void setupActions() {
        binding.importButton.setOnClickListener(v -> {
            if (!importing) {
                openModel.launch(new String[]{"*/*"});
            }
        });
        binding.startButton.setOnClickListener(v -> {
            if (server.isActive()) {
                server.stop();
            } else {
                validateAndStart();
            }
        });
        binding.openChatButton.setOnClickListener(v -> openChat());
        binding.copyButton.setOnClickListener(v -> copyEndpoint());
        binding.deleteModelButton.setOnClickListener(v -> confirmDeleteModel());
        binding.copyLogButton.setOnClickListener(v -> copyLog());
        binding.clearLogButton.setOnClickListener(v -> clearLog());
        binding.shareLogButton.setOnClickListener(v -> shareLog());
    }

    private void validateAndStart() {
        if (selectedModel == null || !selectedModel.file.isFile()) {
            snackbar(R.string.no_model_selected);
            return;
        }

        Integer port = readInt(binding.portInput, binding.portLayout, 1024, 65535, R.string.invalid_port);
        Integer threads = readInt(binding.threadsInput, binding.threadsLayout, 1, 16, R.string.invalid_threads);
        Integer context = readInt(binding.contextInput, binding.contextLayout, 256, 32768, R.string.invalid_context);
        if (port == null || threads == null || context == null) {
            return;
        }

        binding.startButton.setEnabled(false);
        binding.statusDetail.setText(R.string.checking_port);
        io.execute(() -> {
            boolean free = canBind(port);
            main.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                binding.startButton.setEnabled(true);
                if (!free) {
                    binding.portLayout.setError(getString(R.string.port_in_use, port));
                    renderState(server.getState(), server.getDetail());
                    return;
                }
                prefs.setPort(port);
                prefs.setThreads(threads);
                prefs.setContext(context);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        && ContextCompat.checkSelfPermission(MainActivity.this,
                        Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    pendingStartAfterPermission = true;
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
                } else {
                    startServerService();
                }
            });
        });
    }

    private void startServerService() {
        if (selectedModel == null || !selectedModel.file.isFile()) {
            snackbar(R.string.no_model_selected);
            return;
        }
        Intent intent = new Intent(this, ServerService.class)
                .setAction(ServerService.ACTION_START)
                .putExtra(ServerService.EXTRA_MODEL, selectedModel.path())
                .putExtra(ServerService.EXTRA_PORT, prefs.port())
                .putExtra(ServerService.EXTRA_THREADS, prefs.threads())
                .putExtra(ServerService.EXTRA_CONTEXT, prefs.context());
        try {
            ContextCompat.startForegroundService(this, intent);
        } catch (Exception e) {
            snackbar(getString(R.string.cannot_start,
                    e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    private void importModel(Uri uri) {
        if (importing) {
            return;
        }
        importing = true;
        importCancelled = false;
        renderState(server.getState(), server.getDetail());

        View content = getLayoutInflater().inflate(R.layout.dialog_import, null);
        importName = content.findViewById(R.id.importName);
        importProgress = content.findViewById(R.id.importProgress);
        importStatus = content.findViewById(R.id.importStatus);
        importName.setText(displayName(uri));
        importProgress.setIndeterminate(true);
        importStatus.setText(R.string.importing_preparing);

        importDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.importing_title)
                .setView(content)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel, (dialog, which) -> {
                    importCancelled = true;
                    if (importStatus != null) {
                        importStatus.setText(R.string.cancelling);
                    }
                })
                .create();
        importDialog.show();

        io.execute(() -> {
            try {
                ModelStore.Model model = ModelStore.importFromUri(this, uri, (copied, total) -> {
                    if (importCancelled) {
                        throw new IOException("Cancelled");
                    }
                    main.post(() -> updateImportProgress(copied, total));
                });
                main.post(() -> {
                    importing = false;
                    dismissImportDialog();
                    refreshModels(model.path());
                    snackbar(R.string.model_imported);
                    renderState(server.getState(), server.getDetail());
                });
            } catch (Exception e) {
                main.post(() -> {
                    importing = false;
                    dismissImportDialog();
                    renderState(server.getState(), server.getDetail());
                    if (importCancelled) {
                        snackbar(R.string.import_cancelled);
                    } else {
                        showError(getString(R.string.import_failed),
                                e.getMessage() == null ? e.toString() : e.getMessage());
                    }
                });
            }
        });
    }

    private void updateImportProgress(long copied, long total) {
        if (importDialog == null || !importDialog.isShowing()) {
            return;
        }
        if (total > 0) {
            int permille = (int) Math.min(1000L, (copied * 1000L) / total);
            int percent = (int) Math.min(100L, (copied * 100L) / total);
            importProgress.setIndeterminate(false);
            importProgress.setProgress(permille);
            importStatus.setText(getString(R.string.importing_progress, percent,
                    ModelStore.formatBytes(copied), ModelStore.formatBytes(total)));
        } else {
            importProgress.setIndeterminate(true);
            importStatus.setText(ModelStore.formatBytes(copied));
        }
    }

    private void dismissImportDialog() {
        if (importDialog != null) {
            if (importDialog.isShowing()) {
                importDialog.dismiss();
            }
            importDialog = null;
        }
        importProgress = null;
        importStatus = null;
        importName = null;
    }

    private void confirmDeleteModel() {
        if (selectedModel == null) {
            return;
        }
        if (server.isActive()) {
            snackbar(R.string.delete_model_running);
            return;
        }
        final ModelStore.Model model = selectedModel;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_model_title)
                .setMessage(getString(R.string.delete_model_message, model.name()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.remove, (dialog, which) -> {
                    File file = model.file;
                    if (file.delete()) {
                        selectedModel = null;
                        refreshModels(null);
                        snackbar(R.string.model_deleted);
                        renderState(server.getState(), server.getDetail());
                    } else {
                        snackbar(R.string.delete_failed);
                    }
                })
                .show();
    }

    private void openChat() {
        if (chatLaunching) {
            return;
        }
        if (!resumed || server.getState() != LlamaServer.State.RUNNING) {
            chatOpenedForCurrentRun = false;
            if (resumed) {
                snackbar(R.string.chat_status_offline);
            }
            return;
        }
        chatLaunching = true;
        chatOpenedForCurrentRun = true;
        try {
            startActivity(new Intent(this, ChatActivity.class));
            binding.getRoot().postDelayed(() -> chatLaunching = false, 1000L);
        } catch (RuntimeException e) {
            chatOpenedForCurrentRun = false;
            chatLaunching = false;
        }
    }

    private void copyEndpoint() {
        copyToClipboard("llama.cpp endpoint", endpointForDisplay());
        snackbar(R.string.copied);
    }

    private void copyLog() {
        String text = logBuffer.length() > 0 ? logBuffer.toString() : server.getLog();
        if (text.isEmpty()) {
            snackbar(R.string.log_empty);
            return;
        }
        copyToClipboard("llama.cpp log", text);
        snackbar(R.string.logs_copied);
    }

    private void clearLog() {
        logBuffer.setLength(0);
        server.clearLog();
        renderLogs(true);
    }

    private void shareLog() {
        String text = logBuffer.length() > 0 ? logBuffer.toString() : server.getLog();
        if (text.isEmpty()) {
            snackbar(R.string.log_empty);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.share_log_subject))
                .putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(intent, getString(R.string.share_log)));
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }

    private void renderState(LlamaServer.State state, String detail) {
        if (binding == null) {
            return;
        }

        int color;
        int textRes;
        boolean showProgress = false;
        switch (state) {
            case STARTING:
                color = getColor(R.color.accent);
                textRes = R.string.status_starting;
                showProgress = true;
                break;
            case RUNNING:
                color = getColor(R.color.green);
                textRes = R.string.status_running;
                break;
            case STOPPING:
                color = getColor(R.color.accent);
                textRes = R.string.status_stopping;
                showProgress = true;
                break;
            case ERROR:
                color = getColor(R.color.red);
                textRes = R.string.status_error;
                break;
            case IDLE:
            default:
                color = getColor(R.color.gray);
                textRes = R.string.status_stopped;
                break;
        }

        binding.statusDot.getBackground().mutate().setTint(color);
        binding.statusText.setText(textRes);
        binding.statusText.setTextColor(color);
        binding.progress.setVisibility(showProgress ? View.VISIBLE : View.GONE);

        String shownDetail = detail;
        if (shownDetail == null || shownDetail.isEmpty()) {
            if (state == LlamaServer.State.IDLE) {
                shownDetail = getString(R.string.status_idle_detail);
            } else if (state == LlamaServer.State.ERROR) {
                shownDetail = getString(R.string.server_error);
            } else {
                shownDetail = "";
            }
        }
        binding.statusDetail.setText(shownDetail);
        binding.statusPort.setText(getString(R.string.status_port, displayPort()));
        binding.endpointText.setText(endpointForDisplay());

        boolean active = server.isActive();
        boolean lock = active || importing;

        if (state == LlamaServer.State.RUNNING
                && !chatOpenedForCurrentRun
                && !chatOpenScheduled
                && resumed) {
            chatOpenScheduled = true;
            binding.getRoot().post(() -> {
                chatOpenScheduled = false;
                openChat();
            });
        } else if (state == LlamaServer.State.IDLE || state == LlamaServer.State.ERROR) {
            chatOpenedForCurrentRun = false;
            chatOpenScheduled = false;
        }

        binding.openChatButton.setEnabled(state == LlamaServer.State.RUNNING && !importing);
        binding.importButton.setEnabled(!lock);
        binding.modelDropdown.setEnabled(!lock);
        binding.modelLayout.setEnabled(!lock);
        binding.portInput.setEnabled(!lock);
        binding.threadsInput.setEnabled(!lock);
        binding.contextInput.setEnabled(!lock);
        binding.portLayout.setEnabled(!lock);
        binding.threadsLayout.setEnabled(!lock);
        binding.contextLayout.setEnabled(!lock);
        binding.deleteModelButton.setEnabled(!lock && selectedModel != null);

        binding.startButton.setText(active ? R.string.stop_server : R.string.start_server);
        binding.startButton.setEnabled(state != LlamaServer.State.STOPPING && !importing);
        binding.startButton.setBackgroundTintList(ColorStateList.valueOf(
                active ? getColor(R.color.red) : getColor(R.color.accent)));
        binding.startButton.setTextColor(active ? getColor(R.color.white) : getColor(R.color.ink));
        binding.startButton.setIconResource(active ? R.drawable.ic_stop : R.drawable.ic_play);
        binding.startButton.setIconTint(ColorStateList.valueOf(
                active ? getColor(R.color.white) : getColor(R.color.ink)));
    }

    private String endpointForDisplay() {
        String endpoint = server.getEndpoint();
        if (endpoint != null) {
            return endpoint;
        }
        return getString(R.string.endpoint_url, displayPort());
    }

    private int displayPort() {
        if (binding != null) {
            try {
                String value = binding.portInput.getText() == null
                        ? "" : binding.portInput.getText().toString().trim();
                return Integer.parseInt(value);
            } catch (NumberFormatException ignored) {
                // Fall through to the persisted value.
            }
        }
        return prefs.port();
    }

    private void persistSettingsQuietly() {
        if (importing || server.isActive()) {
            return;
        }
        Integer port = parseQuietly(binding.portInput, 1024, 65535);
        Integer threads = parseQuietly(binding.threadsInput, 1, 16);
        Integer context = parseQuietly(binding.contextInput, 256, 32768);
        if (port != null) {
            prefs.setPort(port);
        }
        if (threads != null) {
            prefs.setThreads(threads);
        }
        if (context != null) {
            prefs.setContext(context);
        }
    }

    private Integer parseQuietly(TextInputEditText input, int min, int max) {
        String text = input.getText() == null ? "" : input.getText().toString().trim();
        try {
            int value = Integer.parseInt(text);
            return value >= min && value <= max ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer readInt(TextInputEditText input, TextInputLayout layout,
                            int min, int max, int errorRes) {
        String text = input.getText() == null ? "" : input.getText().toString().trim();
        try {
            int value = Integer.parseInt(text);
            if (value < min || value > max) {
                layout.setError(getString(errorRes));
                return null;
            }
            layout.setError(null);
            return value;
        } catch (NumberFormatException e) {
            layout.setError(getString(errorRes));
            return null;
        }
    }

    private boolean canBind(int port) {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0 && !cursor.isNull(index)) {
                    return cursor.getString(index);
                }
            }
        } catch (RuntimeException ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? "model.gguf" : last;
    }

    private void syncLog() {
        logBuffer.setLength(0);
        logBuffer.append(server.getLog());
        renderLogs(true);
    }

    private void appendLog(String line) {
        if (line == null) {
            return;
        }
        if (logBuffer.length() > 0) {
            logBuffer.append('\n');
        }
        logBuffer.append(line);
        if (logBuffer.length() > LOG_LIMIT) {
            int cut = logBuffer.indexOf("\n", logBuffer.length() - LOG_LIMIT);
            logBuffer.delete(0, cut >= 0 ? cut + 1 : logBuffer.length() - LOG_LIMIT);
        }
        scheduleLogRender();
    }

    private void scheduleLogRender() {
        if (logRenderScheduled) {
            return;
        }
        logRenderScheduled = true;
        main.postDelayed(() -> {
            logRenderScheduled = false;
            renderLogs(false);
        }, 120L);
    }

    private void renderLogs(boolean forceScroll) {
        if (binding == null) {
            return;
        }
        boolean atBottom = isLogAtBottom();
        binding.logText.setText(logBuffer.length() == 0
                ? getString(R.string.log_empty) : logBuffer.toString());
        if (forceScroll || atBottom) {
            binding.logScroll.post(() -> binding.logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private boolean isLogAtBottom() {
        View child = binding.logScroll.getChildAt(0);
        if (child == null) {
            return true;
        }
        int distance = child.getBottom() - (binding.logScroll.getHeight() + binding.logScroll.getScrollY());
        return distance <= dp(24);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void snackbar(int res) {
        Snackbar.make(binding.mainScroll, res, Snackbar.LENGTH_LONG).show();
    }

    private void snackbar(String text) {
        Snackbar.make(binding.mainScroll, text, Snackbar.LENGTH_LONG).show();
    }

    private void showError(String title, String message) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }
}
