package nl.johninnl.soundcloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Full-width Patch settings sheet with dynamic feature registry and live Visualizer editor/preview.
 */
@SuppressWarnings("unused")
final class MorpheSettingsDialog {

    private static final int ACCENT = 0xFFFF5500;
    private static final int PAGE_MAIN = 0;
    private static final int PAGE_VISUALIZER = 1;

    private final Activity activity;
    private final boolean dark;
    private final float density;
    private final int bgColor;
    private final int cardColor;
    private final int cardStroke;
    private final int ink;
    private final int subInk;
    private final int dividerColor;

    private final Dialog dialog;
    private final LinearLayout sheet;
    private final TextView titleView;
    private final TextView navBtn;
    private final FrameLayout bodyContainer;

    private int currentPage = PAGE_MAIN;

    // Visualizer editor state
    private ScrollView vizScroll;
    private LinearLayout vizList;
    private PreviewStageView previewView;
    private int previewMode; // 0=Live audio, 1=Line test, 2=Sine
    private float previewAngle = 45f;
    private float previewVolume = 0.6f;

    private final MorphePrefs.Listener prefListener = key -> {
        if (previewView != null && key != null && key.startsWith(VisualizerConfig.KEY_PREFIX)) {
            previewView.onConfigChanged();
        }
    };

    private MorpheSettingsDialog(Activity activity) {
        this.activity = activity;
        MorphePrefs.init(activity);
        this.dark = MorpheSettingsMenu.isDarkTheme(activity);
        this.density = activity.getResources().getDisplayMetrics().density;

        this.bgColor = dark ? 0xFF101012 : 0xFFF2F2F7;
        this.cardColor = dark ? 0xFF1C1C1F : Color.WHITE;
        this.cardStroke = dark ? 0x1AFFFFFF : 0x14000000;
        this.ink = dark ? Color.WHITE : 0xFF141416;
        this.subInk = dark ? 0xFF9E9EA8 : 0xFF63636B;
        this.dividerColor = dark ? 0x14FFFFFF : 0x12000000;

        this.dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        this.dialog.setCanceledOnTouchOutside(true);

        FrameLayout backdrop = new FrameLayout(activity);
        backdrop.setOnClickListener(v -> dialog.dismiss());

        this.sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(bgColor);
        float r = dp(24);
        sheetBg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        sheet.setBackground(sheetBg);
        sheet.setPadding(0, dp(8), 0, 0);

        // Handle pill
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(dark ? 0x44FFFFFF : 0x33000000);
        handleBg.setCornerRadius(dp(2));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(38), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(6);
        sheet.addView(handle, handleLp);

        // Header toolbar
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(4), dp(12), dp(10));

