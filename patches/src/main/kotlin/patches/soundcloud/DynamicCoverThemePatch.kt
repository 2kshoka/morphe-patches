package patches.soundcloud

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.BuilderInstruction
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference

private const val DYNAMIC_THEME_MANAGER = "Lnl/johninnl/soundcloud/DynamicCoverThemeManager;"
private const val CUSTOM_FONT_MANAGER = "Lnl/johninnl/soundcloud/CustomFontManager;"
private const val COVER_PALETTE_TRACKER = "Lnl/johninnl/soundcloud/CoverPaletteTracker;"
private const val TOGGLE_BTN = "Lcom/soundcloud/android/ui/components/buttons/ToggleActionButton;"
private const val TOGGLE_STATE = "Lcom/soundcloud/android/ui/components/buttons/ToggleActionButton\$ViewState;"
private const val TOGGLE_TYPE = "Lcom/soundcloud/android/ui/components/buttons/ToggleActionButton\$Type;"
private const val WAVEFORM_VIEW = "Lcom/soundcloud/android/player/progress/waveform/WaveformView;"
private const val APPCOMPAT_RES = "Landroidx/appcompat/content/res/AppCompatResources;"

private const val COMPOSER = "Landroidx/compose/runtime/Composer;"
private const val STATE = "Landroidx/compose/runtime/State;"
private const val MUTABLE_STATE = "Landroidx/compose/runtime/MutableState;"
private const val MUTABLE_LONG_STATE = "Landroidx/compose/runtime/MutableLongState;"
private const val MUTATION_POLICY = "Landroidx/compose/runtime/SnapshotMutationPolicy;"
private const val COMPOSE_COLOR = "Landroidx/compose/ui/graphics/Color;"
private const val COLOR_RESOURCES_KT = "Landroidx/compose/ui/res/ColorResources_androidKt;"
private const val MATERIAL_THEME = "Landroidx/compose/material/MaterialTheme;"
private const val MATERIAL_COLORS = "Landroidx/compose/material/Colors;"
private const val SOUNDCLOUD_THEME_KT = "Lcom/soundcloud/android/ui/components/compose/ThemeKt;"
private const val SOUNDCLOUD_COLORS = "Lcom/soundcloud/android/ui/components/compose/Colors;"

private data class SdkHookTarget(
    val owner: String,
    val name: String,
    val params: List<String>,
    val returnType: String,
    val replacementRef: ImmutableMethodReference,
)

private data class ResolvedMethod(val owner: String, val name: String, val isInterface: Boolean) {
    val invokeOp: String get() = if (isInterface) "invoke-interface" else "invoke-virtual"
}

private val PALETTE_SDK_HOOKS = listOf(
    SdkHookTarget(
        "Landroid/media/session/MediaSession;", "setMetadata", listOf("Landroid/media/MediaMetadata;"), "V",
        ImmutableMethodReference(COVER_PALETTE_TRACKER, "onSetMediaMetadata", listOf("Landroid/media/session/MediaSession;", "Landroid/media/MediaMetadata;"), "V"),
    ),
    SdkHookTarget(
        "Landroid/app/Notification\$Builder;", "setLargeIcon", listOf("Landroid/graphics/Bitmap;"), "Landroid/app/Notification\$Builder;",
        ImmutableMethodReference(COVER_PALETTE_TRACKER, "onSetLargeIcon", listOf("Landroid/app/Notification\$Builder;", "Landroid/graphics/Bitmap;"), "Landroid/app/Notification\$Builder;"),
    ),
    SdkHookTarget(
        "Landroid/app/Notification\$Builder;", "setLargeIcon", listOf("Landroid/graphics/drawable/Icon;"), "Landroid/app/Notification\$Builder;",
        ImmutableMethodReference(COVER_PALETTE_TRACKER, "onSetLargeIconIcon", listOf("Landroid/app/Notification\$Builder;", "Landroid/graphics/drawable/Icon;"), "Landroid/app/Notification\$Builder;"),
    ),
)

private val COLOR_SDK_HOOKS = listOf(
    SdkHookTarget(
        "Landroid/content/Context;", "getColor", listOf("I"), "I",
        ImmutableMethodReference(DYNAMIC_THEME_MANAGER, "filterContextColor", listOf("Landroid/content/Context;", "I"), "I"),
    ),
    SdkHookTarget(
        "Landroid/content/res/Resources;", "getColor", listOf("I"), "I",
        ImmutableMethodReference(DYNAMIC_THEME_MANAGER, "filterResourcesColor", listOf("Landroid/content/res/Resources;", "I"), "I"),
    ),
    SdkHookTarget(
        "Landroid/content/res/Resources;", "getColor", listOf("I", "Landroid/content/res/Resources\$Theme;"), "I",
        ImmutableMethodReference(DYNAMIC_THEME_MANAGER, "filterResourcesColorThemed", listOf("Landroid/content/res/Resources;", "I", "Landroid/content/res/Resources\$Theme;"), "I"),
    ),
    SdkHookTarget(
        owner = "Landroid/content/Context;",
        name = "getColorStateList",
        params = listOf("I"),
        returnType = "Landroid/content/res/ColorStateList;",
        replacementRef = ImmutableMethodReference(
            DYNAMIC_THEME_MANAGER,
            "filterContextColorStateList",
            listOf("Landroid/content/Context;", "I"),
            "Landroid/content/res/ColorStateList;",
        ),
    ),
    SdkHookTarget(
        owner = "Landroid/content/res/Resources;",
        name = "getColorStateList",
        params = listOf("I"),
        returnType = "Landroid/content/res/ColorStateList;",
        replacementRef = ImmutableMethodReference(
            DYNAMIC_THEME_MANAGER,
            "filterResourcesColorStateList",
            listOf("Landroid/content/res/Resources;", "I"),
            "Landroid/content/res/ColorStateList;",
        ),
    ),
    SdkHookTarget(
        owner = "Landroid/content/res/Resources;",
        name = "getColorStateList",
        params = listOf("I", "Landroid/content/res/Resources\$Theme;"),
        returnType = "Landroid/content/res/ColorStateList;",
        replacementRef = ImmutableMethodReference(
            DYNAMIC_THEME_MANAGER,
            "filterResourcesColorStateListThemed",
            listOf("Landroid/content/res/Resources;", "I", "Landroid/content/res/Resources\$Theme;"),
            "Landroid/content/res/ColorStateList;",
        ),
    ),
    SdkHookTarget(
        owner = "Landroid/content/res/TypedArray;",
        name = "getColor",
        params = listOf("I", "I"),
        returnType = "I",
        replacementRef = ImmutableMethodReference(
            DYNAMIC_THEME_MANAGER,
            "filterTypedArrayColor",
            listOf("Landroid/content/res/TypedArray;", "I", "I"),
            "I",
        ),
    ),
    SdkHookTarget(
        owner = "Landroid/content/res/TypedArray;",
        name = "getColorStateList",
        params = listOf("I"),
        returnType = "Landroid/content/res/ColorStateList;",
        replacementRef = ImmutableMethodReference(
            DYNAMIC_THEME_MANAGER,
            "filterTypedArrayColorStateList",
            listOf("Landroid/content/res/TypedArray;", "I"),
            "Landroid/content/res/ColorStateList;",
        ),
    ),
)

