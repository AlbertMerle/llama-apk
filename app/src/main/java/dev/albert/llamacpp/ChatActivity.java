package dev.albert.llamacpp;

import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import dev.albert.llamacpp.databinding.ActivityChatBinding;

/** The llama.cpp built-in chat UI, served by the local server. */
public final class ChatActivity extends AppCompatActivity {

    static final String EXTRA_URL = "url";

    private ActivityChatBinding binding;
    private String url;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityChatBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(
                getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(false);
        controller.setAppearanceLightNavigationBars(false);
        ViewCompat.setOnApplyWindowInsetsListener(binding.chatRoot, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        url = getIntent().getStringExtra(EXTRA_URL);
        if (!isLocalUrl(url)) {
            finish();
            return;
        }

        binding.toolbar.setNavigationOnClickListener(v -> finish());
        binding.toolbar.setOnMenuItemClickListener(this::onMenuItem);
        binding.toolbar.setSubtitle(Uri.parse(url).getAuthority());

        configureWebView();
        binding.webView.loadUrl(url);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack();
                } else {
                    finish();
                }
            }
        });
    }

    private void configureWebView() {
        WebSettings settings = binding.webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);

        binding.chatProgress.setIndeterminate(true);
        binding.webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri target = request.getUrl();
                if (isLocalUrl(target.toString())) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, target));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                binding.chatProgress.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                binding.chatProgress.setVisibility(View.GONE);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    showLoadError();
                }
            }
        });
    }

    private void showLoadError() {
        binding.chatProgress.setVisibility(View.GONE);
        String safeUrl = TextUtils.htmlEncode(url);
        String html = "<!doctype html><html><head><meta name=\"viewport\" "
                + "content=\"width=device-width, initial-scale=1\"><style>"
                + "body{background:#0C0D10;color:#EEF1F6;font-family:sans-serif;"
                + "padding:32px;line-height:1.5}h1{font-size:20px;color:#FF6B6B}"
                + "p{color:#9AA1AD;font-size:14px}button{margin-top:16px;background:#F6A623;"
                + "color:#141414;border:0;border-radius:12px;padding:12px 20px;"
                + "font-size:15px;font-weight:600}</style></head><body>"
                + "<h1>" + TextUtils.htmlEncode(getString(R.string.chat_error_title)) + "</h1>"
                + "<p>" + TextUtils.htmlEncode(getString(R.string.chat_error_body)) + "</p>"
                + "<button onclick=\"location.href='" + safeUrl + "'\">"
                + TextUtils.htmlEncode(getString(R.string.retry)) + "</button>"
                + "</body></html>";
        binding.webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
    }

    private boolean onMenuItem(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_reload) {
            binding.webView.reload();
            return true;
        }
        if (id == R.id.action_browser) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) {
            }
            return true;
        }
        return false;
    }

    private static boolean isLocalUrl(String value) {
        if (value == null) {
            return false;
        }
        Uri uri = Uri.parse(value);
        String host = uri.getHost();
        return "http".equalsIgnoreCase(uri.getScheme())
                && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host));
    }

    @Override
    protected void onDestroy() {
        if (binding != null) {
            binding.webView.stopLoading();
            binding.webView.loadUrl("about:blank");
            ViewParent parent = binding.webView.getParent();
            if (parent instanceof ViewGroup) {
                ((ViewGroup) parent).removeView(binding.webView);
            }
            binding.webView.destroy();
        }
        super.onDestroy();
    }
}
