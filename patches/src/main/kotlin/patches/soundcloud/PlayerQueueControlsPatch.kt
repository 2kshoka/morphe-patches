package patches.soundcloud

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter

private const val QUEUE_CONTROLS_MANAGER = "Lnl/johninnl/soundcloud/QueueControlsManager;"

private const val PLAY_QUEUE_MANAGER = "Lcom/soundcloud/android/features/playqueue/PlayQueueManager;"
private const val PLAY_QUEUE = "Lcom/soundcloud/android/foundation/playqueue/PlayQueue;"
private const val PLAY_QUEUE_SHUFFLED = "Lcom/soundcloud/android/foundation/playqueue/PlayQueue\$Shuffled;"
private const val PLAY_QUEUE_ITEM = "Lcom/soundcloud/android/foundation/playqueue/PlayQueueItem;"
private const val PLAY_QUEUE_TRACK = "Lcom/soundcloud/android/foundation/playqueue/PlayQueueItem\$Playable\$Track;"
private const val REPEAT_MODE = "Lcom/soundcloud/android/foundation/domain/playqueue/RepeatMode;"
private const val URN = "Lcom/soundcloud/android/foundation/domain/Urn;"
private const val BEHAVIOR_RELAY = "Lcom/jakewharton/rxrelay3/BehaviorRelay;"

private const val TRACK_PAGE_PRESENTER = "Lcom/soundcloud/android/playback/ui/TrackPagePresenter;"
private const val TRACK_PAGE_VIEW_HOLDER = "Lcom/soundcloud/android/playback/ui/TrackPageViewHolder;"
private const val PLAYER_ITEM = "Lcom/soundcloud/android/playback/ui/PlayerItem;"
private const val PLAYER_TRACK_STATE = "Lcom/soundcloud/android/playback/ui/PlayerTrackState;"
private const val TRACK_ITEM = "Lcom/soundcloud/android/foundation/domain/tracks/TrackItem;"
private const val SKIP_LISTENER = "Lcom/soundcloud/android/playback/ui/SkipListener;"

private const val REPEAT_MODE_PROVIDER_IMPL =
    "Lcom/soundcloud/android/playback/ui/PlayerUIModule\$providePlayQueueAccess\$1;"
private const val CAST_DEP_FUNC = "Lcom/soundcloud/android/cast/api/CastDependingFunctionality;"
private const val CAST_CONN_HELPER = "Lcom/soundcloud/android/cast/api/CastConnectionHelper;"

private fun MutableClass.replaceQueueStub(
    name: String,
    params: List<String>,
    returnType: String,
    registerCount: Int,
    bodySmali: String,
) {
    val existing = methods.firstOrNull {
        it.name == name && it.parameters.map { p -> p.type } == params && it.returnType == returnType
    } ?: throw PatchException("Stub method $type->$name(${params.joinToString("")})$returnType not found.")
    val immutableParams = existing.parameters.map { ImmutableMethodParameter(it.type, it.annotations, it.name) }
    methods.remove(existing)

    val rebuilt = ImmutableMethod(
        type,
        name,
        immutableParams,
        returnType,
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount),
    ).toMutable()
    rebuilt.addInstructions(0, bodySmali.trimIndent())
    methods.add(rebuilt)
}

private fun Method.containsString(marker: String): Boolean {
    val impl = implementation ?: return false
    return impl.instructions.any { insn ->
        val ref = (insn as? ReferenceInstruction)?.reference as? StringReference ?: return@any false
        ref.string.contains(marker)
    }
}

private fun Method.invokesMethod(owner: String, name: String? = null, returnType: String? = null): Boolean {
    val impl = implementation ?: return false
    return impl.instructions.any { insn ->
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: return@any false
        ref.definingClass == owner
            && (name == null || ref.name == name)
            && (returnType == null || ref.returnType == returnType)
    }
}

private fun computeParamRegister(method: Method, targetType: String): Int {
    var reg = if (AccessFlags.STATIC.isSet(method.accessFlags)) 0 else 1
    for (p in method.parameters) {
        if (p.type == targetType) return reg
        reg += if (p.type == "J" || p.type == "D") 2 else 1
    }
    throw PatchException("Parameter $targetType not found in ${method.definingClass}->${method.name}.")
}

