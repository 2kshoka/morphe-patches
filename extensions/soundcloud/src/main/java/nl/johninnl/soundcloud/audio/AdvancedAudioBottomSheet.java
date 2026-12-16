package nl.johninnl.soundcloud.audio;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 3-tab Bottom Sheet UI for Advanced Audio Settings:
 *   Top bar: X (close keeping changes) | Save for Track | A/B | Checkmark (apply global)
 *   Tabs: Equalizer | Speed & Pitch | Settings
 */
final class AdvancedAudioBottomSheet {

    private static final int ACCENT = 0xFFFF5500;
    private static WeakReference<Dialog> currentDialog = new WeakReference<>(null);

    static void show(Activity activity) {
        Dialog prev = currentDialog.get();
        if (prev != null && prev.isShowing()) {
            prev.dismiss();
        }
        new AdvancedAudioBottomSheet(activity).display();
    }

    private final Activity activity;
    private final Context app;
    private final boolean dark;
    private final boolean ru;
    private final float density;

    private final int bgSurface;
    private final int bgCard;
    private final int bgButton;
    private final int textPrimary;
    private final int textSecondary;

    private Dialog dialog;
    private LinearLayout sheetRoot;

    private final TextView[] tabButtons = new TextView[3];
    private final View[] tabPages = new View[3];
    private View tabIndicator;
    private TextView abButton;
    private TextView saveTrackButton;
    private TextView profileSubtitle;

    // Tab 1 controls
    private PresetCarouselView presetCarousel;
    private EqualizerGraphView eqGraph;
    private Switch adjacentSwitch;
    private SleekSliderView preampSlider;
    private SleekSliderView bassBoostSlider;
    private Switch compSwitch;
    private RotaryKnobView compThreshKnob;
    private RotaryKnobView compRatioKnob;
    private RotaryKnobView compMakeupKnob;
    private Switch limiterSwitch;
    private SleekSliderView limiterCeilingSlider;

    // Tab 2 controls
    private SpeedPitchDualSliderView speedPitchView;
    private TextView linkButton;
    private SleekSliderView balanceSlider;
    private SleekSliderView widthSlider;
    private SleekSliderView reverbSlider;
    private SleekSliderView roomSizeSlider;
    private Switch monoSwitch;

    // Tab 3 controls
    private SleekSliderView crossfadeSlider;
    private Switch loudnessSwitch;
    private SleekSliderView lufsSlider;
    private final List<TextView> rateChips = new ArrayList<>();
    private final List<Integer> rateValues = new ArrayList<>();
    private Switch enhanceMasterSwitch;
    private SleekSliderView enhanceIntensitySlider;
    private Switch exciterSwitch;
    private Switch transientSwitch;
    private Switch midSideSwitch;
    private Switch softKneeSwitch;

    private boolean syncingUi;

    private AdvancedAudioBottomSheet(Activity activity) {
        this.activity = activity;
        this.app = activity.getApplicationContext();
        this.dark = isDarkTheme(activity);
        this.ru = "ru".equalsIgnoreCase(Locale.getDefault().getLanguage());
        this.density = activity.getResources().getDisplayMetrics().density;

        this.bgSurface = dark ? 0xFF151518 : 0xFFF7F7FA;
        this.bgCard = dark ? 0xFF202025 : 0xFFFFFFFF;
        this.bgButton = dark ? 0xFF2C2C33 : 0xFFE9E9EF;
        this.textPrimary = dark ? 0xFFFFFFFF : 0xFF16161A;
        this.textSecondary = dark ? 0x9EFFFFFF : 0x9916161A;
    }