private val FONT_TYPEFACE_HOOKS = listOf(
    SdkHookTarget(
        "Landroid/graphics/Paint;", "setTypeface", listOf("Landroid/graphics/Typeface;"), "Landroid/graphics/Typeface;",
        ImmutableMethodReference(CUSTOM_FONT_MANAGER, "filterSetTypeface", listOf("Landroid/graphics/Paint;", "Landroid/graphics/Typeface;"), "Landroid/graphics/Typeface;"),
    ),
    // TextPaint call sites name TextPaint as the owner, so they need their own entry.
    SdkHookTarget(
        "Landroid/text/TextPaint;", "setTypeface", listOf("Landroid/graphics/Typeface;"), "Landroid/graphics/Typeface;",
        ImmutableMethodReference(CUSTOM_FONT_MANAGER, "filterSetTypeface", listOf("Landroid/graphics/Paint;", "Landroid/graphics/Typeface;"), "Landroid/graphics/Typeface;"),
    ),
)

private val COMPOSE_TEXT_SIZE_HOOKS = listOf(
    SdkHookTarget(
        "Landroid/graphics/Paint;", "setTextSize", listOf("F"), "V",
        ImmutableMethodReference(CUSTOM_FONT_MANAGER, "filterComposeTextSize", listOf("Landroid/graphics/Paint;", "F"), "V"),
    ),
    // TextPaint call sites name TextPaint as the owner, so they need their own entry.
    SdkHookTarget(
        "Landroid/text/TextPaint;", "setTextSize", listOf("F"), "V",
        ImmutableMethodReference(CUSTOM_FONT_MANAGER, "filterComposeTextSize", listOf("Landroid/graphics/Paint;", "F"), "V"),
    ),
)

private fun MutableClass.replaceStaticStub(name: String, params: List<String>, returnType: String, registerCount: Int, bodySmali: String) {
    val existing = methods.firstOrNull {
        it.name == name && it.parameters.map { p -> p.type } == params && it.returnType == returnType
    } ?: throw PatchException("Stub method $type->$name(${params.joinToString("")})$returnType not found.")
    val immutableParams = existing.parameters.map { ImmutableMethodParameter(it.type, it.annotations, it.name) }
    methods.remove(existing)
    val rebuilt = ImmutableMethod(
        type, name, immutableParams, returnType,
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null, null, MutableMethodImplementation(registerCount),
    ).toMutable()
    rebuilt.addInstructions(0, bodySmali.trimIndent())
    methods.add(rebuilt)
}

private fun BytecodePatchContext.buildInheritanceMap(): Map<String, Pair<String?, List<String>>> {
    val map = HashMap<String, Pair<String?, List<String>>>()
    classDefForEach { cls -> map[cls.type] = cls.superclass to cls.interfaces.toList() }
    return map
}

private fun implementsOrExtends(type: String, target: String, inheritance: Map<String, Pair<String?, List<String>>>): Boolean {
    val stack = ArrayDeque<String>()
    val visited = HashSet<String>()
    stack.add(type)
    while (stack.isNotEmpty()) {
        val cur = stack.removeLast()
        if (!visited.add(cur)) continue
        if (cur == target) return true
        val entry = inheritance[cur] ?: continue
        entry.first?.let { stack.add(it) }
        for (iface in entry.second) stack.add(iface)
    }
    return false
}

private fun BytecodePatchContext.findMethodInHierarchy(
    startType: String,
    inheritance: Map<String, Pair<String?, List<String>>>,
    preferred: (owner: String, method: Method) -> Boolean,
    fallback: (owner: String, method: Method) -> Boolean,
): ResolvedMethod? {
    val ordered = ArrayList<String>()
    val queue = ArrayDeque<String>()
    val visited = HashSet<String>()
    queue.add(startType)
    while (queue.isNotEmpty()) {
        val cur = queue.removeFirst()
        if (!visited.add(cur)) continue
        ordered.add(cur)
        val entry = inheritance[cur] ?: continue
        entry.first?.let { if (it != "Ljava/lang/Object;") queue.add(it) }
        for (iface in entry.second) queue.add(iface)
    }
    for (owner in ordered) {
        val cls = mutableClassDefByOrNull(owner) ?: continue
        val m = cls.methods.firstOrNull { !AccessFlags.STATIC.isSet(it.accessFlags) && preferred(owner, it) }
        if (m != null) return ResolvedMethod(owner, m.name, AccessFlags.INTERFACE.isSet(cls.accessFlags))
    }
    for (owner in ordered) {
        val cls = mutableClassDefByOrNull(owner) ?: continue
        val m = cls.methods.firstOrNull { !AccessFlags.STATIC.isSet(it.accessFlags) && fallback(owner, it) }
        if (m != null) return ResolvedMethod(owner, m.name, AccessFlags.INTERFACE.isSet(cls.accessFlags))
    }
    return null
}