private data class PlayQueueManagerMembers(
    val getQueueName: String,
    val getPosName: String,
    val getCurrentItemName: String,
    val setRepeatModeName: String,
    val applyReorderedName: String,
    val queueRelayField: FieldReference,
)

private fun BytecodePatchContext.resolveAndHookPlayQueueManager(): PlayQueueManagerMembers {
    val pqm = mutableClassDefByOrNull(PLAY_QUEUE_MANAGER)
        ?: throw PatchException("Could not find $PLAY_QUEUE_MANAGER.")

    val getQueue = pqm.methods.firstOrNull {
        AccessFlags.PUBLIC.isSet(it.accessFlags)
            && !AccessFlags.STATIC.isSet(it.accessFlags)
            && it.parameters.isEmpty()
            && it.returnType == PLAY_QUEUE
    } ?: throw PatchException("Could not find PlayQueueManager.getQueue().")

    val getPos = pqm.methods.firstOrNull {
        AccessFlags.PUBLIC.isSet(it.accessFlags)
            && !AccessFlags.STATIC.isSet(it.accessFlags)
            && it.parameters.isEmpty()
            && it.returnType == "I"
            && it.invokesMethod(PLAY_QUEUE, "getCurrentPosition", "I")
    } ?: throw PatchException("Could not find PlayQueueManager.getCurrentPosition().")

    val getCurrentItem = pqm.methods.firstOrNull {
        AccessFlags.PUBLIC.isSet(it.accessFlags)
            && !AccessFlags.STATIC.isSet(it.accessFlags)
            && it.parameters.isEmpty()
            && it.returnType == PLAY_QUEUE_ITEM
            && it.invokesMethod(PLAY_QUEUE, "getCurrentItemWithContext")
    } ?: throw PatchException("Could not find PlayQueueManager.getCurrentItem().")

    val setRepeatMode = pqm.methods.firstOrNull {
        AccessFlags.PUBLIC.isSet(it.accessFlags)
            && !AccessFlags.STATIC.isSet(it.accessFlags)
            && it.returnType == "V"
            && it.parameters.map { p -> p.type } == listOf(REPEAT_MODE, "Z")
    } ?: throw PatchException("Could not find PlayQueueManager.setRepeatMode(RepeatMode, Z).")

    val applyReordered = pqm.methods.firstOrNull {
        AccessFlags.PUBLIC.isSet(it.accessFlags)
            && !AccessFlags.STATIC.isSet(it.accessFlags)
            && it.returnType == "V"
            && it.parameters.map { p -> p.type } == listOf(PLAY_QUEUE)
            && (it.invokesMethod(PLAY_QUEUE, "indexOfPlayQueueItem", "I")
                || it.containsString("The current play queue item must be present"))
    } ?: throw PatchException("Could not find PlayQueueManager.applyReordered(PlayQueue).")

    val ctor = pqm.methods.firstOrNull {
        it.name == "<init>" && !AccessFlags.STATIC.isSet(it.accessFlags) && it.implementation != null
    } ?: throw PatchException("Could not find PlayQueueManager.<init>.")

    // Locate the BehaviorRelay<PlayQueue> field initialized in <init>.
    val ctorInsns = ctor.instructions.toList()
    var queueRelayField: FieldReference? = null
    for ((idx, insn) in ctorInsns.withIndex()) {
        val op = insn.opcode
        if (op != Opcode.INVOKE_STATIC && op != Opcode.INVOKE_STATIC_RANGE) continue
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
        if (ref.definingClass != BEHAVIOR_RELAY
            || ref.returnType != BEHAVIOR_RELAY
            || ref.parameterTypes != listOf("Ljava/lang/Object;")
        ) continue

        for (j in (idx + 1)..minOf(idx + 3, ctorInsns.lastIndex)) {
            val next = ctorInsns[j]
            if (next.opcode == Opcode.IPUT_OBJECT) {
                val fRef = (next as? ReferenceInstruction)?.reference as? FieldReference ?: continue
                if (fRef.definingClass == PLAY_QUEUE_MANAGER && fRef.type == BEHAVIOR_RELAY) {
                    queueRelayField = fRef
                    break
                }
            }
        }
        if (queueRelayField != null) break
    }
    if (queueRelayField == null) {
        throw PatchException("Could not locate PlayQueueManager queue BehaviorRelay field.")
    }

    // Capture singleton PlayQueueManager instance after construction.
    val ctorRetIndices = ctor.instructions.withIndex()
        .filter { it.value.opcode == Opcode.RETURN_VOID }
        .map { it.index }
        .sortedDescending()
    for (retIdx in ctorRetIndices) {
        ctor.replaceInstruction(
            retIdx,
            "invoke-static/range { p0 .. p0 }, $QUEUE_CONTROLS_MANAGER->setPlayQueueManager(Ljava/lang/Object;)V",
        )
        ctor.addInstructions(retIdx + 1, "return-void")
    }

    // Notify UI whenever PlayQueueManager publishes a new PlayQueue to its queue relay.
    var acceptHooks = 0
    for (method in pqm.methods) {
        if (method.implementation == null || method.name == "<init>") continue
        val insns = method.instructions.toList()
        val insertAfter = ArrayList<Int>()
        for ((idx, insn) in insns.withIndex()) {
            val op = insn.opcode
            if (op != Opcode.INVOKE_VIRTUAL && op != Opcode.INVOKE_VIRTUAL_RANGE) continue
            val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
            if (ref.definingClass != BEHAVIOR_RELAY
                || ref.name != "accept"
                || ref.returnType != "V"
                || ref.parameterTypes != listOf("Ljava/lang/Object;")
            ) continue

            val receiverReg = when (insn) {
                is FiveRegisterInstruction -> insn.registerC
                is RegisterRangeInstruction -> insn.startRegister
                else -> continue
            }

            var isQueueRelay = false
            val minBack = maxOf(0, idx - 8)
            for (k in (idx - 1) downTo minBack) {
                val prev = insns[k]
                if (prev.opcode == Opcode.IGET_OBJECT) {
                    val two = prev as? TwoRegisterInstruction ?: continue
                    if (two.registerA == receiverReg) {
                        val fRef = (prev as? ReferenceInstruction)?.reference as? FieldReference
                        isQueueRelay = (fRef?.name == queueRelayField.name && fRef.type == queueRelayField.type)
                        break
                    }
                }
            }
            if (isQueueRelay) {
                insertAfter.add(idx)
            }
        }
        for (idx in insertAfter.sortedDescending()) {
            method.addInstructions(
                idx + 1,
                "invoke-static {}, $QUEUE_CONTROLS_MANAGER->notifyStateChanged()V",
            )
            acceptHooks++
        }
    }
    if (acceptHooks == 0) {
        throw PatchException("No PlayQueue BehaviorRelay.accept() calls hooked in PlayQueueManager.")
    }

    return PlayQueueManagerMembers(
        getQueueName = getQueue.name,
        getPosName = getPos.name,
        getCurrentItemName = getCurrentItem.name,
        setRepeatModeName = setRepeatMode.name,
        applyReorderedName = applyReordered.name,
        queueRelayField = queueRelayField,
    )
}

