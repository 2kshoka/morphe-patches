package nl.johninnl.soundcloud;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * Loads, validates, caches, and applies user-selected .ttf/.otf fonts and font scaling.
 * Pure Android SDK (no androidx imports).
 */
@SuppressWarnings("unused")
public final class CustomFontManager {

    public static final int REQUEST_PICK_FONT = 0x4D54; // lower 16 bits safe for FragmentActivity
    private static final long MAX_FONT_BYTES = 25L * 1024L * 1024L;
    private static final String FONT_DIR = "morphe_fonts";
    private static final String FONT_FILE = "custom_font.ttf";
    private static final String TEMP_FILE = "custom_font.tmp";

    private static volatile Typeface activeTypeface;
    private static volatile Typeface cachedNormal;
    private static volatile Typeface cachedBold;
    private static volatile Typeface cachedItalic;
    private static volatile Typeface cachedBoldItalic;
    private static volatile float fontScaleCached = 1.0f;
    private static volatile String loadedPath = "";

    private CustomFontManager() {
    }

    public static void reload() {
        ThemeConfig.Snapshot cfg = ThemeConfig.get();
        fontScaleCached = cfg.enabled ? cfg.fontScale : 1.0f;

        if (!cfg.enabled || !cfg.fontEnabled || cfg.fontPath.isEmpty()) {
            clearCachedTypefaces();
            loadedPath = "";
            return;
        }
        if (cfg.fontPath.equals(loadedPath) && activeTypeface != null) {
            return;
        }
        try {
            File f = new File(cfg.fontPath);
            if (!f.isFile() || f.length() < 12) {
                clearCachedTypefaces();
                loadedPath = "";
                return;
            }
            Typeface tf = Typeface.createFromFile(f);
            if (tf == null) {
                clearCachedTypefaces();
                loadedPath = "";
                return;
            }
            activeTypeface = tf;
            cachedNormal = Typeface.create(tf, Typeface.NORMAL);
            cachedBold = Typeface.create(tf, Typeface.BOLD);
            cachedItalic = Typeface.create(tf, Typeface.ITALIC);
            cachedBoldItalic = Typeface.create(tf, Typeface.BOLD_ITALIC);
            loadedPath = cfg.fontPath;
        } catch (Throwable ignored) {
            clearCachedTypefaces();
            loadedPath = "";
        }
    }

    private static void clearCachedTypefaces() {
        activeTypeface = null;
        cachedNormal = null;
        cachedBold = null;
        cachedItalic = null;
        cachedBoldItalic = null;
    }

    public static Typeface getActiveTypeface() {
        return activeTypeface;
    }

    public static float getFontScale() {
        return fontScaleCached;
    }

    public static Typeface getStyledTypeface(int style) {
        Typeface base = activeTypeface;
        if (base == null) return null;
        switch (style & Typeface.BOLD_ITALIC) {
            case Typeface.BOLD:
                return cachedBold != null ? cachedBold : base;
            case Typeface.ITALIC:
                return cachedItalic != null ? cachedItalic : base;
            case Typeface.BOLD_ITALIC:
                return cachedBoldItalic != null ? cachedBoldItalic : base;
            default:
                return cachedNormal != null ? cachedNormal : base;
        }
    }

    private static final class Api28FontHelper {
        static Typeface matchWeight(Typeface custom, Typeface original) {
            if (original == null) return custom;
            try {
                int w = Math.max(100, Math.min(1000, original.getWeight()));
                return Typeface.create(custom, w, original.isItalic());
            } catch (Throwable ignored) {
                return custom;
            }
        }
    }

    // What the app itself set (original) and what we set last. If the current value differs
    // from the last applied one, the app has restyled the view and that is the new original.
    private static final java.util.WeakHashMap<android.widget.TextView, Typeface> ORIG_TF = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<android.widget.TextView, Typeface> LAST_TF = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<android.widget.TextView, Float> ORIG_PX = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<android.widget.TextView, Float> LAST_PX = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<android.widget.TextView, Boolean> FIXED_SIZE = new java.util.WeakHashMap<>();

    /** For views whose size is enforced elsewhere (LiquidGlass tab labels). */
    public static void excludeFromScaling(android.widget.TextView tv) {
        FIXED_SIZE.put(tv, Boolean.TRUE);
    }

    public static void applyToViewTree(android.view.View root) {
        if (root == null) return;
        applyFontNode(root, 0);
    }