private fun BytecodePatchContext.wireComposeInteropStubs(managerClass: MutableClass, inheritance: Map<String, Pair<String?, List<String>>>) {
    if (mutableClassDefByOrNull(MUTABLE_STATE) == null) throw PatchException("Compose class $MUTABLE_STATE not found.")

    val getValueMethod = findMethodInHierarchy(
        MUTABLE_STATE, inheritance,
        preferred = { _, m -> m.name == "getValue" && m.parameters.isEmpty() && m.returnType == "Ljava/lang/Object;" },
        fallback = { owner, m -> owner == STATE && m.parameters.isEmpty() && m.returnType == "Ljava/lang/Object;" },
    ) ?: findMethodInHierarchy(
        MUTABLE_STATE, inheritance,
        preferred = { _, m -> m.parameters.isEmpty() && m.returnType == "Ljava/lang/Object;" && m.name != "component1" && m.name != "toString" && m.name != "clone" },
        fallback = { _, m -> m.parameters.isEmpty() && m.returnType == "Ljava/lang/Object;" && m.name != "toString" },
    ) ?: throw PatchException("Could not find MutableState/State.getValue().")

    val setValueMethod = findMethodInHierarchy(
        MUTABLE_STATE, inheritance,
        preferred = { _, m -> m.name == "setValue" && m.parameters.size == 1 && m.parameters[0].type == "Ljava/lang/Object;" && m.returnType == "V" },
        fallback = { _, m -> m.parameters.size == 1 && m.parameters[0].type == "Ljava/lang/Object;" && m.returnType == "V" },
    ) ?: throw PatchException("Could not find MutableState.setValue(Object).")

    managerClass.replaceStaticStub("isMutableState", listOf("Ljava/lang/Object;"), "Z", 2, "instance-of v0, p0, $MUTABLE_STATE\nreturn v0")
    managerClass.replaceStaticStub(
        "readMutableState", listOf("Ljava/lang/Object;"), "Ljava/lang/Object;", 2,
        """
            check-cast p0, $MUTABLE_STATE
            ${getValueMethod.invokeOp} {p0}, ${getValueMethod.owner}->${getValueMethod.name}()Ljava/lang/Object;
            move-result-object v0
            return-object v0
        """,
    )
    managerClass.replaceStaticStub(
        "writeMutableState", listOf("Ljava/lang/Object;", "Ljava/lang/Object;"), "V", 2,
        """
            check-cast p0, $MUTABLE_STATE
            ${setValueMethod.invokeOp} {p0, p1}, ${setValueMethod.owner}->${setValueMethod.name}(Ljava/lang/Object;)V
            return-void
        """,
    )

    val colorCls = mutableClassDefByOrNull(COMPOSE_COLOR) ?: throw PatchException("Compose class $COMPOSE_COLOR not found.")
    val boxMethod = colorCls.methods.firstOrNull {
        it.name == "box-impl" && AccessFlags.STATIC.isSet(it.accessFlags) && it.parameters.size == 1 && it.parameters[0].type == "J" && it.returnType == COMPOSE_COLOR
    } ?: colorCls.methods.firstOrNull {
        AccessFlags.STATIC.isSet(it.accessFlags) && it.parameters.size == 1 && it.parameters[0].type == "J" && it.returnType == COMPOSE_COLOR
    } ?: throw PatchException("Could not find Color.box-impl(J).")

    val unboxMethod = colorCls.methods.firstOrNull {
        it.name == "unbox-impl" && !AccessFlags.STATIC.isSet(it.accessFlags) && it.parameters.isEmpty() && it.returnType == "J"
    } ?: colorCls.methods.firstOrNull {
        !AccessFlags.STATIC.isSet(it.accessFlags) && it.parameters.isEmpty() && it.returnType == "J"
    }
    val colorValueField = if (unboxMethod == null) {
        colorCls.fields.firstOrNull { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == "J" }
            ?: throw PatchException("Could not find Color.unbox-impl() or backing long field.")
    } else null

    managerClass.replaceStaticStub(
        "boxComposeColor", listOf("J"), "Ljava/lang/Object;", 3,
        "invoke-static {p0, p1}, $COMPOSE_COLOR->${boxMethod.name}(J)$COMPOSE_COLOR\nmove-result-object v0\nreturn-object v0",
    )
    val unboxRead = if (unboxMethod != null) {
        "invoke-virtual {p0}, $COMPOSE_COLOR->${unboxMethod.name}()J\nmove-result-wide v0"
    } else {
        "iget-wide v0, p0, $COMPOSE_COLOR->${colorValueField!!.name}:J"
    }
    managerClass.replaceStaticStub(
        "unboxComposeColor", listOf("Ljava/lang/Object;"), "J", 4,
        "instance-of v0, p0, $COMPOSE_COLOR\nif-eqz v0, :not_color\ncheck-cast p0, $COMPOSE_COLOR\n$unboxRead\nreturn-wide v0\n:not_color\nconst-wide/16 v0, -0x1\nreturn-wide v0",
    )

    if (mutableClassDefByOrNull(MUTABLE_LONG_STATE) != null) {
        val getLong = findMethodInHierarchy(
            MUTABLE_LONG_STATE, inheritance,
            preferred = { _, m -> m.name == "getLongValue" && m.parameters.isEmpty() && m.returnType == "J" },
            fallback = { _, m -> m.parameters.isEmpty() && m.returnType == "J" },
        )
        val setLong = findMethodInHierarchy(
            MUTABLE_LONG_STATE, inheritance,
            preferred = { _, m -> m.name == "setLongValue" && m.parameters.size == 1 && m.parameters[0].type == "J" && m.returnType == "V" },
            fallback = { _, m -> m.parameters.size == 1 && m.parameters[0].type == "J" && m.returnType == "V" },
        )
        var longFactory: Pair<String, String>? = null
        var longCtor: String? = null
        classDefForEach { cls ->
            if (!cls.type.startsWith("Landroidx/compose/runtime/")) return@classDefForEach
            if (longFactory == null) {
                cls.methods.firstOrNull {
                    AccessFlags.PUBLIC.isSet(it.accessFlags) && AccessFlags.STATIC.isSet(it.accessFlags)
                        && it.parameters.size == 1 && it.parameters[0].type == "J" && it.returnType == MUTABLE_LONG_STATE
                }?.let { longFactory = cls.type to it.name }
            }
            if (longCtor == null && !AccessFlags.ABSTRACT.isSet(cls.accessFlags) && !AccessFlags.INTERFACE.isSet(cls.accessFlags)
                && implementsOrExtends(cls.type, MUTABLE_LONG_STATE, inheritance)
            ) {
                cls.methods.firstOrNull { it.name == "<init>" && AccessFlags.PUBLIC.isSet(it.accessFlags) && it.parameters.size == 1 && it.parameters[0].type == "J" }
                    ?.let { longCtor = cls.type }
            }
        }
        if (getLong != null && setLong != null && (longFactory != null || longCtor != null)) {
            val createBody = if (longFactory != null) {
                val (o, n) = longFactory!!
                "invoke-static {p0, p1}, $o->$n(J)$MUTABLE_LONG_STATE\nmove-result-object v0\nreturn-object v0"
            } else {
                val c = longCtor!!
                "new-instance v0, $c\ninvoke-direct {v0, p0, p1}, $c-><init>(J)V\nreturn-object v0"
            }
            managerClass.replaceStaticStub("createComposeColorState", listOf("J"), "Ljava/lang/Object;", 4, createBody)
            managerClass.replaceStaticStub("readComposeColorState", listOf("Ljava/lang/Object;"), "J", 4, "check-cast p0, $MUTABLE_LONG_STATE\n${getLong.invokeOp} {p0}, ${getLong.owner}->${getLong.name}()J\nmove-result-wide v0\nreturn-wide v0")
            managerClass.replaceStaticStub("writeComposeColorState", listOf("Ljava/lang/Object;", "J"), "V", 4, "check-cast p0, $MUTABLE_LONG_STATE\n${setLong.invokeOp} {p0, p1, p2}, ${setLong.owner}->${setLong.name}(J)V\nreturn-void")
            return
        }
    }

    var policyGetter: Pair<String, String>? = null
    var policyScore = -1
    var stateFactory: Pair<String, String>? = null
    var stateCtor: String? = null
    classDefForEach { cls ->
        if (!cls.type.startsWith("Landroidx/compose/runtime/")) return@classDefForEach
        for (m in cls.methods) {
            if (AccessFlags.PUBLIC.isSet(m.accessFlags) && AccessFlags.STATIC.isSet(m.accessFlags)) {
                if (m.parameters.isEmpty() && m.returnType == MUTATION_POLICY) {
                    val score = when {
                        m.name.lowercase().contains("structural") -> 3
                        m.implementation?.instructions?.any { insn ->
                            val r = (insn as? ReferenceInstruction)?.reference as? MethodReference
                            r?.name == "areEqual" || r?.name == "equals"
                        } == true -> 2
                        else -> 1
                    }
                    if (score > policyScore) { policyScore = score; policyGetter = cls.type to m.name }
                }
                if (stateFactory == null && m.parameters.size == 2 && m.parameters[0].type == "Ljava/lang/Object;" && m.parameters[1].type == MUTATION_POLICY && m.returnType == MUTABLE_STATE) {
                    stateFactory = cls.type to m.name
                }
            }
        }
        if (stateCtor == null && !AccessFlags.ABSTRACT.isSet(cls.accessFlags) && !AccessFlags.INTERFACE.isSet(cls.accessFlags)
            && implementsOrExtends(cls.type, MUTABLE_STATE, inheritance)
        ) {
            if (cls.methods.any { it.name == "<init>" && AccessFlags.PUBLIC.isSet(it.accessFlags) && it.parameters.size == 2 && it.parameters[0].type == "Ljava/lang/Object;" && it.parameters[1].type == MUTATION_POLICY }) {
                stateCtor = cls.type
            }
        }
    }
    val (po, pn) = policyGetter ?: throw PatchException("Could not find SnapshotMutationPolicy getter.")
    if (stateFactory != null) {
        val (fo, fn) = stateFactory!!
        managerClass.replaceStaticStub(
            "createComposeColorState", listOf("J"), "Ljava/lang/Object;", 4,
            "invoke-static {p0, p1}, Ljava/lang/Long;->valueOf(J)Ljava/lang/Long;\nmove-result-object v0\ninvoke-static {}, $po->$pn()$MUTATION_POLICY\nmove-result-object v1\ninvoke-static {v0, v1}, $fo->$fn(Ljava/lang/Object;$MUTATION_POLICY)$MUTABLE_STATE\nmove-result-object v0\nreturn-object v0",
        )
    } else if (stateCtor != null) {
        val c = stateCtor!!
        managerClass.replaceStaticStub(
            "createComposeColorState", listOf("J"), "Ljava/lang/Object;", 5,
            "invoke-static {p0, p1}, Ljava/lang/Long;->valueOf(J)Ljava/lang/Long;\nmove-result-object v0\ninvoke-static {}, $po->$pn()$MUTATION_POLICY\nmove-result-object v1\nnew-instance v2, $c\ninvoke-direct {v2, v0, v1}, $c-><init>(Ljava/lang/Object;$MUTATION_POLICY)V\nreturn-object v2",
        )
    } else throw PatchException("Could not find MutableState factory or constructor.")

    managerClass.replaceStaticStub(
        "readComposeColorState", listOf("Ljava/lang/Object;"), "J", 4,
        "check-cast p0, $MUTABLE_STATE\n${getValueMethod.invokeOp} {p0}, ${getValueMethod.owner}->${getValueMethod.name}()Ljava/lang/Object;\nmove-result-object v0\ncheck-cast v0, Ljava/lang/Long;\ninvoke-virtual {v0}, Ljava/lang/Long;->longValue()J\nmove-result-wide v0\nreturn-wide v0",
    )
    managerClass.replaceStaticStub(
        "writeComposeColorState", listOf("Ljava/lang/Object;", "J"), "V", 4,
        "check-cast p0, $MUTABLE_STATE\ninvoke-static {p1, p2}, Ljava/lang/Long;->valueOf(J)Ljava/lang/Long;\nmove-result-object v0\n${setValueMethod.invokeOp} {p0, v0}, ${setValueMethod.owner}->${setValueMethod.name}(Ljava/lang/Object;)V\nreturn-void",
    )
}