private fun BytecodePatchContext.resolveCastInfo(): Triple<String, String, String>? {
    val provider = mutableClassDefByOrNull(REPEAT_MODE_PROVIDER_IMPL) ?: return null
    val canRepeat = provider.methods.firstOrNull {
        it.name == "getCanBeRepeated" && it.parameters.isEmpty() && it.returnType == "Z"
    } ?: return null

    var helperFieldName: String? = null
    var isCastingName: String? = null
    var isCastingOp: String? = null

    for (insn in canRepeat.instructions) {
        val ref = (insn as? ReferenceInstruction)?.reference ?: continue
        if (insn.opcode == Opcode.IGET_OBJECT && ref is FieldReference) {
            if (ref.definingClass == CAST_DEP_FUNC && ref.type == CAST_CONN_HELPER) {
                helperFieldName = ref.name
            }
        } else if ((insn.opcode == Opcode.INVOKE_INTERFACE || insn.opcode == Opcode.INVOKE_VIRTUAL) && ref is MethodReference) {
            if (ref.definingClass == CAST_CONN_HELPER && ref.returnType == "Z" && ref.parameterTypes.isEmpty()) {
                isCastingName = ref.name
                isCastingOp = if (insn.opcode == Opcode.INVOKE_INTERFACE) "invoke-interface" else "invoke-virtual"
            }
        }
    }
    return if (helperFieldName != null && isCastingName != null && isCastingOp != null) {
        Triple(helperFieldName, isCastingName, isCastingOp)
    } else null
}

