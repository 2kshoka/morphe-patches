package patches.soundcloud

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import patches.shared.uniqueMatch

private const val SC_ROOT = "Lcom/soundcloud/android/"
private const val AUDIO_TAP = "Lnl/johninnl/soundcloud/AudioTapProcessor;"
private const val ANALYZER = "Lnl/johninnl/soundcloud/RealtimeAudioAnalyzer;"
private const val PALETTE_TRACKER = "Lnl/johninnl/soundcloud/CoverPaletteTracker;"

@Suppress("unused")
val miniPlayerVisualizerPatch = bytecodePatch(
    name = "Mini-player real-time audio visualizer",
    description = "Captures live Media3 PCM audio and playback timing to drive a real-time filled-wave visualizer inside the Liquid Glass mini-player.",
    default = true,
) {
    compatibleWith(soundcloud)
    dependsOn(originalInput, liquidGlassTabBarPatch)
    extendWith("extensions/soundcloud.mpe")

    execute {
        // 1. Hook Media3 DefaultAudioSink$DefaultAudioProcessorChain.<init>(AudioProcessor[])
        val processorChainCtor = Fingerprint(
            definingClass = "Landroidx/media3/exoplayer/audio/DefaultAudioSink\$DefaultAudioProcessorChain;",
            name = "<init>",
            parameters = listOf("[Landroidx/media3/common/audio/AudioProcessor;"),
        ).uniqueMatch().method

        processorChainCtor.addInstructions(
            0,
            """
                invoke-static { p1 }, $AUDIO_TAP->withProcessor([Landroidx/media3/common/audio/AudioProcessor;)[Landroidx/media3/common/audio/AudioProcessor;
                move-result-object p1
            """.trimIndent(),
        )

        // 2. Hook ExoPlayer state listener (playWhenReady, playbackState)
        val stateMethod = Fingerprint(
            definingClass = "${SC_ROOT}exoplayer/BaseExoPlayer\$exoPlayerEventListener\$1;",
            name = "onPlayerStateChanged",
            returnType = "V",
            parameters = listOf("Z", "I"),
        ).uniqueMatch().method

        stateMethod.addInstruction(
            0,
            "invoke-static/range { p1 .. p2 }, $ANALYZER->onPlayerStateChanged(ZI)V",
        )

        // 3. Hook LocalPlayback progress event for accurate audio/UI synchronization
        val progressEvent = "${SC_ROOT}playback/core/event/ProgressChangeEvent;"
        val progressMethod = Fingerprint(
            definingClass = "${SC_ROOT}playback/players/playback/local/LocalPlayback;",
            returnType = "V",
            parameters = listOf(progressEvent),
        ).uniqueMatch().method

        val paramWords = 1 /* this */ + 1 /* ProgressChangeEvent */
        val localRegs = (progressMethod.implementation?.registerCount ?: 0) - paramWords
        if (localRegs < 2) {
            throw PatchException("LocalPlayback progress method needs >= 2 local registers (has $localRegs)")
        }

        // Resolve the first long field (position ms) safely; in 2026.12.03-release it is 'b:J'
        val posFieldName = progressMethod.instructions.firstNotNullOfOrNull { insn ->
            val ref = (insn as? ReferenceInstruction)?.reference as? FieldReference
            if (ref != null && ref.definingClass == progressEvent && ref.type == "J") ref.name else null
        } ?: "b"

        progressMethod.addInstructions(
            0,
            """
                move-object/from16 v0, p1
                iget-wide v0, v0, $progressEvent->$posFieldName:J
                invoke-static/range { v0 .. v1 }, $ANALYZER->onProgressMs(J)V
            """.trimIndent(),
        )

        // 4. Hook MediaService metadata updates for track key & cover bitmap extraction
        val metadataMethod = Fingerprint(
            definingClass = "${SC_ROOT}playback/players/MediaService;",
            name = "o",
            returnType = "V",
            parameters = listOf("Landroid/support/v4/media/MediaMetadataCompat;"),
        ).uniqueMatch().method

        metadataMethod.addInstruction(
            0,
            "invoke-static/range { p1 .. p1 }, $PALETTE_TRACKER->onMediaMetadata(Ljava/lang/Object;)V",
        )
    }
}