private fun BytecodePatchContext.replaceStaticCallsGlobal(
    owner: String, name: String, params: List<String>, returnType: String,
    replacementRef: ImmutableMethodReference, skipClass: (String) -> Boolean,
): Int {
    val targetTypes = ArrayList<String>()
    classDefForEach { cls ->
        if (skipClass(cls.type)) return@classDefForEach
        if (cls.methods.any { m ->
                m.implementation?.instructions?.any { insn ->
                    val op = insn.opcode
                    if (op != Opcode.INVOKE_STATIC && op != Opcode.INVOKE_STATIC_RANGE) return@any false
                    val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: return@any false
                    ref.definingClass == owner && ref.name == name && ref.returnType == returnType && ref.parameterTypes == params
                } == true
            }
        ) targetTypes.add(cls.type)
    }
    var count = 0
    for (type in targetTypes) {
        val mCls = mutableClassDefByOrNull(type) ?: continue
        for (method in mCls.methods) {
            if (method.implementation == null) continue
            val reps = ArrayList<Pair<Int, BuilderInstruction>>()
            for ((idx, insn) in method.instructions.toList().withIndex()) {
                val op = insn.opcode
                if (op != Opcode.INVOKE_STATIC && op != Opcode.INVOKE_STATIC_RANGE) continue
                val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                if (ref.definingClass != owner || ref.name != name || ref.returnType != returnType || ref.parameterTypes != params) continue
                val newInsn: BuilderInstruction = if (op == Opcode.INVOKE_STATIC) {
                    val f = insn as? FiveRegisterInstruction ?: continue
                    BuilderInstruction35c(Opcode.INVOKE_STATIC, f.registerCount, f.registerC, f.registerD, f.registerE, f.registerF, f.registerG, replacementRef)
                } else {
                    val r = insn as? RegisterRangeInstruction ?: continue
                    BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, r.startRegister, r.registerCount, replacementRef)
                }
                reps.add(idx to newInsn)
            }
            for ((idx, ni) in reps) { method.replaceInstruction(idx, ni); count++ }
        }
    }
    return count
}