private fun BytecodePatchContext.hookTrackPage(): Pair<String, String> {
    val presenter = mutableClassDefByOrNull(TRACK_PAGE_PRESENTER)
        ?: throw PatchException("Could not find $TRACK_PAGE_PRESENTER.")

    val createView = presenter.methods.firstOrNull {
        AccessFlags.PUBLIC.isSet(it.accessFlags)
            && !AccessFlags.STATIC.isSet(it.accessFlags)
            && it.returnType == "Landroid/view/View;"
            && it.parameters.map { p -> p.type } == listOf("Landroid/view/ViewGroup;", SKIP_LISTENER)
    } ?: throw PatchException("Could not find TrackPagePresenter.createView(ViewGroup, SkipListener)View.")

    val retObjects = createView.instructions.withIndex()
        .filter { it.value.opcode == Opcode.RETURN_OBJECT }
        .sortedByDescending { it.index }
    if (retObjects.isEmpty()) {
        throw PatchException("No return-object found in TrackPagePresenter.createView.")
    }
    for ((idx, insn) in retObjects) {
        val reg = (insn as OneRegisterInstruction).registerA
        createView.replaceInstruction(
            idx,
            "invoke-static/range { v$reg .. v$reg }, $QUEUE_CONTROLS_MANAGER->onTrackPageCreated(Landroid/view/View;)V",
        )
        createView.addInstructions(idx + 1, "return-object v$reg")
    }

    val bindMethod = presenter.methods.firstOrNull {
        AccessFlags.PUBLIC.isSet(it.accessFlags)
            && !AccessFlags.STATIC.isSet(it.accessFlags)
            && it.returnType == "V"
            && it.parameters.map { p -> p.type } == listOf("Landroid/view/View;", PLAYER_ITEM)
    } ?: throw PatchException("Could not find TrackPagePresenter.bind(View, PlayerItem)V.")

    bindMethod.addInstructions(
        0,
        "invoke-static/range { p1 .. p2 }, $QUEUE_CONTROLS_MANAGER->onBindTrackPage(Landroid/view/View;Ljava/lang/Object;)V",
    )

    val holder = mutableClassDefByOrNull(TRACK_PAGE_VIEW_HOLDER)
        ?: throw PatchException("Could not find $TRACK_PAGE_VIEW_HOLDER.")

    val holderBind = holder.methods.firstOrNull { m ->
        AccessFlags.PUBLIC.isSet(m.accessFlags)
            && !AccessFlags.STATIC.isSet(m.accessFlags)
            && m.returnType == "V"
            && m.parameters.any { it.type == TRACK_ITEM }
            && m.parameters.any { it.type == CAST_DEP_FUNC }
    } ?: throw PatchException("Could not find TrackPageViewHolder.bind(...).")

    // Locate the shareView field (the only View field receiving setTag(TrackUrn) in holder.bind).
    val hbInsns = holderBind.instructions.toList()
    var shareFieldName: String? = null
    for ((idx, insn) in hbInsns.withIndex()) {
        val op = insn.opcode
        if (op != Opcode.INVOKE_VIRTUAL && op != Opcode.INVOKE_VIRTUAL_RANGE) continue
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
        if (ref.definingClass != "Landroid/view/View;"
            || ref.name != "setTag"
            || ref.parameterTypes != listOf("Ljava/lang/Object;")
        ) continue

        val viewReg = when (insn) {
            is FiveRegisterInstruction -> insn.registerC
            is RegisterRangeInstruction -> insn.startRegister
            else -> continue
        }
        val minBack = maxOf(0, idx - 5)
        for (k in (idx - 1) downTo minBack) {
            val prev = hbInsns[k]
            if (prev.opcode == Opcode.IGET_OBJECT) {
                val two = prev as? TwoRegisterInstruction ?: continue
                if (two.registerA == viewReg) {
                    val fRef = (prev as? ReferenceInstruction)?.reference as? FieldReference ?: continue
                    if (fRef.definingClass == TRACK_PAGE_VIEW_HOLDER && fRef.type == "Landroid/view/View;") {
                        shareFieldName = fRef.name
                        break
                    }
                }
            }
        }
        if (shareFieldName != null) break
    }
    if (shareFieldName == null) {
        throw PatchException("Could not locate track_page_share View field in TrackPageViewHolder.")
    }

    val castParamReg = computeParamRegister(holderBind, CAST_DEP_FUNC)
    holderBind.addInstructions(
        0,
        "invoke-static/range { p$castParamReg .. p$castParamReg }, $QUEUE_CONTROLS_MANAGER->setCastHelper(Ljava/lang/Object;)V",
    )

    val hbRets = holderBind.instructions.withIndex()
        .filter { it.value.opcode == Opcode.RETURN_VOID }
        .map { it.index }
        .sortedDescending()
    for (retIdx in hbRets) {
        holderBind.replaceInstruction(
            retIdx,
            "invoke-static/range { p0 .. p0 }, $QUEUE_CONTROLS_MANAGER->onHolderBound(Ljava/lang/Object;)V",
        )
        holderBind.addInstructions(retIdx + 1, "return-void")
    }

    val stateCls = mutableClassDefByOrNull(PLAYER_TRACK_STATE)
        ?: throw PatchException("Could not find $PLAYER_TRACK_STATE.")
    val trackItemField = stateCls.fields.singleOrNull {
        !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == TRACK_ITEM
    } ?: throw PatchException("Could not locate TrackItem field in PlayerTrackState.")

    return shareFieldName to trackItemField.name
}

