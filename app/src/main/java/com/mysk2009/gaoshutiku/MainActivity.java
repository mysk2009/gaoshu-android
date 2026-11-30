package com.mysk2009.gaoshutiku;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.MimeTypeMap;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.util.Collections;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final String TAG = "GaoshuTikuApp";
    private static final String HOME_URL = "https://gaoshu-mobile.onrender.com";
    private static final String HOME_HOST = "gaoshu-mobile.onrender.com";
    private static final String APP_WEBVIEW_DATA_DIRECTORY = "app_webview";
    private static final String SERVICE_WORKER_DIRECTORY = "Service Worker";
    private static final int REQUEST_SAVE_DOCUMENT = 1001;
    private static final int REQUEST_FILE_CHOOSER = 1002;
    private static final long EXIT_CONFIRM_WINDOW_MS = 2000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable resetExitConfirmation = () -> exitConfirmationArmed = false;
    private boolean exitConfirmationArmed;
    private WebView webView;
    private PendingDownload pendingDownload;
    private ValueCallback<Uri[]> pendingFileChooser;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        configureEdgeToEdge();

        clearServiceWorkerStorage();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));
        setContentView(root);

        webView.clearCache(true);
        configureWebView();
        installBackHandler();
        loadHomeWithNoCache();
    }

    private void configureEdgeToEdge() {
        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(attributes);
        }
    }

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setUserAgentString(
                settings.getUserAgentString() + " GaoshuTikuApp/2.1"
        );

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ServiceWorkerController.getInstance().setServiceWorkerClient(
                    new ServiceWorkerClient() {
                        @Override
                        public WebResourceResponse shouldInterceptRequest(
                                WebResourceRequest request
                        ) {
                            // Keep Service Worker requests on WebView's normal network path.
                            return null;
                        }
                    }
            );
        }

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleNavigation(request.getUrl());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleNavigation(Uri.parse(url));
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(
                    WebView view,
                    ValueCallback<Uri[]> filePathCallback,
                    FileChooserParams fileChooserParams
            ) {
                if (pendingFileChooser != null) {
                    pendingFileChooser.onReceiveValue(null);
                }
                pendingFileChooser = filePathCallback;
                try {
                    startActivityForResult(fileChooserParams.createIntent(), REQUEST_FILE_CHOOSER);
                    return true;
                } catch (ActivityNotFoundException exception) {
                    pendingFileChooser = null;
                    toast("没有可用的文件选择器");
                    return false;
                }
            }
        });

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(
                    String url,
                    String userAgent,
                    String contentDisposition,
                    String mimeType,
                    long contentLength
            ) {
                handleDownload(url, userAgent, contentDisposition, mimeType);
            }
        });
    }

    private void clearServiceWorkerStorage() {
        File appWebViewDirectory = new File(
                getDataDir(),
                APP_WEBVIEW_DATA_DIRECTORY
        );
        // Only Service Worker data is removed. Local Storage and IndexedDB are
        // sibling profile directories and remain untouched by this cleanup.
        deleteTree(new File(
                new File(appWebViewDirectory, "Default"),
                SERVICE_WORKER_DIRECTORY
        ));
        deleteTree(new File(appWebViewDirectory, SERVICE_WORKER_DIRECTORY));
    }

    private void deleteTree(File target) {
        if (target == null || !target.exists()) {
            return;
        }
        File[] children = target.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        if (!target.delete()) {
            Log.w(TAG, "Unable to delete stale Service Worker data: " + target);
        }
    }

    private void loadHomeWithNoCache() {
        WebSettings settings = webView.getSettings();
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webView.loadUrl(
                HOME_URL,
                Collections.singletonMap("Cache-Control", "no-cache")
        );
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
    }

    private boolean handleNavigation(Uri uri) {
        if (uri == null) {
            return true;
        }

        String scheme = uri.getScheme() == null
                ? ""
                : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null
                ? ""
                : uri.getHost().toLowerCase(Locale.ROOT);

        if (("http".equals(scheme) || "https".equals(scheme)) && HOME_HOST.equals(host)) {
            return false;
        }

        if ("http".equals(scheme) || "https".equals(scheme)
                || "mailto".equals(scheme) || "tel".equals(scheme)
                || "sms".equals(scheme) || "geo".equals(scheme)) {
            openExternal(uri);
            return true;
        }

        if ("intent".equals(scheme)) {
            try {
                Intent intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                startActivity(intent);
            } catch (Exception exception) {
                toast("无法打开此链接");
            }
            return true;
        }

        return true;
    }

    private void openExternal(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException exception) {
            toast("没有可打开此链接的应用");
        }
    }

    private void installBackHandler() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    this::handleBackNavigation
            );
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            handleBackNavigation();
        } else {
            super.onBackPressed();
        }
    }

    private void handleBackNavigation() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }

        if (exitConfirmationArmed) {
            mainHandler.removeCallbacks(resetExitConfirmation);
            finish();
            return;
        }

        exitConfirmationArmed = true;
        toast("再按一次返回键退出");
        mainHandler.postDelayed(resetExitConfirmation, EXIT_CONFIRM_WINDOW_MS);
    }

    private void handleDownload(
            String url,
            String userAgent,
            String contentDisposition,
            String initialMimeType
    ) {
        if (url == null || url.trim().isEmpty()) {
            toast("下载地址无效");
            return;
        }

        String mimeType = normalizeMimeType(initialMimeType);
        String suggestedName = suggestFileName(url, contentDisposition, mimeType);

        if (url.startsWith("data:")) {
            byte[] bytes = decodeDataUrl(url);
            if (bytes == null) {
                toast("无法读取下载内容");
                return;
            }
            saveBytes(bytes, suggestedName, mimeType);
            return;
        }

        if (url.startsWith("blob:")) {
            fetchBlobAndSave(url, suggestedName, mimeType);
            return;
        }

        downloadWithSystemManager(url, userAgent, suggestedName, mimeType);
    }

    private void downloadWithSystemManager(
            String url,
            String userAgent,
            String fileName,
            String mimeType
    ) {
        try {
            DownloadManager.Request request =
                    new DownloadManager.Request(Uri.parse(url));
            if (userAgent != null && !userAgent.trim().isEmpty()) {
                request.addRequestHeader("User-Agent", userAgent);
            }
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null && !cookie.trim().isEmpty()) {
                request.addRequestHeader("Cookie", cookie);
            }
            request.setMimeType(mimeType);
            request.setTitle(fileName);
            request.setDescription("正在下载到系统下载目录");
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            );
            request.setAllowedOverMetered(true);
            request.setAllowedOverRoaming(false);

            DownloadManager manager =
                    (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            manager.enqueue(request);
            toast("已开始下载，可在系统通知或下载目录查看");
        } catch (Exception exception) {
            toast("下载失败：" + readableError(exception));
        }
    }

    private void fetchBlobAndSave(String blobUrl, String fileName, String mimeType) {
        String resultKey = "__gaoshuDownload_" + System.nanoTime();
        String script = "(function(){"
                + "window[" + JSONObject.quote(resultKey) + "]=null;"
                + "fetch(" + JSONObject.quote(blobUrl) + ",{credentials:'include'})"
                + ".then(function(response){return response.blob();})"
                + ".then(function(blob){"
                + "var reader=new FileReader();"
                + "reader.onloadend=function(){"
                + "window[" + JSONObject.quote(resultKey) + "]=JSON.stringify({"
                + "ok:true,data:String(reader.result),type:blob.type||''});"
                + "};"
                + "reader.onerror=function(){"
                + "window[" + JSONObject.quote(resultKey) + "]=JSON.stringify({"
                + "ok:false,error:'blob-read-failed'});"
                + "};"
                + "reader.readAsDataURL(blob);"
                + "}).catch(function(error){"
                + "window[" + JSONObject.quote(resultKey) + "]=JSON.stringify({"
                + "ok:false,error:String(error)});"
                + "});"
                + "})();";

        webView.evaluateJavascript(script, null);
        toast("正在准备下载文件");
        pollBlobResult(resultKey, fileName, mimeType, 0);
    }

    private void pollBlobResult(
            String resultKey,
            String fileName,
            String mimeType,
            int attempt
    ) {
        if (webView == null) {
            return;
        }
        if (attempt > 100) {
            toast("准备下载文件超时，请重试");
            return;
        }

        webView.evaluateJavascript("window[" + JSONObject.quote(resultKey) + "] || null",
                rawResult -> {
                    if (rawResult == null || "null".equals(rawResult)) {
                        mainHandler.postDelayed(
                                () -> pollBlobResult(resultKey, fileName, mimeType, attempt + 1),
                                150L
                        );
                        return;
                    }

                    try {
                        Object unwrapped = new JSONTokener(rawResult).nextValue();
                        JSONObject result = new JSONObject((String) unwrapped);
                        if (!result.optBoolean("ok")) {
                            throw new IllegalStateException(
                                    result.optString("error", "unknown error")
                            );
                        }
                        String actualMime = normalizeMimeType(
                                result.optString("type", mimeType)
                        );
                        byte[] bytes = decodeDataUrl(result.getString("data"));
                        if (bytes == null) {
                            throw new IllegalStateException("invalid data URL");
                        }
                        saveBytes(
                                bytes,
                                ensureFileExtension(fileName, actualMime),
                                actualMime
                        );
                        webView.evaluateJavascript(
                                "delete window[" + JSONObject.quote(resultKey) + "]",
                                null
                        );
                    } catch (Exception exception) {
                        toast("读取导出文件失败：" + readableError(exception));
                    }
                });
    }

    private void saveBytes(byte[] bytes, String fileName, String mimeType) {
        String safeName = ensureFileExtension(sanitizeFileName(fileName), mimeType);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveToMediaStore(bytes, safeName, mimeType);
            return;
        }

        pendingDownload = new PendingDownload(bytes, safeName, mimeType);
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mimeType);
        intent.putExtra(Intent.EXTRA_TITLE, safeName);
        try {
            startActivityForResult(intent, REQUEST_SAVE_DOCUMENT);
        } catch (ActivityNotFoundException exception) {
            pendingDownload = null;
            toast("没有可用的文件保存位置");
        }
    }

    private void saveToMediaStore(byte[] bytes, String fileName, String mimeType) {
        Uri outputUri = null;
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
            values.put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/高数题库"
            );
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            outputUri = getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    values
            );
            if (outputUri == null) {
                throw new IllegalStateException("cannot create download entry");
            }

            try (OutputStream output = getContentResolver().openOutputStream(outputUri)) {
                if (output == null) {
                    throw new IllegalStateException("cannot open download destination");
                }
                output.write(bytes);
                output.flush();
            }

            ContentValues completed = new ContentValues();
            completed.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(outputUri, completed, null, null);
            toast("已保存到 Download/高数题库/" + fileName);
        } catch (Exception exception) {
            if (outputUri != null) {
                getContentResolver().delete(outputUri, null, null);
            }
            toast("保存文件失败：" + readableError(exception));
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_FILE_CHOOSER) {
            if (pendingFileChooser != null) {
                pendingFileChooser.onReceiveValue(
                        WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                );
                pendingFileChooser = null;
            }
            return;
        }

        if (requestCode != REQUEST_SAVE_DOCUMENT) {
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            pendingDownload = null;
            toast("已取消保存");
            return;
        }
        if (pendingDownload == null) {
            toast("没有可保存的文件数据");
            return;
        }

        try (OutputStream output =
                     getContentResolver().openOutputStream(data.getData())) {
            if (output == null) {
                throw new IllegalStateException("cannot open selected destination");
            }
            output.write(pendingDownload.bytes);
            output.flush();
            toast("文件已保存");
        } catch (Exception exception) {
            toast("保存文件失败：" + readableError(exception));
        } finally {
            pendingDownload = null;
        }
    }

    private String suggestFileName(String url, String contentDisposition, String mimeType) {
        String guessed = URLUtil.guessFileName(url, contentDisposition, mimeType);
        guessed = sanitizeFileName(guessed);
        if (guessed.trim().isEmpty() || "downloadfile.bin".equalsIgnoreCase(guessed)) {
            guessed = "gaoshutiku-download";
        }
        return ensureFileExtension(guessed, mimeType);
    }

    private String sanitizeFileName(String fileName) {
        String baseName = fileName == null ? "" : fileName;
        baseName = baseName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (baseName.startsWith(".")) {
            baseName = baseName.substring(1);
        }
        if (baseName.length() > 120) {
            baseName = baseName.substring(baseName.length() - 120);
        }
        return baseName.trim().isEmpty() ? "gaoshutiku-download" : baseName;
    }

    private String ensureFileExtension(String fileName, String mimeType) {
        if (fileName.contains(".")) {
            return fileName;
        }
        String extension = MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(mimeType);
        return extension == null || extension.trim().isEmpty()
                ? fileName
                : fileName + "." + extension;
    }

    private String normalizeMimeType(String mimeType) {
        if (mimeType == null || mimeType.trim().isEmpty() || "*/*".equals(mimeType)) {
            return "application/octet-stream";
        }
        int separator = mimeType.indexOf(';');
        return (separator < 0 ? mimeType : mimeType.substring(0, separator)).trim();
    }

    private byte[] decodeDataUrl(String dataUrl) {
        int commaIndex = dataUrl.indexOf(',');
        if (commaIndex < 0 || commaIndex == dataUrl.length() - 1) {
            return null;
        }
        String metadata = dataUrl.substring(5, commaIndex);
        String payload = dataUrl.substring(commaIndex + 1);
        try {
            if (metadata.toLowerCase(Locale.ROOT).contains(";base64")) {
                return android.util.Base64.decode(payload, android.util.Base64.DEFAULT);
            }
            return URLDecoder.decode(payload, "UTF-8").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception exception) {
            return null;
        }
    }

    private String readableError(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty()
                ? exception.getClass().getSimpleName()
                : message;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void enterImmersiveMode() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                );
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            );
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            enterImmersiveMode();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
        enterImmersiveMode();
    }

    @Override
    protected void onPause() {
        CookieManager.getInstance().flush();
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        if (pendingFileChooser != null) {
            pendingFileChooser.onReceiveValue(null);
            pendingFileChooser = null;
        }
        if (webView != null) {
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private static final class PendingDownload {
        final byte[] bytes;
        final String fileName;
        final String mimeType;

        PendingDownload(byte[] bytes, String fileName, String mimeType) {
            this.bytes = bytes;
            this.fileName = fileName;
            this.mimeType = mimeType;
        }
    }
}