private fun BytecodePatchContext.replaceVirtualCallsGlobal(hooks: List<SdkHookTarget>, skipClass: (String) -> Boolean): Int {
    val targetTypes = ArrayList<String>()
    classDefForEach { cls ->
        if (skipClass(cls.type)) return@classDefForEach
        if (cls.methods.any { m ->
                m.implementation?.instructions?.any { insn ->
                    val op = insn.opcode
                    if (op != Opcode.INVOKE_VIRTUAL && op != Opcode.INVOKE_VIRTUAL_RANGE) return@any false
                    val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: return@any false
                    hooks.any { h -> ref.definingClass == h.owner && ref.name == h.name && ref.returnType == h.returnType && ref.parameterTypes == h.params }
                } == true
            }
        ) targetTypes.add(cls.type)
    }
    var count = 0
    for (type in targetTypes) {
        val mCls = mutableClassDefByOrNull(type) ?: continue
        for (method in mCls.methods) {
            if (method.implementation == null) continue
            val reps = ArrayList<Pair<Int, BuilderInstruction>>()
            for ((idx, insn) in method.instructions.toList().withIndex()) {
                val op = insn.opcode
                if (op != Opcode.INVOKE_VIRTUAL && op != Opcode.INVOKE_VIRTUAL_RANGE) continue
                val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                val h = hooks.firstOrNull { ref.definingClass == it.owner && ref.name == it.name && ref.returnType == it.returnType && ref.parameterTypes == it.params } ?: continue
                val newInsn: BuilderInstruction = if (op == Opcode.INVOKE_VIRTUAL) {
                    val f = insn as? FiveRegisterInstruction ?: continue
                    BuilderInstruction35c(Opcode.INVOKE_STATIC, f.registerCount, f.registerC, f.registerD, f.registerE, f.registerF, f.registerG, h.replacementRef)
                } else {
                    val r = insn as? RegisterRangeInstruction ?: continue
                    BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, r.startRegister, r.registerCount, h.replacementRef)
                }
                reps.add(idx to newInsn)
            }
            for ((idx, ni) in reps) { method.replaceInstruction(idx, ni); count++ }
        }
    }
    return count
}

private fun BytecodePatchContext.hookComposeColorResources() {
    val cls = mutableClassDefByOrNull(COLOR_RESOURCES_KT) ?: throw PatchException("Could not find $COLOR_RESOURCES_KT.")
    val params = listOf("I", COMPOSER, "I")
    val orig = cls.methods.firstOrNull {
        it.name == "colorResource" && AccessFlags.STATIC.isSet(it.accessFlags) && it.returnType == "J" && it.parameters.map { p -> p.type } == params
    } ?: throw PatchException("Could not find ColorResources_androidKt.colorResource.")
    val wrapperName = "morpheColorResource"
    if (cls.methods.none { it.name == wrapperName }) {
        val w = ImmutableMethod(
            COLOR_RESOURCES_KT, wrapperName,
            listOf(ImmutableMethodParameter("I", null, null), ImmutableMethodParameter(COMPOSER, null, null), ImmutableMethodParameter("I", null, null)),
            "J", AccessFlags.PUBLIC.value or AccessFlags.STATIC.value, null, null, MutableMethodImplementation(5),
        ).toMutable()
        w.addInstructions(0, "invoke-static {p0, p1, p2}, $COLOR_RESOURCES_KT->${orig.name}(I${COMPOSER}I)J\nmove-result-wide v0\ninvoke-static {p0, v0, v1}, $DYNAMIC_THEME_MANAGER->filterComposeResourceColor(IJ)J\nmove-result-wide v0\nreturn-wide v0")
        cls.methods.add(w)
    }
    val replaced = replaceStaticCallsGlobal(
        COLOR_RESOURCES_KT, orig.name, params, "J",
        ImmutableMethodReference(COLOR_RESOURCES_KT, wrapperName, params, "J"),
        skipClass = { it == COLOR_RESOURCES_KT || it.startsWith("Lnl/johninnl/soundcloud/") || it.startsWith("Landroid/") },
    )
    if (replaced == 0) throw PatchException("No call sites found for ColorResources_androidKt.colorResource.")
}

private fun BytecodePatchContext.hookMaterialThemeColors() {
    val cls = mutableClassDefByOrNull(MATERIAL_THEME) ?: throw PatchException("Could not find $MATERIAL_THEME.")
    val params = listOf(COMPOSER)
    val orig = cls.methods.firstOrNull {
        AccessFlags.PUBLIC.isSet(it.accessFlags) && AccessFlags.STATIC.isSet(it.accessFlags) && it.returnType == MATERIAL_COLORS && it.parameters.map { p -> p.type } == params
    } ?: throw PatchException("Could not find MaterialTheme.getColors.")
    val wrapperName = "morpheGetColors"
    if (cls.methods.none { it.name == wrapperName }) {
        val w = ImmutableMethod(
            MATERIAL_THEME, wrapperName, listOf(ImmutableMethodParameter(COMPOSER, null, null)),
            MATERIAL_COLORS, AccessFlags.PUBLIC.value or AccessFlags.STATIC.value, null, null, MutableMethodImplementation(2),
        ).toMutable()
        w.addInstructions(0, "invoke-static {p0}, $MATERIAL_THEME->${orig.name}($COMPOSER)$MATERIAL_COLORS\nmove-result-object v0\ninvoke-static {v0}, $DYNAMIC_THEME_MANAGER->onMaterialColors(Ljava/lang/Object;)V\nreturn-object v0")
        cls.methods.add(w)
    }
    replaceStaticCallsGlobal(
        MATERIAL_THEME, orig.name, params, MATERIAL_COLORS,
        ImmutableMethodReference(MATERIAL_THEME, wrapperName, params, MATERIAL_COLORS),
        skipClass = { it == MATERIAL_THEME || it.startsWith("Lnl/johninnl/soundcloud/") || it.startsWith("Landroid/") },
    )
}

