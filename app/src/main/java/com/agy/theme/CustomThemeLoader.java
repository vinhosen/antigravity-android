package com.agy.theme;

import android.content.Context;
import android.content.res.AssetManager;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.widget.Toast;

import com.agy.util.LoopbackHost;
import com.agy.util.MainThreadPost;
import com.agy.util.MimeTypes;
import com.agy.util.PathSafety;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads, validates, and applies custom themes stored under
 * {@code /storage/emulated/0/Documents/AGY-Themes/<themeId>/}.
 *
 * <p>Security model:
 * <ul>
 *   <li>Default mode injects sanitized CSS and static media assets only.</li>
 *   <li>Declarative video backgrounds ({@code backgroundVideo} in {@code theme.json})
 *       stream via loopback HTTP 206 Byte-Range responses with {@code allowScript=false}.</li>
 *   <li>Theme JS ({@code theme.js}) is blocked unless {@code allowScript: true} is explicitly
 *       set in {@code theme.json}, and runs inside a strict sandbox without {@code window.Android}.</li>
 * </ul>
 */
public final class CustomThemeLoader {

    private static final String TAG = "CustomThemeLoader";

    public static final String THEMES_DIR_PATH = "/storage/emulated/0/Documents/AGY-Themes";
    public static final String ASSET_URL_PREFIX = "/__agy_theme_assets__/";
    private static final String SEED_ASSETS_ROOT = "themes";

    private static final String STYLE_ELEMENT_ID = "agy-custom-theme";
    private static final String VIDEO_ELEMENT_ID = "agy-custom-theme-video";

    private static final int MAX_JSON_BYTES = 64 * 1024;
    private static final int MAX_CSS_BYTES = 512 * 1024;
    private static final int MAX_JS_BYTES = 256 * 1024;
    private static final long MAX_ASSET_BYTES = 5L * 1024L * 1024L;
    private static final long MAX_VIDEO_BYTES = 25L * 1024L * 1024L;

