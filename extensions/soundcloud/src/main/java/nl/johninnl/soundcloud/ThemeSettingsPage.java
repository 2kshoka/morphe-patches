package nl.johninnl.soundcloud;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Live Theme settings page: configures background/gradient surfaces, accent color
 * (Default / Cover / Monet / Custom HEX with quick swatches), presets, and system bars.
 */
final class ThemeSettingsPage {

    interface PreviewHandle {
        void onConfigChanged();
        void stop();
    }

    private final MorpheSettingsDialog host;
    private final Context ctx;
    private ScrollView scroll;
    private LinearLayout list;
    private ThemePreviewView preview;

    private ThemeSettingsPage(MorpheSettingsDialog host) {
        this.host = host;
        this.ctx = host.activity;
    }

    static View build(MorpheSettingsDialog host, PreviewHandle[] outHandle) {
        ThemeSettingsPage page = new ThemeSettingsPage(host);
        View v = page.createRoot();
        if (outHandle != null && outHandle.length > 0) {
            outHandle[0] = page.preview;
        }
        return v;
    }

    private View createRoot() {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout previewCard = host.makeCard();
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

        ThemeConfig.Snapshot cfg = ThemeConfig.get();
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
                this::showPresetsDialog, true);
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
                    s("morphe_theme_custom_bg_hex", "Custom background HEX"),
                    cfg.customBgHex,
                    () -> host.showTextDialog(
                            s("morphe_theme_custom_bg_hex", "Custom background HEX"),
                            "#0B1020",
                            cfg.customBgHex,
                            raw -> {
                                String hex = ThemeConfig.normalizeHex(raw, null);
                                if (hex == null) {
                                    host.toast(s("morphe_theme_invalid_hex", "Invalid HEX color"));
                                    return;
                                }
                                MorphePrefs.putString(ThemeConfig.K_CUSTOM_BG_HEX, hex);
                                rebuildSections(true, false, null);
                            }), true);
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
                    s("morphe_theme_custom_accent_hex", "Custom accent HEX"),
                    cfg.customAccentHex,
                    () -> host.showTextDialog(
                            s("morphe_theme_custom_accent_hex", "Custom accent HEX"),
                            "#FF5500",
                            cfg.customAccentHex,
                            raw -> {
                                String hex = ThemeConfig.normalizeHex(raw, null);
                                if (hex == null) {
                                    host.toast(s("morphe_theme_invalid_hex", "Invalid HEX color"));
                                    return;
                                }
                                MorphePrefs.putString(ThemeConfig.K_CUSTOM_ACCENT_HEX, hex);
                                rebuildSections(true, false, null);
                            }), true);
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
            if (selected) {
                bg.setStroke(host.dp(2.5f), host.dark ? Color.WHITE : 0xFF141416);
            } else {
                bg.setStroke(Math.max(1, host.dp(1f)), host.dark ? 0x33FFFFFF : 0x22000000);
            }
            swatch.setBackground(bg);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(host.dp(28), host.dp(28));
            lp.rightMargin = host.dp(10);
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

    private void showPresetsDialog() {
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

        host.showPresetListDialog(
                s("morphe_viz_presets_browse", "Presets"),
                entries,
                new MorpheSettingsDialog.PresetCallbacks() {
                    @Override
                    public void onApply(MorpheSettingsDialog.PresetEntry entry) {
                        applyPresetSmooth(entry.data);
                        host.toast(String.format(Locale.ROOT,
                                s("morphe_viz_toast_applied", "Applied preset: %1$s"), entry.name));
                    }

                    @Override
                    public void onCopy(MorpheSettingsDialog.PresetEntry entry) {
                        try {
                            host.copyToClipboard(ThemeConfig.exportPresetJson(entry.name, entry.data));
                            host.toast(s("morphe_viz_toast_copied", "Preset JSON copied"));
                        } catch (Exception e) {
                            host.toast(s("morphe_viz_toast_error", "Error") + ": " + e.getMessage());
                        }
                    }

                    @Override
                    public void onDelete(MorpheSettingsDialog.PresetEntry entry) {
                        if (entry.builtinId != null) {
                            ThemeConfig.hideBuiltinPreset(entry.builtinId);
                            host.toast(s("morphe_viz_toast_deleted", "Preset deleted"));
                            return;
                        }
                        if (entry.userKey == null) return;
                        Map<String, JSONObject> map = ThemeConfig.loadUserPresets();
                        map.remove(entry.userKey);
                        ThemeConfig.saveUserPresets(map);
                        host.toast(s("morphe_viz_toast_deleted", "Preset deleted"));
                    }
                });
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

    // ── Zero-overhead Live Theme Preview Card ───────────────────────────────

    private static final class ThemePreviewView extends View implements PreviewHandle {
        private final boolean dark;
        private final float d;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path heart = new Path();
        private final float[] bars = {0.35f, 0.6f, 0.85f, 0.45f, 0.95f, 0.7f, 0.5f, 0.8f, 0.4f, 0.65f, 0.9f, 0.55f, 0.35f, 0.6f, 0.45f, 0.75f, 0.5f, 0.3f};

        ThemePreviewView(Context ctx, boolean dark) {
            super(ctx);
            this.dark = dark;
            this.d = ctx.getResources().getDisplayMetrics().density;
        }

        @Override
        public void onConfigChanged() {
            invalidate();
        }

        @Override
        public void stop() {
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            ThemeConfig.Snapshot cfg = ThemeConfig.get();
            WidgetPaletteExtractor.PaletteColors pal = CoverPaletteTracker.getTargetPalette();
            if (pal == null) {
                pal = new WidgetPaletteExtractor.PaletteColors(0xFF7B2FF7, 0xFF00D2FF, 0xFF1A1432, 0xFF121212, 0xFFFFFFFF);
            }

            DynamicCoverThemeManager.PreviewPalette colors =
                    DynamicCoverThemeManager.computePreviewPalette(getContext(), pal, dark, cfg);

            float rad = 14f * d;
            rect.set(0f, 0f, w, h);

            paint.setShader(new LinearGradient(0f, 0f, 0f, h,
                    new int[]{colors.top, colors.mid, colors.bottom}, null, Shader.TileMode.CLAMP));
            paint.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(rect, rad, rad, paint);
            paint.setShader(null);

            float pad = 12f * d;
            rect.set(pad, pad, w - pad, h - pad);
            paint.setColor(colors.card);
            canvas.drawRoundRect(rect, 11f * d, 11f * d, paint);

            if (cfg.tintDividers) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, 0.8f * d));
                paint.setColor(colors.divider);
                canvas.drawRoundRect(rect, 11f * d, 11f * d, paint);
                paint.setStyle(Paint.Style.FILL);
            }

            float artSize = 52f * d;
            float ax = rect.left + 12f * d;
            float ay = rect.centerY() - artSize * 0.5f;
            RectF artR = new RectF(ax, ay, ax + artSize, ay + artSize);
            paint.setShader(new LinearGradient(ax, ay, ax + artSize, ay + artSize,
                    new int[]{pal.primaryAccent, pal.secondaryAccent}, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(artR, 8f * d, 8f * d, paint);
            paint.setShader(null);

            float tx = ax + artSize + 12f * d;
            int textInk = dark ? 0xFFFFFFFF : 0xFF141416;
            paint.setColor(textInk);
            canvas.drawRoundRect(tx, ay + 4f * d, Math.min(rect.right - 56f * d, tx + 118f * d), ay + 14f * d, 4f * d, 4f * d, paint);
            paint.setColor(colors.link);
            canvas.drawRoundRect(tx, ay + 20f * d, Math.min(rect.right - 90f * d, tx + 76f * d), ay + 27f * d, 3.5f * d, 3.5f * d, paint);

            float wy = ay + artSize - 3f * d;
            float barW = 3f * d;
            float gap = 3.5f * d;
            int playedCount = 10;
            for (int i = 0; i < bars.length; i++) {
                float bx = tx + i * (barW + gap);
                if (bx + barW > rect.right - 56f * d) break;
                float bh = Math.max(3f * d, bars[i] * 16f * d);
                paint.setColor(i < playedCount ? colors.accent : (dark ? 0x44FFFFFF : 0x33000000));
                canvas.drawRoundRect(bx, wy - bh, bx + barW, wy, 1.5f * d, 1.5f * d, paint);
            }

            float hx = rect.right - 28f * d;
            float hy = rect.centerY() - 10f * d;
            paint.setColor(colors.accent);
            heart.reset();
            float hs = 9f * d;
            heart.moveTo(hx, hy + hs * 0.72f);
            heart.cubicTo(hx - hs * 1.1f, hy + hs * 0.1f, hx - hs * 1.0f, hy - hs * 0.75f, hx - hs * 0.45f, hy - hs * 0.75f);
            heart.cubicTo(hx - hs * 0.15f, hy - hs * 0.75f, hx, hy - hs * 0.42f, hx, hy - hs * 0.42f);
            heart.cubicTo(hx, hy - hs * 0.42f, hx + hs * 0.15f, hy - hs * 0.75f, hx + hs * 0.45f, hy - hs * 0.75f);
            heart.cubicTo(hx + hs * 1.0f, hy - hs * 0.75f, hx + hs * 1.1f, hy + hs * 0.1f, hx, hy + hs * 0.72f);
            heart.close();
            canvas.drawPath(heart, paint);

            float chipY = rect.bottom - 10f * d;
            float chipR = 4f * d;
            float startX = rect.right - 40f * d;
            int[] chips = {colors.top, colors.card, colors.accent};
            for (int i = 0; i < chips.length; i++) {
                float cx = startX + i * 11f * d;
                paint.setColor(chips[i]);
                canvas.drawCircle(cx, chipY, chipR, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, 0.7f * d));
                paint.setColor(dark ? 0x44FFFFFF : 0x22000000);
                canvas.drawCircle(cx, chipY, chipR, paint);
                paint.setStyle(Paint.Style.FILL);
            }
        }
    }
}