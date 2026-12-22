package patches.soundcloud

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.stringOption
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.BuilderInstruction
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference

private const val DYNAMIC_THEME_MANAGER = "Lnl/johninnl/soundcloud/DynamicCoverThemeManager;"
private const val COVER_PALETTE_TRACKER = "Lnl/johninnl/soundcloud/CoverPaletteTracker;"

private data class SdkHookTarget(
    val owner: String,
    val name: String,
    val params: List<String>,
    val returnType: String,
    val replacementRef: ImmutableMethodReference,
)

private val PALETTE_SDK_HOOKS = listOf(
    SdkHookTarget(
        owner = "Landroid/media/session/MediaSession;",
        name = "setMetadata",
        params = listOf("Landroid/media/MediaMetadata;"),
        returnType = "V",
        replacementRef = ImmutableMethodReference(
            COVER_PALETTE_TRACKER,
            "onSetMediaMetadata",
            listOf("Landroid/media/session/MediaSession;", "Landroid/media/MediaMetadata;"),
            "V",
        ),
    ),
    SdkHookTarget(
        owner = "Landroid/app/Notification\$Builder;",
        name = "setLargeIcon",
        params = listOf("Landroid/graphics/Bitmap;"),
        returnType = "Landroid/app/Notification\$Builder;",
        replacementRef = ImmutableMethodReference(
            COVER_PALETTE_TRACKER,
            "onSetLargeIcon",
            listOf("Landroid/app/Notification\$Builder;", "Landroid/graphics/Bitmap;"),
            "Landroid/app/Notification\$Builder;",
        ),
    ),
    SdkHookTarget(
        owner = "Landroid/app/Notification\$Builder;",
        name = "setLargeIcon",
        params = listOf("Landroid/graphics/drawable/Icon;"),
        returnType = "Landroid/app/Notification\$Builder;",
        replacementRef = ImmutableMethodReference(
            COVER_PALETTE_TRACKER,
            "onSetLargeIconIcon",
            listOf("Landroid/app/Notification\$Builder;", "Landroid/graphics/drawable/Icon;"),
            "Landroid/app/Notification\$Builder;",
        ),
    ),
)

private val CANVAS_SDK_HOOKS = listOf(
    SdkHookTarget(
        owner = "Landroid/graphics/Canvas;",
        name = "drawRect",
        params = listOf("F", "F", "F", "F", "Landroid/graphics/Paint;"),
        returnType = "V",
        replacementRef = ImmutableMethodReference(
            DYNAMIC_THEME_MANAGER,
            "onDrawRect",
            listOf("Landroid/graphics/Canvas;", "F", "F", "F", "F", "Landroid/graphics/Paint;"),
            "V",
        ),
    ),
)

private fun MutableClass.replaceStaticStub(
    name: String,
    returnType: String,
    bodySmali: String,
) {
    val existing = methods.firstOrNull {
        it.name == name && it.parameters.isEmpty() && it.returnType == returnType
    } ?: throw PatchException("Stub method $type->$name()$returnType not found.")
    methods.remove(existing)

    val rebuilt = ImmutableMethod(
        type,
        name,
        emptyList(),
        returnType,
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(1),
    ).toMutable()
    rebuilt.addInstructions(0, bodySmali.trimIndent())
    methods.add(rebuilt)
}

