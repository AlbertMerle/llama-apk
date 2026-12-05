package dev.albert.llamacpp;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.albert.llamacpp.databinding.ActivityChatBinding;

/**
 * Single-conversation chat, modeled on lltalk's minimal layout. It talks to the
 * local llama-server over /v1/chat/completions and streams SSE tokens directly
 * into a RecyclerView.
 */
public final class ChatActivity extends AppCompatActivity {

    private static final int MAX_TOKENS = 1024;
    private static final int MAX_HISTORY_CHARS = 12_000;

    private ActivityChatBinding binding;
    private LlamaServer server;
    private final List<ChatMessage> messages = new ArrayList<>();
    private ChatAdapter adapter;
    private LinearLayoutManager layoutManager;
    private ExecutorService io;
    private final Handler main = new Handler(Looper.getMainLooper());

    private Future<?> generationFuture;
    private volatile HttpURLConnection activeConnection;
    private volatile boolean generating;
    private volatile boolean cancelled;
    private boolean closing;
    private boolean destroyed;
    private volatile boolean streamRenderScheduled;
    private ChatMessage activeAssistant;

    private final LlamaServer.Listener serverListener = new LlamaServer.Listener() {
        @Override
        public void onState(LlamaServer.State state, String detail) {
            runOnUiThread(() -> {
                if (destroyed || binding == null) {
                    return;
                }
                updateStatus(state);
                updateComposerState();
            });
        }

        @Override
        public void onLog(String line) {
            // The chat screen only needs the HTTP stream.
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityChatBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        io = Executors.newSingleThreadExecutor();

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(
                getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(false);
        controller.setAppearanceLightNavigationBars(false);
        ViewCompat.setOnApplyWindowInsetsListener(binding.chatRoot, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
            return insets;
        });

        server = LlamaServer.get();
        server.addListener(serverListener);

        layoutManager = new LinearLayoutManager(this);
        layoutManager.setStackFromEnd(false);
        binding.messageList.setLayoutManager(layoutManager);
        adapter = new ChatAdapter(this, messages);
        binding.messageList.setAdapter(adapter);
        binding.messageList.setItemAnimator(null);

        binding.newChatButton.setOnClickListener(v -> startNewChat());
        binding.closeChatButton.setOnClickListener(v -> confirmEndChat());
        binding.sendButton.setOnClickListener(v -> onSendOrStop());
        binding.input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updateComposerState();
            }
        });
        binding.input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                if (!generating) {
                    sendMessage();
                }
                return true;
            }
            return false;
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                confirmEndChat();
            }
        });

        updateEmptyState();
        updateStatus(server.getState());
        updateComposerState();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        cancelled = true;
        if (generationFuture != null) {
            generationFuture.cancel(true);
        }
        if (activeConnection != null) {
            activeConnection.disconnect();
        }
        if (io != null) {
            io.shutdownNow();
        }
        server.removeListener(serverListener);
        if (isFinishing() && !closing) {
            // Ending the chat, pressing Back, or removing the task unloads the model.
            server.shutdown();
        }
        super.onDestroy();
    }

    private void updateStatus(LlamaServer.State state) {
        if (binding == null) {
            return;
        }
        String model = server.getModelName();
        if (model == null || model.isEmpty()) {
            model = getString(R.string.chat_title);
        }
        switch (state) {
            case RUNNING:
                binding.chatStatus.setText(getString(R.string.chat_status_connected, model));
                binding.chatStatus.setTextColor(getColor(R.color.green));
                break;
            case STARTING:
                binding.chatStatus.setText(R.string.chat_status_loading);
                binding.chatStatus.setTextColor(getColor(R.color.amber));
                break;
            case ERROR:
            case IDLE:
            default:
                binding.chatStatus.setText(R.string.chat_status_offline);
                binding.chatStatus.setTextColor(getColor(R.color.red));
                break;
        }
    }

    private void updateComposerState() {
        if (binding == null) {
            return;
        }
        boolean running = server.getState() == LlamaServer.State.RUNNING;
        boolean hasText = binding.input.getText() != null
                && binding.input.getText().toString().trim().length() > 0;
        boolean canSend = !generating && running && hasText;
        binding.sendButton.setEnabled(generating || canSend);
        binding.sendButton.setImageResource(generating ? R.drawable.ic_stop : R.drawable.ic_arrow_up);
        binding.sendButton.setBackgroundResource(generating
                ? R.drawable.bg_send_stop : R.drawable.bg_send);
        binding.sendButton.setImageTintList(ColorStateList.valueOf(
                getColor(generating ? R.color.white : R.color.ink)));
        binding.sendButton.setContentDescription(getString(
                generating ? R.string.chat_stop : R.string.chat_send));
        binding.sendButton.setAlpha(generating || canSend ? 1f : 0.42f);
    }

    private void onSendOrStop() {
        if (generating) {
            cancelGeneration();
        } else {
            sendMessage();
        }
    }

    private void sendMessage() {
        if (binding == null || generating) {
            return;
        }
        String text = binding.input.getText() == null
                ? "" : binding.input.getText().toString().trim();
        if (text.isEmpty()) {
            return;
        }
        if (server.getState() != LlamaServer.State.RUNNING) {
            addSystemMessage(getString(R.string.chat_offline_detail), true);
            return;
        }

        cancelled = false;
        binding.input.setText("");
        ChatMessage user = new ChatMessage(ChatMessage.USER);
        user.content = text;
        messages.add(user);
        adapter.notifyItemInserted(messages.size() - 1);
        updateEmptyState();
        scrollToBottom();

        JSONArray history;
        try {
            history = buildHistory();
        } catch (JSONException e) {
            addSystemMessage(getString(R.string.chat_error, e.getMessage()), true);
            return;
        }

        ChatMessage assistant = new ChatMessage(ChatMessage.ASSISTANT);
        assistant.streaming = true;
        messages.add(assistant);
        activeAssistant = assistant;
        adapter.notifyItemInserted(messages.size() - 1);
        scrollToBottom();

        generating = true;
        updateComposerState();
        try {
            generationFuture = io.submit(() -> streamChat(history, assistant));
        } catch (RuntimeException e) {
            generating = false;
            assistant.streaming = false;
            assistant.error = true;
            assistant.content = getString(R.string.chat_error, e.getMessage());
            adapter.notifyItemChanged(messages.size() - 1);
            updateComposerState();
        }
    }

    private JSONArray buildHistory() throws JSONException {
        List<JSONObject> items = new ArrayList<>();
        int chars = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage message = messages.get(i);
            String role = null;
            if (message.role == ChatMessage.USER && !message.content.isEmpty()) {
                role = "user";
            } else if (message.role == ChatMessage.ASSISTANT
                    && !message.streaming
                    && !message.error
                    && !message.content.isEmpty()) {
                role = "assistant";
            }
            if (role == null) {
                continue;
            }
            if (!items.isEmpty() && chars + message.content.length() > MAX_HISTORY_CHARS) {
                break;
            }
            JSONObject item = new JSONObject();
            item.put("role", role);
            item.put("content", message.content);
            items.add(0, item);
            chars += message.content.length();
        }
        JSONArray array = new JSONArray();
        for (JSONObject item : items) {
            array.put(item);
        }
        return array;
    }

    private void streamChat(JSONArray history, ChatMessage assistant) {
        if (cancelled) {
            main.post(() -> finishStream(assistant, null));
            return;
        }
        HttpURLConnection connection = null;
        String error = null;
        try {
            String endpoint = server.getEndpoint();
            if (endpoint == null) {
                throw new IOException("server offline");
            }

            JSONObject body = new JSONObject();
            body.put("messages", history);
            body.put("stream", true);
            body.put("max_tokens", MAX_TOKENS);
            body.put("temperature", 0.7);
            body.put("cache_prompt", true);
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);

            connection = (HttpURLConnection) new URL(
                    endpoint + "/v1/chat/completions").openConnection();
            activeConnection = connection;
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(0);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "text/event-stream");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(payload);
            }

            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                String detail = readAll(connection.getErrorStream());
                throw new IOException("HTTP " + code + (detail.isEmpty() ? "" : ": " + detail));
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while (!cancelled && (line = reader.readLine()) != null) {
                    line = line.trim();
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String data = line.substring(5).trim();
                    if (data.equals("[DONE]")) {
                        break;
                    }
                    JSONObject event;
                    try {
                        event = new JSONObject(data);
                    } catch (JSONException malformed) {
                        continue;
                    }
                    JSONObject errorObject = event.optJSONObject("error");
                    if (errorObject != null) {
                        error = errorObject.optString("message", errorObject.toString());
                        break;
                    }
                    JSONArray choices = event.optJSONArray("choices");
                    if (choices == null || choices.length() == 0) {
                        continue;
                    }
                    JSONObject choice = choices.optJSONObject(0);
                    if (choice == null) {
                        continue;
                    }
                    JSONObject delta = choice.optJSONObject("delta");
                    if (delta == null) {
                        continue;
                    }
                    String content = delta.isNull("content")
                            ? "" : delta.optString("content", "");
                    String reasoning = delta.isNull("reasoning_content")
                            ? "" : delta.optString("reasoning_content", "");
                    if (reasoning.isEmpty()) {
                        reasoning = delta.isNull("reasoning")
                                ? "" : delta.optString("reasoning", "");
                    }
                    if (!content.isEmpty() || !reasoning.isEmpty()) {
                        assistant.content += content;
                        assistant.reasoning += reasoning;
                        scheduleStreamRender(assistant);
                    }
                }
            }
        } catch (Exception e) {
            if (!cancelled) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
            activeConnection = null;
            String finalError = error;
            main.post(() -> finishStream(assistant, finalError));
        }
    }

    private void scheduleStreamRender(ChatMessage assistant) {
        if (streamRenderScheduled) {
            return;
        }
        streamRenderScheduled = true;
        main.postDelayed(() -> {
            streamRenderScheduled = false;
            if (destroyed || binding == null) {
                return;
            }
            int index = messages.indexOf(assistant);
            if (index >= 0) {
                adapter.notifyItemChanged(index);
                maybeScrollToBottom();
            }
        }, 50L);
    }

    private void finishStream(ChatMessage assistant, String error) {
        if (destroyed || binding == null) {
            return;
        }
        assistant.streaming = false;
        int index = messages.indexOf(assistant);
        if (index < 0) {
            // New chat cleared the list while the old request was unwinding.
            generating = false;
            cancelled = false;
            activeAssistant = null;
            updateComposerState();
            return;
        }

        if (cancelled) {
            if (assistant.content.isEmpty()) {
                messages.remove(index);
                adapter.notifyItemRemoved(index);
            } else {
                adapter.notifyItemChanged(index);
                addSystemMessage(getString(R.string.chat_stopped), false);
            }
        } else if (error != null) {
            assistant.error = true;
            assistant.content = getString(R.string.chat_error, error);
            adapter.notifyItemChanged(index);
        } else if (assistant.content.isEmpty()) {
            assistant.error = true;
            assistant.content = getString(R.string.chat_empty_reply);
            adapter.notifyItemChanged(index);
        } else {
            adapter.notifyItemChanged(index);
        }

        generating = false;
        cancelled = false;
        activeAssistant = null;
        updateComposerState();
        maybeScrollToBottom();
    }

    private void cancelGeneration() {
        cancelled = true;
        // Do not Future.cancel() here: if the task has not started yet it would never
        // run and "generating" would stick. disconnect()/cancelled makes it unwind.
        if (activeConnection != null) {
            activeConnection.disconnect();
        }
        main.postDelayed(() -> {
            if (destroyed || binding == null || !generating || !cancelled) {
                return;
            }
            if (activeAssistant != null) {
                activeAssistant.streaming = false;
                int index = messages.indexOf(activeAssistant);
                if (index >= 0) {
                    adapter.notifyItemChanged(index);
                }
            }
            generating = false;
            cancelled = false;
            activeAssistant = null;
            updateComposerState();
        }, 2000L);
    }

    private void startNewChat() {
        if (generating) {
            cancelGeneration();
        }
        messages.clear();
        activeAssistant = null;
        adapter.notifyDataSetChanged();
        binding.input.setText("");
        updateEmptyState();
        updateComposerState();
        binding.input.requestFocus();
    }

    private void confirmEndChat() {
        if (closing || destroyed) {
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.chat_end_title)
                .setMessage(R.string.chat_end_message)
                .setNegativeButton(R.string.chat_keep, null)
                .setPositiveButton(R.string.chat_end_confirm, (dialog, which) -> endChat())
                .show();
    }

    private void endChat() {
        closing = true;
        cancelled = true;
        if (activeConnection != null) {
            activeConnection.disconnect();
        }
        messages.clear();
        server.shutdown();
        finish();
    }

    private void addSystemMessage(String text, boolean error) {
        ChatMessage message = new ChatMessage(ChatMessage.SYSTEM);
        message.content = text;
        message.error = error;
        messages.add(message);
        adapter.notifyItemInserted(messages.size() - 1);
        updateEmptyState();
        scrollToBottom();
    }

    private void updateEmptyState() {
        if (binding == null) {
            return;
        }
        binding.emptyState.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void scrollToBottom() {
        if (binding == null) {
            return;
        }
        binding.messageList.post(() -> {
            if (messages.isEmpty()) {
                return;
            }
            int last = messages.size() - 1;
            layoutManager.scrollToPositionWithOffset(last, 0);
            binding.messageList.post(() ->
                    binding.messageList.scrollBy(0, 100_000));
        });
    }

    private void maybeScrollToBottom() {
        if (binding == null || messages.isEmpty()) {
            return;
        }
        int last = layoutManager.findLastVisibleItemPosition();
        if (last == RecyclerView.NO_POSITION || last >= messages.size() - 2) {
            scrollToBottom();
        }
    }

    private static String readAll(InputStream stream) {
        if (stream == null) {
            return "";
        }
        try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            int total = 0;
            while ((read = input.read(buffer)) != -1 && total < 8192) {
                output.write(buffer, 0, read);
                total += read;
            }
            String text = new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
            return text.length() > 800 ? text.substring(0, 800) : text;
        } catch (IOException e) {
            return "";
        }
    }
}
