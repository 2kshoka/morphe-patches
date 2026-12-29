package nl.johninnl.soundcloud;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import nl.johninnl.soundcloud.lyrics.LyricsCache;
import nl.johninnl.soundcloud.lyrics.LyricsConfig;

/**
 * Curated settings page for Synced Lyrics inside MorpheSettingsDialog:
 * theme/cover color accent, display & smooth animations, hideable toolbar buttons,
 * customizable source registry & hierarchy, per-script transliteration exclusions,
 * and cache storage readout + selective clearing.
 */
final class LyricsSettingsPage {

    private final MorpheSettingsDialog host;
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ScrollView scroll;
    private LinearLayout list;
    private TextView cacheStatsSubTv;

    private LyricsSettingsPage(MorpheSettingsDialog host) {
        this.host = host;
        this.ctx = host.activity;
    }

    static View build(MorpheSettingsDialog host) {
        LyricsSettingsPage page = new LyricsSettingsPage(host);
        return page.createRoot();
    }

    private View createRoot() {
        scroll = new ScrollView(ctx);
        list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(host.dp(14), host.dp(4), host.dp(14), host.dp(32) + host.bottomInsetPx);
        scroll.addView(list);

        rebuildSections(false, true);
        return scroll;
    }

    private void rebuildSections(boolean preserveScroll, boolean animateCards) {
        final int savedY = preserveScroll ? scroll.getScrollY() : 0;
        list.removeAllViews();
        host.clearBindings();

        LyricsConfig.Snapshot cfg = LyricsConfig.get();
        int idx = 0;

        // ── Display & Theme ──
        LinearLayout dispCard = host.makeCard();
        host.addSwitchRow(dispCard, LyricsConfig.K_COVER_COLORS,
                s("morphe_lyrics_set_cover_colors", "Track cover accent"),
                s("morphe_lyrics_set_cover_colors_sub", "Adapt highlight color from artwork instead of theme"),
                cfg.useCoverColors,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_COVER_COLORS, on), true);
        host.addSliderRow(dispCard, LyricsConfig.K_FONT_SIZE_SP,
                s("morphe_lyrics_set_font_size", "Font size"),
                null,
                16f, 28f, 0.5f, 15f, 30f,
                cfg.fontSizeSp, "%.1f sp",
                v -> MorphePrefs.putFloat(LyricsConfig.K_FONT_SIZE_SP, v), true);
        host.addSliderRow(dispCard, LyricsConfig.K_LINE_GAP_DP,
                s("morphe_lyrics_set_line_gap", "Line spacing"),
                null,
                8f, 30f, 1f, 6f, 34f,
                cfg.lineGapDp, "%.0f dp",
                v -> MorphePrefs.putFloat(LyricsConfig.K_LINE_GAP_DP, v), true);
        host.addSliderRow(dispCard, LyricsConfig.K_CONTAINER_HEIGHT_PCT,
                s("morphe_lyrics_set_container_h", "Container height"),
                null,
                50f, 100f, 5f, 45f, 100f,
                cfg.containerHeightPct, "%.0f%%",
                v -> MorphePrefs.putFloat(LyricsConfig.K_CONTAINER_HEIGHT_PCT, v), true);
        String[] aligns = {
                s("morphe_lyrics_align_left", "Left"),
                s("morphe_lyrics_align_center", "Center"),
        };
        host.addSelectorRow(dispCard, LyricsConfig.K_CENTER_ALIGN,
                s("morphe_lyrics_set_align", "Text alignment"),
                aligns, cfg.centerAlign ? 1 : 0,
                which -> MorphePrefs.putBoolean(LyricsConfig.K_CENTER_ALIGN, which == 1), true);
        host.addSliderRow(dispCard, LyricsConfig.K_BG_BLUR_RADIUS,
                s("morphe_lyrics_set_bg_blur", "Background blur"),
                null,
                0f, 60f, 2f, 0f, 70f,
                cfg.bgBlurRadiusDp, "%.0f dp",
                v -> MorphePrefs.putFloat(LyricsConfig.K_BG_BLUR_RADIUS, v), true);
        host.addSliderRow(dispCard, LyricsConfig.K_BG_DIM_ALPHA,
                s("morphe_lyrics_set_bg_dim", "Background dim"),
                null,
                20f, 85f, 5f, 15f, 90f,
                cfg.bgDimAlpha * 100f, "%.0f%%",
                v -> MorphePrefs.putFloat(LyricsConfig.K_BG_DIM_ALPHA, v / 100f), true);
        host.addSwitchRow(dispCard, LyricsConfig.K_SHOW_TIME_UNDER_WAVE,
                s("morphe_lyrics_set_time_under_wave", "Show time under waveform"),
                s("morphe_lyrics_set_time_under_wave_sub", "Display playback timer below the waveform while lyrics are open"),
                cfg.showTimeUnderWave,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_SHOW_TIME_UNDER_WAVE, on), false);
        list.addView(dispCard);
        if (animateCards) host.staggerAppear(dispCard, idx++);

        // ── Animations ──
        host.addSectionTitle(list, s("morphe_lyrics_sec_anim", "Animations"));
        LinearLayout animCard = host.makeCard();
        host.addSwitchRow(animCard, LyricsConfig.K_ANIM_SYLLABLE,
                s("morphe_lyrics_set_anim_syllable", "Syllable sweep"),
                s("morphe_lyrics_set_anim_syllable_sub", "Smooth word-by-word highlight fill when available"),
                cfg.animSyllable,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_ANIM_SYLLABLE, on), true);
        String[] lineAnims = {
                s("morphe_lyrics_line_anim_off", "Off"),
                s("morphe_lyrics_line_anim_sweep", "Soft sweep"),
                s("morphe_lyrics_line_anim_shimmer", "Shimmer"),
                s("morphe_lyrics_line_anim_wave", "Wave"),
                s("morphe_lyrics_line_anim_breathe", "Breathe"),
        };
        host.addSelectorRow(animCard, LyricsConfig.K_ACTIVE_LINE_ANIM,
                s("morphe_lyrics_set_line_anim", "Active line animation"),
                lineAnims, cfg.activeLineAnim,
                picked -> MorphePrefs.putString(LyricsConfig.K_ACTIVE_LINE_ANIM, String.valueOf(picked)), true);
        host.addSwitchRow(animCard, LyricsConfig.K_ANIM_DYNAMIC_SPACING,
                s("morphe_lyrics_set_anim_dynamic", "Dynamic line scale & spacing"),
                s("morphe_lyrics_set_anim_dynamic_sub", "Subtle focus expansion and breathing gaps around the active line"),
                cfg.animDynamicSpacing,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_ANIM_DYNAMIC_SPACING, on), true);
        host.addSwitchRow(animCard, LyricsConfig.K_ANIM_WORD_LIFT_GLOW,
                s("morphe_lyrics_set_anim_lift_glow", "Word lift & glow"),
                s("morphe_lyrics_set_anim_lift_glow_sub", "Gentle float and soft glow on sustained words"),
                cfg.animWordLiftGlow,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_ANIM_WORD_LIFT_GLOW, on), true);
        host.addSwitchRow(animCard, LyricsConfig.K_ANIM_WAITING_DOTS,
                s("morphe_lyrics_set_anim_dots", "Waiting dots"),
                s("morphe_lyrics_set_anim_dots_sub", "Animated indicator during intros and long pauses"),
                cfg.animWaitingDots,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_ANIM_WAITING_DOTS, on), true);
        host.addSwitchRow(animCard, LyricsConfig.K_ANIM_BLUR_INACTIVE,
                s("morphe_lyrics_set_anim_blur", "Depth blur"),
                s("morphe_lyrics_set_anim_blur_sub", "Softly blur distant lines (Android 12+)"),
                cfg.animBlurInactive,
                on -> {
                    MorphePrefs.putBoolean(LyricsConfig.K_ANIM_BLUR_INACTIVE, on);
                    rebuildSections(true, false);
                }, true);
        if (cfg.animBlurInactive) {
            host.addSliderRow(animCard, LyricsConfig.K_BLUR_STRENGTH_DP,
                    s("morphe_lyrics_set_blur_strength", "Blur intensity"),
                    null,
                    0.5f, 6.0f, 0.2f, 0f, 6.0f,
                    cfg.blurStrengthDp, "%.1f dp",
                    v -> MorphePrefs.putFloat(LyricsConfig.K_BLUR_STRENGTH_DP, v), true);
        }
        host.addSwitchRow(animCard, LyricsConfig.K_ANIM_CASCADE_SCROLL,
                s("morphe_lyrics_set_anim_cascade", "Cascade scroll"),
                s("morphe_lyrics_set_anim_cascade_sub", "Neighboring lines follow with fluid wave delay"),
                cfg.animCascadeScroll,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_ANIM_CASCADE_SCROLL, on), true);
        host.addSwitchRow(animCard, LyricsConfig.K_SHOW_DUETS_BG,
                s("morphe_lyrics_set_duets_bg", "Duets & background vocals"),
                s("morphe_lyrics_set_duets_bg_sub", "Align second vocals opposite and show backing lines"),
                cfg.showDuetsBg,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_SHOW_DUETS_BG, on), true);
        host.addSwitchRow(animCard, LyricsConfig.K_SHOW_CREDITS,
                s("morphe_lyrics_set_credits", "Show credits"),
                s("morphe_lyrics_set_credits_sub", "Brief uploader and songwriter note at the bottom"),
                cfg.showCredits,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_SHOW_CREDITS, on), false);
        list.addView(animCard);
        if (animateCards) host.staggerAppear(animCard, idx++);

        // ── Toolbar Buttons ──
        host.addSectionTitle(list, s("morphe_lyrics_sec_buttons", "Toolbar buttons"));
        LinearLayout btnCard = host.makeCard();
        host.addSwitchRow(btnCard, LyricsConfig.K_BTN_OFFSET,
                s("morphe_lyrics_set_btn_offset", "Sync offset (\u2212 0.0s +)"),
                null,
                cfg.btnOffset,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_BTN_OFFSET, on), true);
        host.addSwitchRow(btnCard, LyricsConfig.K_BTN_ROMANIZE,
                s("morphe_lyrics_set_btn_romanize", "Transliteration (Aa)"),
                null,
                cfg.btnRomanize,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_BTN_ROMANIZE, on), true);
        host.addSwitchRow(btnCard, LyricsConfig.K_BTN_SCROLL_SEEK,
                s("morphe_lyrics_set_btn_scroll_seek", "Scroll-to-seek"),
                null,
                cfg.btnScrollSeek,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_BTN_SCROLL_SEEK, on), true);
        host.addSwitchRow(btnCard, LyricsConfig.K_BTN_EDIT,
                s("morphe_lyrics_set_btn_edit", "Edit lyrics"),
                null,
                cfg.btnEdit,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_BTN_EDIT, on), false);
        list.addView(btnCard);
        if (animateCards) host.staggerAppear(btnCard, idx++);

        // ── Sources & Priority ──
        host.addSectionTitle(list, s("morphe_lyrics_sec_sources", "Lyrics sources"));
        LinearLayout srcCard = host.makeCard();
        host.addSwitchRow(srcCard, LyricsConfig.K_PREFER_BETTER_SYNC,
                s("morphe_lyrics_set_prefer_sync", "Prefer higher sync precision"),
                s("morphe_lyrics_set_prefer_sync_sub", "Keep checking lower sources to find line or syllable timing"),
                cfg.preferBetterSync,
                on -> MorphePrefs.putBoolean(LyricsConfig.K_PREFER_BETTER_SYNC, on), true);

        List<LyricsConfig.SourceEntry> sources = LyricsConfig.loadSources();
        for (int i = 0; i < sources.size(); i++) {
            addSourceRow(srcCard, sources, i);
            addThinDivider(srcCard);
        }

        host.addNavRow(srcCard,
                s("morphe_lyrics_src_add", "Add custom source"),
                s("morphe_lyrics_src_add_sub", "LRCLIB mirror, JSON API or raw LRC URL"),
                () -> showSourceEditorDialog(null, -1), true);
        host.addNavRow(srcCard,
                s("morphe_lyrics_src_reset", "Reset sources to default"),
                null,
                () -> {
                    LyricsConfig.resetSources();
                    host.toast(s("morphe_lyrics_toast_sources_reset", "Sources reset"));
                    rebuildSections(true, false);
                }, false);
        list.addView(srcCard);
        if (animateCards) host.staggerAppear(srcCard, idx++);

        // ── Transliteration ──
        host.addSectionTitle(list, s("morphe_lyrics_sec_ro", "Transliteration"));
        LinearLayout roCard = host.makeCard();
        host.addSwitchRow(roCard, LyricsConfig.K_RO_AUTO,
                s("morphe_lyrics_set_ro_auto", "Auto-transliterate lyrics"),
                s("morphe_lyrics_set_ro_auto_sub", "Automatically convert non-Latin scripts on open"),
                cfg.roAuto,
                on -> {
                    MorphePrefs.putBoolean(LyricsConfig.K_RO_AUTO, on);
                    rebuildSections(true, false);
                }, cfg.roAuto);
        if (cfg.roAuto) {
            host.addSwitchRow(roCard, LyricsConfig.K_RO_SKIP_JA,
                    s("morphe_lyrics_ro_skip_ja", "Skip Japanese"),
                    null, cfg.roSkipJa,
                    on -> MorphePrefs.putBoolean(LyricsConfig.K_RO_SKIP_JA, on), true);
            host.addSwitchRow(roCard, LyricsConfig.K_RO_SKIP_KO,
                    s("morphe_lyrics_ro_skip_ko", "Skip Korean"),
                    null, cfg.roSkipKo,
                    on -> MorphePrefs.putBoolean(LyricsConfig.K_RO_SKIP_KO, on), true);
            host.addSwitchRow(roCard, LyricsConfig.K_RO_SKIP_ZH,
                    s("morphe_lyrics_ro_skip_zh", "Skip Chinese"),
                    null, cfg.roSkipZh,
                    on -> MorphePrefs.putBoolean(LyricsConfig.K_RO_SKIP_ZH, on), true);
            host.addSwitchRow(roCard, LyricsConfig.K_RO_SKIP_CYR,
                    s("morphe_lyrics_ro_skip_cyr", "Skip Cyrillic"),
                    null, cfg.roSkipCyr,
                    on -> MorphePrefs.putBoolean(LyricsConfig.K_RO_SKIP_CYR, on), true);
            host.addSwitchRow(roCard, LyricsConfig.K_RO_SKIP_OTHER,
                    s("morphe_lyrics_ro_skip_other", "Skip other non-Latin"),
                    null, cfg.roSkipOther,
                    on -> MorphePrefs.putBoolean(LyricsConfig.K_RO_SKIP_OTHER, on), false);
        }
        list.addView(roCard);
        if (animateCards) host.staggerAppear(roCard, idx++);

        // ── Cache & Storage ──
        host.addSectionTitle(list, s("morphe_lyrics_sec_cache", "Cache & storage"));
        LinearLayout cacheCard = host.makeCard();
        cacheStatsSubTv = addInfoStatRow(cacheCard,
                s("morphe_lyrics_cache_size", "Cache size"),
                s("morphe_lyrics_cache_calculating", "Calculating\u2026"));
        addThinDivider(cacheCard);
        host.addNavRow(cacheCard,
                s("morphe_lyrics_cache_clear_unmod", "Clear unmodified cache"),
                s("morphe_lyrics_cache_clear_unmod_sub", "Keep manually edited and custom lyrics"),
                this::confirmClearUnmodified, true);
        host.addNavRow(cacheCard,
                s("morphe_lyrics_cache_clear_all", "Clear all lyrics cache"),
                s("morphe_lyrics_cache_clear_all_sub", "Delete every cached and edited lyric"),
                this::confirmClearAll, false);
        list.addView(cacheCard);
        if (animateCards) host.staggerAppear(cacheCard, idx);

        // ── Reset Settings (keeps cache) ──
        LinearLayout resetCard = host.makeCard();
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = host.dp(10);
        rLp.bottomMargin = host.dp(4);
        resetCard.setLayoutParams(rLp);
        host.addNavRow(resetCard,
                s("morphe_lyrics_reset_defaults", "Reset settings to defaults"),
                s("morphe_lyrics_reset_defaults_sub", "Removes custom API sources. Cached lyrics are kept."),
                this::confirmResetSettings, false);
        list.addView(resetCard);
        if (animateCards) host.staggerAppear(resetCard, idx + 1);

        refreshCacheStatsAsync();

        if (preserveScroll) {
            scroll.post(() -> scroll.scrollTo(0, savedY));
        }
    }

    private void confirmResetSettings() {
        TextView msg = new TextView(ctx);
        msg.setText(s("morphe_lyrics_reset_confirm",
                "Reset all lyrics settings and remove custom API sources? Your cached and edited lyrics will not be deleted."));
        msg.setTextColor(host.subInk);
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(host.dp(20), host.dp(16), host.dp(20), host.dp(16));

        host.createCenteredDialog(
                s("morphe_lyrics_reset_defaults", "Reset settings to defaults"),
                msg,
                () -> {
                    LyricsConfig.resetToDefaults();
                    host.toast(s("morphe_lyrics_toast_reset", "Lyrics settings reset"));
                    rebuildSections(false, true);
                },
                s("morphe_viz_preset_apply", "Apply")).show();
    }

    // ── Source Row & Editor ─────────────────────────────────────────────────

    private void addSourceRow(LinearLayout card, List<LyricsConfig.SourceEntry> sources, int pos) {
        final LyricsConfig.SourceEntry entry = sources.get(pos);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(host.dp(14), host.dp(10), host.dp(10), host.dp(10));
        row.setBackground(host.ripple());
        row.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            showSourceEditorDialog(entry, pos);
        });

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText((pos + 1) + ". " + entry.name);
        titleTv.setTextColor(entry.enabled ? host.ink : host.subInk);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(titleTv);

        TextView subTv = new TextView(ctx);
        subTv.setText(sourceTypeLabel(entry));
        subTv.setTextColor(host.subInk);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(subTv);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView upBtn = makeArrowBtn("\u2191", pos > 0);
        upBtn.setOnClickListener(v -> {
            if (pos <= 0) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            List<LyricsConfig.SourceEntry> next = new ArrayList<>(LyricsConfig.loadSources());
            if (pos < next.size()) {
                LyricsConfig.SourceEntry cur = next.remove(pos);
                next.add(pos - 1, cur);
                LyricsConfig.saveSources(next);
                rebuildSections(true, false);
            }
        });
        row.addView(upBtn, new LinearLayout.LayoutParams(host.dp(30), host.dp(32)));

        TextView dnBtn = makeArrowBtn("\u2193", pos < sources.size() - 1);
        dnBtn.setOnClickListener(v -> {
            if (pos >= sources.size() - 1) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            List<LyricsConfig.SourceEntry> next = new ArrayList<>(LyricsConfig.loadSources());
            if (pos < next.size() - 1) {
                LyricsConfig.SourceEntry cur = next.remove(pos);
                next.add(pos + 1, cur);
                LyricsConfig.saveSources(next);
                rebuildSections(true, false);
            }
        });
        row.addView(dnBtn, new LinearLayout.LayoutParams(host.dp(30), host.dp(32)));

        Switch sw = new Switch(ctx);
        sw.setChecked(entry.enabled);
        sw.setThumbTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{host.accent, host.dark ? 0xFFB0B0BA : 0xFFCCCCCC}));
        sw.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{WidgetPaletteExtractor.withAlpha(host.accent, 0x66), host.dark ? 0x33FFFFFF : 0x22000000}));
        sw.setOnCheckedChangeListener((b, on) -> {
            b.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            List<LyricsConfig.SourceEntry> next = new ArrayList<>(LyricsConfig.loadSources());
            if (pos < next.size()) {
                next.set(pos, next.get(pos).withEnabled(on));
                LyricsConfig.saveSources(next);
                titleTv.setTextColor(on ? host.ink : host.subInk);
            }
        });
        row.addView(sw);

        card.addView(row);
    }

    private TextView makeArrowBtn(String symbol, boolean enabled) {
        TextView tv = new TextView(ctx);
        tv.setText(symbol);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(enabled ? host.ink : WidgetPaletteExtractor.withAlpha(host.subInk, 0x44));
        tv.setBackground(host.ripple());
        tv.setEnabled(enabled);
        return tv;
    }

    private String sourceTypeLabel(LyricsConfig.SourceEntry e) {
        if (e.builtin) return s("morphe_lyrics_src_builtin", "Built-in");
        switch (e.type) {
            case LyricsConfig.TYPE_LRCLIB_COMPAT:
                return s("morphe_lyrics_src_type_lrclib", "LRCLIB mirror");
            case LyricsConfig.TYPE_RAW_LRC:
                return s("morphe_lyrics_src_type_raw", "Raw LRC / Text");
            default:
                return s("morphe_lyrics_src_type_json", "JSON API");
        }
    }

    private void showSourceEditorDialog(LyricsConfig.SourceEntry existing, int editIndex) {
        boolean isNew = existing == null;
        boolean isBuiltin = existing != null && existing.builtin;

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(host.dp(18), host.dp(12), host.dp(18), host.dp(10));

        final String[] typeCodes = {
                LyricsConfig.TYPE_LRCLIB_COMPAT,
                LyricsConfig.TYPE_JSON_TEMPLATE,
                LyricsConfig.TYPE_RAW_LRC,
        };
        final String[] typeLabels = {
                s("morphe_lyrics_src_type_lrclib", "LRCLIB mirror"),
                s("morphe_lyrics_src_type_json", "JSON API"),
                s("morphe_lyrics_src_type_raw", "Raw LRC / Text"),
        };
        final int[] pickedType = {0};
        if (existing != null && !isBuiltin) {
            for (int i = 0; i < typeCodes.length; i++) {
                if (typeCodes[i].equals(existing.type)) pickedType[0] = i;
            }
        }

        final EditText nameEd = addLabeledInput(body,
                s("morphe_lyrics_src_name", "Name"),
                "My Lyrics Source",
                existing != null ? existing.name : "",
                false);
        if (isBuiltin) nameEd.setEnabled(false);

        final TextView typeBtn;
        if (!isBuiltin) {
            TextView lbl = makeSmallLabel(s("morphe_lyrics_src_type", "Format"));
            body.addView(lbl);
            typeBtn = new TextView(ctx);
            typeBtn.setText(typeLabels[pickedType[0]]);
            typeBtn.setTextColor(host.ink);
            typeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            typeBtn.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
            GradientDrawable tbBg = new GradientDrawable();
            tbBg.setColor(host.dark ? 0x16FFFFFF : 0x0E000000);
            tbBg.setCornerRadius(host.dp(10));
            tbBg.setStroke(Math.max(1, host.dp(0.75f)), host.cardStroke);
            typeBtn.setBackground(tbBg);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.bottomMargin = host.dp(10);
            body.addView(typeBtn, tlp);
        } else {
            typeBtn = null;
        }

        final EditText urlEd = addLabeledInput(body,
                s("morphe_lyrics_src_url", "Base URL or URL template"),
                "https://example.com/lyrics?a={artist}&t={title}",
                existing != null ? existing.url : "",
                true);

        final EditText authEd = addLabeledInput(body,
                s("morphe_lyrics_src_auth", "API key / Auth header (optional)"),
                "Bearer ... or Header: value",
                existing != null ? existing.authHeader : "",
                true);

        final EditText syncedFieldEd = (!isBuiltin)
                ? addLabeledInput(body,
                        s("morphe_lyrics_src_synced_path", "JSON synced field (optional)"),
                        "syncedLyrics or data.lrc",
                        existing != null ? existing.syncedField : "",
                        false)
                : null;
        final EditText plainFieldEd = (!isBuiltin)
                ? addLabeledInput(body,
                        s("morphe_lyrics_src_plain_path", "JSON plain field (optional)"),
                        "plainLyrics or data.lyrics",
                        existing != null ? existing.plainField : "",
                        false)
                : null;

        final Runnable updateFieldVis = () -> {
            if (isBuiltin || syncedFieldEd == null || plainFieldEd == null) return;
            boolean isJson = LyricsConfig.TYPE_JSON_TEMPLATE.equals(typeCodes[pickedType[0]]);
            int vis = isJson ? View.VISIBLE : View.GONE;
            ((View) syncedFieldEd.getParent()).setVisibility(vis);
            ((View) plainFieldEd.getParent()).setVisibility(vis);
            if (typeBtn != null) typeBtn.setText(typeLabels[pickedType[0]]);
        };
        if (typeBtn != null) {
            typeBtn.setOnClickListener(v -> host.showSingleChoiceDialog(
                    s("morphe_lyrics_src_type", "Format"),
                    typeLabels, pickedType[0],
                    which -> {
                        pickedType[0] = which;
                        updateFieldVis.run();
                    }));
        }
        updateFieldVis.run();

        final Dialog[] dlgHolder = new Dialog[1];
        if (!isNew && editIndex >= 0) {
            TextView delTv = new TextView(ctx);
            delTv.setText(s("morphe_viz_preset_delete", "Delete"));
            delTv.setTextColor(0xFFFF4D4F);
            delTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            delTv.setTypeface(Typeface.DEFAULT_BOLD);
            delTv.setGravity(Gravity.CENTER);
            delTv.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(4));
            delTv.setBackground(host.ripple());
            delTv.setOnClickListener(v -> {
                List<LyricsConfig.SourceEntry> listNow = new ArrayList<>(LyricsConfig.loadSources());
                if (editIndex < listNow.size()) {
                    listNow.remove(editIndex);
                    LyricsConfig.saveSources(listNow);
                }
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                rebuildSections(true, false);
            });
            body.addView(delTv);
        }

        ScrollView sv = new ScrollView(ctx);
        sv.addView(body);
        int maxH = Math.round(ctx.getResources().getDisplayMetrics().heightPixels * 0.62f);
        FrameLayout wrap = new FrameLayout(ctx) {
            @Override
            protected void onMeasure(int ws, int hs) {
                super.onMeasure(ws, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
            }
        };
        wrap.addView(sv);

        String title = isNew
                ? s("morphe_lyrics_src_add", "Add custom source")
                : existing.name;

        dlgHolder[0] = host.createCenteredDialog(title, wrap, () -> {
            String nm = isBuiltin ? existing.name : nameEd.getText().toString().trim();
            String url = urlEd.getText().toString().trim();
            String auth = authEd.getText().toString().trim();
            if (nm.isEmpty() || (!isBuiltin && url.isEmpty())) {
                host.toast(s("morphe_lyrics_src_invalid", "Name and URL are required"));
                return;
            }
            List<LyricsConfig.SourceEntry> next = new ArrayList<>(LyricsConfig.loadSources());
            if (isNew) {
                LyricsConfig.SourceEntry created = new LyricsConfig.SourceEntry(
                        "custom_" + UUID.randomUUID().toString().substring(0, 8),
                        nm,
                        typeCodes[pickedType[0]],
                        true,
                        false,
                        url,
                        auth,
                        syncedFieldEd != null ? syncedFieldEd.getText().toString().trim() : "",
                        plainFieldEd != null ? plainFieldEd.getText().toString().trim() : "");
                next.add(created);
            } else if (editIndex >= 0 && editIndex < next.size()) {
                LyricsConfig.SourceEntry updated = new LyricsConfig.SourceEntry(
                        existing.id,
                        nm,
                        isBuiltin ? existing.type : typeCodes[pickedType[0]],
                        existing.enabled,
                        isBuiltin,
                        url,
                        auth,
                        syncedFieldEd != null ? syncedFieldEd.getText().toString().trim() : existing.syncedField,
                        plainFieldEd != null ? plainFieldEd.getText().toString().trim() : existing.plainField);
                next.set(editIndex, updated);
            }
            LyricsConfig.saveSources(next);
            rebuildSections(true, false);
        }, s("morphe_lyrics_btn_save", "Save"));
        dlgHolder[0].show();
    }

    private EditText addLabeledInput(LinearLayout parent, String label, String hint, String value, boolean uriMode) {
        LinearLayout group = new LinearLayout(ctx);
        group.setOrientation(LinearLayout.VERTICAL);

        group.addView(makeSmallLabel(label));

        EditText ed = new EditText(ctx);
        ed.setHint(hint);
        ed.setText(value != null ? value : "");
        ed.setSingleLine(true);
        ed.setTextColor(host.ink);
        ed.setHintTextColor(host.subInk);
        ed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        if (uriMode) {
            ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        }
        ed.setBackground(null);
        ed.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));

        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(host.dark ? 0x16FFFFFF : 0x0E000000);
        boxBg.setCornerRadius(host.dp(10));
        boxBg.setStroke(Math.max(1, host.dp(0.75f)), host.cardStroke);
        FrameLayout box = new FrameLayout(ctx);
        box.setBackground(boxBg);
        box.addView(ed);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = host.dp(10);
        group.addView(box, blp);

        parent.addView(group);
        return ed;
    }

    private TextView makeSmallLabel(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(host.subInk);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(host.dp(2), host.dp(2), 0, host.dp(4));
        return tv;
    }

    // ── Cache Stats & Clearing ──────────────────────────────────────────────

    private TextView addInfoStatRow(LinearLayout card, String title, String initialSub) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(host.dp(16), host.dp(13), host.dp(16), host.dp(13));

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextColor(host.ink);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        row.addView(t);

        TextView st = new TextView(ctx);
        st.setText(initialSub);
        st.setTextColor(host.accent);
        st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        st.setTypeface(Typeface.DEFAULT_BOLD);
        st.setPadding(0, host.dp(3), 0, 0);
        row.addView(st);

        card.addView(row);
        return st;
    }

    private void addThinDivider(LinearLayout card) {
        View v = new View(ctx);
        v.setBackgroundColor(host.dividerColor);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, host.dp(0.75f)));
        lp.leftMargin = host.dp(16);
        lp.rightMargin = host.dp(16);
        card.addView(v, lp);
    }

    private void refreshCacheStatsAsync() {
        final TextView target = cacheStatsSubTv;
        if (target == null) return;
        new Thread(() -> {
            LyricsCache.CacheStats stats = LyricsCache.computeStats(ctx);
            main.post(() -> {
                if (cacheStatsSubTv != target) return;
                if (host.activity.isFinishing() || host.activity.isDestroyed()) return;
                String size = formatBytes(stats.totalBytes);
                String summary = PatchStrings.fmt(
                        ctx,
                        "morphe_lyrics_cache_stats_fmt",
                        "%1$s \u00B7 %2$d tracks (%3$d edited)",
                        size, stats.trackCount, stats.modifiedCount);
                target.setText(summary);
            });
        }, "morphe-lyrics-stats").start();
    }

    private void confirmClearUnmodified() {
        TextView msg = new TextView(ctx);
        msg.setText(s("morphe_lyrics_cache_confirm_unmod",
                "Remove downloaded lyrics and not-found markers? Your edited and custom lyrics will be kept."));
        msg.setTextColor(host.subInk);
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(host.dp(20), host.dp(16), host.dp(20), host.dp(16));

        host.createCenteredDialog(
                s("morphe_lyrics_cache_clear_unmod", "Clear unmodified cache"),
                msg,
                () -> {
                    int n = LyricsCache.clearUnmodified(ctx);
                    host.toast(PatchStrings.fmt(
                            ctx, "morphe_lyrics_toast_cleared_n", "Cleared %1$d entries", n));
                    refreshCacheStatsAsync();
                },
                s("morphe_viz_preset_delete", "Delete")).show();
    }

    private void confirmClearAll() {
        TextView msg = new TextView(ctx);
        msg.setText(s("morphe_lyrics_cache_confirm_all",
                "Delete ALL cached lyrics, including your edited and custom ones?"));
        msg.setTextColor(host.subInk);
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(host.dp(20), host.dp(16), host.dp(20), host.dp(16));

        host.createCenteredDialog(
                s("morphe_lyrics_cache_clear_all", "Clear all lyrics cache"),
                msg,
                () -> {
                    LyricsCache.clearAll(ctx);
                    host.toast(s("morphe_lyrics_toast_cleared_all", "Lyrics cache cleared"));
                    refreshCacheStatsAsync();
                },
                s("morphe_viz_preset_delete", "Delete")).show();
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private String s(String key, String fallback) {
        return host.s(key, fallback);
    }
}