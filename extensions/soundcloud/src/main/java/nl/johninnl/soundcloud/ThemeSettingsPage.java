package nl.johninnl.soundcloud;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Live Theme & Font settings page with HSV color picker dialog, cached 2-column
 * preset preview cards, and custom .ttf/.otf font + scale controls.
 */
final class ThemeSettingsPage {

    interface PreviewHandle {
        void onConfigChanged();
        void stop();
    }

    private static final LruCache<String, Bitmap> PRESET_THUMB_CACHE = new LruCache<>(24);

    private static final int FALLBACK_ART_1 = 0xFF7B2FF7;
    private static final int FALLBACK_ART_2 = 0xFF00D2FF;
    private static final int FALLBACK_GLASS = 0xFF1A1432;

    private final MorpheSettingsDialog host;
    private final Context ctx;
    private ScrollView scroll;
    private LinearLayout list;
    private ThemePreviewView preview;
    private LinearLayout previewCard;
    private String shownFontPath = "";

    private ThemeSettingsPage(MorpheSettingsDialog host) {
        this.host = host;
        this.ctx = host.activity;
    }

    static View build(MorpheSettingsDialog host, PreviewHandle[] outHandle) {
        ThemeSettingsPage page = new ThemeSettingsPage(host);
        View v = page.createRoot();
        if (outHandle != null && outHandle.length > 0) {
            outHandle[0] = new PreviewHandle() {
                @Override public void onConfigChanged() { page.onPrefsChanged(); }
                @Override public void stop() { page.preview.stop(); }
            };
        }
        return v;
    }

    private View createRoot() {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        previewCard = host.makeCard();
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.setMargins(host.dp(14), host.dp(2), host.dp(14), host.dp(8));

        LinearLayout hdrRow = new LinearLayout(ctx);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setPadding(host.dp(14), host.dp(10), host.dp(14), host.dp(4));

        TextView label = new TextView(ctx);
        label.setText(s("morphe_theme_preview", "Live preview"));
        label.setTextColor(host.subInk);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        hdrRow.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        previewCard.addView(hdrRow);

        preview = new ThemePreviewView(ctx, host.dark);
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(116));
        pvLp.setMargins(host.dp(10), host.dp(4), host.dp(10), host.dp(10));
        previewCard.addView(preview, pvLp);

        root.addView(previewCard, pLp);

