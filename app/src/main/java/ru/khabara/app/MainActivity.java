package ru.khabara.app;

import android.Manifest;
import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.webkit.SslErrorHandler;
import android.net.http.SslError;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import androidx.webkit.WebSettingsCompat;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.net.Uri;
import android.graphics.Color;
import android.view.Gravity;
import android.view.ActionMode;
import android.view.View;
import android.view.MotionEvent;
import android.view.GestureDetector;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Button;
import android.widget.PopupMenu;
import android.widget.Toast;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.Menu;
import android.view.MenuItem;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;
import java.net.HttpURLConnection;
import java.net.URL;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.ExistingWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.util.concurrent.TimeUnit;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity {
    public static final String EXTRA_OPEN_URL = "ru.khabara.app.OPEN_URL";
    private static final int NOTIFICATION_PERMISSION_REQUEST = 41;
    private static final String WORK_NAME = "khabara_rss_news_check";
    private static final String HOME_URL = "https://khabara.ru/";
    private static final String RETRY_URL = "https://khabara.ru/__app_retry__";

    private WebView webView;
    private SwipeRefreshLayout swipeRefresh;
    private TextView errorMessage;
    private Button updateButton;
    private FrameLayout errorOverlay;
    private FrameLayout pageContainer;
    private String targetUrl = HOME_URL;
    private boolean showingError = false;
    private final ExecutorService copyExecutor = Executors.newSingleThreadExecutor();

    // Блокируются отдельные сторонние рекламные/трекерные домены.
    // Реклама, встроенная непосредственно в HTML с khabara.ru, этим способом не удаляется.
    private static final Set<String> BLOCKED_HOSTS = new HashSet<>(Arrays.asList(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "googletagmanager.com", "google-analytics.com", "adservice.google.com",
            "ads.yandex.ru", "an.yandex.ru", "adfox.ru", "adsystem.ru",
            "mytarget.ru", "top.mail.ru"
    ));

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.rgb(22, 55, 91));
        getWindow().setNavigationBarColor(Color.BLACK);

        buildScreen();
        configureWebView();
        checkForAppUpdates();

        if (savedInstanceState != null) {
            String restoredUrl = savedInstanceState.getString("targetUrl");
            if (restoredUrl != null && restoredUrl.startsWith("https://khabara.ru/")) targetUrl = restoredUrl;
            if (webView.restoreState(savedInstanceState) == null) loadSite();
        } else {
            String target = getIntent().getStringExtra(EXTRA_OPEN_URL);
            if (target != null && target.startsWith("https://khabara.ru/")) targetUrl = target;
            loadSite();
        }

        scheduleRssChecks();
        requestNotificationPermissionIfNeeded();
    }

    private void buildScreen() {
        swipeRefresh = new SwipeRefreshLayout(this);
        swipeRefresh.setColorSchemeColors(Color.rgb(0, 145, 235), Color.rgb(22, 55, 91));

        pageContainer = new FrameLayout(this);
        webView = new ArticleWebView(this);
        webView.setBackgroundColor(isSystemDarkTheme() ? Color.rgb(25, 28, 32) : Color.WHITE);
        pageContainer.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        updateButton = new Button(this);
        updateButton.setText("Доступно обновление — обновить");
        updateButton.setVisibility(View.GONE);
        updateButton.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://khabara.ru/android.html")));
            } catch (Exception ignored) { }
        });
        FrameLayout.LayoutParams updateParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        updateParams.setMargins(dp(12), dp(8), dp(12), 0);
        pageContainer.addView(updateButton, updateParams);

        LinearLayout errorPage = new LinearLayout(this);
        errorPage.setOrientation(LinearLayout.VERTICAL);
        errorPage.setGravity(Gravity.CENTER);
        errorPage.setPadding(dp(32), dp(24), dp(32), dp(24));
        boolean dark = isSystemDarkTheme();
        errorPage.setBackgroundColor(dark ? Color.rgb(25, 28, 32) : Color.WHITE);

        TextView symbol = new TextView(this);
        symbol.setText("☁");
        symbol.setTextSize(58);
        symbol.setTextColor(dark ? Color.rgb(170, 180, 190) : Color.rgb(120, 130, 140));
        symbol.setGravity(Gravity.CENTER);
        errorPage.addView(symbol, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("Сайт временно недоступен");
        title.setTextSize(21);
        title.setTextColor(dark ? Color.rgb(240, 243, 247) : Color.rgb(35, 45, 55));
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(12), 0, dp(8));
        errorPage.addView(title);

        errorMessage = new TextView(this);
        errorMessage.setText("Не удалось загрузить Khabara.Ru. Проверьте подключение к интернету или попробуйте позже.");
        errorMessage.setTextSize(15);
        errorMessage.setTextColor(dark ? Color.rgb(185, 195, 205) : Color.rgb(100, 110, 120));
        errorMessage.setGravity(Gravity.CENTER);
        errorMessage.setPadding(0, 0, 0, dp(22));
        errorPage.addView(errorMessage);

        Button retryButton = new Button(this);
        retryButton.setText("Обновить страницу");
        retryButton.setOnClickListener(v -> loadSite());
        errorPage.addView(retryButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        errorOverlay = new FrameLayout(this);
        errorOverlay.addView(errorPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        errorOverlay.setVisibility(View.GONE);
        pageContainer.addView(errorOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        swipeRefresh.addView(pageContainer, new SwipeRefreshLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        swipeRefresh.setOnChildScrollUpCallback((parent, child) -> webView != null && webView.canScrollVertically(-1));
        swipeRefresh.setOnRefreshListener(this::loadSite);
        setContentView(swipeRefresh);
    }

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        // Режим HTML + CSS: выполнение JavaScript и хранилища отключены.
        settings.setJavaScriptEnabled(false);
        // Автоматическое затемнение WebView по системной теме Android.
        if (Build.VERSION.SDK_INT >= 33) {
            // Android 13+: алгоритмическое затемнение страниц WebView.
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, true);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10–12: принудительное затемнение независимо от эвристики WebView.
            WebSettingsCompat.setForceDark(settings, WebSettingsCompat.FORCE_DARK_ON);
        }
        settings.setDomStorageEnabled(false);
        settings.setDatabaseEnabled(false);
        settings.setLoadsImagesAutomatically(true);
        // Используем системный sans-serif и масштаб текста из настроек Android.
        settings.setStandardFontFamily("sans-serif");
        settings.setSansSerifFontFamily("sans-serif");
        settings.setSerifFontFamily("serif");
        settings.setFixedFontFamily("monospace");
        // WebView textZoom applies Android's system font scale to page text,
        // including text styled with CSS. Keep fallback font sizes at their
        // normal CSS-independent baseline so the scale is not applied twice.
        float systemFontScale = getResources().getConfiguration().fontScale;
        int textZoom = Math.max(50, Math.min(300, Math.round(systemFontScale * 100f)));
        settings.setTextZoom(textZoom);
        settings.setDefaultFontSize(16);
        settings.setDefaultFixedFontSize(13);
        settings.setMinimumFontSize(8);
        settings.setMinimumLogicalFontSize(8);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setLongClickable(false);
        webView.setHapticFeedbackEnabled(true);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri requested = request.getUrl();
                String host = requested.getHost();
                if (host != null && isBlockedAdHost(host.toLowerCase(Locale.ROOT))) {
                    return new android.webkit.WebResourceResponse(
                            "text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (RETRY_URL.equals(uri.toString())) {
                    loadSite();
                    return true;
                }
                String scheme = uri.getScheme() == null ? "" : uri.getScheme();
                if (scheme.equals("http") || scheme.equals("https")) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); } catch (Exception ignored) { }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (url != null && url.startsWith("https://khabara.ru/") && !RETRY_URL.equals(url)) {
                    targetUrl = url;
                }
                showingError = false;
                setErrorVisible(false);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                swipeRefresh.setRefreshing(false);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        android.webkit.WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame()) showLoadError();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            android.webkit.WebResourceResponse response) {
                super.onReceivedHttpError(view, request, response);
                if (request.isForMainFrame() && response.getStatusCode() >= 400) showLoadError();
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                showLoadError();
            }
        });
    }

    private class ArticleWebView extends WebView {
        private final GestureDetector longPressDetector;

        ArticleWebView(android.content.Context context) {
            super(context);
            longPressDetector = new GestureDetector(context,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override
                        public boolean onDown(MotionEvent event) {
                            return true;
                        }

                        @Override
                        public void onLongPress(MotionEvent event) {
                            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                            showCopyMenu();
                        }
                    });
            setLongClickable(false);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            longPressDetector.onTouchEvent(event);
            return super.onTouchEvent(event);
        }

        @Override
        public ActionMode startActionMode(android.view.ActionMode.Callback callback) {
            return null;
        }

        @Override
        public ActionMode startActionMode(android.view.ActionMode.Callback callback, int type) {
            return null;
        }
    }

    private void checkForAppUpdates() {
        copyExecutor.execute(() -> {
            HttpURLConnection connection = null;
            try {
                URL url = new URL("https://api.github.com/repos/jcrush2/KhabarovskAndroid/actions/runs?branch=main&status=success&per_page=1");
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(10000);
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("User-Agent", "Khabarovsk-Android");
                StringBuilder response = new StringBuilder();
                try (java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(connection.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) response.append(line);
                }
                JSONObject root = new JSONObject(response.toString());
                JSONArray runs = root.optJSONArray("workflow_runs");
                if (runs == null || runs.length() == 0) return;
                int latestRun = runs.getJSONObject(0).optInt("run_number", 0);
                int installedRun = BuildConfig.GITHUB_RUN_NUMBER;
                if (latestRun > installedRun) {
                    runOnUiThread(() -> updateButton.setVisibility(View.VISIBLE));
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private void showCopyMenu() {
        PopupMenu menu = new PopupMenu(this, webView);
        menu.getMenu().add(Menu.NONE, 1, Menu.NONE, "Копировать");
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) {
                copyCurrentArticle();
                return true;
            }
            return false;
        });
        menu.show();
    }

    private void copyCurrentArticle() {
        final String articleUrl = webView != null ? webView.getUrl() : targetUrl;
        if (articleUrl == null || !articleUrl.startsWith("https://khabara.ru/")) {
            Toast.makeText(this, "Не удалось определить ссылку на новость", Toast.LENGTH_SHORT).show();
            return;
        }

        Toast.makeText(this, "Копируем новость…", Toast.LENGTH_SHORT).show();
        copyExecutor.execute(() -> {
            try {
                Document document = Jsoup.connect(articleUrl)
                        .userAgent("Mozilla/5.0 (Android) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                        .timeout(15000)
                        .get();

                String title = document.selectFirst("h1") != null
                        ? document.selectFirst("h1").text().trim()
                        : document.title().trim();

                String description = "";
                org.jsoup.nodes.Element descriptionElement = document.selectFirst("meta[name=description]");
                if (descriptionElement == null) {
                    descriptionElement = document.selectFirst("meta[property=og:description]");
                }
                if (descriptionElement != null) {
                    description = descriptionElement.attr("content").trim();
                }

                if (title.isEmpty()) title = document.title().trim();
                final String copiedText = title
                        + "\\n➤ ПОДРОБНОСТИ: " + articleUrl
                        + (description.isEmpty() ? "" : "\\n\\n" + description)
                        + "\\n\\n➡️ Подписаться - @KHV_NEWS";

                runOnUiThread(() -> {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(ClipData.newPlainText("Новость Khabara.Ru", copiedText));
                    Toast.makeText(this, "Новость скопирована", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                runOnUiThread(() ->
                        Toast.makeText(this, "Не удалось получить текст новости", Toast.LENGTH_LONG).show());
            }
        });
    }

    private boolean isBlockedAdHost(String host) {
        for (String blocked : BLOCKED_HOSTS) {
            if (host.equals(blocked) || host.endsWith("." + blocked)) return true;
        }
        return false;
    }

    private void loadSite() {
        showingError = false;
        setErrorVisible(false);
        swipeRefresh.setRefreshing(true);
        webView.loadUrl(targetUrl);
    }

    private void showLoadError() {
        showingError = true;
        swipeRefresh.setRefreshing(false);
        setErrorVisible(true);
    }

    private void setErrorVisible(boolean visible) {
        if (errorOverlay != null) errorOverlay.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible && webView != null) webView.scrollTo(0, 0);
    }

    private boolean isSystemDarkTheme() {
        int nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return nightMode == Configuration.UI_MODE_NIGHT_YES;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void scheduleRssChecks() {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(RssNewsWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build();
        WorkManager manager = WorkManager.getInstance(getApplicationContext());
        OneTimeWorkRequest initialCheck = new OneTimeWorkRequest.Builder(RssNewsWorker.class)
                .setConstraints(constraints)
                .build();
        manager.enqueueUniqueWork(WORK_NAME + "_initial", ExistingWorkPolicy.KEEP, initialCheck);
        manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request);
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION_REQUEST);
        }
    }

    @Override
    public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String target = intent.getStringExtra(EXTRA_OPEN_URL);
        if (target != null && target.startsWith("https://khabara.ru/")) {
            targetUrl = target;
            loadSite();
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (webView != null) webView.saveState(outState);
        outState.putString("targetUrl", targetUrl);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        copyExecutor.shutdownNow();
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
