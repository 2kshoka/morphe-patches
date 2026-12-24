package patches.soundcloud

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import org.w3c.dom.Element

private const val MORPHE_PREFS = "Lnl/johninnl/soundcloud/MorphePrefs;"
private const val SETTINGS_MENU = "Lnl/johninnl/soundcloud/MorpheSettingsMenu;"
private const val SETTINGS_REGISTRY = "Lnl/johninnl/soundcloud/MorpheSettingsRegistry;"
private const val VIEW_TYPE = "Landroid/view/View;"

private val BASE_MORPHE_STRINGS = linkedMapOf(
    "morphe_settings_title" to "Patch settings",
    "morphe_settings_empty" to "No configurable patches enabled in this build.",
    "morphe_settings_section_info" to "Info",
    "morphe_settings_about_title" to "About & License",
    "morphe_settings_about_sub" to "Morphe patches · GPLv3 license notice",
    "morphe_settings_about_body" to
        "Morphe patches for SoundCloud.\\n\\n" +
        "Distributed under the GNU General Public License v3.0 (GPLv3).\\n" +
        "Visualizer settings & AVP1 preset format are inspired by and compatible with " +
        "the ExteraGram Audio Visualizer plugin.\\n\\n" +
        "Preferences are stored locally on your device.",
    "morphe_common_on" to "Enabled",
    "morphe_common_off" to "Disabled",
    "morphe_viz_title" to "Audio Visualizer",
    "morphe_viz_subtitle" to "Shapes, colors, bloom, beat pulse & DSP",
    "morphe_viz_preview" to "Preview",
    "morphe_viz_preview_live" to "Live",
    "morphe_viz_preview_line" to "Line",
    "morphe_viz_preview_sine" to "Sine",
    "morphe_viz_preview_angle" to "Angle",
    "morphe_viz_preview_volume" to "Level",
    "morphe_viz_preview_idle_hint" to "Play a track",
    "morphe_viz_enable" to "Enable visualizer",
    "morphe_viz_enable_sub" to "Show realtime audio spectrum on the mini-player",
    "morphe_viz_section_presets" to "Presets",
    "morphe_viz_presets_browse" to "Presets",
    "morphe_viz_presets_browse_sub" to "Built-in & saved looks (AVP1 compatible)",
    "morphe_viz_preset_save" to "Save current look",
    "morphe_viz_preset_name_hint" to "Preset name",
    "morphe_viz_preset_import" to "Import AVP1 code",
    "morphe_viz_preset_import_sub" to "Works with ExteraGram preset codes",
    "morphe_viz_preset_apply" to "Apply",
    "morphe_viz_preset_copy" to "Copy AVP1 code",
    "morphe_viz_preset_delete" to "Delete",
    "morphe_viz_preset_sc_glass" to "SoundCloud Glass (Default)",
    "morphe_viz_preset_extera_std" to "Standard (ExteraGram)",
    "morphe_viz_preset_neon_lasers" to "Neon Lasers",
    "morphe_viz_preset_radial_cover" to "Radial Cover",
    "morphe_viz_reset_defaults" to "Reset to defaults",
    "morphe_viz_toast_reset" to "Visualizer settings reset",
    "morphe_viz_toast_applied" to "Applied preset: %1\$s",
    "morphe_viz_toast_copied" to "Preset code copied",
    "morphe_viz_toast_error" to "Error",
    "morphe_viz_toast_deleted" to "Preset deleted",
    "morphe_viz_toast_saved" to "Preset saved",
    "morphe_viz_toast_import_fail" to "Invalid preset code",
    "morphe_viz_section_appearance" to "Appearance",
    "morphe_viz_shape" to "Shape",
    "morphe_viz_shape_square" to "Square bars",
    "morphe_viz_shape_rounded" to "Rounded bars",
    "morphe_viz_shape_lasers" to "Lasers",
    "morphe_viz_shape_filled_wave" to "Filled wave",
    "morphe_viz_shape_wave" to "Wave",
    "morphe_viz_shape_radial" to "Radial",
    "morphe_viz_shape_circles" to "Floating circles",
    "morphe_viz_radial_mirror" to "Radial mirror",
    "morphe_viz_radial_mirror_sub" to "Symmetrical 360° reflection",
    "morphe_viz_radial_center" to "Radial center",
    "morphe_viz_radial_center_play" to "Play button",
    "morphe_viz_radial_center_pill" to "Capsule center",
    "morphe_viz_direction" to "Position",
    "morphe_viz_dir_bottom_in" to "Bottom inside",
    "morphe_viz_dir_top_in" to "Top inside",
    "morphe_viz_dir_center" to "Center",
    "morphe_viz_dir_bottom_out" to "Bottom outside",
    "morphe_viz_dir_top_out" to "Top outside",
    "morphe_viz_color_scheme" to "Color scheme",
    "morphe_viz_color_neon" to "Neon (Cyan → Purple)",
    "morphe_viz_color_lava" to "Lava (Red → Yellow)",
    "morphe_viz_color_sunset" to "Sunset (Pink → Orange)",
    "morphe_viz_color_emerald" to "Emerald (Green → Cyan)",
    "morphe_viz_color_white" to "White",
    "morphe_viz_color_theme" to "Theme accent",
    "morphe_viz_color_custom" to "Custom HEX / gradient",
    "morphe_viz_color_cover" to "Track cover colors",
    "morphe_viz_custom_hex" to "Custom HEX colors",
    "morphe_viz_custom_hex_hint" to "#FF007F or comma-separated colors",
    "morphe_viz_grad_orient" to "Gradient direction",
    "morphe_viz_grad_horiz" to "Horizontal",
    "morphe_viz_grad_vert" to "Vertical",
    "morphe_viz_grad_level" to "By volume level",
    "morphe_viz_grad_anim" to "Animated gradient",
    "morphe_viz_grad_anim_type" to "Animation type",
    "morphe_viz_grad_anim_shift" to "Continuous shift",
    "morphe_viz_grad_anim_pingpong" to "Ping-pong",
    "morphe_viz_grad_anim_rotate" to "Rotation",
    "morphe_viz_grad_speed" to "Cycle duration",
    "morphe_viz_grad_speed_sub" to "Lower = faster",
    "morphe_viz_max_height" to "Max height",
    "morphe_viz_section_beat" to "Beat pulse",
    "morphe_viz_beat_pulse" to "Beat pulse",
    "morphe_viz_beat_pulse_sub" to "Capsule flashes on rhythm hits",
    "morphe_viz_beat_source" to "Reacts to",
    "morphe_viz_beat_bass" to "Bass",
    "morphe_viz_beat_kick" to "Kick (35–120 Hz)",
    "morphe_viz_beat_snare" to "Snare",
    "morphe_viz_beat_hihat" to "Hi-hat (7–16 kHz)",
    "morphe_viz_beat_all" to "Overall loudness",
    "morphe_viz_beat_strength" to "Pulse strength",
    "morphe_viz_section_peaks" to "Peak hold",
    "morphe_viz_peak_hold" to "Show peaks",
    "morphe_viz_peak_hold_sub" to "Floating markers or wave envelope",
    "morphe_viz_peak_wave_line" to "Wave peak contour",
    "morphe_viz_peak_wave_line_sub" to "Connected glowing line above the wave",
    "morphe_viz_peak_drop" to "Peak fall speed",
    "morphe_viz_section_bloom" to "Glow (Bloom)",
    "morphe_viz_bloom" to "Enable glow",
    "morphe_viz_bloom_color" to "Glow color",
    "morphe_viz_bloom_color_bars" to "Bar / cover color",
    "morphe_viz_bloom_color_white" to "White",
    "morphe_viz_bloom_radius" to "Glow radius",
    "morphe_viz_bloom_alpha" to "Glow intensity",
    "morphe_viz_section_dsp" to "Audio processing",
    "morphe_viz_num_bars" to "Bar count",
    "morphe_viz_num_bars_sub" to "Spectrum detail",
    "morphe_viz_sensitivity" to "Sensitivity",
    "morphe_viz_preemphasis" to "High-freq preemphasis",
    "morphe_viz_preemphasis_sub" to "Boosts upper frequencies",
    "morphe_viz_tilt_max" to "Frequency tilt",
    "morphe_viz_tilt_max_sub" to "Lower = more bass emphasis",
    "morphe_viz_min_db" to "Dynamic floor",
    "morphe_viz_min_db_sub" to "dB threshold for bar baseline",
    "morphe_viz_attack_ms" to "Attack smoothing",
    "morphe_viz_attack_ms_sub" to "Rise responsiveness",
    "morphe_viz_release_ms" to "Release smoothing",
    "morphe_viz_release_ms_sub" to "Fall decay time",
    "morphe_viz_spatial_smooth" to "Spatial smoothing",
    "morphe_viz_spatial_smooth_sub" to "3-tap filter between adjacent points",
    "morphe_viz_silence_gate" to "Silence gate",
    "morphe_viz_silence_gate_sub" to "Smooth fade out during silence",
    "morphe_viz_idle" to "Idle animation",
    "morphe_viz_idle_off" to "Off",
    "morphe_viz_idle_sine" to "Sine wave",
    "morphe_viz_idle_pingpong" to "Ping-pong",
    "morphe_viz_idle_line" to "Underscores",
)