private fun BytecodePatchContext.hookSoundCloudThemeKt() {
    val themeKt = mutableClassDefByOrNull(SOUNDCLOUD_THEME_KT) ?: throw PatchException("Could not find $SOUNDCLOUD_THEME_KT.")
    val m = themeKt.methods.firstOrNull {
        AccessFlags.STATIC.isSet(it.accessFlags) && it.returnType == "V"
            && it.parameters.map { p -> p.type } == listOf("J", "Lkotlin/jvm/functions/Function2;", COMPOSER, "I", "I")
            && it.implementation != null
    } ?: throw PatchException("Could not find SoundCloud ThemeKt entry composable.")
    val insns = m.instructions.toList()
    val surfIdx = insns.indexOfFirst { insn ->
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
        ref?.definingClass == SOUNDCLOUD_COLORS && ref.returnType == "J" && ref.parameterTypes == listOf(COMPOSER)
    }
    if (surfIdx < 0) throw PatchException("Could not find Colors surface getter inside ThemeKt.")
    val endDefIdx = ((surfIdx + 1) until insns.size).firstOrNull { i ->
        val op = insns[i].opcode
        if (op != Opcode.INVOKE_INTERFACE && op != Opcode.INVOKE_INTERFACE_RANGE) return@firstOrNull false
        val ref = (insns[i] as? ReferenceInstruction)?.reference as? MethodReference
        ref?.definingClass == COMPOSER && ref.returnType == "V" && ref.parameterTypes.isEmpty()
    } ?: throw PatchException("Could not find Composer.endDefaults() inside ThemeKt.")
    m.addInstructions(endDefIdx + 1, "invoke-static/range { p0 .. p1 }, $DYNAMIC_THEME_MANAGER->resolveComposeSurfaceColor(J)J\nmove-result-wide p0")
}

private fun BytecodePatchContext.hookSoundCloudToolbars() {
    for (clsType in listOf(
        "Lcom/soundcloud/android/ui/components/toolbars/NavigationToolbar;",
        "Lcom/soundcloud/android/ui/components/toolbars/CollapsingAppBar;",
    )) {
        val cls = mutableClassDefByOrNull(clsType) ?: continue
        cls.methods.filter { it.name == "<init>" && !AccessFlags.STATIC.isSet(it.accessFlags) && it.implementation != null }.forEach { ctor ->
            for (retIdx in ctor.instructions.withIndex().filter { it.value.opcode == Opcode.RETURN_VOID }.map { it.index }.sortedDescending()) {
                ctor.replaceInstruction(retIdx, "invoke-static/range { p0 .. p0 }, $DYNAMIC_THEME_MANAGER->onToolbarCreated(Landroid/view/View;)V")
                ctor.addInstructions(retIdx + 1, "return-void")
            }
        }
    }
}

private fun BytecodePatchContext.hookDialogShow() {
    val ref = ImmutableMethodReference(DYNAMIC_THEME_MANAGER, "onDialogShow", listOf("Landroid/app/Dialog;"), "V")
    replaceVirtualCallsGlobal(
        listOf(
            SdkHookTarget("Landroid/app/Dialog;", "show", emptyList(), "V", ref),
            SdkHookTarget("Lcom/google/android/material/bottomsheet/BottomSheetDialog;", "show", emptyList(), "V", ref),
        ),
        skipClass = { it.startsWith("Lnl/johninnl/soundcloud/") || it.startsWith("Landroid/") },
    )
}

private fun BytecodePatchContext.hookFontPickerResult() {
    val cls = mutableClassDefByOrNull("Landroidx/activity/ComponentActivity;") ?: return
    val m = cls.methods.firstOrNull {
        it.name == "onActivityResult"
            && !AccessFlags.STATIC.isSet(it.accessFlags)
            && it.returnType == "V"
            && it.parameters.map { p -> p.type } == listOf("I", "I", "Landroid/content/Intent;")
            && it.implementation != null
    } ?: return
    val impl = m.implementation ?: return
    // Guard: need at least 1 local register for v0 (4 param regs: p0..p3).
    if (impl.registerCount < 5) return
    m.addInstructions(
        0,
        """
            invoke-static/range { p0 .. p3 }, $CUSTOM_FONT_MANAGER->handleActivityResult(Landroid/app/Activity;IILandroid/content/Intent;)Z
            move-result v0
            if-eqz v0, :cond_morphe_font
            return-void
            :cond_morphe_font
        """.trimIndent(),
    )
}

private fun BytecodePatchContext.hookApplicationOnCreate(inheritance: Map<String, Pair<String?, List<String>>>) {
    val roots = setOf("Landroid/app/Application;", "Landroidx/multidex/MultiDexApplication;", "Lcom/google/android/play/core/splitcompat/SplitCompatApplication;")
    val targets = ArrayList<String>()
    classDefForEach { cls ->
        val t = cls.type
        if (t.startsWith("Lnl/johninnl/soundcloud/") || t.startsWith("Landroid/") || t.startsWith("Landroidx/") || t.startsWith("Lcom/google/")) return@classDefForEach
        if (roots.none { implementsOrExtends(t, it, inheritance) }) return@classDefForEach
        if (cls.methods.any { it.name == "onCreate" && it.parameters.isEmpty() && it.returnType == "V" && !AccessFlags.STATIC.isSet(it.accessFlags) && it.implementation != null }) {
            targets.add(t)
        }
    }
    var hooked = 0
    for (t in targets) {
        val m = mutableClassDefByOrNull(t)?.methods?.firstOrNull {
            it.name == "onCreate" && it.parameters.isEmpty() && it.returnType == "V" && !AccessFlags.STATIC.isSet(it.accessFlags) && it.implementation != null
        } ?: continue
        m.addInstructions(0, "invoke-static/range { p0 .. p0 }, $DYNAMIC_THEME_MANAGER->init(Landroid/app/Application;)V")
        hooked++
    }
    if (hooked == 0) throw PatchException("Could not locate Application.onCreate().")
}

private fun BytecodePatchContext.hookPaletteSdkCalls() {
    var alreadyHooked = false
    classDefForEach { cls ->
        if (alreadyHooked) return@classDefForEach
        for (m in cls.methods) {
            if (m.implementation?.instructions?.any {
                    val r = (it as? ReferenceInstruction)?.reference as? MethodReference
                    r?.definingClass == COVER_PALETTE_TRACKER && r.name == "onSetMediaMetadata"
                } == true
            ) { alreadyHooked = true; return@classDefForEach }
        }
    }
    val replaced = replaceVirtualCallsGlobal(
        PALETTE_SDK_HOOKS,
        skipClass = { it.startsWith("Lnl/johninnl/soundcloud/") || it.startsWith("Landroidx/") || (it.startsWith("Landroid/") && !it.startsWith("Landroid/support/v4/media/")) },
    )
    if (replaced == 0 && !alreadyHooked) throw PatchException("Could not hook MediaSession.setMetadata or Notification.Builder.setLargeIcon.")
}