        this.navBtn = new TextView(activity);
        navBtn.setGravity(Gravity.CENTER);
        navBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        navBtn.setTextColor(ink);
        navBtn.setBackground(ripple());
        navBtn.setOnClickListener(v -> {
            if (currentPage == PAGE_MAIN) dialog.dismiss();
            else showPage(PAGE_MAIN);
        });
        header.addView(navBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        this.titleView = new TextView(activity);
        titleView.setTextColor(ink);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setPadding(dp(8), 0, dp(8), 0);
        header.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        sheet.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        this.bodyContainer = new FrameLayout(activity);
        sheet.addView(bodyContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        int sheetH = Math.round(screenH * 0.90f);
        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sheetH, Gravity.BOTTOM);
        backdrop.addView(sheet, sheetLp);

        dialog.setContentView(backdrop);
        Window w = dialog.getWindow();
        if (w != null) {
            w.getDecorView().setPadding(0, 0, 0, 0);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.55f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        dialog.setOnDismissListener(d -> {
            MorphePrefs.removeListener(prefListener);
            if (previewView != null) {
                previewView.stopLoop();
                previewView = null;
            }
        });

        MorphePrefs.addListener(prefListener);
        showPage(PAGE_MAIN);
    }

    static void show(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        new MorpheSettingsDialog(activity).dialog.show();
    }

    private void showPage(int page) {
        currentPage = page;
        if (previewView != null) {
            previewView.stopLoop();
            previewView = null;
        }
        bodyContainer.removeAllViews();

        if (page == PAGE_MAIN) {
            titleView.setText(s("morphe_settings_title", "Patch settings"));
            navBtn.setText("\u2715");
            buildMainPage();
        } else if (page == PAGE_VISUALIZER) {
            titleView.setText(s("morphe_viz_title", "Audio Visualizer"));
            navBtn.setText("\u2190");
            buildVisualizerPage();
        }
    }

    // ── Main Menu Page ──────────────────────────────────────────────────────

    private void buildMainPage() {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(4), dp(14), dp(28));

        LinearLayout patchesCard = makeCard();
        boolean anyPatch = false;

        if (MorpheSettingsRegistry.isVisualizerEnabled()) {
            anyPatch = true;
            VisualizerConfig.Snapshot cfg = VisualizerConfig.get();
            String status = cfg.enabled
                    ? s("morphe_common_on", "Enabled")
                    : s("morphe_common_off", "Disabled");
            addNavRow(
                    patchesCard,
                    s("morphe_viz_title", "Audio Visualizer"),
                    s("morphe_viz_subtitle", "Shapes, colors, bloom, beat pulse & DSP") + " \u00B7 " + status,
                    () -> showPage(PAGE_VISUALIZER),
                    false);
        }

        // Future configurable patches plug in here via MorpheSettingsRegistry:
        // if (MorpheSettingsRegistry.isLiquidGlassEnabled()) { ... }
        // if (MorpheSettingsRegistry.isLyricsEnabled()) { ... }
        // if (MorpheSettingsRegistry.isAdvancedAudioEnabled()) { ... }

        if (!anyPatch) {
            addInfoRow(patchesCard,
                    s("morphe_settings_empty", "No configurable patches enabled in this build."));
        }
        content.addView(patchesCard);

        // Footer card: About & License (GPLv3 §7(b))
        addSectionTitle(content, s("morphe_settings_section_info", "Info"));
        LinearLayout infoCard = makeCard();
        addNavRow(
                infoCard,
                s("morphe_settings_about_title", "About & License"),
                s("morphe_settings_about_sub", "Morphe patches \u00B7 GPLv3 license notice"),
                this::showAboutDialog,
                false);
        content.addView(infoCard);

        scroll.addView(content);
        bodyContainer.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showAboutDialog() {
        String msg = s("morphe_settings_about_body",
                "Morphe patches for SoundCloud.\n\n"
                        + "Distributed under the GNU General Public License v3.0 (GPLv3).\n"
                        + "Visualizer settings & AVP1 preset format are inspired by and compatible with "
                        + "the ExteraGram Audio Visualizer plugin.\n\n"
                        + "Preferences are stored locally on your device.");
        AlertDialog d = new AlertDialog.Builder(activity, alertTheme())
                .setTitle(s("morphe_settings_about_title", "About & License"))
                .setMessage(msg)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        showStyledDialog(d);
    }

    // ── Visualizer Settings Page (Sticky Preview + Dynamic Sections) ────────

    private void buildVisualizerPage() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        // Sticky Live Preview Card
        LinearLayout previewCard = makeCard();
        LinearLayout.LayoutParams pCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pCardLp.setMargins(dp(14), dp(2), dp(14), dp(8));

        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        chipRow.setPadding(dp(12), dp(10), dp(12), dp(4));

        TextView previewLabel = new TextView(activity);
        previewLabel.setText(s("morphe_viz_preview", "Preview"));
        previewLabel.setTextColor(subInk);
        previewLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        previewLabel.setTypeface(Typeface.DEFAULT_BOLD);
        chipRow.addView(previewLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String[] modes = {
                s("morphe_viz_preview_live", "Live"),
                s("morphe_viz_preview_line", "Line"),
                s("morphe_viz_preview_sine", "Sine")
        };
        LinearLayout lineControls = new LinearLayout(activity);
        lineControls.setOrientation(LinearLayout.VERTICAL);
        lineControls.setPadding(dp(12), 0, dp(12), dp(8));
        lineControls.setVisibility(previewMode == 1 ? View.VISIBLE : View.GONE);

        TextView[] chips = new TextView[modes.length];
        for (int i = 0; i < modes.length; i++) {
            final int idx = i;
            TextView chip = new TextView(activity);
            chip.setText(modes[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setPadding(dp(10), dp(4), dp(10), dp(4));
            chip.setOnClickListener(v -> {
                previewMode = idx;
                stylePreviewChips(chips);
                lineControls.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
                if (previewView != null) previewView.setMode(idx);
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(4);
            chipRow.addView(chip, clp);
            chips[i] = chip;
        }
        stylePreviewChips(chips);
        previewCard.addView(chipRow);

        previewView = new PreviewStageView(activity);
        previewCard.addView(previewView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Inline sliders for Line test mode
        addCompactSlider(lineControls, s("morphe_viz_preview_angle", "Angle"),
                -85f, 85f, 1f, previewAngle, "%.0f\u00B0", v -> {
                    previewAngle = v;
                    if (previewView != null) previewView.invalidate();
                });
        addCompactSlider(lineControls, s("morphe_viz_preview_volume", "Level"),
                0f, 100f, 1f, previewVolume * 100f, "%.0f%%", v -> {
                    previewVolume = v / 100f;
                    if (previewView != null) previewView.invalidate();
                });
        previewCard.addView(lineControls);

        root.addView(previewCard, pCardLp);

        vizScroll = new ScrollView(activity);
        vizList = new LinearLayout(activity);
        vizList.setOrientation(LinearLayout.VERTICAL);
        vizList.setPadding(dp(14), 0, dp(14), dp(32));
        vizScroll.addView(vizList);

        root.addView(vizScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        bodyContainer.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        rebuildVisualizerSections(false);
        previewView.startLoop();
    }

    private void stylePreviewChips(TextView[] chips) {
        for (int i = 0; i < chips.length; i++) {
            boolean sel = i == previewMode;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(sel ? ACCENT : (dark ? 0x1AFFFFFF : 0x14000000));
            chips[i].setBackground(bg);
            chips[i].setTextColor(sel ? Color.WHITE : subInk);
        }
    }

    private void rebuildVisualizerSections(boolean preserveScroll) {
        if (vizList == null || vizScroll == null) return;
        final int savedY = preserveScroll ? vizScroll.getScrollY() : 0;
        vizList.removeAllViews();

        VisualizerConfig.Snapshot cfg = VisualizerConfig.get();

        // ── General ──
        LinearLayout genCard = makeCard();
        addSwitchRow(genCard,
                s("morphe_viz_enable", "Enable visualizer"),
                s("morphe_viz_enable_sub", "Show realtime audio spectrum on the mini-player"),
                cfg.enabled,
                on -> {
                    MorphePrefs.putBoolean(VisualizerConfig.K_ENABLED, on);
                    if (previewView != null) previewView.onConfigChanged();
                },
                false);
        vizList.addView(genCard);

        // ── Presets ──
        addSectionTitle(vizList, s("morphe_viz_section_presets", "Presets"));
        LinearLayout presetCard = makeCard();
        addNavRow(presetCard,
                s("morphe_viz_presets_browse", "Presets"),
                s("morphe_viz_presets_browse_sub", "Built-in & saved looks (AVP1 compatible)"),
                this::showPresetsDialog, true);
        addNavRow(presetCard,
                s("morphe_viz_preset_save", "Save current look"),
                null,
                this::showSavePresetDialog, true);
        addNavRow(presetCard,
                s("morphe_viz_preset_import", "Import AVP1 code"),
                s("morphe_viz_preset_import_sub", "Works with ExteraGram preset codes"),
                this::showImportPresetDialog, true);
        addNavRow(presetCard,
                s("morphe_viz_reset_defaults", "Reset to defaults"),
                null,
                () -> {
                    VisualizerConfig.applyPresetJson(VisualizerConfig.buildPresetJson(VisualizerConfig.PRESET_SC_GLASS));
                    toast(s("morphe_viz_toast_reset", "Visualizer settings reset"));
                    rebuildVisualizerSections(true);
                }, false);
        vizList.addView(presetCard);

        // ── Appearance ──
        addSectionTitle(vizList, s("morphe_viz_section_appearance", "Appearance"));
        LinearLayout appCard = makeCard();

        String[] shapeNames = {
                s("morphe_viz_shape_square", "Square bars"),
                s("morphe_viz_shape_rounded", "Rounded bars"),
                s("morphe_viz_shape_lasers", "Lasers"),
                s("morphe_viz_shape_filled_wave", "Filled wave"),
                s("morphe_viz_shape_wave", "Wave"),
                s("morphe_viz_shape_radial", "Radial"),
                s("morphe_viz_shape_circles", "Floating circles"),
        };
        int uiShape = VisualizerConfig.engineShapeToUi(cfg.shapeMode);
        addSelectorRow(appCard,
                s("morphe_viz_shape", "Shape"),
                shapeNames, uiShape,
                picked -> {
                    MorphePrefs.putInt(VisualizerConfig.K_SHAPE_MODE, VisualizerConfig.uiShapeToEngine(picked));
                    rebuildVisualizerSections(true);
                }, true);

        if (cfg.shapeMode == VisualizerConfig.SHAPE_RADIAL) {
            addSwitchRow(appCard,
                    s("morphe_viz_radial_mirror", "Radial mirror"),
                    s("morphe_viz_radial_mirror_sub", "Symmetrical 360\u00B0 reflection"),
                    cfg.radialMirror,
                    on -> MorphePrefs.putBoolean(VisualizerConfig.K_RADIAL_MIRROR, on), true);
            String[] centers = {
                    s("morphe_viz_radial_center_play", "Play button"),
                    s("morphe_viz_radial_center_pill", "Capsule center"),
            };
            addSelectorRow(appCard,
                    s("morphe_viz_radial_center", "Radial center"),
                    centers, cfg.radialCenter,
                    picked -> MorphePrefs.putInt(VisualizerConfig.K_RADIAL_CENTER, picked), true);
        } else {
            String[] dirs = {
                    s("morphe_viz_dir_bottom_in", "Bottom inside"),
                    s("morphe_viz_dir_top_in", "Top inside"),
                    s("morphe_viz_dir_center", "Center"),
                    s("morphe_viz_dir_bottom_out", "Bottom outside"),
                    s("morphe_viz_dir_top_out", "Top outside"),
            };
            addSelectorRow(appCard,
                    s("morphe_viz_direction", "Position"),
                    dirs, cfg.renderDirection,
                    picked -> {
                        MorphePrefs.putInt(VisualizerConfig.K_RENDER_DIR, picked);
                        rebuildVisualizerSections(true);
                    }, true);
        }

        String[] colorNames = {
                s("morphe_viz_color_neon", "Neon (Cyan \u2192 Purple)"),
                s("morphe_viz_color_lava", "Lava (Red \u2192 Yellow)"),
                s("morphe_viz_color_sunset", "Sunset (Pink \u2192 Orange)"),
                s("morphe_viz_color_emerald", "Emerald (Green \u2192 Cyan)"),
                s("morphe_viz_color_white", "White"),
                s("morphe_viz_color_theme", "Theme accent"),
                s("morphe_viz_color_custom", "Custom HEX / gradient"),
                s("morphe_viz_color_cover", "Track cover colors"),
        };
        addSelectorRow(appCard,
                s("morphe_viz_color_scheme", "Color scheme"),
                colorNames, cfg.colorMode,
                picked -> {
                    MorphePrefs.putInt(VisualizerConfig.K_COLOR_MODE, picked);
                    rebuildVisualizerSections(true);
                }, true);

        if (cfg.colorMode == VisualizerConfig.COLOR_CUSTOM) {
            addNavRow(appCard,
                    s("morphe_viz_custom_hex", "Custom HEX colors"),
                    cfg.customHex,
                    () -> showTextDialog(
                            s("morphe_viz_custom_hex", "Custom HEX colors"),
                            s("morphe_viz_custom_hex_hint", "#FF007F or comma-separated colors"),
                            cfg.customHex,
                            val -> {
                                String cleaned = val.trim();
                                if (cleaned.isEmpty()) cleaned = VisualizerConfig.DEFAULT_CUSTOM_HEX;
                                MorphePrefs.putString(VisualizerConfig.K_CUSTOM_HEX, cleaned);
                                rebuildVisualizerSections(true);
                            }), true);
        }

        String[] orients = {
                s("morphe_viz_grad_horiz", "Horizontal"),
                s("morphe_viz_grad_vert", "Vertical"),
                s("morphe_viz_grad_level", "By volume level"),
        };
        addSelectorRow(appCard,
                s("morphe_viz_grad_orient", "Gradient direction"),
                orients, cfg.gradOrient,
                picked -> {
                    MorphePrefs.putInt(VisualizerConfig.K_GRAD_ORIENT, picked);
                    rebuildVisualizerSections(true);
                }, true);

        boolean canAnimate = cfg.gradOrient != VisualizerConfig.GRAD_BY_LEVEL;
        if (canAnimate) {
            addSwitchRow(appCard,
                    s("morphe_viz_grad_anim", "Animated gradient"),
                    null,
                    cfg.animatedGradient,
                    on -> {
                        MorphePrefs.putBoolean(VisualizerConfig.K_ANIM_GRAD, on);
                        rebuildVisualizerSections(true);
                    }, true);
            if (cfg.animatedGradient) {
                String[] animTypes = {
                        s("morphe_viz_grad_anim_shift", "Continuous shift"),
                        s("morphe_viz_grad_anim_pingpong", "Ping-pong"),
                        s("morphe_viz_grad_anim_rotate", "Rotation"),
                };
                addSelectorRow(appCard,
                        s("morphe_viz_grad_anim_type", "Animation type"),
                        animTypes, cfg.gradAnimType,
                        picked -> MorphePrefs.putInt(VisualizerConfig.K_GRAD_ANIM_TYPE, picked), true);
                addSliderRow(appCard,
                        s("morphe_viz_grad_speed", "Cycle duration"),
                        s("morphe_viz_grad_speed_sub", "Lower = faster"),
                        0.5f, 30f, 0.5f, 0.1f, 120f,
                        cfg.gradSpeed, "%.1f s",
                        v -> MorphePrefs.putFloat(VisualizerConfig.K_GRAD_SPEED, v), true);
            }
        }

        addSliderRow(appCard,
                s("morphe_viz_max_height", "Max height"),
                null,
                8f, 120f, 1f, 4f, 400f,
                cfg.maxHDp, "%.0f dp",
                v -> MorphePrefs.putFloat(VisualizerConfig.K_MAX_H_DP, v), false);
        vizList.addView(appCard);

        // ── Beat Pulse ──
        addSectionTitle(vizList, s("morphe_viz_section_beat", "Beat pulse"));
        LinearLayout beatCard = makeCard();
        addSwitchRow(beatCard,
                s("morphe_viz_beat_pulse", "Beat pulse"),
                s("morphe_viz_beat_pulse_sub", "Capsule flashes on rhythm hits"),
                cfg.beatPulse,
                on -> {
                    MorphePrefs.putBoolean(VisualizerConfig.K_BEAT_PULSE, on);
                    rebuildVisualizerSections(true);
                }, cfg.beatPulse);
        if (cfg.beatPulse) {
            String[] sources = {
                    s("morphe_viz_beat_bass", "Bass"),
                    s("morphe_viz_beat_kick", "Kick (35\u2013120 Hz)"),
                    s("morphe_viz_beat_snare", "Snare"),
                    s("morphe_viz_beat_hihat", "Hi-hat (7\u201316 kHz)"),
                    s("morphe_viz_beat_all", "Overall loudness"),
            };
            addSelectorRow(beatCard,
                    s("morphe_viz_beat_source", "Reacts to"),
                    sources, cfg.beatSource,
                    picked -> MorphePrefs.putInt(VisualizerConfig.K_BEAT_SOURCE, picked), true);
            addSliderRow(beatCard,
                    s("morphe_viz_beat_strength", "Pulse strength"),
                    null,
                    0f, 3.0f, 0.05f, 0f, 5.0f,
                    cfg.beatStrength, "%.2f",
                    v -> MorphePrefs.putFloat(VisualizerConfig.K_BEAT_STRENGTH, v), false);
        }
        vizList.addView(beatCard);

        // ── Peak Hold ──
        addSectionTitle(vizList, s("morphe_viz_section_peaks", "Peak hold"));
        LinearLayout peakCard = makeCard();
        addSwitchRow(peakCard,
                s("morphe_viz_peak_hold", "Show peaks"),
                s("morphe_viz_peak_hold_sub", "Floating markers or wave envelope"),
                cfg.peakHold,
                on -> {
                    MorphePrefs.putBoolean(VisualizerConfig.K_PEAK_HOLD, on);
                    rebuildVisualizerSections(true);
                }, cfg.peakHold);
        if (cfg.peakHold) {
            boolean isWave = cfg.shapeMode == VisualizerConfig.SHAPE_WAVE
                    || cfg.shapeMode == VisualizerConfig.SHAPE_FILLED_WAVE;
            if (isWave) {
                addSwitchRow(peakCard,
                        s("morphe_viz_peak_wave_line", "Wave peak contour"),
                        s("morphe_viz_peak_wave_line_sub", "Connected glowing line above the wave"),
                        cfg.peakWaveLine,
                        on -> MorphePrefs.putBoolean(VisualizerConfig.K_PEAK_WAVE_LINE, on), true);
            }
            addSliderRow(peakCard,
                    s("morphe_viz_peak_drop", "Peak fall speed"),
                    null,
                    0.002f, 0.080f, 0.001f, 0f, 0.5f,
                    cfg.peakDrop, "%.3f",
                    v -> MorphePrefs.putFloat(VisualizerConfig.K_PEAK_DROP, v), false);
        }
        vizList.addView(peakCard);

        // ── Glow (Bloom) ──
        addSectionTitle(vizList, s("morphe_viz_section_bloom", "Glow (Bloom)"));
        LinearLayout bloomCard = makeCard();
        addSwitchRow(bloomCard,
                s("morphe_viz_bloom", "Enable glow"),
                null,
                cfg.bloom,
                on -> {
                    MorphePrefs.putBoolean(VisualizerConfig.K_BLOOM, on);
                    rebuildVisualizerSections(true);
                }, cfg.bloom);
        if (cfg.bloom) {
            String[] bColors = {
                    s("morphe_viz_bloom_color_bars", "Bar / cover color"),
                    s("morphe_viz_bloom_color_white", "White"),
            };
            addSelectorRow(bloomCard,
                    s("morphe_viz_bloom_color", "Glow color"),
                    bColors, cfg.bloomWhite ? 1 : 0,
                    picked -> MorphePrefs.putBoolean(VisualizerConfig.K_BLOOM_WHITE, picked == 1), true);
            addSliderRow(bloomCard,
                    s("morphe_viz_bloom_radius", "Glow radius"),
                    null,
                    0f, 24f, 0.5f, 0f, 32f,
                    cfg.bloomRadius, "%.1f dp",
                    v -> MorphePrefs.putFloat(VisualizerConfig.K_BLOOM_RADIUS, v), true);
            addSliderRow(bloomCard,
                    s("morphe_viz_bloom_alpha", "Glow intensity"),
                    null,
                    0f, 255f, 1f, 0f, 255f,
                    cfg.bloomAlpha, "%.0f",
                    v -> MorphePrefs.putInt(VisualizerConfig.K_BLOOM_ALPHA, Math.round(v)), false);
        }
        vizList.addView(bloomCard);

        // ── Audio Processing (DSP) ──
        addSectionTitle(vizList, s("morphe_viz_section_dsp", "Audio processing"));
        LinearLayout dspCard = makeCard();
        addSliderRow(dspCard,
                s("morphe_viz_num_bars", "Bar count"),
                s("morphe_viz_num_bars_sub", "Spectrum detail"),
                8f, 128f, 1f, 4f, RealtimeAudioAnalyzer.MAX_BARS,
                cfg.numBars, "%.0f",
                v -> MorphePrefs.putInt(VisualizerConfig.K_NUM_BARS, Math.round(v)), true);
        addSliderRow(dspCard,
                s("morphe_viz_sensitivity", "Sensitivity"),
                null,
                0.2f, 3.0f, 0.05f, 0.05f, 5.0f,
                cfg.sensitivity, "%.2f",
                v -> MorphePrefs.putFloat(VisualizerConfig.K_SENSITIVITY, v), true);
        addSliderRow(dspCard,
                s("morphe_viz_preemphasis", "High-freq preemphasis"),
                s("morphe_viz_preemphasis_sub", "Boosts upper frequencies"),
                0f, 1.0f, 0.01f, 0f, 1.0f,
                cfg.preemphasis, "%.2f",
                v -> MorphePrefs.putFloat(VisualizerConfig.K_PREEMPHASIS, v), true);
        addSliderRow(dspCard,
                s("morphe_viz_tilt_max", "Frequency tilt"),
                s("morphe_viz_tilt_max_sub", "Lower = more bass emphasis"),
                0f, 24f, 0.5f, -12f, 36f,
                cfg.tiltMax, "%.1f dB",
                v -> MorphePrefs.putFloat(VisualizerConfig.K_TILT_MAX, v), true);
        addSliderRow(dspCard,
                s("morphe_viz_min_db", "Dynamic floor"),
                s("morphe_viz_min_db_sub", "dB threshold for bar baseline"),
                -60f, -10f, 1f, -70f, -6f,
                cfg.minDb, "%.0f dB",
                v -> MorphePrefs.putFloat(VisualizerConfig.K_MIN_DB, v), true);
        addSliderRow(dspCard,
                s("morphe_viz_attack_ms", "Attack smoothing"),
                s("morphe_viz_attack_ms_sub", "Rise responsiveness"),
                5f, 200f, 5f, 5f, 300f,
                cfg.attackMs, "%.0f ms",
                v -> MorphePrefs.putFloat(VisualizerConfig.K_ATTACK_MS, v), true);
        addSliderRow(dspCard,
                s("morphe_viz_release_ms", "Release smoothing"),
                s("morphe_viz_release_ms_sub", "Fall decay time"),
                15f, 400f, 5f, 10f, 600f,
                cfg.releaseMs, "%.0f ms",
                v -> MorphePrefs.putFloat(VisualizerConfig.K_RELEASE_MS, v), true);
        addSwitchRow(dspCard,
                s("morphe_viz_spatial_smooth", "Spatial smoothing"),
                s("morphe_viz_spatial_smooth_sub", "3-tap filter between adjacent points"),
                cfg.spatialSmooth,
                on -> MorphePrefs.putBoolean(VisualizerConfig.K_SPATIAL_SMOOTH, on), true);
        addSwitchRow(dspCard,
                s("morphe_viz_silence_gate", "Silence gate"),
                s("morphe_viz_silence_gate_sub", "Smooth fade out during silence"),
                cfg.silenceGate,
                on -> MorphePrefs.putBoolean(VisualizerConfig.K_SILENCE_GATE, on), true);
        String[] idles = {
                s("morphe_viz_idle_off", "Off"),
                s("morphe_viz_idle_sine", "Sine wave"),
                s("morphe_viz_idle_pingpong", "Ping-pong"),
                s("morphe_viz_idle_line", "Underscores"),
        };
        addSelectorRow(dspCard,
                s("morphe_viz_idle", "Idle animation"),
                idles, cfg.idleMode,
                picked -> MorphePrefs.putInt(VisualizerConfig.K_IDLE_MODE, picked), false);
        vizList.addView(dspCard);

        if (preserveScroll) {
            vizScroll.post(() -> vizScroll.scrollTo(0, savedY));
        }
    }

    // ── Preset Dialogs ──────────────────────────────────────────────────────

    private void showPresetsDialog() {
        Map<String, JSONObject> user = VisualizerConfig.loadUserPresets();
        List<String> keys = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (String id : VisualizerConfig.BUILTIN_IDS) {
            keys.add("builtin:" + id);
            labels.add("\u2605 " + VisualizerConfig.builtinDisplayName(activity, id));
        }
        for (String name : user.keySet()) {
            keys.add("user:" + name);
            labels.add(name);
        }

        AlertDialog d = new AlertDialog.Builder(activity, alertTheme())
                .setTitle(s("morphe_viz_presets_browse", "Presets"))
                .setItems(labels.toArray(new String[0]), (di, which) -> {
                    String key = keys.get(which);
                    if (key.startsWith("builtin:")) {
                        String id = key.substring(8);
                        showPresetActions(
                                VisualizerConfig.builtinDisplayName(activity, id),
                                VisualizerConfig.buildPresetJson(id),
                                null);
                    } else {
                        String name = key.substring(5);
                        showPresetActions(name, user.get(name), name);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        showStyledDialog(d);
    }

    private void showPresetActions(String displayName, JSONObject data, String userKey) {
        List<String> actions = new ArrayList<>();
        actions.add(s("morphe_viz_preset_apply", "Apply"));
        actions.add(s("morphe_viz_preset_copy", "Copy AVP1 code"));
        if (userKey != null) {
            actions.add(s("morphe_viz_preset_delete", "Delete"));
        }
        AlertDialog d = new AlertDialog.Builder(activity, alertTheme())
                .setTitle(displayName)
                .setItems(actions.toArray(new String[0]), (di, which) -> {
                    if (which == 0) {
                        VisualizerConfig.applyPresetJson(data);
                        toast(String.format(Locale.ROOT,
                                s("morphe_viz_toast_applied", "Applied preset: %1$s"), displayName));
                        rebuildVisualizerSections(true);
                    } else if (which == 1) {
                        try {
                            String code = VisualizerConfig.encodePresetCode(displayName, data);
                            copyToClipboard(code);
                            toast(s("morphe_viz_toast_copied", "Preset code copied"));
                        } catch (Exception e) {
                            toast(s("morphe_viz_toast_error", "Error") + ": " + e.getMessage());
                        }
                    } else if (which == 2 && userKey != null) {
                        Map<String, JSONObject> map = VisualizerConfig.loadUserPresets();
                        map.remove(userKey);
                        VisualizerConfig.saveUserPresets(map);
                        toast(s("morphe_viz_toast_deleted", "Preset deleted"));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        showStyledDialog(d);
    }

    private void showSavePresetDialog() {
        showTextDialog(
                s("morphe_viz_preset_save", "Save current look"),
                s("morphe_viz_preset_name_hint", "Preset name"),
                "",
                raw -> {
                    String name = raw.trim();
                    if (name.isEmpty()) return;
                    Map<String, JSONObject> map = VisualizerConfig.loadUserPresets();
                    map.put(name, VisualizerConfig.snapshotToPresetJson(VisualizerConfig.get()));
                    VisualizerConfig.saveUserPresets(map);
                    toast(s("morphe_viz_toast_saved", "Preset saved"));
                });
    }

    private void showImportPresetDialog() {
        String initial = "";
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence txt = clip.getItemAt(0).coerceToText(activity);
                if (txt != null && txt.toString().trim().startsWith(VisualizerConfig.PRESET_CODE_PREFIX)) {
                    initial = txt.toString().trim();
                }
            }
        } catch (Throwable ignored) {
        }
        showTextDialog(
                s("morphe_viz_preset_import", "Import AVP1 code"),
                "AVP1:...",
                initial,
                code -> {
                    try {
                        VisualizerConfig.DecodedPreset dec = VisualizerConfig.decodePresetCode(code);
                        Map<String, JSONObject> map = VisualizerConfig.loadUserPresets();
                        map.put(dec.name, dec.settings);
                        VisualizerConfig.saveUserPresets(map);
                        VisualizerConfig.applyPresetJson(dec.settings);
                        toast(String.format(Locale.ROOT,
                                s("morphe_viz_toast_applied", "Applied preset: %1$s"), dec.name));
                        rebuildVisualizerSections(true);
                    } catch (Exception e) {
                        toast(s("morphe_viz_toast_import_fail", "Invalid preset code"));
                    }
                });
    }

    // ── Reusable UI Builders ────────────────────────────────────────────────

    private interface BoolConsumer {
        void accept(boolean value);
    }

    private interface IntConsumer {
        void accept(int value);
    }

    private interface FloatConsumer {
        void accept(float value);
    }

    private interface StringConsumer {
        void accept(String value);
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cardColor);
        bg.setCornerRadius(dp(16));
        bg.setStroke(Math.max(1, dp(0.75f)), cardStroke);
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        card.setLayoutParams(lp);
        return card;
    }

    private void addSectionTitle(LinearLayout parent, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text.toUpperCase(Locale.ROOT));
        tv.setTextColor(ACCENT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLetterSpacing(0.04f);
        tv.setPadding(dp(12), dp(14), dp(12), dp(6));
        parent.addView(tv);
    }

    private void addDivider(LinearLayout card) {
        View v = new View(activity);
        v.setBackgroundColor(dividerColor);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.75f)));
        lp.leftMargin = dp(16);
        lp.rightMargin = dp(16);
        card.addView(v, lp);
    }

    private void addInfoRow(LinearLayout card, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(subInk);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.addView(tv);
    }

    private void addNavRow(LinearLayout card, String title, String sub, Runnable onClick, boolean dividerAfter) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(13), dp(14), dp(13));
        row.setBackground(ripple());
        row.setOnClickListener(v -> onClick.run());

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextColor(ink);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView st = new TextView(activity);
            st.setText(sub);
            st.setTextColor(subInk);
            st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            st.setMaxLines(2);
            st.setEllipsize(TextUtils.TruncateAt.END);
            st.setPadding(0, dp(2), 0, 0);
            texts.addView(st);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(activity);
        arrow.setText("\u203A");
        arrow.setTextColor(subInk);
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        arrow.setPadding(dp(8), 0, dp(2), 0);
        row.addView(arrow);

        card.addView(row);
        if (dividerAfter) addDivider(card);
    }

    private void addSwitchRow(LinearLayout card, String title, String sub, boolean checked,
                              BoolConsumer onChange, boolean dividerAfter) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(11), dp(14), dp(11));
        row.setBackground(ripple());

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextColor(ink);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView st = new TextView(activity);
            st.setText(sub);
            st.setTextColor(subInk);
            st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            st.setPadding(0, dp(2), 0, 0);
            texts.addView(st);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(activity);
        sw.setChecked(checked);
        sw.setThumbTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ACCENT, dark ? 0xFFB0B0BA : 0xFFCCCCCC}));
        sw.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{0x66FF5500, dark ? 0x33FFFFFF : 0x22000000}));
        sw.setOnCheckedChangeListener((b, on) -> onChange.accept(on));
        row.setOnClickListener(v -> sw.toggle());
        row.addView(sw);

        card.addView(row);
        if (dividerAfter) addDivider(card);
    }

    private void addSelectorRow(LinearLayout card, String title, String[] options, int selected,
                                IntConsumer onPick, boolean dividerAfter) {
        int safe = Math.max(0, Math.min(options.length - 1, selected));
        addNavRow(card, title, options[safe], () -> {
            AlertDialog d = new AlertDialog.Builder(activity, alertTheme())
                    .setTitle(title)
                    .setSingleChoiceItems(options, safe, (di, which) -> {
                        di.dismiss();
                        if (which != safe) onPick.accept(which);
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .create();
            showStyledDialog(d);
        }, dividerAfter);
    }

    private void addSliderRow(LinearLayout card, String title, String sub,
                              float min, float max, float step, float hardMin, float hardMax,
                              float current, String fmt, FloatConsumer onChange, boolean dividerAfter) {
        final float[] liveVal = {current};

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(11), dp(16), dp(8));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextColor(ink);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView st = new TextView(activity);
            st.setText(sub);
            st.setTextColor(subInk);
            st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            texts.addView(st);
        }
        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView valTv = new TextView(activity);
        valTv.setText(String.format(Locale.ROOT, fmt, current));
        valTv.setTextColor(ACCENT);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        valTv.setTypeface(Typeface.DEFAULT_BOLD);
        valTv.setPadding(dp(10), dp(4), dp(4), dp(4));
        top.addView(valTv);
        box.addView(top);

        int steps = Math.max(1, Math.round((max - min) / step));
        SeekBar bar = new SeekBar(activity);
        bar.setMax(steps);
        bar.setProgress(clampStep(current, min, step, steps));
        bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        bar.setThumbTintList(ColorStateList.valueOf(ACCENT));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(dark ? 0x33FFFFFF : 0x22000000));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                float val = Math.round((min + progress * step) / step) * step;
                val = Math.max(hardMin, Math.min(hardMax, val));
                liveVal[0] = val;
                valTv.setText(String.format(Locale.ROOT, fmt, val));
                onChange.accept(val);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(4);
        box.addView(bar, blp);

        // Tap readout value to type exact number (e.g. 400 dp max height)
        valTv.setOnClickListener(v -> showNumberDialog(title, hardMin, hardMax,
                String.valueOf(liveVal[0]), newVal -> {
                    liveVal[0] = newVal;
                    bar.setProgress(clampStep(newVal, min, step, steps));
                    valTv.setText(String.format(Locale.ROOT, fmt, newVal));
                    onChange.accept(newVal);
                }));

        card.addView(box);
        if (dividerAfter) addDivider(card);
    }

    private void addCompactSlider(LinearLayout parent, String label, float min, float max, float step,
                                  float current, String fmt, FloatConsumer onChange) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(2), 0, dp(2));

        TextView lbl = new TextView(activity);
        lbl.setText(label);
        lbl.setTextColor(subInk);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        row.addView(lbl, new LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView valTv = new TextView(activity);
        valTv.setText(String.format(Locale.ROOT, fmt, current));
        valTv.setTextColor(ink);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        valTv.setGravity(Gravity.END);

        int steps = Math.max(1, Math.round((max - min) / step));
        SeekBar bar = new SeekBar(activity);
        bar.setMax(steps);
        bar.setProgress(clampStep(current, min, step, steps));
        bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        bar.setThumbTintList(ColorStateList.valueOf(ACCENT));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                float val = min + p * step;
                valTv.setText(String.format(Locale.ROOT, fmt, val));
                onChange.accept(val);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
            }
        });
        row.addView(bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(valTv, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row);
    }

    private void showTextDialog(String title, String hint, String initial, StringConsumer onDone) {
        EditText edit = new EditText(activity);
        edit.setHint(hint);
        edit.setText(initial != null ? initial : "");
        edit.setSingleLine(true);
        edit.setTextColor(ink);
        edit.setHintTextColor(subInk);
        FrameLayout wrap = new FrameLayout(activity);
        wrap.setPadding(dp(20), dp(12), dp(20), dp(4));
        wrap.addView(edit);

        AlertDialog d = new AlertDialog.Builder(activity, alertTheme())
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton(android.R.string.ok, (di, w) -> onDone.accept(edit.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        showStyledDialog(d);
    }

    private void showNumberDialog(String title, float min, float max, String initial, FloatConsumer onDone) {
        EditText edit = new EditText(activity);
        edit.setText(initial);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        edit.setTextColor(ink);
        edit.selectAll();
        FrameLayout wrap = new FrameLayout(activity);
        wrap.setPadding(dp(20), dp(12), dp(20), dp(4));
        wrap.addView(edit);

        AlertDialog d = new AlertDialog.Builder(activity, alertTheme())
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton(android.R.string.ok, (di, w) -> {
                    try {
                        float val = Float.parseFloat(edit.getText().toString().trim().replace(',', '.'));
                        if (!Float.isNaN(val) && !Float.isInfinite(val)) {
                            onDone.accept(Math.max(min, Math.min(max, val)));
                        }
                    } catch (NumberFormatException ignored) {
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        showStyledDialog(d);
    }

    private int alertTheme() {
        return dark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    private void showStyledDialog(AlertDialog d) {
        d.setOnShowListener(di -> {
            int btnColor = dark ? 0xFFFFFFFF : 0xFF161616;
            for (int which : new int[]{
                    AlertDialog.BUTTON_POSITIVE,
                    AlertDialog.BUTTON_NEGATIVE,
                    AlertDialog.BUTTON_NEUTRAL}) {
                if (d.getButton(which) != null) {
                    d.getButton(which).setTextColor(btnColor);
                }
            }
        });
        d.show();
    }

    private RippleDrawable ripple() {
        return new RippleDrawable(
                ColorStateList.valueOf(dark ? 0x22FFFFFF : 0x1A000000),
                null,
                new ColorDrawable(Color.WHITE));
    }

    private void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Morphe Preset", text));
        }
    }

    private void toast(String msg) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
    }

    private String s(String key, String fallback) {
        return PatchStrings.get(activity, key, fallback);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private static int clampStep(float val, float min, float step, int maxSteps) {
        int p = Math.round((val - min) / step);
        return Math.max(0, Math.min(maxSteps, p));
    }

    // ── Live Preview Stage View (uses real MiniPlayerVisualizer) ────────────

    private final class PreviewStageView extends View {
        private final MiniPlayerVisualizer viz = new MiniPlayerVisualizer();
        private final RectF pillRect = new RectF();
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path triPath = new Path();
        private final float[] buf = new float[RealtimeAudioAnalyzer.MAX_BARS];
        private boolean running;
        private int lastPadTop;
        private int lastPadBottom;

        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!running || !isAttachedToWindow()) return;
                invalidate();
            }
        };

        PreviewStageView(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
        }

        void startLoop() {
            running = true;
            requestLayout();
            invalidate();
        }

        void stopLoop() {
            running = false;
            removeCallbacks(tick);
        }

        void setMode(int mode) {
            previewMode = mode;
            invalidate();
        }

        void onConfigChanged() {
            requestLayout();
            invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            stopLoop();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            VisualizerConfig.Snapshot cfg = VisualizerConfig.get();
            int pillH = dp(56);
            int small = dp(12);
            int cappedExtra = Math.min(dp(86), dp(cfg.maxHDp + Math.min(14f, cfg.bloomRadius) + 6f));
            if (cfg.shapeMode == VisualizerConfig.SHAPE_RADIAL) {
                int radialPad = Math.max(small, Math.min(dp(72), dp(cfg.maxHDp + 12f - 28f + 6f)));
                lastPadTop = radialPad;
                lastPadBottom = radialPad;
            } else if (cfg.renderDirection == VisualizerConfig.DIR_BOTTOM_OUT) {
                lastPadTop = small;
                lastPadBottom = cappedExtra;
            } else if (cfg.renderDirection == VisualizerConfig.DIR_TOP_OUT) {
                lastPadTop = cappedExtra;
                lastPadBottom = small;
            } else {
                lastPadTop = small;
                lastPadBottom = small;
            }
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = lastPadTop + pillH + lastPadBottom;
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            VisualizerConfig.Snapshot cfg = VisualizerConfig.get();
            float left = dp(14);
            float right = w - dp(14);
            float top = lastPadTop;
            float bottom = h - lastPadBottom;
            float radius = (bottom - top) * 0.5f;
            pillRect.set(left, top, right, bottom);

            // Mock mini-player pill surface
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.FILL);
            p.setColor(dark ? 0xFF28282E : 0xFFE5E5EC);
            canvas.drawRoundRect(pillRect, radius, radius, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(0.75f)));
            p.setColor(dark ? 0x22FFFFFF : 0x1A000000);
            canvas.drawRoundRect(pillRect, radius, radius, p);

            // Mock play button circle on left
            float playCx = left + dp(28);
            float playCy = (top + bottom) * 0.5f;
            float playR = dp(14);

            // Signal source
            float[] signal = null;
            if (previewMode == 1) {
                fillLineSignal(cfg.numBars);
                signal = buf;
            } else if (previewMode == 2) {
                fillSineSignal(cfg.numBars);
                signal = buf;
            }

            if (cfg.shapeMode == VisualizerConfig.SHAPE_RADIAL && cfg.radialCenter == 0) {
                viz.setOverrideCenter(playCx, playCy, playR + dp(2));
            } else {
                viz.clearOverrideCenter();
            }

            boolean forceAnim = previewMode == 2
                    || (previewMode == 1 && cfg.animatedGradient && cfg.gradOrient != VisualizerConfig.GRAD_BY_LEVEL);
            boolean drawAgain = viz.draw(canvas, this, pillRect, radius, density, signal, forceAnim, cfg.isOverflow());

            // Subtle mock mini-player foreground (play circle + title bars)
            p.reset();
            p.setAntiAlias(true);
            p.setColor(dark ? 0xCCFFFFFF : 0xCC161616);
            p.setStyle(Paint.Style.FILL);
            canvas.drawCircle(playCx, playCy, playR, p);
            p.setColor(dark ? 0xFF1A1A1D : Color.WHITE);
            triPath.reset();
            triPath.moveTo(playCx - dp(3.5f), playCy - dp(5.5f));
            triPath.lineTo(playCx + dp(5.5f), playCy);
            triPath.lineTo(playCx - dp(3.5f), playCy + dp(5.5f));
            triPath.close();
            canvas.drawPath(triPath, p);

            p.setColor(dark ? 0x55FFFFFF : 0x44000000);
            float barX = playCx + playR + dp(12);
            canvas.drawRoundRect(barX, playCy - dp(7), Math.min(right - dp(64), barX + dp(128)), playCy - dp(1.5f), dp(3), dp(3), p);
            p.setColor(dark ? 0x33FFFFFF : 0x26000000);
            canvas.drawRoundRect(barX, playCy + dp(2), Math.min(right - dp(96), barX + dp(84)), playCy + dp(6.5f), dp(2.5f), dp(2.5f), p);

            // Hint when live preview has no active audio
            if (previewMode == 0 && !RealtimeAudioAnalyzer.isPlaying()) {
                p.setColor(subInk);
                p.setTextSize(12f * activity.getResources().getDisplayMetrics().scaledDensity);
                p.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText(s("morphe_viz_preview_idle_hint", "Play a track"),
                        right - dp(16), playCy + dp(4), p);
            }

            if (running) {
                removeCallbacks(tick);
                if (drawAgain || previewMode == 2) {
                    postOnAnimation(tick);
                } else {
                    postDelayed(tick, 220L);
                }
            }
        }

        private void fillLineSignal(int n) {
            double clampedDeg = Math.max(-89.9, Math.min(89.9, previewAngle));
            double tan = Math.tan(Math.toRadians(clampedDeg));
            double vol = previewVolume * 2.0;
            for (int i = 0; i < n; i++) {
                double t = n > 1 ? (double) i / (n - 1) : 0.5;
                double v = ((t - 0.5) * tan + 0.5) * vol;
                buf[i] = (float) Math.max(0.0, Math.min(1.0, v));
            }
        }

        private void fillSineSignal(int n) {
            double nowSec = System.nanoTime() / 1e9;
            for (int i = 0; i < n; i++) {
                double v = 0.5 + 0.45 * Math.sin(3.0 * nowSec + ((double) i / Math.max(1, n)) * 2.0 * Math.PI);
                buf[i] = (float) Math.max(0.0, Math.min(1.0, v));
            }
        }
    }
}