private val morpheSettingsResourcePatch = resourcePatch {
    execute {
        document("res/values/strings.xml").use { doc ->
            val nodes = doc.getElementsByTagName("string")
            val existing = HashSet<String>(nodes.length)
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                existing.add(el.getAttribute("name"))
            }
            for ((name, value) in BASE_MORPHE_STRINGS) {
                if (name in existing) continue
                val el = doc.createElement("string")
                el.setAttribute("name", name)
                el.textContent = value
                doc.documentElement.appendChild(el)
            }
        }
    }
}

/**
 * Rewrites a boolean stub in MorpheSettingsRegistry safely from scratch so d8 register
 * optimization cannot cause VerifyError.
 */
internal fun BytecodePatchContext.enableSettingsFeature(stubMethodName: String) {
    val mutableCls = mutableClassDefBy(SETTINGS_REGISTRY)
    val original = mutableCls.methods.singleOrNull {
        it.name == stubMethodName && it.parameterTypes.isEmpty() && it.returnType == "Z"
    } ?: throw PatchException("SoundCloud: MorpheSettingsRegistry.$stubMethodName()Z not found")

    val replacement = ImmutableMethod(
        SETTINGS_REGISTRY,
        stubMethodName,
        emptyList(),
        "Z",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(1),
    ).toMutable().apply {
        addInstructions(
            0,
            """
                const/4 v0, 0x1
                return v0
            """.trimIndent(),
        )
    }

    mutableCls.methods.remove(original)
    mutableCls.methods.add(replacement)
}