private fun BytecodePatchContext.hookApplicationOnCreate() {
    val knownRoots = setOf(
        "Landroid/app/Application;",
        "Landroidx/multidex/MultiDexApplication;",
        "Lcom/google/android/play/core/splitcompat/SplitCompatApplication;",
    )
    val superMap = HashMap<String, String?>()
    classDefForEach { cls ->
        superMap[cls.type] = cls.superclass
    }

    fun extendsApplication(type: String): Boolean {
        var cur: String? = type
        var guard = 0
        while (cur != null && guard++ < 16) {
            if (cur in knownRoots) return true
            cur = superMap[cur]
        }
        return false
    }

    val targets = ArrayList<String>()
    classDefForEach { cls ->
        val type = cls.type
        if (type.startsWith("Lnl/johninnl/soundcloud/")
            || type.startsWith("Landroid/")
            || type.startsWith("Landroidx/")
            || type.startsWith("Lcom/google/")
        ) return@classDefForEach

        if (!extendsApplication(type)) return@classDefForEach

        val hasOnCreate = cls.methods.any { m ->
            m.name == "onCreate"
                && m.parameters.isEmpty()
                && m.returnType == "V"
                && !AccessFlags.STATIC.isSet(m.accessFlags)
                && m.implementation != null
        }
        if (hasOnCreate) targets.add(type)
    }

    var hooked = 0
    for (type in targets) {
        val mutable = mutableClassDefByOrNull(type) ?: continue
        val onCreate = mutable.methods.firstOrNull { m ->
            m.name == "onCreate"
                && m.parameters.isEmpty()
                && m.returnType == "V"
                && !AccessFlags.STATIC.isSet(m.accessFlags)
                && m.implementation != null
        } ?: continue
        onCreate.addInstructions(
            0,
            "invoke-static/range { p0 .. p0 }, $DYNAMIC_THEME_MANAGER->init(Landroid/app/Application;)V",
        )
        hooked++
    }

    if (hooked == 0) {
        throw PatchException("Could not locate Application.onCreate() to initialize DynamicCoverThemeManager.")
    }
}

private fun BytecodePatchContext.replaceVirtualCalls(
    hooks: List<SdkHookTarget>,
    skipAndroidX: Boolean,
    allowSupportMedia: Boolean,
    alreadyHookedCheck: (MethodReference) -> Boolean,
    errorMessage: String,
) {
    val targetClassTypes = ArrayList<String>()
    var alreadyHooked = false

    classDefForEach { cls ->
        val type = cls.type
        if (type.startsWith("Lnl/johninnl/soundcloud/")) return@classDefForEach
        if (skipAndroidX && type.startsWith("Landroidx/")) return@classDefForEach
        if (type.startsWith("Landroid/") && !(allowSupportMedia && type.startsWith("Landroid/support/v4/media/"))) {
            return@classDefForEach
        }

        var classNeedsPatch = false
        for (method in cls.methods) {
            val impl = method.implementation ?: continue
            for (insn in impl.instructions) {
                val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                if (alreadyHookedCheck(ref)) {
                    alreadyHooked = true
                }
                val op = insn.opcode
                if (op != Opcode.INVOKE_VIRTUAL && op != Opcode.INVOKE_VIRTUAL_RANGE) continue
                val matches = hooks.any { hook ->
                    ref.definingClass == hook.owner
                        && ref.name == hook.name
                        && ref.returnType == hook.returnType
                        && ref.parameterTypes == hook.params
                }
                if (matches) {
                    classNeedsPatch = true
                    break
                }
            }
            if (classNeedsPatch) break
        }
        if (classNeedsPatch) targetClassTypes.add(type)
    }

    var replacedCount = 0
    for (type in targetClassTypes) {
        val mutableClass = mutableClassDefByOrNull(type) ?: continue
        for (method in mutableClass.methods) {
            if (method.implementation == null) continue
            val insns = method.instructions.toList()
            val replacements = ArrayList<Pair<Int, BuilderInstruction>>()

            for ((idx, insn) in insns.withIndex()) {
                val op = insn.opcode
                if (op != Opcode.INVOKE_VIRTUAL && op != Opcode.INVOKE_VIRTUAL_RANGE) continue
                val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                val hook = hooks.firstOrNull { h ->
                    ref.definingClass == h.owner
                        && ref.name == h.name
                        && ref.returnType == h.returnType
                        && ref.parameterTypes == h.params
                } ?: continue

                val newInsn: BuilderInstruction = if (op == Opcode.INVOKE_VIRTUAL) {
                    val five = insn as? FiveRegisterInstruction ?: continue
                    BuilderInstruction35c(
                        Opcode.INVOKE_STATIC,
                        five.registerCount,
                        five.registerC,
                        five.registerD,
                        five.registerE,
                        five.registerF,
                        five.registerG,
                        hook.replacementRef,
                    )
                } else {
                    val range = insn as? RegisterRangeInstruction ?: continue
                    BuilderInstruction3rc(
                        Opcode.INVOKE_STATIC_RANGE,
                        range.startRegister,
                        range.registerCount,
                        hook.replacementRef,
                    )
                }
                replacements.add(idx to newInsn)
            }

            for ((idx, newInsn) in replacements) {
                method.replaceInstruction(idx, newInsn)
                replacedCount++
            }
        }
    }

    if (replacedCount == 0 && !alreadyHooked) {
        throw PatchException(errorMessage)
    }
}