@Suppress("unused")
val playerQueueControlsPatch = bytecodePatch(
    name = "Player queue controls",
    description = "Replaces the Share button in the player action bar with a single animated button cycling through Repeat Queue, Repeat One, and Shuffle. Automatically enables Repeat One when a queue contains a single track.",
    default = false,
) {
    compatibleWith(soundcloud)
    category(INTERFACE)
    dependsOn(originalInput)
    extendWith("extensions/soundcloud.mpe")

    val autoRepeatSingleTrackOption = booleanOption(
        key = "autoRepeatSingleTrack",
        default = true,
        title = "Auto-repeat single track",
        description = "Automatically switch to Repeat One when the play queue contains only one track.",
    )

    val useAccentColorOption = booleanOption(
        key = "useAccentColor",
        default = true,
        title = "Use orange active highlight",
        description = "Highlight active repeat and shuffle modes with SoundCloud's accent color instead of white.",
    )

    val showIndicatorDotOption = booleanOption(
        key = "showIndicatorDot",
        default = true,
        title = "Show active indicator dot",
        description = "Display a subtle dot beneath the button when repeat or shuffle is active.",
    )

    val hapticFeedbackOption = booleanOption(
        key = "hapticFeedback",
        default = true,
        title = "Haptic feedback",
        description = "Play a subtle vibration tick when cycling the queue mode.",
    )

    execute {
        val autoRepeatSingle = autoRepeatSingleTrackOption.value ?: true
        val useAccent = useAccentColorOption.value ?: true
        val showDot = showIndicatorDotOption.value ?: true
        val haptics = hapticFeedbackOption.value ?: true

        val managerCls = mutableClassDefBy(QUEUE_CONTROLS_MANAGER)
        val pqmMembers = resolveAndHookPlayQueueManager()
        val castInfo = resolveCastInfo()
        val (shareFieldName, trackItemFieldName) = hookTrackPage()

        managerCls.replaceQueueStub("isEnabled", emptyList(), "Z", 1, "const/4 v0, 0x1\nreturn v0")
        managerCls.replaceQueueStub("autoRepeatSingleTrack", emptyList(), "Z", 1, "const/4 v0, ${if (autoRepeatSingle) "0x1" else "0x0"}\nreturn v0")
        managerCls.replaceQueueStub("useAccentColor", emptyList(), "Z", 1, "const/4 v0, ${if (useAccent) "0x1" else "0x0"}\nreturn v0")
        managerCls.replaceQueueStub("showIndicatorDot", emptyList(), "Z", 1, "const/4 v0, ${if (showDot) "0x1" else "0x0"}\nreturn v0")
        managerCls.replaceQueueStub("hapticFeedback", emptyList(), "Z", 1, "const/4 v0, ${if (haptics) "0x1" else "0x0"}\nreturn v0")

        managerCls.replaceQueueStub(
            name = "getRepeatModeOrdinal",
            params = listOf("Ljava/lang/Object;"),
            returnType = "I",
            registerCount = 3,
            bodySmali = """
                if-eqz p0, :none
                check-cast p0, $PLAY_QUEUE_MANAGER
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getQueueName}()$PLAY_QUEUE
                move-result-object v0
                if-eqz v0, :none
                invoke-virtual {v0}, $PLAY_QUEUE->getRepeatMode()$REPEAT_MODE
                move-result-object v0
                if-eqz v0, :none
                invoke-virtual {v0}, Ljava/lang/Enum;->ordinal()I
                move-result v0
                return v0
                :none
                const/4 v0, 0x0
                return v0
            """,
        )

        managerCls.replaceQueueStub(
            name = "setRepeatModeByOrdinal",
            params = listOf("Ljava/lang/Object;", "I"),
            returnType = "V",
            registerCount = 4,
            bodySmali = """
                if-eqz p0, :done
                check-cast p0, $PLAY_QUEUE_MANAGER
                const/4 v0, 0x1
                if-ne p1, v0, :check_all
                sget-object v1, $REPEAT_MODE->REPEAT_ONE:$REPEAT_MODE
                goto :apply
                :check_all
                const/4 v0, 0x2
                if-ne p1, v0, :use_none
                sget-object v1, $REPEAT_MODE->REPEAT_ALL:$REPEAT_MODE
                goto :apply
                :use_none
                sget-object v1, $REPEAT_MODE->REPEAT_NONE:$REPEAT_MODE
                :apply
                const/4 v0, 0x1
                invoke-virtual {p0, v1, v0}, $PLAY_QUEUE_MANAGER->${pqmMembers.setRepeatModeName}(${REPEAT_MODE}Z)V
                :done
                return-void
            """,
        )

        managerCls.replaceQueueStub(
            name = "isQueueShuffled",
            params = listOf("Ljava/lang/Object;"),
            returnType = "Z",
            registerCount = 3,
            bodySmali = """
                if-eqz p0, :ret_false
                check-cast p0, $PLAY_QUEUE_MANAGER
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getQueueName}()$PLAY_QUEUE
                move-result-object v0
                instance-of v0, v0, $PLAY_QUEUE_SHUFFLED
                return v0
                :ret_false
                const/4 v0, 0x0
                return v0
            """,
        )

        managerCls.replaceQueueStub(
            name = "getQueueSize",
            params = listOf("Ljava/lang/Object;"),
            returnType = "I",
            registerCount = 3,
            bodySmali = """
                if-eqz p0, :zero
                check-cast p0, $PLAY_QUEUE_MANAGER
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getQueueName}()$PLAY_QUEUE
                move-result-object v0
                if-eqz v0, :zero
                invoke-virtual {v0}, $PLAY_QUEUE->size()I
                move-result v0
                return v0
                :zero
                const/4 v0, 0x0
                return v0
            """,
        )

        managerCls.replaceQueueStub(
            name = "isSingleTrackQueue",
            params = listOf("Ljava/lang/Object;"),
            returnType = "Z",
            registerCount = 4,
            bodySmali = """
                if-eqz p0, :ret_false
                check-cast p0, $PLAY_QUEUE_MANAGER
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getQueueName}()$PLAY_QUEUE
                move-result-object v0
                if-eqz v0, :ret_false
                invoke-virtual {v0}, $PLAY_QUEUE->size()I
                move-result v1
                const/4 v2, 0x1
                if-ne v1, v2, :ret_false
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getCurrentItemName}()$PLAY_QUEUE_ITEM
                move-result-object v0
                instance-of v0, v0, $PLAY_QUEUE_TRACK
                return v0
                :ret_false
                const/4 v0, 0x0
                return v0
            """,
        )

        managerCls.replaceQueueStub(
            name = "getCurrentTrackKey",
            params = listOf("Ljava/lang/Object;"),
            returnType = "Ljava/lang/String;",
            registerCount = 3,
            bodySmali = """
                if-eqz p0, :ret_null
                check-cast p0, $PLAY_QUEUE_MANAGER
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getCurrentItemName}()$PLAY_QUEUE_ITEM
                move-result-object v0
                if-eqz v0, :ret_null
                invoke-virtual {v0}, $PLAY_QUEUE_ITEM->getUrn()$URN
                move-result-object v0
                if-eqz v0, :ret_null
                invoke-virtual {v0}, Ljava/lang/Object;->toString()Ljava/lang/String;
                move-result-object v0
                return-object v0
                :ret_null
                const/4 v0, 0x0
                return-object v0
            """,
        )

        managerCls.replaceQueueStub(
            name = "enableShuffle",
            params = listOf("Ljava/lang/Object;"),
            returnType = "Z",
            registerCount = 5,
            bodySmali = """
                if-eqz p0, :ret_false
                check-cast p0, $PLAY_QUEUE_MANAGER
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getQueueName}()$PLAY_QUEUE
                move-result-object v0
                if-eqz v0, :ret_false
                instance-of v1, v0, $PLAY_QUEUE_SHUFFLED
                if-eqz v1, :not_shuffled
                const/4 v0, 0x1
                return v0
                :not_shuffled
                invoke-virtual {v0}, $PLAY_QUEUE->size()I
                move-result v1
                const/4 v2, 0x1
                if-le v1, v2, :ret_false
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getCurrentItemName}()$PLAY_QUEUE_ITEM
                move-result-object v3
                if-eqz v3, :ret_false
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getPosName}()I
                move-result v3
                add-int/lit8 v3, v3, 0x1
                if-lt v3, v1, :start_ok
                const/4 v3, 0x0
                :start_ok
                invoke-virtual {v0, v3}, $PLAY_QUEUE->shuffle(I)$PLAY_QUEUE_SHUFFLED
                move-result-object v0
                invoke-virtual {p0, v0}, $PLAY_QUEUE_MANAGER->${pqmMembers.applyReorderedName}($PLAY_QUEUE)V
                return v2
                :ret_false
                const/4 v0, 0x0
                return v0
            """,
        )

        managerCls.replaceQueueStub(
            name = "disableShuffle",
            params = listOf("Ljava/lang/Object;", "I"),
            returnType = "Z",
            registerCount = 7,
            bodySmali = """
                if-eqz p0, :ret_false
                check-cast p0, $PLAY_QUEUE_MANAGER
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getQueueName}()$PLAY_QUEUE
                move-result-object v0
                if-eqz v0, :ret_false
                const/4 v1, 0x1
                if-ne p1, v1, :check_all
                sget-object v2, $REPEAT_MODE->REPEAT_ONE:$REPEAT_MODE
                goto :resolved
                :check_all
                const/4 v1, 0x2
                if-ne p1, v1, :use_none
                sget-object v2, $REPEAT_MODE->REPEAT_ALL:$REPEAT_MODE
                goto :resolved
                :use_none
                sget-object v2, $REPEAT_MODE->REPEAT_NONE:$REPEAT_MODE
                :resolved
                instance-of v1, v0, $PLAY_QUEUE_SHUFFLED
                if-nez v1, :is_shuffled
                const/4 v0, 0x1
                invoke-virtual {p0, v2, v0}, $PLAY_QUEUE_MANAGER->${pqmMembers.setRepeatModeName}(${REPEAT_MODE}Z)V
                return v0
                :is_shuffled
                invoke-virtual {v0}, $PLAY_QUEUE->size()I
                move-result v1
                invoke-virtual {p0}, $PLAY_QUEUE_MANAGER->${pqmMembers.getCurrentItemName}()$PLAY_QUEUE_ITEM
                move-result-object v3
                if-eqz v3, :fallback_repeat
                check-cast v0, $PLAY_QUEUE_SHUFFLED
                invoke-virtual {v0}, $PLAY_QUEUE_SHUFFLED->getOriginalQueue()$PLAY_QUEUE
                move-result-object v0
                if-eqz v0, :fallback_repeat
                invoke-virtual {v0, v3}, $PLAY_QUEUE->indexOfPlayQueueItem($PLAY_QUEUE_ITEM)I
                move-result v4
                if-ltz v4, :fallback_repeat
                if-ge v4, v1, :fallback_repeat
                invoke-virtual {v0}, $PLAY_QUEUE->getRepeatMode()$REPEAT_MODE
                move-result-object v4
                if-eq v4, v2, :skip_copy
                invoke-virtual {v0, v2}, $PLAY_QUEUE->withNewRepeatMode($REPEAT_MODE)$PLAY_QUEUE
                move-result-object v0
                :skip_copy
                invoke-virtual {p0, v0}, $PLAY_QUEUE_MANAGER->${pqmMembers.applyReorderedName}($PLAY_QUEUE)V
                const/4 v0, 0x1
                invoke-virtual {p0, v2, v0}, $PLAY_QUEUE_MANAGER->${pqmMembers.setRepeatModeName}(${REPEAT_MODE}Z)V
                return v0
                :fallback_repeat
                const/4 v0, 0x1
                invoke-virtual {p0, v2, v0}, $PLAY_QUEUE_MANAGER->${pqmMembers.setRepeatModeName}(${REPEAT_MODE}Z)V
                return v0
                :ret_false
                const/4 v0, 0x0
                return v0
            """,
        )

        val castBody = if (castInfo != null) {
            val (fieldName, methodName, invokeOp) = castInfo
            """
                if-eqz p0, :ret_false
                check-cast p0, $CAST_DEP_FUNC
                iget-object v0, p0, $CAST_DEP_FUNC->$fieldName:$CAST_CONN_HELPER
                if-eqz v0, :ret_false
                $invokeOp {v0}, $CAST_CONN_HELPER->$methodName()Z
                move-result v0
                return v0
                :ret_false
                const/4 v0, 0x0
                return v0
            """
        } else {
            "const/4 v0, 0x0\nreturn v0"
        }
        managerCls.replaceQueueStub("isCastingHelper", listOf("Ljava/lang/Object;"), "Z", 3, castBody)

        managerCls.replaceQueueStub(
            name = "hasTrackItem",
            params = listOf("Ljava/lang/Object;"),
            returnType = "Z",
            registerCount = 3,
            bodySmali = """
                instance-of v0, p0, $PLAYER_TRACK_STATE
                if-eqz v0, :ret_false
                check-cast p0, $PLAYER_TRACK_STATE
                iget-object v0, p0, $PLAYER_TRACK_STATE->$trackItemFieldName:$TRACK_ITEM
                if-eqz v0, :ret_false
                const/4 v0, 0x1
                return v0
                :ret_false
                const/4 v0, 0x0
                return v0
            """,
        )

        managerCls.replaceQueueStub(
            name = "getHolderShareView",
            params = listOf("Ljava/lang/Object;"),
            returnType = "Landroid/view/View;",
            registerCount = 3,
            bodySmali = """
                instance-of v0, p0, $TRACK_PAGE_VIEW_HOLDER
                if-eqz v0, :ret_null
                check-cast p0, $TRACK_PAGE_VIEW_HOLDER
                iget-object v0, p0, $TRACK_PAGE_VIEW_HOLDER->$shareFieldName:Landroid/view/View;
                return-object v0
                :ret_null
                const/4 v0, 0x0
                return-object v0
            """,
        )
    }
}