    private void display() {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int sheetWidth = Math.min(dp(540), dm.widthPixels);
        int maxSheetHeight = (int) (dm.heightPixels * 0.88f);

        sheetRoot = new LinearLayout(activity);
        sheetRoot.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable rootBg = new GradientDrawable();
        rootBg.setColor(bgSurface);
        float rTop = dp(22);
        rootBg.setCornerRadii(new float[]{rTop, rTop, rTop, rTop, 0f, 0f, 0f, 0f});
        sheetRoot.setBackground(rootBg);

        // ---- Header (Drag handle + Top bar + Status + Tabs) ----
        LinearLayout headerWrap = new LinearLayout(activity);
        headerWrap.setOrientation(LinearLayout.VERTICAL);
        headerWrap.setPadding(dp(14), dp(8), dp(14), 0);
        installDragToDismiss(headerWrap);

        View dragPill = new View(activity);
        dragPill.setBackground(rounded(dark ? 0x45FFFFFF : 0x35000000, 3));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(dp(40), dp(4));
        pillLp.gravity = Gravity.CENTER_HORIZONTAL;
        pillLp.bottomMargin = dp(10);
        headerWrap.addView(dragPill, pillLp);

        headerWrap.addView(buildTopBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        profileSubtitle = makeText("", 11, textSecondary, false);
        profileSubtitle.setSingleLine(true);
        profileSubtitle.setEllipsize(TextUtils.TruncateAt.END);
        profileSubtitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        subLp.bottomMargin = dp(6);
        headerWrap.addView(profileSubtitle, subLp);

        headerWrap.addView(buildTabBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sheetRoot.addView(headerWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- Tab Content ----
        FrameLayout contentFrame = new FrameLayout(activity);
        tabPages[0] = wrapScroll(buildEqualizerTab());
        tabPages[1] = wrapScroll(buildSpeedPitchTab());
        tabPages[2] = wrapScroll(buildSettingsTab());
        for (int i = 0; i < 3; i++) {
            tabPages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            contentFrame.addView(tabPages[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        sheetRoot.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout outer = new FrameLayout(activity);
        outer.addView(sheetRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxSheetHeight));

        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(outer);
        dialog.setCanceledOnTouchOutside(true);

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setGravity(Gravity.BOTTOM);
            win.setLayout(sheetWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            win.setDimAmount(0.55f);
        }

        final Application application = activity.getApplication();
        final Application.ActivityLifecycleCallbacks closer = new DismissWithActivity(activity, dialog);
        if (application != null) application.registerActivityLifecycleCallbacks(closer);

        dialog.setOnDismissListener(d -> {
            FftSpectrumTap.setVisualizerVisible(false);
            if (application != null) application.unregisterActivityLifecycleCallbacks(closer);
            if (currentDialog.get() == dialog) currentDialog.clear();
        });

        syncUiFromSnapshot(AudioProfileStore.getActiveSettings(), true);
        selectTab(0);

        currentDialog = new WeakReference<>(dialog);
        dialog.show();

        sheetRoot.setTranslationY(dp(260));
        sheetRoot.setAlpha(0f);
        sheetRoot.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(240L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        // X — close without resetting live changes
        TextView closeBtn = makeCircleIconButton("\u2715", textPrimary, bgButton);
        closeBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            dismissAnimated();
        });
        bar.addView(closeBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        bar.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        // Save for Track
        saveTrackButton = makeText("Save for Track", 12, textPrimary, true);
        saveTrackButton.setGravity(Gravity.CENTER);
        saveTrackButton.setPadding(dp(12), dp(8), dp(12), dp(8));
        saveTrackButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (AudioProfileStore.saveCurrentForTrack()) {
                refreshHeaderStatus();
                toast(ru ? "Настройки сохранены для этого трека" : "Saved settings for this track");
            } else {
                toast(ru ? "Сначала запустите трек" : "Play a track first to save for track");
            }
        });
        saveTrackButton.setOnLongClickListener(v -> {
            if (!AudioProfileStore.hasCurrentTrackProfile()) return false;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            confirmAction(
                    ru ? "Удалить профиль трека?" : "Remove track profile?",
                    ru ? "Трек снова будет использовать глобальные настройки."
                            : "This track will revert to your global audio settings.",
                    () -> {
                        AudioProfileStore.clearCurrentTrackProfile();
                        syncUiFromSnapshot(AudioProfileStore.getActiveSettings(), true);
                        toast(ru ? "Профиль трека удалён" : "Track profile removed");
                    }
            );
            return true;
        });
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        saveLp.rightMargin = dp(8);
        bar.addView(saveTrackButton, saveLp);

        // A/B instant comparison button
        abButton = makeText("A/B", 12, Color.WHITE, true);
        abButton.setGravity(Gravity.CENTER);
        abButton.setPadding(dp(12), dp(8), dp(12), dp(8));
        abButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            AudioProfileStore.toggleAbBypass();
            refreshHeaderStatus();
        });
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        abLp.rightMargin = dp(8);
        bar.addView(abButton, abLp);

        bar.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        // Checkmark — apply current configuration globally to all tracks
        TextView globalBtn = makeCircleIconButton("\u2713", Color.WHITE, ACCENT);
        globalBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            AudioProfileStore.saveCurrentAsGlobal();
            refreshHeaderStatus();
            toast(ru ? "Применено как глобальный профиль" : "Applied globally to all tracks");
        });
        bar.addView(globalBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        return bar;
    }