@Suppress("unused")
val dynamicCoverThemePatch = bytecodePatch(
    name = "Dynamic cover theme",
    description = "Dynamically tints the app background, Compose screens, bars, and player surfaces with a smooth animated gradient extracted from the currently playing track's cover art.",
    default = false,
) {
    compatibleWith(soundcloud)
    category(INTERFACE)
    dependsOn(originalInput)
    extendWith("extensions/soundcloud.mpe")

    val gradientStyleOption = stringOption(
        key = "gradientStyle",
        default = "full",
        values = mapOf(
            "Full gradient" to "full",
            "AMOLED fade (black bottom)" to "amoled",
            "Subtle tint" to "subtle",
        ),
        title = "Gradient style",
        description = "Controls how strongly the cover art gradient blends into dark theme backgrounds.",
        required = true,
    ) { it != null && it in setOf("full", "amoled", "subtle") }

    val transitionSpeedOption = stringOption(
        key = "transitionSpeed",
        default = "650",
        values = mapOf(
            "Fast (350 ms)" to "350",
            "Smooth (650 ms)" to "650",
            "Slow (1100 ms)" to "1100",
        ),
        title = "Transition speed",
        description = "Duration of the smooth color crossfade when switching tracks.",
        required = true,
    ) {
        val ms = it?.trim()?.toIntOrNull()
        ms != null && ms in 100..3000
    }

    val tintLightModeOption = booleanOption(
        key = "tintLightMode",
        default = true,
        title = "Tint light theme",
        description = "Apply soft pastel cover gradients when SoundCloud uses the light theme.",
    )

    val waitForPlaybackOption = booleanOption(
        key = "waitForPlayback",
        default = true,
        title = "Keep default theme until playback",
        description = "Wait until the first track plays before fading from the default or AMOLED background into the cover gradient.",
    )

    execute {
        val style = gradientStyleOption.value?.trim()?.takeIf { it in setOf("full", "amoled", "subtle") } ?: "full"
        val transitionMs = transitionSpeedOption.value?.trim()?.toIntOrNull()?.coerceIn(100, 3000) ?: 650
        val tintLight = tintLightModeOption.value ?: true
        val waitForPlayback = waitForPlaybackOption.value ?: true

        val managerClass = mutableClassDefBy(DYNAMIC_THEME_MANAGER)
        managerClass.replaceStaticStub("isEnabled", "Z", "const/4 v0, 0x1\nreturn v0")
        managerClass.replaceStaticStub("getGradientStyle", "Ljava/lang/String;", "const-string v0, \"$style\"\nreturn-object v0")
        managerClass.replaceStaticStub("getTransitionMs", "I", "const v0, $transitionMs\nreturn v0")
        managerClass.replaceStaticStub("shouldTintLightTheme", "Z", "const/4 v0, ${if (tintLight) "0x1" else "0x0"}\nreturn v0")
        managerClass.replaceStaticStub("shouldWaitForPlayback", "Z", "const/4 v0, ${if (waitForPlayback) "0x1" else "0x0"}\nreturn v0")

        // 1) Palette extraction hooks (keep android/support/v4/media/ for MediaSessionCompat).
        replaceVirtualCalls(
            hooks = PALETTE_SDK_HOOKS,
            skipAndroidX = true,
            allowSupportMedia = true,
            alreadyHookedCheck = { ref ->
                ref.definingClass == COVER_PALETTE_TRACKER && ref.name == "onSetMediaMetadata"
            },
            errorMessage = "Could not hook MediaSession.setMetadata or Notification.Builder.setLargeIcon.",
        )

        // 2) Full-screen Canvas.drawRect hook (do NOT skip Landroidx/ so Compose AndroidCanvas is caught even if un-obfuscated).
        replaceVirtualCalls(
            hooks = CANVAS_SDK_HOOKS,
            skipAndroidX = false,
            allowSupportMedia = false,
            alreadyHookedCheck = { ref ->
                ref.definingClass == DYNAMIC_THEME_MANAGER && ref.name == "onDrawRect"
            },
            errorMessage = "Could not hook Canvas.drawRect for Jetpack Compose backgrounds.",
        )

        // 3) Bootstrap lifecycle callbacks on Application.onCreate().
        hookApplicationOnCreate()
    }
}