private fun BytecodePatchContext.hookAccentWidgets() {
    val managerCls = mutableClassDefBy(DYNAMIC_THEME_MANAGER)

    // 1. ToggleActionButton (Like / Comment / Repost): live text + iconTint + exact heart state
    val toggleCls = mutableClassDefByOrNull(TOGGLE_BTN)
    val stateCls = mutableClassDefByOrNull(TOGGLE_STATE)
    if (toggleCls != null && stateCls != null) {
        val typeField = stateCls.fields.firstOrNull { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == TOGGLE_TYPE }
        val stateCtor = stateCls.methods.firstOrNull {
            it.name == "<init>" && it.parameters.size == 5 && it.parameters[0].type == TOGGLE_TYPE
        }
        var activeBoolField: String? = null
        if (stateCtor != null) {
            for (insn in stateCtor.instructions) {
                if (insn.opcode == Opcode.IPUT_BOOLEAN) {
                    val fRef = (insn as? ReferenceInstruction)?.reference as? FieldReference ?: continue
                    if (fRef.definingClass == TOGGLE_STATE && fRef.type == "Z") {
                        // First boolean field assigned in <init>(Type, Z isActive, ...)
                        activeBoolField = fRef.name
                        break
                    }
                }
            }
        }

        if (typeField != null && activeBoolField != null) {
            managerCls.replaceStaticStub(
                name = "isToggleHeartState",
                params = listOf("Ljava/lang/Object;"),
                returnType = "Z",
                registerCount = 3,
                bodySmali = """
                    instance-of v0, p0, $TOGGLE_STATE
                    if-eqz v0, :ret_false
                    check-cast p0, $TOGGLE_STATE
                    iget-object v0, p0, $TOGGLE_STATE->${typeField.name}:$TOGGLE_TYPE
                    if-eqz v0, :ret_false
                    invoke-virtual {v0}, Ljava/lang/Enum;->name()Ljava/lang/String;
                    move-result-object v0
                    const-string v1, "HEART"
                    invoke-virtual {v0, v1}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z
                    move-result v0
                    return v0
                    :ret_false
                    const/4 v0, 0x0
                    return v0
                """,
            )
            managerCls.replaceStaticStub(
                name = "isToggleActiveState",
                params = listOf("Ljava/lang/Object;"),
                returnType = "Z",
                registerCount = 3,
                bodySmali = """
                    instance-of v0, p0, $TOGGLE_STATE
                    if-eqz v0, :ret_false
                    check-cast p0, $TOGGLE_STATE
                    iget-boolean v0, p0, $TOGGLE_STATE->$activeBoolField:Z
                    return v0
                    :ret_false
                    const/4 v0, 0x0
                    return v0
                """,
            )
        }

        // Find T0 (active accent int field set after colorButtonTextActionActive in <init>)
        val tCtor = toggleCls.methods.firstOrNull {
            it.name == "<init>" && it.parameters.size == 3 && it.parameters[2].type == "I"
        }
        var activeColorField: String? = null
        if (tCtor != null) {
            val insns = tCtor.instructions.toList()
            for ((idx, insn) in insns.withIndex()) {
                val fRef = (insn as? ReferenceInstruction)?.reference as? FieldReference ?: continue
                if (insn.opcode == Opcode.SGET && fRef.name == "colorButtonTextActionActive") {
                    for (j in (idx + 1)..minOf(idx + 5, insns.lastIndex)) {
                        val next = insns[j]
                        if (next.opcode == Opcode.IPUT) {
                            val outRef = (next as? ReferenceInstruction)?.reference as? FieldReference ?: continue
                            if (outRef.definingClass == TOGGLE_BTN && outRef.type == "I") {
                                activeColorField = outRef.name
                                break
                            }
                        }
                    }
                    if (activeColorField != null) break
                }
            }
        }

        val bindZ = toggleCls.methods.firstOrNull {
            AccessFlags.PUBLIC.isSet(it.accessFlags) && it.parameters.map { p -> p.type } == listOf(TOGGLE_STATE)
        }
        if (bindZ != null) {
            bindZ.addInstructions(
                0,
                "invoke-static/range { p0 .. p1 }, $DYNAMIC_THEME_MANAGER->onToggleActionBind(Landroid/view/View;Ljava/lang/Object;)V",
            )
            if (activeColorField != null) {
                val insns = bindZ.instructions.toList()
                val igetIndices = insns.withIndex().filter { (_, insn) ->
                    insn.opcode == Opcode.IGET
                        && ((insn as? ReferenceInstruction)?.reference as? FieldReference)?.let {
                            it.definingClass == TOGGLE_BTN && it.name == activeColorField && it.type == "I"
                        } == true
                }.map { it.index }.sortedDescending()
                for (idx in igetIndices) {
                    val reg = (insns[idx] as com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction).registerA
                    if (reg in 0..255) {
                        bindZ.addInstructions(
                            idx + 1,
                            """
                                invoke-static/range { v$reg .. v$reg }, $DYNAMIC_THEME_MANAGER->filterAccentColor(I)I
                                move-result v$reg
                            """.trimIndent(),
                        )
                    }
                }
            }
        }
    }

    // 2. WaveformView: capture Paints (above, below, orange) dynamically from <init>
    val wfCls = mutableClassDefByOrNull(WAVEFORM_VIEW)
    val wfCtor = wfCls?.methods?.firstOrNull {
        it.name == "<init>" && it.parameters.size == 2 && it.parameters[1].type == "Landroid/util/AttributeSet;"
    }
    if (wfCtor != null) {
        val paintPuts = wfCtor.instructions.withIndex().mapNotNull { (_, insn) ->
            if (insn.opcode != Opcode.IPUT_OBJECT) return@mapNotNull null
            val fRef = (insn as? ReferenceInstruction)?.reference as? FieldReference ?: return@mapNotNull null
            if (fRef.definingClass == WAVEFORM_VIEW && fRef.type == "Landroid/graphics/Paint;") fRef.name else null
        }
        // Verified order in WaveformView.<init>: x=above, y=below, o0=unplayedAbove, p0=unplayedBelow, q0=white60, r0=soundcloud_orange
        if (paintPuts.size >= 6) {
            val aboveF = paintPuts[0]
            val belowF = paintPuts[1]
            val orangeF = paintPuts[5]
            managerCls.replaceStaticStub(
                name = "applyWaveformColors",
                params = listOf("Landroid/view/View;", "I", "I", "Z"),
                returnType = "V",
                registerCount = 6,
                bodySmali = """
                    instance-of v0, p0, $WAVEFORM_VIEW
                    if-eqz v0, :done
                    check-cast p0, $WAVEFORM_VIEW
                    iget-object v0, p0, $WAVEFORM_VIEW->$aboveF:Landroid/graphics/Paint;
                    if-eqz v0, :skip_a
                    invoke-virtual {v0, p1}, Landroid/graphics/Paint;->setColor(I)V
                    :skip_a
                    iget-object v0, p0, $WAVEFORM_VIEW->$belowF:Landroid/graphics/Paint;
                    if-eqz v0, :skip_b
                    invoke-virtual {v0, p2}, Landroid/graphics/Paint;->setColor(I)V
                    :skip_b
                    iget-object v0, p0, $WAVEFORM_VIEW->$orangeF:Landroid/graphics/Paint;
                    if-eqz v0, :skip_o
                    invoke-virtual {v0, p1}, Landroid/graphics/Paint;->setColor(I)V
                    :skip_o
                    invoke-virtual {p0}, $WAVEFORM_VIEW->getLeftLine()Landroid/widget/ImageView;
                    move-result-object v0
                    if-eqz v0, :skip_l
                    if-eqz p3, :clear_cf
                    sget-object v1, Landroid/graphics/PorterDuff${'$'}Mode;->SRC_IN:Landroid/graphics/PorterDuff${'$'}Mode;
                    invoke-virtual {v0, p1, v1}, Landroid/widget/ImageView;->setColorFilter(ILandroid/graphics/PorterDuff${'$'}Mode;)V
                    goto :skip_l
                    :clear_cf
                    invoke-virtual {v0}, Landroid/widget/ImageView;->clearColorFilter()V
                    :skip_l
                    invoke-virtual {p0}, $WAVEFORM_VIEW->getLeftWaveform()Lcom/soundcloud/android/player/progress/waveform/WaveformCanvas;
                    move-result-object v0
                    if-eqz v0, :skip_wl
                    invoke-virtual {v0}, Landroid/view/View;->invalidate()V
                    :skip_wl
                    invoke-virtual {p0}, $WAVEFORM_VIEW->getRightWaveform()Lcom/soundcloud/android/player/progress/waveform/WaveformCanvas;
                    move-result-object v0
                    if-eqz v0, :done
                    invoke-virtual {v0}, Landroid/view/View;->invalidate()V
                    :done
                    return-void
                """,
            )
        }
        val rets = wfCtor.instructions.withIndex().filter { it.value.opcode == Opcode.RETURN_VOID }.map { it.index }.sortedDescending()
        for (idx in rets) {
            wfCtor.replaceInstruction(idx, "invoke-static/range { p0 .. p0 }, $DYNAMIC_THEME_MANAGER->onWaveformViewCreated(Landroid/view/View;)V")
            wfCtor.addInstructions(idx + 1, "return-void")
        }
    }

    // 3. AppCompatResources drawable hook for heart_active / bell / inbox badge / follower exclusive
    val acCls = mutableClassDefByOrNull(APPCOMPAT_RES)
    val getDrw = acCls?.methods?.firstOrNull {
        AccessFlags.STATIC.isSet(it.accessFlags)
            && it.returnType == "Landroid/graphics/drawable/Drawable;"
            && it.parameters.map { p -> p.type } == listOf("I", "Landroid/content/Context;")
    }
    if (getDrw != null) {
        val wrapper = "morpheGetDrawable"
        if (acCls.methods.none { it.name == wrapper }) {
            val m = ImmutableMethod(
                APPCOMPAT_RES,
                wrapper,
                listOf(ImmutableMethodParameter("I", null, null), ImmutableMethodParameter("Landroid/content/Context;", null, null)),
                "Landroid/graphics/drawable/Drawable;",
                AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                null,
                null,
                MutableMethodImplementation(4),
            ).toMutable()
            m.addInstructions(
                0,
                """
                    invoke-static {p0, p1}, $APPCOMPAT_RES->${getDrw.name}(ILandroid/content/Context;)Landroid/graphics/drawable/Drawable;
                    move-result-object v0
                    invoke-static {p0, v0}, $DYNAMIC_THEME_MANAGER->filterAppCompatDrawable(ILandroid/graphics/drawable/Drawable;)Landroid/graphics/drawable/Drawable;
                    move-result-object v0
                    return-object v0
                """.trimIndent(),
            )
            acCls.methods.add(m)
        }
        replaceStaticCallsGlobal(
            owner = APPCOMPAT_RES,
            name = getDrw.name,
            params = listOf("I", "Landroid/content/Context;"),
            returnType = "Landroid/graphics/drawable/Drawable;",
            replacementRef = ImmutableMethodReference(APPCOMPAT_RES, wrapper, listOf("I", "Landroid/content/Context;"), "Landroid/graphics/drawable/Drawable;"),
            skipClass = { it == APPCOMPAT_RES || it.startsWith("Lnl/johninnl/soundcloud/") || it.startsWith("Landroid/") },
        )
    }
}