    private View buildTabBar() {
        LinearLayout wrap = new LinearLayout(activity);
        wrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        String[] titles = {"Equalizer", "Speed & Pitch", "Settings"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView tv = makeText(titles[i], 13, textSecondary, true);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(8), 0, dp(8));
            tv.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                selectTab(idx);
            });
            tabButtons[i] = tv;
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        wrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout indicatorTrack = new FrameLayout(activity);
        indicatorTrack.setBackgroundColor(dark ? 0x18FFFFFF : 0x15000000);
        tabIndicator = new View(activity);
        tabIndicator.setBackground(rounded(ACCENT, 2));
        indicatorTrack.addView(tabIndicator, new FrameLayout.LayoutParams(dp(80), dp(2.5f)));
        wrap.addView(indicatorTrack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2.5f)));

        return wrap;
    }

    private void selectTab(int idx) {
        for (int i = 0; i < 3; i++) {
            tabPages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            tabButtons[i].setTextColor(i == idx ? ACCENT : textSecondary);
        }
        eqGraph.setSpectrumActive(idx == 0);

        tabButtons[idx].post(() -> {
            int w = tabButtons[idx].getWidth();
            if (w > 0) {
                ViewGroup.LayoutParams lp = tabIndicator.getLayoutParams();
                lp.width = (int) (w * 0.65f);
                tabIndicator.setLayoutParams(lp);
                float targetX = tabButtons[idx].getLeft() + (w - lp.width) * 0.5f;
                tabIndicator.animate().translationX(targetX).setDuration(180L).start();
            }
        });
    }

    // ---------------- Tab 1: Equalizer ----------------

    private View buildEqualizerTab() {
        LinearLayout col = makeTabContainer();

        LinearLayout carouselCard = makeCard();
        presetCarousel = new PresetCarouselView(activity, dark);
        presetCarousel.setListener(new PresetCarouselView.Listener() {
            @Override
            public void onPresetCentered(AudioProfileStore.EqPreset preset) {
                if (syncingUi || preset == null) return;
                AudioSettingsSnapshot next = AudioProfileStore.applyPreset(preset);
                // Do not rebuild carousel views while its smoothScrollTo is finishing
                syncUiFromSnapshot(next, false);
            }

            @Override
            public void onDeletePresetRequested(AudioProfileStore.EqPreset preset) {
                confirmAction(
                        ru ? "Удалить пресет?" : "Delete preset?",
                        (ru ? "Пресет «" : "Delete \"") + preset.name + (ru ? "» будет удалён." : "\"?"),
                        () -> {
                            AudioProfileStore.deletePresetById(preset.id);
                            presetCarousel.setPresets(AudioProfileStore.getPresets(),
                                    AudioProfileStore.getActiveSettings().selectedPresetId);
                        }
                );
            }

            @Override
            public void onAddPresetRequested() {
                promptAddPreset();
            }
        });
        carouselCard.addView(presetCarousel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(carouselCard, cardParams());

        LinearLayout eqCard = makeCard();
        eqGraph = new EqualizerGraphView(activity, dark);
        eqGraph.setListener(bands -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.eqBandsDb = bands;
            b.selectedPresetId = "";
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        eqCard.addView(eqGraph, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout eqFooter = new LinearLayout(activity);
        eqFooter.setOrientation(LinearLayout.HORIZONTAL);
        eqFooter.setGravity(Gravity.CENTER_VERTICAL);
        eqFooter.setPadding(dp(4), dp(8), dp(4), 0);

        adjacentSwitch = makeStyledSwitch();
        adjacentSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (syncingUi) return;
            btn.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            eqGraph.setAdjacentBands(checked);
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.adjacentBands = checked;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        eqFooter.addView(makeText("Adjacent Bands", 13, textPrimary, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        eqFooter.addView(adjacentSwitch);

        TextView resetEqBtn = makeText("Flat", 12, ACCENT, true);
        resetEqBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        resetEqBtn.setBackground(rounded(0x22FF5500, 12));
        resetEqBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.eqBandsDb = new float[AudioSettingsSnapshot.NUM_BANDS];
            b.selectedPresetId = "";
            AudioSettingsSnapshot next = b.build();
            AudioProfileStore.updateLiveSettings(next, false, false);
            syncUiFromSnapshot(next, false);
        });
        LinearLayout.LayoutParams flatLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flatLp.leftMargin = dp(10);
        eqFooter.addView(resetEqBtn, flatLp);

        eqCard.addView(eqFooter, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(eqCard, cardParams());

        LinearLayout toneCard = makeCard();
        preampSlider = new SleekSliderView(activity, dark, "Preamp", -12f, 12f, 0.5f, 0f, true,
                v -> String.format(Locale.ROOT, v >= 0 ? "+%.1f dB" : "%.1f dB", v));
        preampSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.preampDb = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        toneCard.addView(preampSlider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bassBoostSlider = new SleekSliderView(activity, dark, "Bass Boost", 0f, 12f, 0.5f, 0f, false,
                v -> String.format(Locale.ROOT, "+%.1f dB", v));
        bassBoostSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.bassBoostDb = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        toneCard.addView(bassBoostSlider, sliderLp(6));
        col.addView(toneCard, cardParams());

        LinearLayout compCard = makeCard();
        compSwitch = makeStyledSwitch();
        compCard.addView(makeSwitchRow("Compressor", null, compSwitch, checked -> {
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.compressorEnabled = checked;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
            updateCompressorEnabledUi(checked);
        }));

        LinearLayout knobsRow = new LinearLayout(activity);
        knobsRow.setOrientation(LinearLayout.HORIZONTAL);
        knobsRow.setGravity(Gravity.CENTER);
        knobsRow.setPadding(0, dp(8), 0, 0);

        compThreshKnob = new RotaryKnobView(activity, dark, "Threshold", "dB", -40f, 0f, 0.5f, -18f);
        compThreshKnob.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.compThresholdDb = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });

        compRatioKnob = new RotaryKnobView(activity, dark, "Ratio", ":1", 1f, 20f, 0.5f, 3f);
        compRatioKnob.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.compRatio = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });

        compMakeupKnob = new RotaryKnobView(activity, dark, "Makeup Gain", "dB", 0f, 24f, 0.5f, 0f);
        compMakeupKnob.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.compMakeupDb = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });

        knobsRow.addView(compThreshKnob, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        knobsRow.addView(compRatioKnob, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        knobsRow.addView(compMakeupKnob, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        compCard.addView(knobsRow);
        col.addView(compCard, cardParams());

        LinearLayout limCard = makeCard();
        limiterSwitch = makeStyledSwitch();
        limCard.addView(makeSwitchRow("Limiter", null, limiterSwitch, checked -> {
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.limiterEnabled = checked;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
            limiterCeilingSlider.setEnabled(checked);
        }));
        limiterCeilingSlider = new SleekSliderView(activity, dark, "Ceiling", -12f, -0.1f, 0.1f, -0.3f, false,
                v -> String.format(Locale.ROOT, "%.1f dB", v));
        limiterCeilingSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.limiterCeilingDb = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        limCard.addView(limiterCeilingSlider, sliderLp(4));
        col.addView(limCard, cardParams());

        return col;
    }

    // ---------------- Tab 2: Speed & Pitch ----------------

    private View buildSpeedPitchTab() {
        LinearLayout col = makeTabContainer();

        LinearLayout splitCard = makeCard();
        LinearLayout splitRow = new LinearLayout(activity);
        splitRow.setOrientation(LinearLayout.HORIZONTAL);
        splitRow.setGravity(Gravity.TOP);

        LinearLayout leftPane = new LinearLayout(activity);
        leftPane.setOrientation(LinearLayout.VERTICAL);
        leftPane.setGravity(Gravity.CENTER_HORIZONTAL);
        leftPane.setPadding(0, 0, dp(8), 0);

        speedPitchView = new SpeedPitchDualSliderView(activity, dark);
        speedPitchView.setListener((spd, pit) -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.speed = spd;
            b.pitch = pit;
            AudioProfileStore.updateLiveSettings(b.build(), false, true);
        });
        leftPane.addView(speedPitchView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(238)));

        linkButton = makeText("Link", 12, textPrimary, true);
        linkButton.setGravity(Gravity.CENTER);
        linkButton.setPadding(dp(10), dp(7), dp(10), dp(7));
        linkButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            AudioSettingsSnapshot cur = AudioProfileStore.getActiveSettings();
            boolean nextLink = !cur.speedPitchLinked;
            AudioSettingsSnapshot.Builder b = cur.toBuilder();
            b.speedPitchLinked = nextLink;
            if (nextLink) b.pitch = cur.speed;
            AudioProfileStore.updateLiveSettings(b.build(), false, true);
            speedPitchView.setLinkedAnimated(nextLink);
            refreshLinkButton(nextLink);
        });
        LinearLayout.LayoutParams linkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        linkLp.topMargin = dp(8);
        leftPane.addView(linkButton, linkLp);

        splitRow.addView(leftPane, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.36f));

        View divider = new View(activity);
        divider.setBackgroundColor(dark ? 0x1AFFFFFF : 0x16000000);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT);
        divLp.leftMargin = dp(2);
        divLp.rightMargin = dp(10);
        splitRow.addView(divider, divLp);

        LinearLayout rightPane = new LinearLayout(activity);
        rightPane.setOrientation(LinearLayout.VERTICAL);

        balanceSlider = new SleekSliderView(activity, dark, "Balance", -1f, 1f, 0.02f, 0f, true, v -> {
            int pct = Math.round(v * 100f);
            if (pct == 0) return "C";
            return pct < 0 ? ("L " + (-pct) + "%") : ("R " + pct + "%");
        });
        balanceSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.balance = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        rightPane.addView(balanceSlider, sliderLp(0));

        widthSlider = new SleekSliderView(activity, dark, "Stereo Width", 0f, 2f, 0.02f, 1f, false,
                v -> Math.round(v * 100f) + "%");
        widthSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.stereoWidth = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        rightPane.addView(widthSlider, sliderLp(6));

        reverbSlider = new SleekSliderView(activity, dark, "Reverb", 0f, 1f, 0.01f, 0f, false,
                v -> Math.round(v * 100f) + "%");
        reverbSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.reverbWet = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
            roomSizeSlider.setEnabled(val > 0.005f);
        });
        rightPane.addView(reverbSlider, sliderLp(6));

        roomSizeSlider = new SleekSliderView(activity, dark, "Room Size", 0f, 1f, 0.01f, 0.5f, false,
                v -> Math.round(v * 100f) + "%");
        roomSizeSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.roomSize = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        rightPane.addView(roomSizeSlider, sliderLp(6));

        monoSwitch = makeStyledSwitch();
        LinearLayout monoRow = makeSwitchRow("Mono", null, monoSwitch, checked -> {
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.mono = checked;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        monoRow.setPadding(dp(2), dp(10), 0, 0);
        rightPane.addView(monoRow);

        splitRow.addView(rightPane, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.64f));
        splitCard.addView(splitRow);
        col.addView(splitCard, cardParams());

        return col;
    }

    // ---------------- Tab 3: Settings ----------------

    private View buildSettingsTab() {
        LinearLayout col = makeTabContainer();

        LinearLayout cfCard = makeCard();
        crossfadeSlider = new SleekSliderView(activity, dark, "Crossfade", 0f, 15f, 1f, 0f, false,
                v -> {
                    int s = Math.round(v);
                    return s == 0 ? "Off" : (s + " s");
                });
        crossfadeSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.crossfadeSeconds = Math.round(val);
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        cfCard.addView(crossfadeSlider);
        col.addView(cfCard, cardParams());

        LinearLayout normCard = makeCard();
        loudnessSwitch = makeStyledSwitch();
        normCard.addView(makeSwitchRow("Loudness Normalization", null, loudnessSwitch, checked -> {
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.loudnessNormEnabled = checked;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
            lufsSlider.setEnabled(checked);
        }));
        lufsSlider = new SleekSliderView(activity, dark, "Target LUFS", -24f, -6f, 0.5f, -14f, false,
                v -> String.format(Locale.ROOT, "%.1f LUFS", v));
        lufsSlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.targetLufs = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        normCard.addView(lufsSlider, sliderLp(6));
        col.addView(normCard, cardParams());

        LinearLayout resCard = makeCard();
        resCard.addView(makeText("Resampling", 14, textPrimary, true));

        int activeInSr = AudioDspProcessor.getActiveInputSampleRate();
        String devDesc = CubicResampler.describeActiveOutputDevice(app);
        String infoTxt = activeInSr > 0
                ? (devDesc + " • Source: " + (activeInSr / 1000f) + " kHz")
                : devDesc;
        TextView resampleInfoLabel = makeText(infoTxt, 11.5f, textSecondary, false);
        LinearLayout.LayoutParams riLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        riLp.topMargin = dp(2);
        riLp.bottomMargin = dp(8);
        resCard.addView(resampleInfoLabel, riLp);

        rateChips.clear();
        rateValues.clear();
        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);

        int[] rates = new int[1 + CubicResampler.CANDIDATE_RATES.length];
        rates[0] = 0;
        System.arraycopy(CubicResampler.CANDIDATE_RATES, 0, rates, 1, CubicResampler.CANDIDATE_RATES.length);

        for (int i = 0; i < rates.length; i++) {
            final int rate = rates[i];
            boolean supported = rate == 0 || CubicResampler.isRateSupported(app, rate, 2, 2);
            String label = rate == 0 ? "Auto" : formatKhz(rate);
            TextView chip = makeText(label, 12, textPrimary, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(4), dp(7), dp(4), dp(7));
            chip.setEnabled(supported);
            chip.setAlpha(supported ? 1f : 0.32f);
            if (supported) {
                chip.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    AudioSettingsSnapshot cur = AudioProfileStore.getActiveSettings();
                    if (cur.targetSampleRate != rate) {
                        AudioSettingsSnapshot.Builder b = cur.toBuilder();
                        b.targetSampleRate = rate;
                        AudioSettingsSnapshot next = b.build();
                        AudioProfileStore.updateLiveSettings(next, true, false);
                        refreshRateChips(rate);
                    }
                });
            }
            rateChips.add(chip);
            rateValues.add(rate);

            LinearLayout targetRow = i < 3 ? row1 : row2;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            clp.leftMargin = (i % 3 == 0) ? 0 : dp(6);
            targetRow.addView(chip, clp);
        }
        resCard.addView(row1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = dp(6);
        resCard.addView(row2, r2Lp);
        col.addView(resCard, cardParams());

        LinearLayout enhCard = makeCard();
        enhanceMasterSwitch = makeStyledSwitch();
        enhCard.addView(makeSwitchRow("Audio Enhancement", null, enhanceMasterSwitch, checked -> {
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.enhancementEnabled = checked;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
            updateEnhancementEnabledUi(checked);
        }));

        enhanceIntensitySlider = new SleekSliderView(activity, dark, "Intensity", 0f, 1f, 0.01f, 0.5f, false,
                v -> Math.round(v * 100f) + "%");
        enhanceIntensitySlider.setListener(val -> {
            if (syncingUi) return;
            AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
            b.enhancementIntensity = val;
            AudioProfileStore.updateLiveSettings(b.build(), false, false);
        });
        enhCard.addView(enhanceIntensitySlider, sliderLp(6));

        exciterSwitch = makeStyledSwitch();
        enhCard.addView(makeSwitchRow("1. Harmonic Exciter",
                ru ? "Генерация высокочастотных гармоник" : "High-frequency harmonic generation",
                exciterSwitch, checked -> {
                    AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
                    b.exciterEnabled = checked;
                    AudioProfileStore.updateLiveSettings(b.build(), false, false);
                }));

        transientSwitch = makeStyledSwitch();
        enhCard.addView(makeSwitchRow("2. Transient Shaper",
                ru ? "Подчёркивание атаки и ударных транзиентов" : "Attack and transient punch shaping",
                transientSwitch, checked -> {
                    AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
                    b.transientShaperEnabled = checked;
                    AudioProfileStore.updateLiveSettings(b.build(), false, false);
                }));

        midSideSwitch = makeStyledSwitch();
        enhCard.addView(makeSwitchRow("3. Mid/Side Processing",
                ru ? "Расширение стерео с моно-басом (<130 Гц)" : "Stereo widening with mono bass anchor",
                midSideSwitch, checked -> {
                    AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
                    b.midSideEnabled = checked;
                    AudioProfileStore.updateLiveSettings(b.build(), false, false);
                }));

        softKneeSwitch = makeStyledSwitch();
        enhCard.addView(makeSwitchRow("4. Soft-Knee Limiter",
                ru ? "Финальная мягкая защита от перегрузок" : "Final soft-knee peak protection",
                softKneeSwitch, checked -> {
                    AudioSettingsSnapshot.Builder b = AudioProfileStore.getActiveSettings().toBuilder();
                    b.softKneeLimiterEnabled = checked;
                    AudioProfileStore.updateLiveSettings(b.build(), false, false);
                }));
        col.addView(enhCard, cardParams());

        TextView resetAllBtn = makeText("Reset All", 14, 0xFFFF5252, true);
        resetAllBtn.setGravity(Gravity.CENTER);
        resetAllBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable resetBg = rounded(dark ? 0x22FF5252 : 0x16FF5252, 14);
        resetBg.setStroke(dp(1), 0x66FF5252);
        resetAllBtn.setBackground(resetBg);
        resetAllBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            confirmAction(
                    ru ? "Сбросить все настройки?" : "Reset all settings?",
                    ru ? "Все параметры EQ, Speed & Pitch, эффектов и глобальный профиль вернутся к исходным значениям."
                            : "All EQ, Speed & Pitch, Effects, and Global profile settings will revert to defaults.",
                    () -> {
                        AudioSettingsSnapshot def = AudioProfileStore.resetAllToDefaults();
                        syncUiFromSnapshot(def, true);
                        toast(ru ? "Все настройки сброшены" : "All settings reset");
                    }
            );
        });
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resetLp.topMargin = dp(4);
        resetLp.bottomMargin = dp(12);
        col.addView(resetAllBtn, resetLp);

        return col;
    }

    // ---------------- UI Sync Helpers ----------------

    private void syncUiFromSnapshot(AudioSettingsSnapshot s, boolean rebuildCarousel) {
        if (s == null) return;
        syncingUi = true;
        try {
            if (rebuildCarousel) {
                presetCarousel.setPresets(AudioProfileStore.getPresets(), s.selectedPresetId);
            }
            eqGraph.setAdjacentBands(s.adjacentBands);
            eqGraph.setBands(s.eqBandsDb);
            adjacentSwitch.setChecked(s.adjacentBands);
            preampSlider.setValue(s.preampDb);
            bassBoostSlider.setValue(s.bassBoostDb);

            compSwitch.setChecked(s.compressorEnabled);
            compThreshKnob.setValue(s.compThresholdDb);
            compRatioKnob.setValue(s.compRatio);
            compMakeupKnob.setValue(s.compMakeupDb);
            updateCompressorEnabledUi(s.compressorEnabled);

            limiterSwitch.setChecked(s.limiterEnabled);
            limiterCeilingSlider.setValue(s.limiterCeilingDb);
            limiterCeilingSlider.setEnabled(s.limiterEnabled);

            speedPitchView.setState(s.speed, s.pitch, s.speedPitchLinked);
            refreshLinkButton(s.speedPitchLinked);

            balanceSlider.setValue(s.balance);
            widthSlider.setValue(s.stereoWidth);
            reverbSlider.setValue(s.reverbWet);
            roomSizeSlider.setValue(s.roomSize);
            roomSizeSlider.setEnabled(s.reverbWet > 0.005f);
            monoSwitch.setChecked(s.mono);

            crossfadeSlider.setValue(s.crossfadeSeconds);
            loudnessSwitch.setChecked(s.loudnessNormEnabled);
            lufsSlider.setValue(s.targetLufs);
            lufsSlider.setEnabled(s.loudnessNormEnabled);
            refreshRateChips(s.targetSampleRate);

            enhanceMasterSwitch.setChecked(s.enhancementEnabled);
            enhanceIntensitySlider.setValue(s.enhancementIntensity);
            exciterSwitch.setChecked(s.exciterEnabled);
            transientSwitch.setChecked(s.transientShaperEnabled);
            midSideSwitch.setChecked(s.midSideEnabled);
            softKneeSwitch.setChecked(s.softKneeLimiterEnabled);
            updateEnhancementEnabledUi(s.enhancementEnabled);

            refreshHeaderStatus();
        } finally {
            syncingUi = false;
        }
    }

    private void refreshHeaderStatus() {
        boolean bypass = AudioProfileStore.isAbBypass();
        abButton.setText(bypass ? "A/B: ORIG" : "A/B: DSP");
        GradientDrawable abBg = rounded(bypass ? bgButton : 0x33FF5500, 17);
        abBg.setStroke(dp(1.2f), bypass ? (dark ? 0x44FFFFFF : 0x33000000) : ACCENT);
        abButton.setBackground(abBg);
        abButton.setTextColor(bypass ? textSecondary : ACCENT);

        boolean hasTrack = AudioProfileStore.hasCurrentTrackProfile();
        GradientDrawable saveBg = rounded(hasTrack ? 0x26FF5500 : bgButton, 17);
        if (hasTrack) saveBg.setStroke(dp(1.2f), ACCENT);
        saveTrackButton.setBackground(saveBg);
        saveTrackButton.setTextColor(hasTrack ? ACCENT : textPrimary);

        String trackLabel = AudioProfileStore.getCurrentTrackLabel();
        String mode = hasTrack
                ? (ru ? "Профиль трека" : "Track profile")
                : (ru ? "Глобальный профиль" : "Global profile");
        profileSubtitle.setText((trackLabel != null && !trackLabel.isEmpty())
                ? (mode + " • " + trackLabel)
                : mode);
    }

    private void refreshLinkButton(boolean linked) {
        linkButton.setText(linked ? "Linked" : "Unlinked");
        GradientDrawable bg = rounded(linked ? 0x2AFF5500 : bgButton, 16);
        if (linked) bg.setStroke(dp(1.2f), ACCENT);
        linkButton.setBackground(bg);
        linkButton.setTextColor(linked ? ACCENT : textPrimary);
    }

    private void refreshRateChips(int selectedRate) {
        for (int i = 0; i < rateChips.size(); i++) {
            TextView chip = rateChips.get(i);
            int rate = rateValues.get(i);
            boolean sel = rate == selectedRate;
            GradientDrawable bg = rounded(sel ? 0x2AFF5500 : bgButton, 12);
            if (sel) bg.setStroke(dp(1.2f), ACCENT);
            chip.setBackground(bg);
            chip.setTextColor(sel ? ACCENT : textPrimary);
        }
    }

    private void updateCompressorEnabledUi(boolean enabled) {
        compThreshKnob.setEnabled(enabled);
        compRatioKnob.setEnabled(enabled);
        compMakeupKnob.setEnabled(enabled);
    }

    private void updateEnhancementEnabledUi(boolean enabled) {
        enhanceIntensitySlider.setEnabled(enabled);
        exciterSwitch.setEnabled(enabled);
        transientSwitch.setEnabled(enabled);
        midSideSwitch.setEnabled(enabled);
        softKneeSwitch.setEnabled(enabled);
    }

    // ---------------- Dialogs & Animations ----------------

    private void promptAddPreset() {
        final EditText input = new EditText(activity);
        input.setHint(ru ? "Название пресета" : "Preset name");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setSingleLine(true);
        input.setTextColor(dark ? Color.WHITE : Color.BLACK);
        input.setHintTextColor(dark ? 0x88FFFFFF : 0x88000000);

        FrameLayout wrap = new FrameLayout(activity);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(20);
        lp.rightMargin = dp(20);
        lp.topMargin = dp(8);
        wrap.addView(input, lp);

        int theme = dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        AlertDialog dlg = new AlertDialog.Builder(activity, theme)
                .setTitle(ru ? "Новый пресет эквалайзера" : "New EQ Preset")
                .setView(wrap)
                .setNegativeButton(ru ? "Отмена" : "Cancel", null)
                .setPositiveButton(ru ? "Сохранить" : "Save", (d, w) -> {
                    String name = input.getText() != null ? input.getText().toString().trim() : "";
                    if (name.isEmpty()) {
                        toast(ru ? "Введите название" : "Enter a preset name");
                        return;
                    }
                    AudioProfileStore.EqPreset created = AudioProfileStore.addPresetFromCurrent(name);
                    if (created != null) {
                        presetCarousel.setPresets(AudioProfileStore.getPresets(), created.id);
                    }
                })
                .create();
        dlg.setOnShowListener(di -> styleAlertButtons(dlg));
        dlg.show();
    }

    private void confirmAction(String title, String message, Runnable onConfirm) {
        int theme = dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        AlertDialog dlg = new AlertDialog.Builder(activity, theme)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton(ru ? "Отмена" : "Cancel", null)
                .setPositiveButton(ru ? "Подтвердить" : "Confirm", (d, w) -> onConfirm.run())
                .create();
        dlg.setOnShowListener(di -> styleAlertButtons(dlg));
        dlg.show();
    }

    private void styleAlertButtons(AlertDialog dlg) {
        if (!dark) return;
        if (dlg.getButton(AlertDialog.BUTTON_POSITIVE) != null) {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xFFFFFFFF);
        }
        if (dlg.getButton(AlertDialog.BUTTON_NEGATIVE) != null) {
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(0xCCFFFFFF);
        }
    }

    private void dismissAnimated() {
        if (dialog == null || !dialog.isShowing()) return;
        sheetRoot.animate()
                .translationY(dp(280))
                .alpha(0f)
                .setDuration(180L)
                .withEndAction(() -> {
                    if (dialog != null && dialog.isShowing()) dialog.dismiss();
                })
                .start();
    }

    private void installDragToDismiss(View dragHandleArea) {
        final float slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        dragHandleArea.setOnTouchListener(new View.OnTouchListener() {
            float downRawY;
            boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawY = e.getRawY();
                        dragging = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        float dy = e.getRawY() - downRawY;
                        if (!dragging && dy > slop) dragging = true;
                        if (dragging) {
                            sheetRoot.setTranslationY(Math.max(0f, dy));
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!dragging) return false;
                        float dyEnd = e.getRawY() - downRawY;
                        if (dyEnd > dp(100)) {
                            dismissAnimated();
                        } else {
                            sheetRoot.animate().translationY(0f).setDuration(160L).start();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    // ---------------- View Helpers ----------------

    private Switch makeStyledSwitch() {
        Switch sw = new Switch(activity);
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{ACCENT, dark ? 0xFFBBBBCC : 0xFFFFFFFF}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0x77FF5500, dark ? 0x33FFFFFF : 0x33000000}));
        return sw;
    }

    private ScrollView wrapScroll(View child) {
        ScrollView sv = new ScrollView(activity);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(child, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private LinearLayout makeTabContainer() {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(12), dp(14), dp(18));
        return col;
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(bgCard, 16));
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        return card;
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        return lp;
    }

    private LinearLayout.LayoutParams sliderLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private interface ToggleCallback {
        void onChanged(boolean checked);
    }

    private LinearLayout makeSwitchRow(String title, String subtitle, Switch sw, ToggleCallback cb) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(6), dp(2), dp(4));

        LinearLayout txtCol = new LinearLayout(activity);
        txtCol.setOrientation(LinearLayout.VERTICAL);
        txtCol.addView(makeText(title, 13, textPrimary, true));
        if (subtitle != null && !subtitle.isEmpty()) {
            txtCol.addView(makeText(subtitle, 11, textSecondary, false));
        }
        row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        sw.setOnCheckedChangeListener((btn, checked) -> {
            if (syncingUi) return;
            btn.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            cb.onChanged(checked);
        });
        row.addView(sw);
        return row;
    }

    private TextView makeCircleIconButton(String symbol, int textColor, int bgColor) {
        TextView tv = makeText(symbol, 15, textColor, true);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(rounded(bgColor, 18));
        return tv;
    }

    private TextView makeText(String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private int dp(float v) {
        return (int) (v * density + 0.5f);
    }

    private static String formatKhz(int hz) {
        if (hz % 1000 == 0) return (hz / 1000) + " kHz";
        return String.format(Locale.ROOT, "%.1f kHz", hz / 1000.0);
    }

    private void toast(String msg) {
        Toast.makeText(app, msg, Toast.LENGTH_SHORT).show();
    }

    private static boolean isDarkTheme(Context context) {
        TypedValue tv = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.colorBackground, tv, true)
                && tv.type >= TypedValue.TYPE_FIRST_COLOR_INT
                && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
            int c = tv.data;
            double lum = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c);
            return lum < 128;
        }
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private static final class DismissWithActivity implements Application.ActivityLifecycleCallbacks {
        private final WeakReference<Activity> target;
        private final WeakReference<Dialog> dialog;

        DismissWithActivity(Activity activity, Dialog dialog) {
            this.target = new WeakReference<>(activity);
            this.dialog = new WeakReference<>(dialog);
        }

        @Override public void onActivityDestroyed(Activity a) {
            if (target.get() != a) return;
            Dialog d = dialog.get();
            if (d != null && d.isShowing()) d.dismiss();
        }

        @Override public void onActivityCreated(Activity a, Bundle b) {}
        @Override public void onActivityStarted(Activity a) {}
        @Override public void onActivityResumed(Activity a) {}
        @Override public void onActivityPaused(Activity a) {}
        @Override public void onActivityStopped(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    }
}