/**
 * Unnamed shared patch: hidden in Morphe Manager and runs automatically once whenever at least
 * one patch declares dependsOn(morpheSettingsPatch).
 */
internal val morpheSettingsPatch = bytecodePatch {
    compatibleWith(soundcloud)
    dependsOn(originalInput, morpheSettingsResourcePatch)
    extendWith("extensions/soundcloud.mpe")

    execute {
        // 1. Initialize MorphePrefs immediately after SoundCloudApplication.super.onCreate()
        //    (safe against R8 reusing p0 later in onCreate).
        val appCls = mutableClassDefByOrNull("Lcom/soundcloud/android/SoundCloudApplication;")
            ?: throw PatchException("SoundCloud: SoundCloudApplication not found")
        val appOnCreate = appCls.methods.singleOrNull {
            it.name == "onCreate" && it.parameterTypes.isEmpty() && it.returnType == "V"
        } ?: throw PatchException("SoundCloud: SoundCloudApplication.onCreate()V not found")

        val (superIdx, receiverReg) = appOnCreate.instructions.toList().mapIndexedNotNull { idx, ins ->
            if (ins.opcode != Opcode.INVOKE_SUPER && ins.opcode != Opcode.INVOKE_SUPER_RANGE) {
                return@mapIndexedNotNull null
            }
            val ref = (ins as? ReferenceInstruction)?.reference as? MethodReference
                ?: return@mapIndexedNotNull null
            if (ref.name != "onCreate" || ref.parameterTypes.isNotEmpty() || ref.returnType != "V") {
                return@mapIndexedNotNull null
            }
            val reg = when (ins) {
                is FiveRegisterInstruction -> ins.registerC
                is RegisterRangeInstruction -> ins.startRegister
                else -> return@mapIndexedNotNull null
            }
            idx to reg
        }.singleOrNull()
            ?: throw PatchException("SoundCloud: cannot identify SoundCloudApplication.super.onCreate()")

        appOnCreate.addInstructions(
            superIdx + 1,
            "invoke-static/range { v$receiverReg .. v$receiverReg }, $MORPHE_PREFS->init(Landroid/content/Context;)V",
        )

        // 2. Wrap SettingsFragment.onCreateView() return value to insert the "Patch settings" row.
        //    Replace every return-object instruction so jumps targeting return-object still run wrap().
        val settingsCls = mutableClassDefByOrNull("Lcom/soundcloud/android/settings/main/SettingsFragment;")
            ?: throw PatchException("SoundCloud: SettingsFragment not found")
        val onCreateView = settingsCls.methods.singleOrNull {
            it.name == "onCreateView" && it.returnType == VIEW_TYPE
        } ?: throw PatchException("SoundCloud: SettingsFragment.onCreateView()View not found")

        val exits = onCreateView.instructions.toList().mapIndexedNotNull { idx, ins ->
            if (ins.opcode == Opcode.RETURN_OBJECT) {
                idx to (ins as OneRegisterInstruction).registerA
            } else {
                null
            }
        }
        if (exits.isEmpty()) {
            throw PatchException("SoundCloud: no return-object in SettingsFragment.onCreateView")
        }

        for ((idx, reg) in exits.asReversed()) {
            if (reg > 255) {
                throw PatchException("SoundCloud: return register v$reg exceeds 8-bit move-result-object")
            }
            onCreateView.replaceInstruction(
                idx,
                "invoke-static/range { v$reg .. v$reg }, $SETTINGS_MENU->wrap($VIEW_TYPE)$VIEW_TYPE",
            )
            onCreateView.addInstructions(
                idx + 1,
                """
                    move-result-object v$reg
                    return-object v$reg
                """.trimIndent(),
            )
        }
    }
}