@Suppress("unused")
val dynamicCoverThemePatch = bytecodePatch(
    name = "Dynamic cover theme",
    description = "Live-configurable theme engine inside Patch settings → Theme: cover gradients, custom 3-stop gradients, AMOLED, Material You, custom accents, and custom fonts (.ttf/.otf) with size scaling.",
    default = false,
) {
    compatibleWith(soundcloud)
    category(INTERFACE)
    dependsOn(originalInput, morpheSettingsPatch)
    extendWith("extensions/soundcloud.mpe")

    execute {
        enableSettingsFeature("isDynamicThemeEnabled")

        val inheritance = buildInheritanceMap()
        val managerClass = mutableClassDefBy(DYNAMIC_THEME_MANAGER)
        managerClass.replaceStaticStub("isEnabled", emptyList(), "Z", 1, "const/4 v0, 0x1\nreturn v0")

        wireComposeInteropStubs(managerClass, inheritance)
        hookComposeColorResources()
        hookMaterialThemeColors()
        hookSoundCloudThemeKt()
        hookSoundCloudToolbars()
        hookDialogShow()
        hookPaletteSdkCalls()
        hookFontPickerResult()
        hookAccentWidgets()

        // Classic View resource color lookups (fast path when disabled).
        replaceVirtualCallsGlobal(
            COLOR_SDK_HOOKS,
            skipClass = { it.startsWith("Lnl/johninnl/soundcloud/") || it.startsWith("Landroidx/") || it.startsWith("Landroid/") || it.startsWith("Lcom/google/") },
        )

        // Custom font hooks (Compose + SoundCloud Views; size hook strictly on Compose to avoid double-scaling TextView).
        replaceVirtualCallsGlobal(
            FONT_TYPEFACE_HOOKS,
            skipClass = { it.startsWith("Lnl/johninnl/soundcloud/") || (!it.startsWith("Lcom/soundcloud/") && !it.startsWith("Landroidx/compose/ui/text/")) },
        )
        replaceVirtualCallsGlobal(
            COMPOSE_TEXT_SIZE_HOOKS,
            skipClass = { !it.startsWith("Landroidx/compose/ui/text/") },
        )

        hookApplicationOnCreate(inheritance)
    }
}