        scroll = new ScrollView(ctx);
        list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(host.dp(14), 0, host.dp(14), host.dp(32) + host.bottomInsetPx);
        scroll.addView(list);

        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        rebuildSections(false, true, null);
        return root;
    }

    private void rebuildSections(boolean preserveScroll, boolean animateCards, Map<String, Float> animateFrom) {
        final int savedY = preserveScroll ? scroll.getScrollY() : 0;
        list.removeAllViews();
        host.clearBindings();
        // clearBindings() also drops the preview card's updater, so register it again.
        final GradientDrawable previewBg = (GradientDrawable) previewCard.getBackground();
        host.addThemeUpdater(() -> {
            previewBg.setColor(host.cardColor);
            previewBg.setStroke(Math.max(1, host.dp(0.75f)), host.cardStroke);
        });

        ThemeConfig.reload();
        ThemeConfig.Snapshot cfg = ThemeConfig.get();
        shownFontPath = cfg.fontPath;
        int idx = 0;

        // ── General ──
        LinearLayout genCard = host.makeCard();
        host.addSwitchRow(genCard, ThemeConfig.K_ENABLED,
                s("morphe_theme_enable", "Enable dynamic theme"),
                s("morphe_theme_enable_sub", "Apply custom backgrounds and accent colors in real time"),
                cfg.enabled,
                on -> {
                    MorphePrefs.putBoolean(ThemeConfig.K_ENABLED, on);
                    if (preview != null) preview.onConfigChanged();
                }, true);
        host.addSwitchRow(genCard, ThemeConfig.K_WAIT_PLAYBACK,
                s("morphe_theme_wait_playback", "Wait for first track"),
                s("morphe_theme_wait_playback_sub", "Keep default theme until cover art is loaded"),
                cfg.waitForPlayback,
                on -> MorphePrefs.putBoolean(ThemeConfig.K_WAIT_PLAYBACK, on), true);
        host.addSwitchRow(genCard, ThemeConfig.K_TINT_LIGHT,
                s("morphe_theme_tint_light", "Tint light theme"),
                s("morphe_theme_tint_light_sub", "Apply soft pastel cover tints in light mode"),
                cfg.tintLightTheme,
                on -> MorphePrefs.putBoolean(ThemeConfig.K_TINT_LIGHT, on), false);
        list.addView(genCard);
        if (animateCards) host.staggerAppear(genCard, idx++);

        // ── Presets ──
        host.addSectionTitle(list, s("morphe_viz_section_presets", "Presets"));
        LinearLayout presetCard = host.makeCard();
        host.addNavRow(presetCard,
                s("morphe_viz_presets_browse", "Presets"),
                s("morphe_theme_presets_sub", "Tap to apply, hold for options"),
                this::showPresetsGridDialog, true);
        host.addNavRow(presetCard,
                s("morphe_viz_preset_save", "Save current look"),
                null,
                this::showSavePresetDialog, true);
        host.addNavRow(presetCard,
                s("morphe_viz_preset_import", "Import JSON"),
                s("morphe_viz_preset_import_sub", "Paste preset JSON settings"),
                this::showImportPresetDialog, true);
        host.addNavRow(presetCard,
                s("morphe_viz_reset_defaults", "Reset to defaults"),
                null,
                () -> {
                    ThemeConfig.restoreAllBuiltins();
                    applyPresetSmooth(ThemeConfig.buildPresetJson(ThemeConfig.PRESET_DYNAMIC_COVER));
                    host.toast(s("morphe_theme_toast_reset", "Theme settings reset"));
                }, false);
        list.addView(presetCard);
        if (animateCards) host.staggerAppear(presetCard, idx++);

        // ── Background & Surfaces ──
        host.addSectionTitle(list, s("morphe_theme_sec_bg", "Background & surfaces"));
        LinearLayout bgCard = host.makeCard();

        String[] bgModes = {
                s("morphe_theme_bg_cover", "Cover art (dynamic)"),
                s("morphe_theme_bg_amoled", "AMOLED black (#000000)"),
                s("morphe_theme_bg_custom", "Custom static color"),
                s("morphe_theme_bg_monet", "Material You (Android 12+)"),
                s("morphe_theme_bg_default", "Default (stock)"),
        };
        host.addSelectorRow(bgCard, ThemeConfig.K_BG_MODE,
                s("morphe_theme_bg_mode", "Background source"),
                bgModes, cfg.bgMode,
                picked -> {
                    MorphePrefs.putInt(ThemeConfig.K_BG_MODE, picked);
                    rebuildSections(true, false, null);
                }, true);

        if (cfg.bgMode == ThemeConfig.BG_COVER) {
            String[] styles = {
                    s("morphe_theme_style_full", "Full gradient"),
                    s("morphe_theme_style_amoled", "AMOLED fade (black bottom)"),
                    s("morphe_theme_style_subtle", "Subtle tint"),
            };
            int styleIdx = ThemeConfig.STYLE_AMOLED.equals(cfg.gradientStyle) ? 1
                    : ThemeConfig.STYLE_SUBTLE.equals(cfg.gradientStyle) ? 2 : 0;
            host.addSelectorRow(bgCard, ThemeConfig.K_GRADIENT_STYLE,
                    s("morphe_theme_grad_style", "Gradient style"),
                    styles, styleIdx,
                    picked -> {
                        String val = picked == 1 ? ThemeConfig.STYLE_AMOLED
                                : picked == 2 ? ThemeConfig.STYLE_SUBTLE : ThemeConfig.STYLE_FULL;
                        MorphePrefs.putString(ThemeConfig.K_GRADIENT_STYLE, val);
                    }, true);
            host.addSliderRow(bgCard, ThemeConfig.K_BG_TINT_STRENGTH,
                    s("morphe_theme_bg_strength", "Tint strength"),
                    null,
                    0f, 150f, 5f, 0f, 150f,
                    cfg.bgTintStrength * 100f, "%.0f%%",
                    v -> MorphePrefs.putFloat(ThemeConfig.K_BG_TINT_STRENGTH, v / 100f), true);
            host.addSliderRow(bgCard, ThemeConfig.K_BG_BRIGHTNESS,
                    s("morphe_theme_bg_brightness", "Surface brightness"),
                    null,
                    -50f, 50f, 2f, -50f, 50f,
                    cfg.bgBrightness * 100f, "%+.0f%%",
                    v -> MorphePrefs.putFloat(ThemeConfig.K_BG_BRIGHTNESS, v / 100f), true);
            host.addSliderRow(bgCard, ThemeConfig.K_BG_MAX_SAT,
                    s("morphe_theme_bg_max_sat", "Max saturation"),
                    null,
                    10f, 80f, 2f, 10f, 80f,
                    cfg.bgMaxSat * 100f, "%.0f%%",
                    v -> MorphePrefs.putFloat(ThemeConfig.K_BG_MAX_SAT, v / 100f), true);
        } else if (cfg.bgMode == ThemeConfig.BG_CUSTOM) {
            addSwatchStrip(bgCard, ThemeConfig.BG_SWATCHES, cfg.customBgHex, hex -> {
                MorphePrefs.putString(ThemeConfig.K_CUSTOM_BG_HEX, hex);
                rebuildSections(true, false, null);
            });
            host.addNavRow(bgCard,
                    s("morphe_theme_custom_bg_hex", "Background color"),
                    cfg.customBgHex,
                    () -> showColorPickerDialog(
                            s("morphe_theme_custom_bg_hex", "Background color"),
                            cfg.customBgHex,
                            ThemeConfig.BG_SWATCHES,
                            ThemeConfig.K_CUSTOM_BG_HEX,
                            () -> rebuildSections(true, false, null)), true);
        }

        if (cfg.bgMode != ThemeConfig.BG_DEFAULT) {
            host.addSliderRow(bgCard, ThemeConfig.K_SURFACE_CONTRAST,
                    s("morphe_theme_surface_contrast", "Card & header contrast"),
                    null,
                    0f, 20f, 1f, 0f, 20f,
                    cfg.surfaceContrast * 100f, "%.0f%%",
                    v -> MorphePrefs.putFloat(ThemeConfig.K_SURFACE_CONTRAST, v / 100f), true);
            host.addSwitchRow(bgCard, ThemeConfig.K_TINT_DIVIDERS,
                    s("morphe_theme_tint_dividers", "Tint dividers & borders"),
                    null,
                    cfg.tintDividers,
                    on -> MorphePrefs.putBoolean(ThemeConfig.K_TINT_DIVIDERS, on), true);
        }

        host.addSliderRow(bgCard, ThemeConfig.K_TRANSITION_MS,
                s("morphe_theme_transition_ms", "Transition speed"),
                s("morphe_theme_transition_ms_sub", "Crossfade duration between tracks"),
                150f, 2000f, 50f, 100f, 3000f,
                cfg.transitionMs, "%.0f ms",
                v -> MorphePrefs.putInt(ThemeConfig.K_TRANSITION_MS, Math.round(v)), false);

        list.addView(bgCard);
        if (animateCards) host.staggerAppear(bgCard, idx++);

        // ── Accent Color ──
        host.addSectionTitle(list, s("morphe_theme_sec_accent", "Accent color"));
        LinearLayout accCard = host.makeCard();

        String[] accModes = {
                s("morphe_theme_accent_default", "Default (SoundCloud orange)"),
                s("morphe_theme_accent_cover", "Cover art (dynamic)"),
                s("morphe_theme_accent_monet", "Material You (Android 12+)"),
                s("morphe_theme_accent_custom", "Custom color"),
        };
        host.addSelectorRow(accCard, ThemeConfig.K_ACCENT_MODE,
                s("morphe_theme_accent_mode", "Accent source"),
                accModes, cfg.accentMode,
                picked -> {
                    MorphePrefs.putInt(ThemeConfig.K_ACCENT_MODE, picked);
                    rebuildSections(true, false, null);
                }, cfg.accentMode != ThemeConfig.ACCENT_DEFAULT);

        if (cfg.accentMode == ThemeConfig.ACCENT_CUSTOM) {
            addSwatchStrip(accCard, ThemeConfig.ACCENT_SWATCHES, cfg.customAccentHex, hex -> {
                MorphePrefs.putString(ThemeConfig.K_CUSTOM_ACCENT_HEX, hex);
                rebuildSections(true, false, null);
            });
            host.addNavRow(accCard,
                    s("morphe_theme_custom_accent_hex", "Accent color"),
                    cfg.customAccentHex,
                    () -> showColorPickerDialog(
                            s("morphe_theme_custom_accent_hex", "Accent color"),
                            cfg.customAccentHex,
                            ThemeConfig.ACCENT_SWATCHES,
                            ThemeConfig.K_CUSTOM_ACCENT_HEX,
                            () -> rebuildSections(true, false, null)), true);
        } else if (cfg.accentMode == ThemeConfig.ACCENT_COVER) {
            host.addSliderRow(accCard, ThemeConfig.K_ACCENT_SATURATION,
                    s("morphe_theme_accent_sat", "Accent vibrancy"),
                    null,
                    30f, 130f, 5f, 30f, 130f,
                    cfg.accentSaturation * 100f, "%.0f%%",
                    v -> MorphePrefs.putFloat(ThemeConfig.K_ACCENT_SATURATION, v / 100f), true);
            host.addSwitchRow(accCard, ThemeConfig.K_ACCENT_AUTO_CONTRAST,
                    s("morphe_theme_accent_contrast", "Auto-boost readability"),
                    s("morphe_theme_accent_contrast_sub", "Lift overly dark or pale cover colors"),
                    cfg.accentAutoContrast,
                    on -> MorphePrefs.putBoolean(ThemeConfig.K_ACCENT_AUTO_CONTRAST, on), true);
        }

        if (cfg.accentMode != ThemeConfig.ACCENT_DEFAULT) {
            host.addSwitchRow(accCard, ThemeConfig.K_ACCENT_LINKS,
                    s("morphe_theme_accent_links", "Tint links"),
                    null,
                    cfg.accentLinks,
                    on -> MorphePrefs.putBoolean(ThemeConfig.K_ACCENT_LINKS, on), true);
            host.addSwitchRow(accCard, ThemeConfig.K_ACCENT_VIEWS,
                    s("morphe_theme_accent_views", "Tint classic buttons & icons"),
                    s("morphe_theme_accent_views_sub", "Apply accent to likes, switches, progress & resource colors"),
                    cfg.accentViews,
                    on -> MorphePrefs.putBoolean(ThemeConfig.K_ACCENT_VIEWS, on), false);
        }

        list.addView(accCard);
        if (animateCards) host.staggerAppear(accCard, idx++);

        // ── Fonts & Text Size ──
        host.addSectionTitle(list, s("morphe_theme_sec_fonts", "Fonts & text size"));
        LinearLayout fontCard = host.makeCard();

        final TextView sampleTv = new TextView(ctx);
        sampleTv.setText(s("morphe_theme_font_sample", "SoundCloud · The quick brown fox 123"));
        sampleTv.setTextColor(host.ink);
        sampleTv.setPadding(host.dp(16), host.dp(12), host.dp(16), host.dp(6));
        fontCard.addView(sampleTv);

        final boolean hasFont = !cfg.fontPath.isEmpty() && new File(cfg.fontPath).isFile();
        final String fontName = hasFont ? cfg.fontName : "";
        String[] fontLabels = {
                s("morphe_theme_font_default", "Default (Soehne)"),
                fontName.isEmpty() ? s("morphe_theme_font_custom", "Custom (.ttf / .otf)") : fontName,
        };
        host.addSelectorRow(fontCard, ThemeConfig.K_FONT_ENABLED,
                s("morphe_theme_font_family", "Font family"),
                fontLabels, hasFont && cfg.fontEnabled ? 1 : 0,
                picked -> {
                    if (picked == 1 && !hasFont) {
                        CustomFontManager.pickFont(host.activity);
                    } else {
                        MorphePrefs.putBoolean(ThemeConfig.K_FONT_ENABLED, picked == 1);
                        applyFont(sampleTv);
                        host.toast(s("morphe_theme_font_applied", "Font saved — restart app to apply everywhere"));
                    }
                    rebuildSections(true, false, null);
                }, true);

        host.addNavRow(fontCard,
                s("morphe_theme_font_pick", "Load font file (.ttf / .otf)"),
                fontName.isEmpty() ? null : fontName,
                () -> CustomFontManager.pickFont(host.activity), true);

        if (hasFont) {
            host.addNavRow(fontCard,
                    s("morphe_theme_font_clear", "Remove custom font"),
                    null,
                    () -> {
                        CustomFontManager.resetFont(ctx);
                        rebuildSections(true, false, null);
                    }, true);
        }

        host.addSliderRow(fontCard, ThemeConfig.K_FONT_SCALE,
                s("morphe_theme_font_scale", "Text size scale"),
                s("morphe_theme_font_scale_sub", "Restart app to update Compose text everywhere"),
                75f, 135f, 5f, 75f, 135f,
                cfg.fontScale * 100f, "%.0f%%",
                v -> {
                    MorphePrefs.putFloat(ThemeConfig.K_FONT_SCALE, v / 100f);
                    applyFont(sampleTv);
                }, false);

        applyFont(sampleTv);
        list.addView(fontCard);
        if (animateCards) host.staggerAppear(fontCard, idx++);

        // ── System & Sheets ──
        host.addSectionTitle(list, s("morphe_theme_sec_system", "System & sheets"));
        LinearLayout sysCard = host.makeCard();
        host.addSwitchRow(sysCard, ThemeConfig.K_TINT_DIALOGS,
                s("morphe_theme_tint_dialogs", "Tint dialogs & bottom sheets"),
                null,
                cfg.tintDialogs,
                on -> MorphePrefs.putBoolean(ThemeConfig.K_TINT_DIALOGS, on), true);
        host.addSwitchRow(sysCard, ThemeConfig.K_TINT_SYSTEM_BARS,
                s("morphe_theme_tint_bars", "Tint status & navigation bars"),
                s("morphe_theme_tint_bars_sub", "Applies on Android 14 and earlier"),
                cfg.tintSystemBars,
                on -> MorphePrefs.putBoolean(ThemeConfig.K_TINT_SYSTEM_BARS, on), false);
        list.addView(sysCard);
        if (animateCards) host.staggerAppear(sysCard, idx);

        if (animateFrom != null) {
            for (Map.Entry<String, Float> e : animateFrom.entrySet()) {
                host.animateSliderTo(e.getKey(), e.getValue());
            }
        }
        if (preserveScroll) {
            scroll.post(() -> scroll.scrollTo(0, savedY));
        }
    }

    private void applyFont(TextView sample) {
        ThemeConfig.reload();
        CustomFontManager.reload();
        Typeface tf = CustomFontManager.getActiveTypeface();
        sample.setTypeface(tf != null ? tf : Typeface.DEFAULT);
        sample.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * CustomFontManager.getFontScale());
    }

    /** Also covers the system file picker, which returns without a UI callback. */
    private void onPrefsChanged() {
        preview.onConfigChanged();
        preview.post(() -> {
            ThemeConfig.reload();
            if (!ThemeConfig.get().fontPath.equals(shownFontPath)) {
                rebuildSections(true, false, null);
            }
        });
    }

    private void addSwatchStrip(LinearLayout card, String[] hexes, String currentHex,
                                MorpheSettingsDialog.StringConsumer onPick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(host.dp(14), host.dp(10), host.dp(14), host.dp(6));

        for (String hex : hexes) {
            int col = ThemeConfig.parseHex(hex, Color.BLACK);
            boolean selected = hex.equalsIgnoreCase(currentHex);

            View swatch = new View(ctx);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(col);
            bg.setStroke(
                    selected ? host.dp(2.5f) : Math.max(1, host.dp(1f)),
                    selected ? (host.dark ? Color.WHITE : 0xFF141416) : (host.dark ? 0x33FFFFFF : 0x22000000));
            swatch.setBackground(bg);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(host.dp(28), host.dp(28));
            lp.rightMargin = host.dp(9);
            swatch.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                onPick.accept(hex);
            });
            row.addView(swatch, lp);
        }
        card.addView(row);
    }

    private void applyPresetSmooth(JSONObject data) {
        ThemeConfig.Snapshot before = ThemeConfig.get();
        ThemeConfig.applyPresetJson(data);
        ThemeConfig.Snapshot after = ThemeConfig.get();

        boolean structural = before.bgMode != after.bgMode
                || before.accentMode != after.accentMode
                || (before.bgMode != ThemeConfig.BG_DEFAULT) != (after.bgMode != ThemeConfig.BG_DEFAULT)
                || (before.accentMode != ThemeConfig.ACCENT_DEFAULT) != (after.accentMode != ThemeConfig.ACCENT_DEFAULT);

        if (structural) {
            rebuildSections(true, false, null);
        } else {
            int styleIdx = ThemeConfig.STYLE_AMOLED.equals(after.gradientStyle) ? 1
                    : ThemeConfig.STYLE_SUBTLE.equals(after.gradientStyle) ? 2 : 0;
            host.setSelectorSilent(ThemeConfig.K_GRADIENT_STYLE, styleIdx);
            host.setSwitchSilent(ThemeConfig.K_WAIT_PLAYBACK, after.waitForPlayback);
            host.setSwitchSilent(ThemeConfig.K_TINT_LIGHT, after.tintLightTheme);
            host.setSwitchSilent(ThemeConfig.K_TINT_DIVIDERS, after.tintDividers);
            host.setSwitchSilent(ThemeConfig.K_ACCENT_AUTO_CONTRAST, after.accentAutoContrast);
            host.setSwitchSilent(ThemeConfig.K_ACCENT_LINKS, after.accentLinks);
            host.setSwitchSilent(ThemeConfig.K_ACCENT_VIEWS, after.accentViews);
            host.setSwitchSilent(ThemeConfig.K_TINT_DIALOGS, after.tintDialogs);
            host.setSwitchSilent(ThemeConfig.K_TINT_SYSTEM_BARS, after.tintSystemBars);

            host.animateSliderTo(ThemeConfig.K_BG_TINT_STRENGTH, after.bgTintStrength * 100f);
            host.animateSliderTo(ThemeConfig.K_BG_BRIGHTNESS, after.bgBrightness * 100f);
            host.animateSliderTo(ThemeConfig.K_BG_MAX_SAT, after.bgMaxSat * 100f);
            host.animateSliderTo(ThemeConfig.K_SURFACE_CONTRAST, after.surfaceContrast * 100f);
            host.animateSliderTo(ThemeConfig.K_TRANSITION_MS, after.transitionMs);
            host.animateSliderTo(ThemeConfig.K_ACCENT_SATURATION, after.accentSaturation * 100f);
        }
        if (preview != null) preview.onConfigChanged();
    }

    // ── Cached 2-Column Preset Preview Grid Dialog ──────────────────────────

    private void showPresetsGridDialog() {
        Map<String, JSONObject> user = ThemeConfig.loadUserPresets();
        List<MorpheSettingsDialog.PresetEntry> entries = new ArrayList<>();
        for (String id : ThemeConfig.BUILTIN_IDS) {
            if (ThemeConfig.isBuiltinHidden(id)) continue;
            entries.add(new MorpheSettingsDialog.PresetEntry(
                    ThemeConfig.presetDisplayName(ctx, id),
                    ThemeConfig.buildPresetJson(id),
                    id,
                    null));
        }
        for (Map.Entry<String, JSONObject> e : user.entrySet()) {
            entries.add(new MorpheSettingsDialog.PresetEntry(e.getKey(), e.getValue(), null, e.getKey()));
        }

        ScrollView sv = new ScrollView(ctx);
        LinearLayout grid = new LinearLayout(ctx);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(host.dp(12), host.dp(12), host.dp(12), host.dp(12));
        sv.addView(grid);

        final Dialog[] holder = new Dialog[1];
        WidgetPaletteExtractor.PaletteColors pal = CoverPaletteTracker.getTargetPalette();
        int art1 = pal != null ? pal.primaryAccent : FALLBACK_ART_1;
        int art2 = pal != null ? pal.secondaryAccent : FALLBACK_ART_2;
        int glass = pal != null ? pal.glassTint : FALLBACK_GLASS;

        if (entries.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText(s("morphe_viz_presets_empty", "No presets"));
            empty.setTextColor(host.subInk);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(host.dp(16), host.dp(24), host.dp(16), host.dp(24));
            grid.addView(empty);
        } else {
            for (int i = 0; i < entries.size(); i += 2) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = host.dp(10);

                row.addView(buildPresetCard(entries.get(i), art1, art2, glass, holder, grid),
                        makeGridCellLp(true));
                if (i + 1 < entries.size()) {
                    row.addView(buildPresetCard(entries.get(i + 1), art1, art2, glass, holder, grid),
                            makeGridCellLp(false));
                } else {
                    row.addView(new View(ctx), makeGridCellLp(false));
                }
                grid.addView(row, rLp);
            }
        }

        int maxH = Math.round(ctx.getResources().getDisplayMetrics().heightPixels * 0.60f);
        FrameLayout wrap = new FrameLayout(ctx) {
            @Override
            protected void onMeasure(int ws, int hs) {
                super.onMeasure(ws, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
            }
        };
        wrap.addView(sv);

        holder[0] = host.createCenteredDialog(s("morphe_viz_presets_browse", "Presets"), wrap, null, null);
        holder[0].show();
    }

    private LinearLayout.LayoutParams makeGridCellLp(boolean left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (left) lp.rightMargin = host.dp(5);
        else lp.leftMargin = host.dp(5);
        return lp;
    }

    private View buildPresetCard(MorpheSettingsDialog.PresetEntry entry, int art1, int art2, int glass,
                                 Dialog[] parentDialog, ViewGroup gridRoot) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(host.dp(6), host.dp(6), host.dp(6), host.dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(host.dark ? 0x14FFFFFF : 0x0A000000);
        bg.setCornerRadius(host.dp(14));
        bg.setStroke(Math.max(1, host.dp(0.8f)), host.cardStroke);
        card.setBackground(bg);

        ImageView thumb = new ImageView(ctx);
        thumb.setScaleType(ImageView.ScaleType.FIT_XY);
        Bitmap bmp = getOrRenderPresetThumb(entry, art1, art2, glass);
        thumb.setImageBitmap(bmp);
        thumb.setClipToOutline(true);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(host.dp(10));
        thumb.setBackground(mask);
        card.addView(thumb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.dp(74)));

        TextView nameTv = new TextView(ctx);
        nameTv.setText(entry.name);
        nameTv.setTextColor(host.ink);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        nameTv.setGravity(Gravity.CENTER);
        nameTv.setPadding(host.dp(4), host.dp(6), host.dp(4), 0);
        card.addView(nameTv);

        card.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (parentDialog[0] != null) parentDialog[0].dismiss();
            applyPresetSmooth(entry.data);
            host.toast(String.format(Locale.ROOT,
                    s("morphe_viz_toast_applied", "Applied preset: %1$s"), entry.name));
        });

        card.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showPresetCardMenu(entry, parentDialog);
            return true;
        });

        return card;
    }

    private void showPresetCardMenu(MorpheSettingsDialog.PresetEntry entry, Dialog[] parentDialog) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        final Dialog[] dHolder = new Dialog[1];

        addMenuOption(col, s("morphe_viz_preset_apply", "Apply"), host.ink, () -> {
            if (dHolder[0] != null) dHolder[0].dismiss();
            if (parentDialog[0] != null) parentDialog[0].dismiss();
            applyPresetSmooth(entry.data);
        });
        addMenuOption(col, s("morphe_viz_preset_copy", "Copy JSON"), host.ink, () -> {
            if (dHolder[0] != null) dHolder[0].dismiss();
            try {
                host.copyToClipboard(ThemeConfig.exportPresetJson(entry.name, entry.data));
                host.toast(s("morphe_viz_toast_copied", "Preset JSON copied"));
            } catch (Exception e) {
                host.toast(s("morphe_viz_toast_error", "Error"));
            }
        });
        addMenuOption(col, s("morphe_viz_preset_delete", "Delete"), 0xFFFF4D4F, () -> {
            if (dHolder[0] != null) dHolder[0].dismiss();
            if (entry.builtinId != null) {
                ThemeConfig.hideBuiltinPreset(entry.builtinId);
            } else if (entry.userKey != null) {
                Map<String, JSONObject> map = ThemeConfig.loadUserPresets();
                map.remove(entry.userKey);
                ThemeConfig.saveUserPresets(map);
            }
            host.toast(s("morphe_viz_toast_deleted", "Preset deleted"));
            if (parentDialog[0] != null) parentDialog[0].dismiss();
            showPresetsGridDialog();
        });

        dHolder[0] = host.createCenteredDialog(entry.name, col, null, null);
        dHolder[0].show();
    }

    private void addMenuOption(LinearLayout col, String text, int color, Runnable action) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(host.dp(20), host.dp(14), host.dp(20), host.dp(14));
        tv.setBackground(host.ripple());
        tv.setOnClickListener(v -> action.run());
        col.addView(tv);
    }

    private Bitmap getOrRenderPresetThumb(MorpheSettingsDialog.PresetEntry entry, int art1, int art2, int glass) {
        String key = entry.name + "|" + (entry.data != null ? entry.data.toString().hashCode() : 0)
                + "|" + host.dark + "|" + art1 + "|" + art2;
        Bitmap cached = PRESET_THUMB_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) return cached;

        int tw = Math.max(120, host.dp(148));
        int th = Math.max(72, host.dp(74));
        Bitmap bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        PreviewColors pc = computePreviewColorsFromJson(ctx, entry.data, art1, art2, glass, host.dark);
        boolean tintDiv = entry.data == null || entry.data.optBoolean("tint_dividers", true);
        drawMockThemeScene(c, tw, th, ctx.getResources().getDisplayMetrics().density * 0.72f,
                host.dark, art1, art2, pc.top, pc.mid, pc.bottom, pc.card, pc.divider, pc.accent, pc.link, tintDiv);
        PRESET_THUMB_CACHE.put(key, bmp);
        return bmp;
    }

    // ── HSV Color Picker Dialog (live preview + revert on Cancel) ───────────

    private void showColorPickerDialog(String title, String initialHex, String[] swatches,
                                       String prefKey, Runnable onCommitted) {
        final String startHex = ThemeConfig.normalizeHex(initialHex, "#FF5500");
        final int startColor = ThemeConfig.parseHex(startHex, Color.RED);
        final float[] hsv = new float[3];
        Color.colorToHSV(startColor, hsv);
        final boolean[] committed = {false};
        final boolean[] updatingText = {false};

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(host.dp(18), host.dp(14), host.dp(18), host.dp(12));

        final SvSquareView svView = new SvSquareView(ctx, hsv[0], hsv[1], hsv[2]);
        final HueBarView hueBar = new HueBarView(ctx, hsv[0]);
        final View oldChip = new View(ctx);
        final View newChip = new View(ctx);
        final EditText hexEdit = new EditText(ctx);

        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(185));
        svLp.bottomMargin = host.dp(12);
        body.addView(svView, svLp);

        LinearLayout.LayoutParams hueLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(28));
        hueLp.bottomMargin = host.dp(12);
        body.addView(hueBar, hueLp);

        // Before / After + HEX row
        LinearLayout infoRow = new LinearLayout(ctx);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);

        GradientDrawable oldBg = new GradientDrawable();
        oldBg.setColor(startColor);
        oldBg.setCornerRadii(new float[]{host.dp(10), host.dp(10), 0, 0, 0, 0, host.dp(10), host.dp(10)});
        oldChip.setBackground(oldBg);
        infoRow.addView(oldChip, new LinearLayout.LayoutParams(host.dp(34), host.dp(34)));

        final GradientDrawable newBg = new GradientDrawable();
        newBg.setColor(startColor);
        newBg.setCornerRadii(new float[]{0, 0, host.dp(10), host.dp(10), host.dp(10), host.dp(10), 0, 0});
        newChip.setBackground(newBg);
        LinearLayout.LayoutParams ncLp = new LinearLayout.LayoutParams(host.dp(34), host.dp(34));
        ncLp.rightMargin = host.dp(12);
        infoRow.addView(newChip, ncLp);

        hexEdit.setText(startHex);
        hexEdit.setSingleLine(true);
        hexEdit.setTextColor(host.ink);
        hexEdit.setHintTextColor(host.subInk);
        hexEdit.setTypeface(Typeface.MONOSPACE);
        hexEdit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(9)});
        hexEdit.setBackgroundTintList(ColorStateList.valueOf(host.accent));
        infoRow.addView(hexEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(infoRow);

        final Runnable applyLive = () -> {
            int col = Color.HSVToColor(hsv);
            String hex = String.format(Locale.ROOT, "#%06X", (col & 0x00FFFFFF));
            newBg.setColor(col);
            updatingText[0] = true;
            hexEdit.setText(hex);
            hexEdit.setSelection(hex.length());
            updatingText[0] = false;
            MorphePrefs.putString(prefKey, hex);
            if (preview != null) preview.onConfigChanged();
        };

        svView.listener = (sat, val) -> {
            hsv[1] = sat;
            hsv[2] = val;
            applyLive.run();
        };
        hueBar.listener = hue -> {
            hsv[0] = hue;
            svView.setHue(hue);
            applyLive.run();
        };

        hexEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable e) {
                if (updatingText[0]) return;
                String norm = ThemeConfig.normalizeHex(e.toString(), null);
                if (norm != null) {
                    int col = ThemeConfig.parseHex(norm, startColor);
                    Color.colorToHSV(col, hsv);
                    hueBar.setHue(hsv[0]);
                    svView.setHsv(hsv[0], hsv[1], hsv[2]);
                    newBg.setColor(col);
                    MorphePrefs.putString(prefKey, norm);
                    if (preview != null) preview.onConfigChanged();
                }
            }
        });

        // Quick swatches inside picker
        if (swatches != null && swatches.length > 0) {
            LinearLayout swRow = new LinearLayout(ctx);
            swRow.setOrientation(LinearLayout.HORIZONTAL);
            swRow.setGravity(Gravity.CENTER_VERTICAL);
            swRow.setPadding(0, host.dp(10), 0, 0);
            for (String swHex : swatches) {
                int c = ThemeConfig.parseHex(swHex, Color.BLACK);
                View dot = new View(ctx);
                GradientDrawable dg = new GradientDrawable();
                dg.setShape(GradientDrawable.OVAL);
                dg.setColor(c);
                dg.setStroke(Math.max(1, host.dp(1f)), host.dark ? 0x33FFFFFF : 0x22000000);
                dot.setBackground(dg);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(host.dp(24), host.dp(24));
                dlp.rightMargin = host.dp(8);
                dot.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    Color.colorToHSV(c, hsv);
                    hueBar.setHue(hsv[0]);
                    svView.setHsv(hsv[0], hsv[1], hsv[2]);
                    applyLive.run();
                });
                swRow.addView(dot, dlp);
            }
            body.addView(swRow);
        }

        Dialog d = host.createCenteredDialog(title, body, () -> {
            committed[0] = true;
            int col = Color.HSVToColor(hsv);
            String hex = String.format(Locale.ROOT, "#%06X", (col & 0x00FFFFFF));
            MorphePrefs.putString(prefKey, hex);
            if (onCommitted != null) onCommitted.run();
        }, null);
        d.setOnDismissListener(dialog -> {
            if (!committed[0]) {
                MorphePrefs.putString(prefKey, startHex);
                if (preview != null) preview.onConfigChanged();
            }
        });
        d.show();
    }

    private void showSavePresetDialog() {
        host.showTextDialog(
                s("morphe_viz_preset_save", "Save current look"),
                s("morphe_viz_preset_name_hint", "Preset name"),
                "",
                raw -> {
                    String name = raw.trim();
                    if (name.isEmpty()) return;
                    Map<String, JSONObject> map = ThemeConfig.loadUserPresets();
                    map.put(name, ThemeConfig.snapshotToPresetJson(ThemeConfig.get()));
                    ThemeConfig.saveUserPresets(map);
                    host.toast(s("morphe_viz_toast_saved", "Preset saved"));
                });
    }

    private void showImportPresetDialog() {
        String initial = "";
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence txt = clip.getItemAt(0).coerceToText(ctx);
                if (txt != null && txt.toString().trim().startsWith("{")) {
                    initial = txt.toString().trim();
                }
            }
        } catch (Throwable ignored) {
        }
        host.showTextDialog(
                s("morphe_viz_preset_import", "Import JSON"),
                "{ \"name\": \"...\", \"settings\": { ... } }",
                initial,
                raw -> {
                    try {
                        VisualizerConfig.DecodedPreset dec = ThemeConfig.parsePresetJson(raw);
                        Map<String, JSONObject> map = ThemeConfig.loadUserPresets();
                        map.put(dec.name, dec.settings);
                        ThemeConfig.saveUserPresets(map);
                        applyPresetSmooth(dec.settings);
                        host.toast(String.format(Locale.ROOT,
                                s("morphe_viz_toast_applied", "Applied preset: %1$s"), dec.name));
                    } catch (Exception e) {
                        host.toast(s("morphe_viz_toast_import_fail", "Invalid preset JSON"));
                    }
                });
    }

    private String s(String key, String fallback) {
        return host.s(key, fallback);
    }

    // ── Shared Preview Colors & Mock Renderer (used by Live card & Preset grid) ──

    private static final class PreviewColors {
        final int top, mid, bottom, card, divider, accent, link;

        PreviewColors(int top, int mid, int bottom, int card, int divider, int accent, int link) {
            this.top = top;
            this.mid = mid;
            this.bottom = bottom;
            this.card = card;
            this.divider = divider;
            this.accent = accent;
            this.link = link;
        }
    }

    private static PreviewColors computePreviewColorsFromJson(Context ctx, JSONObject o, int pAcc, int sAcc, int gTint, boolean dark) {
        int bgMode = o != null ? o.optInt("bg_mode", ThemeConfig.BG_COVER) : ThemeConfig.BG_COVER;
        String style = o != null ? o.optString("gradient_style", ThemeConfig.STYLE_FULL) : ThemeConfig.STYLE_FULL;
        float st = o != null ? VisualizerConfig.optFloat(o, "bg_tint_strength", 1f, 0f, 1.5f) : 1f;
        float br = o != null ? VisualizerConfig.optFloat(o, "bg_brightness", 0f, -0.5f, 0.5f) : 0f;
        float maxS = o != null ? VisualizerConfig.optFloat(o, "bg_max_sat", 0.48f, 0.1f, 0.8f) : 0.48f;
        String bgHex = o != null ? o.optString("custom_bg_hex", "#000000") : "#000000";
        float contrast = o != null ? VisualizerConfig.optFloat(o, "surface_contrast", 0.07f, 0f, 0.2f) : 0.07f;

        int accMode = o != null ? o.optInt("accent_mode", ThemeConfig.ACCENT_DEFAULT) : ThemeConfig.ACCENT_DEFAULT;
        String accHex = o != null ? o.optString("custom_accent_hex", "#FF5500") : "#FF5500";
        float accSat = o != null ? VisualizerConfig.optFloat(o, "accent_saturation", 1f, 0.3f, 1.3f) : 1f;
        boolean accAuto = o == null || o.optBoolean("accent_auto_contrast", true);
        boolean accLinks = o == null || o.optBoolean("accent_links", true);

        int accent = 0xFFFF5500;
        int link = dark ? 0xFF5CA3FF : 0xFF0066CC;
        if (accMode == ThemeConfig.ACCENT_CUSTOM) {
            accent = ThemeConfig.parseHex(accHex, 0xFFFF5500);
            if (accLinks) link = accent;
        } else if (accMode == ThemeConfig.ACCENT_MONET) {
            accent = ThemeConfig.resolveMonetAccent(ctx, ThemeConfig.parseHex(accHex, 0xFFFF5500));
            if (accLinks) link = ThemeConfig.resolveMonetLink(ctx, dark, accent);
        } else if (accMode == ThemeConfig.ACCENT_COVER) {
            accent = ThemeConfig.shapeCoverAccent(pAcc, dark, accSat, accAuto);
            if (accLinks) link = accent;
        }

        int top = dark ? 0xFF121212 : 0xFFFFFFFF;
        int mid = top, bottom = top, card = dark ? 0xFF1E1E22 : 0xFFFFFFFF;
        if (bgMode == ThemeConfig.BG_AMOLED && dark) {
            top = mid = bottom = 0xFF000000;
            card = VisualizerConfig.lerpColor(0xFF000000, Color.WHITE, Math.max(0.03f, contrast));
        } else if (bgMode == ThemeConfig.BG_CUSTOM) {
            int base = ThemeConfig.parseHex(bgHex, dark ? 0xFF000000 : 0xFFFFFFFF);
            top = mid = bottom = dark ? base : VisualizerConfig.lerpColor(0xFFFFFFFF, base, 0.1f);
            card = dark ? VisualizerConfig.lerpColor(base, Color.WHITE, contrast) : 0xFFFFFFFF;
        } else if (bgMode == ThemeConfig.BG_MONET) {
            int base = ThemeConfig.resolveMonetBg(ctx, dark, dark ? 0xFF121212 : 0xFFF5F5F7);
            top = mid = bottom = base;
            card = dark ? VisualizerConfig.lerpColor(base, Color.WHITE, contrast) : 0xFFFFFFFF;
        } else if (bgMode == ThemeConfig.BG_COVER) {
            if (!dark) {
                top = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFFF4F5FA, pAcc, clamp01(0.2f * st)), maxS * 0.72f, 0.86f, 0.95f);
                mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFFFAFAFC, sAcc, clamp01(0.12f * st)), maxS * 0.55f, 0.91f, 0.98f);
                bottom = 0xFFFFFFFF;
                card = 0xFFFFFFFF;
            } else if (ThemeConfig.STYLE_AMOLED.equals(style)) {
                top = clampHsl(WidgetPaletteExtractor.lerpArgb(gTint, pAcc, clamp01(0.28f * st)), maxS, clamp01(0.10f + br * 0.14f), clamp01(0.17f + br * 0.18f));
                mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF040406, sAcc, clamp01(0.12f * st)), maxS * 0.75f, 0.035f, 0.075f);
                bottom = 0xFF000000;
                card = VisualizerConfig.lerpColor(mid, Color.WHITE, contrast);
            } else if (ThemeConfig.STYLE_SUBTLE.equals(style)) {
                top = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF0B0B0F, pAcc, clamp01(0.14f * st)), maxS * 0.75f, 0.07f, 0.11f);
                mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF08080B, sAcc, clamp01(0.09f * st)), maxS * 0.58f, 0.04f, 0.07f);
                bottom = 0xFF040406;
                card = VisualizerConfig.lerpColor(mid, Color.WHITE, contrast);
            } else {
                top = clampHsl(WidgetPaletteExtractor.lerpArgb(gTint, pAcc, clamp01(0.30f * st)), maxS, clamp01(0.12f + br * 0.15f), clamp01(0.19f + br * 0.20f));
                mid = clampHsl(WidgetPaletteExtractor.lerpArgb(gTint, sAcc, clamp01(0.18f * st)), maxS * 0.85f, 0.065f, 0.115f);
                bottom = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF060608, sAcc, clamp01(0.10f * st)), maxS * 0.70f, 0.025f, 0.055f);
                card = VisualizerConfig.lerpColor(mid, Color.WHITE, contrast);
            }
        }
        int div = VisualizerConfig.lerpColor(card, dark ? Color.WHITE : Color.BLACK, 0.14f);
        return new PreviewColors(top, mid, bottom, card, div, accent, link);
    }

    private static float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }

    private static int clampHsl(int argb, float maxSat, float minLight, float maxLight) {
        float[] hsl = new float[3];
        ThemeConfig.rgbToHsl((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, hsl);
        if (hsl[1] > maxSat) hsl[1] = maxSat;
        if (hsl[2] < minLight) hsl[2] = minLight;
        if (hsl[2] > maxLight) hsl[2] = maxLight;
        return ThemeConfig.hslToRgb(hsl);
    }

    private static void drawMockThemeScene(Canvas canvas, int w, int h, float d, boolean dark,
                                           int art1, int art2,
                                           int top, int mid, int bottom, int card, int divider,
                                           int accent, int link, boolean drawBorder) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF rect = new RectF(0f, 0f, w, h);
        float rad = 12f * d;

        paint.setShader(new LinearGradient(0f, 0f, 0f, h, new int[]{top, mid, bottom}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, rad, rad, paint);
        paint.setShader(null);

        float pad = 10f * d;
        rect.set(pad, pad, w - pad, h - pad);
        paint.setColor(card);
        canvas.drawRoundRect(rect, 10f * d, 10f * d, paint);

        if (drawBorder) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, 0.8f * d));
            paint.setColor(divider);
            canvas.drawRoundRect(rect, 10f * d, 10f * d, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        float artSize = Math.min(rect.height() * 0.62f, 52f * d);
        float ax = rect.left + 10f * d;
        float ay = rect.centerY() - artSize * 0.5f;
        RectF artR = new RectF(ax, ay, ax + artSize, ay + artSize);
        paint.setShader(new LinearGradient(ax, ay, ax + artSize, ay + artSize, new int[]{art1, art2}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(artR, 7f * d, 7f * d, paint);
        paint.setShader(null);

        float tx = ax + artSize + 10f * d;
        paint.setColor(dark ? 0xFFFFFFFF : 0xFF141416);
        canvas.drawRoundRect(tx, ay + 4f * d, Math.min(rect.right - 40f * d, tx + 105f * d), ay + 12f * d, 3.5f * d, 3.5f * d, paint);
        paint.setColor(link);
        canvas.drawRoundRect(tx, ay + 18f * d, Math.min(rect.right - 70f * d, tx + 68f * d), ay + 24f * d, 3f * d, 3f * d, paint);

        float[] bars = {0.35f, 0.6f, 0.85f, 0.45f, 0.95f, 0.7f, 0.5f, 0.8f, 0.4f, 0.65f, 0.9f, 0.55f, 0.35f, 0.6f};
        float wy = ay + artSize - 2f * d;
        float barW = 2.8f * d, gap = 3.2f * d;
        for (int i = 0; i < bars.length; i++) {
            float bx = tx + i * (barW + gap);
            if (bx + barW > rect.right - 36f * d) break;
            float bh = Math.max(2.5f * d, bars[i] * 14f * d);
            paint.setColor(i < 8 ? accent : (dark ? 0x44FFFFFF : 0x33000000));
            canvas.drawRoundRect(bx, wy - bh, bx + barW, wy, 1.4f * d, 1.4f * d, paint);
        }

        float hx = rect.right - 22f * d;
        float hy = rect.centerY() - 6f * d;
        float hs = 8f * d;
        Path heart = new Path();
        heart.moveTo(hx, hy + hs * 0.72f);
        heart.cubicTo(hx - hs * 1.1f, hy + hs * 0.1f, hx - hs * 1.0f, hy - hs * 0.75f, hx - hs * 0.45f, hy - hs * 0.75f);
        heart.cubicTo(hx - hs * 0.15f, hy - hs * 0.75f, hx, hy - hs * 0.42f, hx, hy - hs * 0.42f);
        heart.cubicTo(hx, hy - hs * 0.42f, hx + hs * 0.15f, hy - hs * 0.75f, hx + hs * 0.45f, hy - hs * 0.75f);
        heart.cubicTo(hx + hs * 1.0f, hy - hs * 0.75f, hx + hs * 1.1f, hy + hs * 0.1f, hx, hy + hs * 0.72f);
        heart.close();
        paint.setColor(accent);
        canvas.drawPath(heart, paint);

        float chipY = rect.bottom - 9f * d;
        int[] chips = {top, card, accent};
        for (int i = 0; i < chips.length; i++) {
            float cx = rect.right - 34f * d + i * 9.5f * d;
            paint.setColor(chips[i]);
            canvas.drawCircle(cx, chipY, 3.6f * d, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, 0.7f * d));
            paint.setColor(dark ? 0x44FFFFFF : 0x22000000);
            canvas.drawCircle(cx, chipY, 3.6f * d, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    // ── Live preview view ───────────────────────────────────────────────────

    private static final class ThemePreviewView extends View implements PreviewHandle {
        private final boolean dark;
        private final float d;

        ThemePreviewView(Context ctx, boolean dark) {
            super(ctx);
            this.dark = dark;
            this.d = ctx.getResources().getDisplayMetrics().density;
        }

        @Override public void onConfigChanged() { invalidate(); }
        @Override public void stop() {}

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            ThemeConfig.Snapshot cfg = ThemeConfig.get();
            WidgetPaletteExtractor.PaletteColors pal = CoverPaletteTracker.getTargetPalette();
            int art1 = pal != null ? pal.primaryAccent : FALLBACK_ART_1;
            int art2 = pal != null ? pal.secondaryAccent : FALLBACK_ART_2;
            DynamicCoverThemeManager.PreviewPalette colors =
                    DynamicCoverThemeManager.computePreviewPalette(getContext(), pal, dark, cfg);
            drawMockThemeScene(canvas, w, h, d, dark, art1, art2,
                    colors.top, colors.mid, colors.bottom, colors.card, colors.divider,
                    colors.accent, colors.link, cfg.tintDividers);
        }
    }

    // ── HSV Color Picker Components (pure Android SDK) ──────────────────────

    private interface SvListener { void onChange(float sat, float val); }
    private interface HueListener { void onChange(float hue); }

    private static final class SvSquareView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float d;
        private float hue, sat, val;
        private Shader valShader;
        private float builtW, builtH, builtHue = -1f;
        SvListener listener;

        SvSquareView(Context ctx, float hue, float sat, float val) {
            super(ctx);
            this.d = ctx.getResources().getDisplayMetrics().density;
            this.hue = hue; this.sat = sat; this.val = val;
            thumbPaint.setStyle(Paint.Style.STROKE);
            thumbPaint.setStrokeWidth(2.4f * d);
        }

        void setHue(float h) { this.hue = h; invalidate(); }
        void setHsv(float h, float s, float v) { this.hue = h; this.sat = s; this.val = v; invalidate(); }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                int w = getWidth(), h = getHeight();
                if (w > 0 && h > 0) {
                    sat = clamp01(ev.getX() / w);
                    val = 1f - clamp01(ev.getY() / h);
                    invalidate();
                    if (listener != null) listener.onChange(sat, val);
                }
                return true;
            }
            return super.onTouchEvent(ev);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (valShader == null || builtW != w || builtH != h || builtHue != hue) {
                builtW = w; builtH = h; builtHue = hue;
                Shader valueGrad = new LinearGradient(0f, 0f, 0f, h, Color.WHITE, Color.BLACK, Shader.TileMode.CLAMP);
                int rgb = Color.HSVToColor(new float[]{hue, 1f, 1f});
                Shader satGrad = new LinearGradient(0f, 0f, w, 0f, Color.WHITE, rgb, Shader.TileMode.CLAMP);
                valShader = new ComposeShader(valueGrad, satGrad, PorterDuff.Mode.MULTIPLY);
            }
            rect.set(0f, 0f, w, h);
            paint.setShader(valShader);
            canvas.drawRoundRect(rect, 12f * d, 12f * d, paint);
            paint.setShader(null);

            float tx = sat * w;
            float ty = (1f - val) * h;
            thumbPaint.setColor(0x99000000);
            canvas.drawCircle(tx, ty, 9.5f * d, thumbPaint);
            thumbPaint.setColor(Color.WHITE);
            canvas.drawCircle(tx, ty, 8.2f * d, thumbPaint);
        }
    }

    private static final class HueBarView extends View {
        private static final int[] RAINBOW = {
                0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000
        };
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float d;
        private float hue;
        HueListener listener;

        HueBarView(Context ctx, float hue) {
            super(ctx);
            this.d = ctx.getResources().getDisplayMetrics().density;
            this.hue = hue;
        }

        void setHue(float h) { this.hue = h; invalidate(); }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0) paint.setShader(new LinearGradient(0f, 0f, w, 0f, RAINBOW, null, Shader.TileMode.CLAMP));
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                int w = getWidth();
                if (w > 0) {
                    hue = clamp01(ev.getX() / w) * 360f;
                    invalidate();
                    if (listener != null) listener.onChange(hue);
                }
                return true;
            }
            return super.onTouchEvent(ev);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = h * 0.5f;
            float inset = 5f * d;
            rect.set(0f, inset, w, h - inset);
            canvas.drawRoundRect(rect, (h - inset * 2f) * 0.5f, (h - inset * 2f) * 0.5f, paint);

            float tx = Math.max(r, Math.min(w - r, (hue / 360f) * w));
            thumbPaint.setStyle(Paint.Style.FILL);
            thumbPaint.setColor(Color.HSVToColor(new float[]{hue, 1f, 1f}));
            canvas.drawCircle(tx, h * 0.5f, 10.5f * d, thumbPaint);
            thumbPaint.setStyle(Paint.Style.STROKE);
            thumbPaint.setStrokeWidth(2.4f * d);
            thumbPaint.setColor(Color.WHITE);
            canvas.drawCircle(tx, h * 0.5f, 10.5f * d, thumbPaint);
        }
    }
}