    private static final Pattern THEME_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern CSS_URL_PATTERN = Pattern.compile(
            "url\\(\\s*(['\"]?)([^)'\"\\s]+)\\1\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_UNSAFE_IMPORT_PATTERN = Pattern.compile(
            "@import\\s+[^;]*;", Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_EXPRESSION_PATTERN = Pattern.compile(
            "(expression\\s*\\(|behavior\\s*:|-moz-binding\\s*:|javascript\\s*:|vbscript\\s*:)",
            Pattern.CASE_INSENSITIVE);

    private static final List<Pattern> FORBIDDEN_JS_PATTERNS = Arrays.asList(
            Pattern.compile("\\bAndroidBridge\\b"),
            Pattern.compile("__agy_nb_"),
            Pattern.compile("\\bwindow\\s*\\.\\s*Android\\b"),
            Pattern.compile("\\bself\\s*\\.\\s*Android\\b"),
            Pattern.compile("\\bglobalThis\\b"),
            Pattern.compile("\\bdefaultView\\b"),
            Pattern.compile("\\bexecAuth\\b"),
            Pattern.compile("\\bshizuku(?:Available)?\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bsaveBlob(?:Auth)?\\b"),
            Pattern.compile("\\bgetCsrfToken(?:Auth)?\\b"),
            Pattern.compile("\\b__AG_CSRF__\\b"),
            Pattern.compile("\\b__APP_CONFIG__\\b"),
            Pattern.compile("\\[\\s*['\"`]Android['\"`]\\s*\\]"),
            Pattern.compile("\\bnew\\s+Function\\b"),
            Pattern.compile("\\beval\\b"),
            Pattern.compile("constructor\\s*\\.\\s*constructor"),
            Pattern.compile("getOwnPropertyDescriptor")
    );

    private static final Set<String> ALLOWED_STATIC_MIMES = new HashSet<>(Arrays.asList(
            "image/png", "image/jpeg", "image/webp", "image/gif",
            "image/svg+xml", "image/x-icon",
            "font/woff2", "font/woff", "font/ttf"
    ));

    private static final Set<String> ALLOWED_VIDEO_MIMES = new HashSet<>(Arrays.asList(
            "video/mp4", "video/webm"
    ));

    private static final class ThemeMeta {
        final String id;
        final String name;
        final String author;
        final String version;
        final String description;
        final boolean allowScript;
        final String jsFile;
        final String backgroundVideo;
        final String backgroundVideoPoster;
        final double backgroundVideoOpacity;
        final boolean hasVideo;

        ThemeMeta(String id, String name, String author, String version, String description,
                  boolean allowScript, String jsFile, String backgroundVideo,
                  String backgroundVideoPoster, double backgroundVideoOpacity, boolean hasVideo) {
            this.id = id;
            this.name = name;
            this.author = author;
            this.version = version;
            this.description = description;
            this.allowScript = allowScript;
            this.jsFile = jsFile;
            this.backgroundVideo = backgroundVideo;
            this.backgroundVideoPoster = backgroundVideoPoster;
            this.backgroundVideoOpacity = backgroundVideoOpacity;
            this.hasVideo = hasVideo;
        }
    }

    private CustomThemeLoader() {
    }

    public static File getThemesRoot() {
        return new File(THEMES_DIR_PATH);
    }

    public static boolean isValidThemeId(String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        if (".".equals(id) || "..".equals(id) || id.contains("..")) {
            return false;
        }
        return THEME_NAME_PATTERN.matcher(id).matches();
    }

    private static boolean isSafeRelativeSubpath(String relPath, String requiredPrefix) {
        if (relPath == null || relPath.isEmpty()) {
            return false;
        }
        String norm = relPath.trim();
        if (norm.startsWith("./")) {
            norm = norm.substring(2);
        }
        if (norm.startsWith("/") || norm.contains("\\") || norm.contains("\0") || norm.contains("..")) {
            return false;
        }
        return requiredPrefix == null || norm.startsWith(requiredPrefix);
    }

    private static String normalizeRelativeAssetPath(String relPath) {
        if (relPath == null) {
            return "";
        }
        String norm = relPath.trim();
        if (norm.startsWith("./")) {
            norm = norm.substring(2);
        }
        return norm;
    }

    /**
     * Copies bundled starter themes from {@code assets/themes/} to
     * {@code /storage/emulated/0/Documents/AGY-Themes/} once per theme without
     * overwriting any user-customized files or local background videos.
     */
    public static void ensureSeedThemes(Context context) {
        if (context == null) {
            return;
        }
        Context appCtx = context.getApplicationContext();
        AssetManager am = appCtx.getAssets();
        String[] entries;
        try {
            entries = am.list(SEED_ASSETS_ROOT);
        } catch (IOException e) {
            return;
        }
        if (entries == null || entries.length == 0) {
            return;
        }

        File root = getThemesRoot();
        if (!root.exists() && !root.mkdirs()) {
            return;
        }
        if (!root.isDirectory() || !root.canWrite()) {
            return;
        }

        for (String entry : entries) {
            if (!isValidThemeId(entry)) {
                continue;
            }
            if (ThemePrefs.isThemeSeeded(appCtx, entry)) {
                continue;
            }
            String assetDir = SEED_ASSETS_ROOT + "/" + entry;
            try {
                String[] children = am.list(assetDir);
                if (children == null || children.length == 0) {
                    continue;
                }
                File destDir = new File(root, entry);
                if (!PathSafety.isInside(root, destDir)) {
                    continue;
                }
                if (copyAssetTreeNoOverwrite(am, assetDir, destDir)) {
                    ThemePrefs.markThemeSeeded(appCtx, entry);
                }
            } catch (Throwable t) {
                Log.w(TAG, "Seed theme copy failed for " + entry + ": " + t.getMessage());
            }
        }
    }

    private static boolean copyAssetTreeNoOverwrite(AssetManager am, String assetPath, File dest)
            throws IOException {
        String[] children = am.list(assetPath);
        if (children != null && children.length > 0) {
            if (!dest.exists() && !dest.mkdirs()) {
                return false;
            }
            boolean allOk = true;
            for (String child : children) {
                if (".".equals(child) || "..".equals(child) || child.contains("..")) {
                    continue;
                }
                if (!copyAssetTreeNoOverwrite(am, assetPath + "/" + child, new File(dest, child))) {
                    allOk = false;
                }
            }
            return allOk;
        }
        if (dest.exists()) {
            return true;
        }
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return false;
        }
        try (InputStream in = am.open(assetPath);
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        return true;
    }

    public static String listThemesJson(Context context) {
        ensureSeedThemes(context);
        File root = getThemesRoot();
        if (!root.isDirectory() || !root.canRead()) {
            return "[]";
        }
        File[] dirs = root.listFiles();
        if (dirs == null || dirs.length == 0) {
            return "[]";
        }
        List<ThemeMeta> metas = new ArrayList<>();
        for (File dir : dirs) {
            if (!dir.isDirectory()) {
                continue;
            }
            String id = dir.getName();
            if (!isValidThemeId(id)) {
                continue;
            }
            try {
                if (!PathSafety.isInside(root, dir)) {
                    continue;
                }
                File cssFile = new File(dir, "theme.css");
                if (!PathSafety.isInside(dir, cssFile) || !cssFile.isFile() || !cssFile.canRead()) {
                    continue;
                }
                metas.add(readMeta(dir, id));
            } catch (Exception e) {
                Log.w(TAG, "Skipping theme " + id + ": " + e.getMessage());
            }
        }
        Collections.sort(metas, new Comparator<ThemeMeta>() {
            @Override
            public int compare(ThemeMeta a, ThemeMeta b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        JSONArray arr = new JSONArray();
        for (ThemeMeta m : metas) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", m.id);
                o.put("name", m.name);
                o.put("author", m.author);
                o.put("version", m.version);
                o.put("description", m.description);
                o.put("allowScript", m.allowScript);
                o.put("hasVideo", m.hasVideo);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        return arr.toString();
    }

    private static ThemeMeta readMeta(File themeDir, String id) {
        String name = id;
        String author = "";
        String version = "1.0.0";
        String description = "";
        boolean allowScript = false;
        String jsFile = "theme.js";
        String bgVideo = "";
        String bgPoster = "";
        double bgOpacity = 0.42;

        File jsonFile = new File(themeDir, "theme.json");
        try {
            if (PathSafety.isInside(themeDir, jsonFile) && jsonFile.isFile()
                    && jsonFile.canRead() && jsonFile.length() <= MAX_JSON_BYTES) {
                String raw = readUtf8Limited(jsonFile, MAX_JSON_BYTES);
                JSONObject obj = new JSONObject(raw);
                String optName = obj.optString("name", "").trim();
                if (!optName.isEmpty()) {
                    name = optName;
                }
                author = obj.optString("author", "").trim();
                String optVer = obj.optString("version", "").trim();
                if (!optVer.isEmpty()) {
                    version = optVer;
                }
                description = obj.optString("description", "").trim();
                allowScript = obj.optBoolean("allowScript", false);
                String optJs = obj.optString("jsFile", "theme.js").trim();
                if (!optJs.isEmpty() && isSafeRelativeSubpath(optJs, null) && !optJs.contains("/")) {
                    jsFile = optJs;
                }
                String optVid = normalizeRelativeAssetPath(obj.optString("backgroundVideo", ""));
                if (isSafeRelativeSubpath(optVid, "assets/")) {
                    bgVideo = optVid;
                }
                String optPoster = normalizeRelativeAssetPath(obj.optString("backgroundVideoPoster", ""));
                if (isSafeRelativeSubpath(optPoster, "assets/")) {
                    bgPoster = optPoster;
                }
                if (obj.has("backgroundVideoOpacity")) {
                    double op = obj.optDouble("backgroundVideoOpacity", 0.42);
                    if (!Double.isNaN(op) && !Double.isInfinite(op)) {
                        bgOpacity = Math.max(0.05, Math.min(1.0, op));
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed parsing theme.json for " + id + ": " + e.getMessage());
        }

        boolean hasVideo = resolveValidVideoAsset(themeDir, bgVideo) != null;
        return new ThemeMeta(id, name, author, version, description, allowScript,
                jsFile, bgVideo, bgPoster, bgOpacity, hasVideo);
    }

    private static File resolveValidVideoAsset(File themeDir, String relVideoPath) {
        if (relVideoPath == null || relVideoPath.isEmpty() || !isSafeRelativeSubpath(relVideoPath, "assets/")) {
            return null;
        }
        try {
            File assetsDir = new File(themeDir, "assets");
            File target = new File(themeDir, relVideoPath);
            if (!PathSafety.isInside(assetsDir, target)) {
                return null;
            }
            if (!target.isFile() || !target.canRead() || target.length() <= 0 || target.length() > MAX_VIDEO_BYTES) {
                return null;
            }
            String mime = MimeTypes.getMimeType(target.getName());
            if (!ALLOWED_VIDEO_MIMES.contains(mime)) {
                return null;
            }
            return target;
        } catch (Exception e) {
            return null;
        }
    }

    private static File resolveValidStaticAsset(File themeDir, String relAssetPath) {
        if (relAssetPath == null || relAssetPath.isEmpty() || !isSafeRelativeSubpath(relAssetPath, "assets/")) {
            return null;
        }
        try {
            File assetsDir = new File(themeDir, "assets");
            File target = new File(themeDir, relAssetPath);
            if (!PathSafety.isInside(assetsDir, target)) {
                return null;
            }
            if (!target.isFile() || !target.canRead() || target.length() <= 0 || target.length() > MAX_ASSET_BYTES) {
                return null;
            }
            String mime = MimeTypes.getMimeType(target.getName());
            if (!ALLOWED_STATIC_MIMES.contains(mime)) {
                return null;
            }
            return target;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Serves custom theme assets (images, fonts, and Byte-Range streaming MP4/WebM videos)
     * from {@code /storage/emulated/0/Documents/AGY-Themes/<theme>/assets/...} over loopback.
     */
    public static WebResourceResponse interceptAsset(Uri uri, String method,
                                                     Map<String, String> requestHeaders,
                                                     int enginePort) {
        if (uri == null || !"GET".equalsIgnoreCase(method) || enginePort <= 0) {
            return null;
        }
        if (!LoopbackHost.isLoopback(uri.getHost()) || uri.getPort() != enginePort) {
            return null;
        }
        String rawEncodedPath = uri.getEncodedPath();
        if (rawEncodedPath == null) {
            return null;
        }
        String lowerEncoded = rawEncodedPath.toLowerCase(Locale.US);
        if (lowerEncoded.contains("%2e") || lowerEncoded.contains("%5c") || lowerEncoded.contains("%00")) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || !path.startsWith(ASSET_URL_PREFIX)) {
            return null;
        }
        String rest = path.substring(ASSET_URL_PREFIX.length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash >= rest.length() - 1) {
            return null;
        }
        String themeId = rest.substring(0, slash);
        String relPath = rest.substring(slash + 1);
        if (!isValidThemeId(themeId) || !isSafeRelativeSubpath(relPath, "assets/")) {
            return null;
        }

        try {
            File root = getThemesRoot();
            File themeDir = new File(root, themeId);
            if (!PathSafety.isInside(root, themeDir) || !themeDir.isDirectory()) {
                return null;
            }
            File assetsDir = new File(themeDir, "assets");
            File target = new File(themeDir, relPath);
            if (!PathSafety.isInside(assetsDir, target) || !target.isFile() || !target.canRead()) {
                return null;
            }

            String mime = MimeTypes.getMimeType(target.getName());
            boolean isVideo = ALLOWED_VIDEO_MIMES.contains(mime);
            boolean isStatic = ALLOWED_STATIC_MIMES.contains(mime);
            if (!isVideo && !isStatic) {
                return null;
            }
            long totalLen = target.length();
            long maxLen = isVideo ? MAX_VIDEO_BYTES : MAX_ASSET_BYTES;
            if (totalLen <= 0 || totalLen > maxLen) {
                return null;
            }

            String rangeHeader = findHeaderIgnoreCase(requestHeaders, "Range");
            if (rangeHeader != null && !rangeHeader.trim().isEmpty()) {
                return serveByteRange(target, totalLen, mime, rangeHeader);
            }

            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Cache-Control", "no-cache");
            headers.put("X-Content-Type-Options", "nosniff");
            headers.put("Content-Length", String.valueOf(totalLen));
            String encoding = MimeTypes.isTextMime(mime) ? "UTF-8" : null;
            InputStream stream = new BoundedFileInputStream(target, 0L, totalLen);
            return new WebResourceResponse(mime, encoding, 200, "OK", headers, stream);
        } catch (Exception e) {
            Log.w(TAG, "interceptAsset failed for " + path, e);
            return null;
        }
    }

    private static WebResourceResponse serveByteRange(File target, long totalLen,
                                                      String mime, String rangeHeader) {
        String trimmed = rangeHeader.trim().toLowerCase(Locale.US);
        if (!trimmed.startsWith("bytes=")) {
            return rangeNotSatisfiable(totalLen);
        }
        String spec = trimmed.substring("bytes=".length());
        int comma = spec.indexOf(',');
        if (comma >= 0) {
            spec = spec.substring(0, comma).trim();
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return rangeNotSatisfiable(totalLen);
        }
        String startStr = spec.substring(0, dash).trim();
        String endStr = spec.substring(dash + 1).trim();

        long start;
        long end;
        try {
            if (startStr.isEmpty()) {
                long suffixLen = Long.parseLong(endStr);
                if (suffixLen <= 0) {
                    return rangeNotSatisfiable(totalLen);
                }
                start = Math.max(0L, totalLen - suffixLen);
                end = totalLen - 1L;
            } else {
                start = Long.parseLong(startStr);
                end = endStr.isEmpty() ? (totalLen - 1L) : Long.parseLong(endStr);
            }
        } catch (NumberFormatException e) {
            return rangeNotSatisfiable(totalLen);
        }

        if (start < 0 || start >= totalLen || end < start) {
            return rangeNotSatisfiable(totalLen);
        }
        if (end >= totalLen) {
            end = totalLen - 1L;
        }
        long chunkLen = (end - start) + 1L;
        try {
            InputStream stream = new BoundedFileInputStream(target, start, chunkLen);
            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Content-Range", "bytes " + start + "-" + end + "/" + totalLen);
            headers.put("Content-Length", String.valueOf(chunkLen));
            headers.put("Cache-Control", "no-cache");
            headers.put("X-Content-Type-Options", "nosniff");
            return new WebResourceResponse(mime, null, 206, "Partial Content", headers, stream);
        } catch (IOException e) {
            Log.w(TAG, "serveByteRange failed", e);
            return null;
        }
    }

    private static WebResourceResponse rangeNotSatisfiable(long totalLen) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Accept-Ranges", "bytes");
        headers.put("Content-Range", "bytes */" + totalLen);
        headers.put("Content-Length", "0");
        return new WebResourceResponse("text/plain", "UTF-8", 416, "Range Not Satisfiable",
                headers, new ByteArrayInputStream(new byte[0]));
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String targetKey) {
        if (headers == null || targetKey == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetKey)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** Applies (or clears, if blank) the selected custom theme on the host WebView. */
    public static void applyToWebView(final Context context, final WebView webView, final String themeId) {
        if (webView == null) {
            return;
        }
        final Context appCtx = context != null ? context.getApplicationContext() : webView.getContext().getApplicationContext();
        final String requestedId = themeId != null ? themeId.trim() : "";

        if (requestedId.isEmpty()) {
            MainThreadPost.post(new Runnable() {
                @Override
                public void run() {
                    evaluateClearJs(webView);
                }
            });
            return;
        }

        if (!isValidThemeId(requestedId)) {
            Log.w(TAG, "Rejected invalid custom theme id: " + requestedId);
            return;
        }

        File root = getThemesRoot();
        File themeDir = new File(root, requestedId);
        final ThemeMeta meta;
        final String sanitizedCss;
        final String videoUrl;
        final String posterUrl;
        final String rawJs;

        try {
            if (!PathSafety.isInside(root, themeDir) || !themeDir.isDirectory()) {
                MainThreadPost.post(new Runnable() {
                    @Override
                    public void run() {
                        evaluateClearJs(webView);
                    }
                });
                return;
            }
            File cssFile = new File(themeDir, "theme.css");
            if (!PathSafety.isInside(themeDir, cssFile) || !cssFile.isFile() || !cssFile.canRead()) {
                MainThreadPost.post(new Runnable() {
                    @Override
                    public void run() {
                        evaluateClearJs(webView);
                    }
                });
                return;
            }
            if (cssFile.length() > MAX_CSS_BYTES) {
                Log.w(TAG, "theme.css exceeds size limit (" + cssFile.length() + " bytes)");
                showToast(appCtx, "Theme CSS exceeds 512 KB limit");
                return;
            }

            meta = readMeta(themeDir, requestedId);
            String cssText = readUtf8Limited(cssFile, MAX_CSS_BYTES);
            sanitizedCss = sanitizeCss(cssText, requestedId);

            File vidFile = resolveValidVideoAsset(themeDir, meta.backgroundVideo);
            videoUrl = vidFile != null ? (ASSET_URL_PREFIX + requestedId + "/" + meta.backgroundVideo) : "";
            File posterFile = resolveValidStaticAsset(themeDir, meta.backgroundVideoPoster);
            posterUrl = posterFile != null ? (ASSET_URL_PREFIX + requestedId + "/" + meta.backgroundVideoPoster) : "";

            String loadedJs = null;
            if (meta.allowScript) {
                File jsFile = new File(themeDir, meta.jsFile);
                if (PathSafety.isInside(themeDir, jsFile) && jsFile.isFile() && jsFile.canRead()) {
                    if (jsFile.length() > MAX_JS_BYTES) {
                        Log.w(TAG, "theme.js exceeds size limit (" + jsFile.length() + " bytes)");
                        showToast(appCtx, "Custom theme script skipped (exceeds 256 KB)");
                    } else {
                        String candidateJs = readUtf8Limited(jsFile, MAX_JS_BYTES);
                        if (containsForbiddenBridgeTokens(candidateJs)) {
                            Log.w(TAG, "Blocked custom theme JS referencing restricted Android bridge tokens");
                            showToast(appCtx, "Custom theme script blocked (unsafe bridge access)");
                        } else {
                            loadedJs = candidateJs;
                        }
                    }
                }
            }
            rawJs = loadedJs;
        } catch (Exception e) {
            Log.w(TAG, "Failed loading custom theme " + requestedId, e);
            return;
        }

        if (rawJs != null && !ThemePrefs.hasWarnedScript(appCtx, requestedId)) {
            ThemePrefs.markWarnedScript(appCtx, requestedId);
            showToast(appCtx, "Custom script enabled for \"" + meta.name + "\" (sandboxed, no Android bridge access)");
        }

        final String scriptPayload = buildApplyScript(
                requestedId, sanitizedCss, videoUrl, posterUrl, meta.backgroundVideoOpacity, rawJs);

        MainThreadPost.post(new Runnable() {
            @Override
            public void run() {
                try {
                    webView.evaluateJavascript(scriptPayload, null);
                } catch (Throwable t) {
                    Log.w(TAG, "evaluateJavascript failed applying theme", t);
                }
            }
        });
    }

    private static void evaluateClearJs(WebView webView) {
        try {
            webView.evaluateJavascript(buildClearOnlyScript(), null);
        } catch (Throwable t) {
            Log.w(TAG, "evaluateJavascript failed clearing theme", t);
        }
    }

    private static String buildClearJsSnippet() {
        return "try{if(Array.isArray(window.__agyThemeTeardownFns)){"
                + "var fns=window.__agyThemeTeardownFns.splice(0);"
                + "for(var i=0;i<fns.length;i++){try{if(typeof fns[i]==='function')fns[i]();}catch(_e){}}"
                + "}}catch(_e){}"
                + "try{var oldVid=document.getElementById(" + JSONObject.quote(VIDEO_ELEMENT_ID) + ");"
                + "if(oldVid){try{oldVid.pause();}catch(_e){}try{oldVid.removeAttribute('src');oldVid.load();}catch(_e){}if(oldVid.parentNode)oldVid.parentNode.removeChild(oldVid);}"
                + "}catch(_e){}"
                + "try{var oldStyle=document.getElementById(" + JSONObject.quote(STYLE_ELEMENT_ID) + ");"
                + "if(oldStyle&&oldStyle.parentNode)oldStyle.parentNode.removeChild(oldStyle);"
                + "}catch(_e){}"
                + "try{document.documentElement.removeAttribute('data-agy-custom-theme');"
                + "document.documentElement.removeAttribute('data-agy-custom-video');"
                + "}catch(_e){}";
    }

    private static String buildClearOnlyScript() {
        return "(function(){" + buildClearJsSnippet() + "})();";
    }

    private static String buildApplyScript(String themeId, String sanitizedCss,
                                           String videoUrl, String posterUrl,
                                           double videoOpacity, String sandboxedJs) {
        StringBuilder sb = new StringBuilder();
        sb.append("(function(){");
        sb.append(buildClearJsSnippet());
        sb.append("if(!window.__agyThemeTeardownFns){try{Object.defineProperty(window,'__agyThemeTeardownFns',{value:[],writable:false,configurable:false});}catch(_e){window.__agyThemeTeardownFns=[];}}");
        sb.append("var head=document.head||document.documentElement;");
        sb.append("if(head){var st=document.createElement('style');st.id=").append(JSONObject.quote(STYLE_ELEMENT_ID)).append(";");
        sb.append("st.textContent=").append(JSONObject.quote(sanitizedCss)).append(";head.appendChild(st);}");
        sb.append("document.documentElement.setAttribute('data-agy-custom-theme',").append(JSONObject.quote(themeId)).append(");");

        if (videoUrl != null && !videoUrl.isEmpty()) {
            sb.append("var mountVid=function(){");
            sb.append("if(!document.body||document.documentElement.getAttribute('data-agy-custom-theme')!==").append(JSONObject.quote(themeId)).append(")return;");
            sb.append("var prev=document.getElementById(").append(JSONObject.quote(VIDEO_ELEMENT_ID)).append(");if(prev&&prev.parentNode)prev.parentNode.removeChild(prev);");
            sb.append("var vid=document.createElement('video');");
            sb.append("vid.id=").append(JSONObject.quote(VIDEO_ELEMENT_ID)).append(";");
            sb.append("vid.autoplay=true;vid.loop=true;vid.muted=true;vid.defaultMuted=true;vid.playsInline=true;");
            sb.append("vid.setAttribute('muted','');vid.setAttribute('playsinline','');vid.setAttribute('autoplay','');vid.setAttribute('loop','');");
            sb.append("vid.preload='auto';");
            if (posterUrl != null && !posterUrl.isEmpty()) {
                sb.append("vid.poster=").append(JSONObject.quote(posterUrl)).append(";");
            }
            sb.append("vid.style.cssText='position:fixed;inset:0;width:100%;height:100%;object-fit:cover;pointer-events:none;z-index:0;opacity:").append(String.format(Locale.US, "%.3f", videoOpacity)).append(";';");
            sb.append("vid.src=").append(JSONObject.quote(videoUrl)).append(";");
            sb.append("document.body.insertBefore(vid,document.body.firstChild);");
            sb.append("document.documentElement.setAttribute('data-agy-custom-video','true');");
            sb.append("var tryPlay=function(){try{var p=vid.play();if(p&&typeof p.catch==='function')p.catch(function(){});}catch(_e){}};");
            sb.append("tryPlay();");
            sb.append("var onVis=function(){if(document.hidden){try{vid.pause();}catch(_e){}}else{tryPlay();}};");
            sb.append("document.addEventListener('visibilitychange',onVis);");
            sb.append("window.__agyThemeTeardownFns.push(function(){document.removeEventListener('visibilitychange',onVis);});");
            sb.append("};");
            sb.append("if(document.body){mountVid();}else{document.addEventListener('DOMContentLoaded',mountVid,{once:true});}");
        }

        if (sandboxedJs != null && !sandboxedJs.isEmpty()) {
            sb.append("try{");
            sb.append(buildSandboxedScriptWrapper(sandboxedJs));
            sb.append("}catch(_themeErr){if(window.console&&console.warn)console.warn('[AGY CustomTheme]',_themeErr);}");
        }

        sb.append("})();");
        return sb.toString();
    }

    /**
     * Wraps user theme JS in a strict sandbox where {@code window.Android},
     * {@code AndroidBridge}, {@code __AG_CSRF__}, {@code __APP_CONFIG__}, {@code eval},
     * {@code Function}, and {@code document.defaultView} bridge escape routes are masked.
     */
    static String buildSandboxedScriptWrapper(String userJs) {
        return "(function(){"
                + "'use strict';"
                + "var _realWin=window;"
                + "var _realDoc=document;"
                + "var _blocked={"
                + "Android:1,AndroidBridge:1,__AG_CSRF__:1,__APP_CONFIG__:1,"
                + "__agMicCallbacks:1,__agResolveMicAccess:1,__agyThemeTeardownFns:1,"
                + "eval:1,Function:1,top:1,parent:1,frames:1,self:1,globalThis:1"
                + "};"
                + "function _isBlocked(p){"
                + "if(typeof p!=='string')return false;"
                + "return !!_blocked[p]||p.indexOf('__agy_nb_')===0;"
                + "}"
                + "var _safeWin=new Proxy(_realWin,{"
                + "has:function(t,p){if(_isBlocked(p))return false;return p in t;},"
                + "get:function(t,p){"
                + "if(p==='window'||p==='self'||p==='globalThis'||p==='top'||p==='parent'||p==='frames')return _safeWin;"
                + "if(p==='document')return _safeDoc;"
                + "if(_isBlocked(p))return undefined;"
                + "var v=Reflect.get(t,p);"
                + "return typeof v==='function'?v.bind(t):v;"
                + "},"
                + "set:function(t,p,v){if(_isBlocked(p))return false;return Reflect.set(t,p,v);},"
                + "defineProperty:function(t,p,d){if(_isBlocked(p))return false;return Reflect.defineProperty(t,p,d);},"
                + "getOwnPropertyDescriptor:function(t,p){if(_isBlocked(p))return undefined;return Reflect.getOwnPropertyDescriptor(t,p);}"
                + "});"
                + "var _safeDoc=new Proxy(_realDoc,{"
                + "get:function(t,p){"
                + "if(p==='defaultView')return _safeWin;"
                + "if(p==='createElement'||p==='createElementNS'){"
                + "return function(){"
                + "var tagIdx=p==='createElementNS'?1:0;"
                + "var tag=String(arguments[tagIdx]||'').toLowerCase();"
                + "if(tag==='script'||tag==='iframe'||tag==='object'||tag==='embed'){"
                + "throw new Error('Blocked element in custom theme sandbox: '+tag);"
                + "}"
                + "return t[p].apply(t,arguments);"
                + "};"
                + "}"
                + "var v=Reflect.get(t,p);"
                + "return typeof v==='function'?v.bind(t):v;"
                + "}"
                + "});"
                + "var _reg=function(fn){if(typeof fn==='function'&&Array.isArray(_realWin.__agyThemeTeardownFns))_realWin.__agyThemeTeardownFns.push(fn);};"
                + "(function(window,document,self,globalThis,top,parent,frames,Android,AndroidBridge,__AG_CSRF__,__APP_CONFIG__,Function,registerCleanup){"
                + "'use strict';\n"
                + userJs
                + "\n})(_safeWin,_safeDoc,_safeWin,_safeWin,_safeWin,_safeWin,_safeWin,undefined,undefined,undefined,undefined,undefined,_reg);"
                + "})();";
    }

    static String sanitizeCss(String rawCss, String themeId) {
        if (rawCss == null) {
            return "";
        }
        String cleaned = CSS_UNSAFE_IMPORT_PATTERN.matcher(rawCss).replaceAll("/* blocked import */");
        cleaned = CSS_EXPRESSION_PATTERN.matcher(cleaned).replaceAll("blocked:");

        Matcher m = CSS_URL_PATTERN.matcher(cleaned);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String rawUrl = m.group(2);
            String replacement = rewriteCssUrl(rawUrl, themeId);
            m.appendReplacement(out, Matcher.quoteReplacement("url(\"" + replacement + "\")"));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String rewriteCssUrl(String rawUrl, String themeId) {
        if (rawUrl == null || rawUrl.isEmpty()) {
            return "about:invalid";
        }
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("#")) {
            return trimmed;
        }
        String lower = trimmed.toLowerCase(Locale.US);
        if (lower.startsWith("data:image/svg+xml") || lower.startsWith("data:image/png")
                || lower.startsWith("data:image/webp") || lower.startsWith("data:image/jpeg")) {
            return trimmed;
        }
        if (lower.startsWith("http:") || lower.startsWith("https:") || lower.startsWith("file:")
                || lower.startsWith("javascript:") || lower.startsWith("data:") || lower.startsWith("//")) {
            return "about:invalid";
        }
        if (trimmed.startsWith(ASSET_URL_PREFIX + themeId + "/assets/")) {
            return trimmed;
        }
        String norm = normalizeRelativeAssetPath(trimmed);
        if (!isSafeRelativeSubpath(norm, "assets/")) {
            return "about:invalid";
        }
        return ASSET_URL_PREFIX + themeId + "/" + norm;
    }

    static boolean containsForbiddenBridgeTokens(String js) {
        if (js == null) {
            return false;
        }
        for (Pattern p : FORBIDDEN_JS_PATTERNS) {
            if (p.matcher(js).find()) {
                return true;
            }
        }
        return false;
    }

    private static String readUtf8Limited(File file, int maxBytes) throws IOException {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = fis.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("File exceeds limit: " + file.getName());
                }
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void showToast(final Context appCtx, final String msg) {
        if (appCtx == null || msg == null || msg.isEmpty()) {
            return;
        }
        MainThreadPost.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** InputStream backed by RandomAccessFile bounded to an exact byte slice. */
    private static final class BoundedFileInputStream extends InputStream {
        private final RandomAccessFile raf;
        private long remaining;

        BoundedFileInputStream(File file, long offset, long length) throws IOException {
            this.raf = new RandomAccessFile(file, "r");
            try {
                this.raf.seek(offset);
            } catch (IOException e) {
                this.raf.close();
                throw e;
            }
            this.remaining = length;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int b = raf.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int toRead = (int) Math.min(len, remaining);
            int n = raf.read(b, off, toRead);
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            raf.close();
        }
    }
}
