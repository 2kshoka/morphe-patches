package patches.soundcloud

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import patches.shared.uniqueMatch

private const val LIQUID_GLASS_HOOK = "Lnl/johninnl/soundcloud/LiquidGlassTabBar;"
private const val PLAY_PAUSE_BTN = "Lcom/soundcloud/android/player/ui/PlayPauseButton;"
private const val PLAY_STATE_PLAYING =
    "Lcom/soundcloud/android/ui/components/compose/buttons/PlayButtonState\$Playing;"

@Suppress("unused")
val liquidGlassTabBarPatch = bytecodePatch(
    name = "Liquid glass tab bar",
    description = "Replaces SoundCloud's bottom navigation bar and mini-player with a full-width Liquid Glass bar featuring real-time backdrop blur, refraction and RGB dispersion.",
    default = false,
) {
    compatibleWith(soundcloud)
    category(INTERFACE)
    dependsOn(originalInput)
    extendWith("extensions/soundcloud.mpe")

    execute {
        listOf(
            "Lcom/soundcloud/android/ui/components/navigations/BottomTabBarRestyle;",
            "Lcom/soundcloud/android/ui/components/navigations/BottomTabBar;",
        ).forEach { targetClass ->
            Fingerprint(
                definingClass = targetClass,
                name = "<init>",
                parameters = listOf("Landroid/content/Context;", "Landroid/util/AttributeSet;", "I"),
            ).uniqueMatch().method.apply {
                val returnIdx = instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID }
                require(returnIdx >= 0) { "$targetClass.<init> has no return-void" }
                addInstructions(
                    returnIdx,
                    "invoke-static {p0}, $LIQUID_GLASS_HOOK->attach(Landroid/view/View;)V",
                )
            }
        }

        // Capture ordered NavigationModel targets so tab icons match regardless of language or hidden items.
        Fingerprint(
            definingClass = "Lcom/soundcloud/android/foundation/navigation/NavigationModel;",
            name = "<init>",
            parameters = listOf("Ljava/util/List;"),
        ).uniqueMatch().method.apply {
            val returnIdx = instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID }
            require(returnIdx >= 0) { "NavigationModel.<init> has no return-void" }
            addInstructions(
                returnIdx,
                "invoke-static/range {p1 .. p1}, $LIQUID_GLASS_HOOK->onNavigationItems(Ljava/util/List;)V",
            )
        }

        // Bridge PlayPauseButton state, enabled flag and progress to the native Liquid Glass morph drawable.
        val playPauseClass = mutableClassDefBy(PLAY_PAUSE_BTN)
        val playStateMethod = playPauseClass.methods.singleOrNull { m ->
            m.returnType == "V" &&
                m.parameterTypes.map(CharSequence::toString) == listOf("Ljava/lang/String;", "Z") &&
                m.implementation?.instructions?.any { insn ->
                    val ref = (insn as? ReferenceInstruction)?.reference
                    (ref as? FieldReference)?.definingClass == PLAY_STATE_PLAYING ||
                        (ref as? TypeReference)?.type == PLAY_STATE_PLAYING
                } == true
        } ?: throw PatchException("PlayPauseButton playing-state updater method not found")
        playStateMethod.addInstructions(
            0,
            "invoke-static {p0, p2}, $LIQUID_GLASS_HOOK->onMiniPlayPauseState(Landroid/view/View;Z)V",
        )

        Fingerprint(
            definingClass = PLAY_PAUSE_BTN,
            name = "setEnabled",
            returnType = "V",
            parameters = listOf("Z"),
        ).uniqueMatch().method.addInstructions(
            0,
            "invoke-static/range {p0 .. p1}, $LIQUID_GLASS_HOOK->onMiniPlayPauseEnabled(Landroid/view/View;Z)V",
        )

        val progressMethod = playPauseClass.methods.singleOrNull { m ->
            m.returnType == "V" &&
                m.parameterTypes.map(CharSequence::toString) == listOf("F")
        } ?: throw PatchException("PlayPauseButton progress setter method not found")
        progressMethod.addInstructions(
            0,
            "invoke-static/range {p0 .. p1}, $LIQUID_GLASS_HOOK->onMiniPlayPauseProgress(Landroid/view/View;F)V",
        )
    }
}