    private static void applyFontNode(android.view.View v, int depth) {
        if (v == null || depth > 40) return;
        if (v instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) v;
            Typeface curTf = tv.getTypeface();
            if (!ORIG_TF.containsKey(tv) || curTf != LAST_TF.get(tv)) ORIG_TF.put(tv, curTf);
            Typeface origTf = ORIG_TF.get(tv);
            Typeface base = activeTypeface;
            Typeface target = origTf;
            if (base != null && origTf != Typeface.MONOSPACE) {
                target = Build.VERSION.SDK_INT >= 28
                        ? Api28FontHelper.matchWeight(base, origTf)
                        : getStyledTypeface(origTf != null ? origTf.getStyle() : Typeface.NORMAL);
            }
            if (tv.getTypeface() != target) tv.setTypeface(target);
            LAST_TF.put(tv, tv.getTypeface());

            if (!FIXED_SIZE.containsKey(tv)) {
                float curPx = tv.getTextSize();
                Float last = LAST_PX.get(tv);
                if (last == null || Math.abs(curPx - last) > 0.25f) ORIG_PX.put(tv, curPx);
                float targetPx = ORIG_PX.get(tv) * fontScaleCached;
                if (targetPx > 0f && Math.abs(curPx - targetPx) > 0.25f) {
                    tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, targetPx);
                }
                LAST_PX.put(tv, tv.getTextSize());
            }
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) applyFontNode(vg.getChildAt(i), depth + 1);
        }
    }

    /** Hooked on Paint.setTypeface(Typeface) in SoundCloud & Compose text classes. */
    public static Typeface filterSetTypeface(Paint paint, Typeface tf) {
        Typeface custom = activeTypeface;
        if (custom == null) return paint.setTypeface(tf);
        Typeface resolved;
        if (Build.VERSION.SDK_INT >= 28) {
            resolved = Api28FontHelper.matchWeight(custom, tf);
        } else {
            int style = tf != null ? tf.getStyle() : Typeface.NORMAL;
            resolved = getStyledTypeface(style);
        }
        return paint.setTypeface(resolved != null ? resolved : custom);
    }

    /** Hooked on Paint.setTextSize(float) strictly inside androidx.compose.ui.text. */
    public static void filterComposeTextSize(Paint paint, float px) {
        float scale = fontScaleCached;
        paint.setTextSize(Math.abs(scale - 1f) < 0.005f ? px : px * scale);
    }

    public static void pickFont(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "font/ttf",
                    "font/otf",
                    "font/sfnt",
                    "application/x-font-ttf",
                    "application/x-font-opentype",
                    "application/font-sfnt",
                    "application/octet-stream",
            });
            activity.startActivityForResult(intent, REQUEST_PICK_FONT);
        } catch (Throwable t) {
            Toast.makeText(activity, PatchStrings.get(activity, "morphe_theme_font_error", "Could not open file picker"), Toast.LENGTH_SHORT).show();
        }
    }

    public static void resetFont(Context ctx) {
        if (ctx != null) {
            try {
                File f = new File(new File(ctx.getFilesDir(), FONT_DIR), FONT_FILE);
                if (f.exists()) f.delete();
            } catch (Throwable ignored) {
            }
        }
        MorphePrefs.putString(ThemeConfig.K_FONT_PATH, "");
        MorphePrefs.putString(ThemeConfig.K_FONT_NAME, "");
        reload();
    }

    /** Hooked at the start of ComponentActivity.onActivityResult(int, int, Intent). */
    public static boolean handleActivityResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_PICK_FONT) return false;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || activity == null) {
            return true;
        }
        Uri uri = data.getData();
        String displayName = queryDisplayName(activity, uri);
        File dir = new File(activity.getFilesDir(), FONT_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            toastError(activity);
            return true;
        }
        File tmp = new File(dir, TEMP_FILE);
        File dst = new File(dir, FONT_FILE);

        try (InputStream in = activity.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(tmp)) {
            if (in == null) {
                toastError(activity);
                return true;
            }
            byte[] buf = new byte[8192];
            long total = 0L;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_FONT_BYTES) {
                    tmp.delete();
                    Toast.makeText(activity, PatchStrings.get(activity, "morphe_theme_font_too_large", "Font file is too large (max 25 MB)"), Toast.LENGTH_SHORT).show();
                    return true;
                }
                out.write(buf, 0, n);
            }
            out.flush();
        } catch (Throwable ignored) {
            tmp.delete();
            toastError(activity);
            return true;
        }

        if (!hasValidFontHeader(tmp)) {
            tmp.delete();
            Toast.makeText(activity, PatchStrings.get(activity, "morphe_theme_font_invalid", "Selected file is not a valid TTF/OTF font"), Toast.LENGTH_SHORT).show();
            return true;
        }

        try {
            Typeface test = Typeface.createFromFile(tmp);
            if (test == null) throw new IllegalStateException("null typeface");
        } catch (Throwable ignored) {
            tmp.delete();
            Toast.makeText(activity, PatchStrings.get(activity, "morphe_theme_font_invalid", "Selected file is not a valid TTF/OTF font"), Toast.LENGTH_SHORT).show();
            return true;
        }

        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            toastError(activity);
            return true;
        }

        MorphePrefs.putBoolean(ThemeConfig.K_FONT_ENABLED, true);
        MorphePrefs.putString(ThemeConfig.K_FONT_NAME, displayName);
        MorphePrefs.putString(ThemeConfig.K_FONT_PATH, dst.getAbsolutePath());
        reload();

        Toast.makeText(activity,
                String.format(Locale.ROOT, PatchStrings.get(activity, "morphe_theme_font_loaded", "Font loaded: %1$s"), displayName),
                Toast.LENGTH_SHORT).show();
        return true;
    }

    private static boolean hasValidFontHeader(File f) {
        if (f.length() < 12) return false;
        try (InputStream in = new java.io.FileInputStream(f)) {
            int b0 = in.read(), b1 = in.read(), b2 = in.read(), b3 = in.read();
            if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) return false;
            int tag = (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
            return tag == 0x00010000 // TrueType TTF
                    || tag == 0x4F54544F // 'OTTO' OpenType CFF
                    || tag == 0x74727565 // 'true' Apple TrueType
                    || tag == 0x74746366; // 'ttcf' TrueType Collection
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String queryDisplayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = c.getString(idx);
                    if (name != null && !name.trim().isEmpty()) return name.trim();
                }
            }
        } catch (Throwable ignored) {
        }
        String last = uri.getLastPathSegment();
        return (last != null && !last.trim().isEmpty()) ? last.trim() : "Custom font";
    }

    private static void toastError(Context ctx) {
        Toast.makeText(ctx, PatchStrings.get(ctx, "morphe_theme_font_error", "Failed to load font"), Toast.LENGTH_SHORT).show();
    }
}