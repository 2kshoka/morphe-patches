package patches.soundcloud

import app.morphe.patcher.patch.BytecodePatchBuilder
import app.morphe.patcher.patch.bytecodePatch

private val CATEGORIES = mapOf(
    "Liquid glass tab bar" to "Interface",
    "Realtime miniplayer audio visualizer" to "Interface",
    "AMOLED dark theme" to "Interface",
    "Russian language" to "Interface",
    "Hide Cast icon" to "Interface",
    "Hide Message icon" to "Interface",
    "Glass player widget" to "Interface",
    "Disable analytics" to "Privacy & Ads",
    "Disable consent popup" to "Privacy & Ads",
    "Remove ads and upsells" to "Privacy & Ads",
    "Enable SoundCloud Go" to "Privacy & Ads",
    "Download tracks from anywhere" to "Playback & Features",
    "Sleep timer in track menu" to "Playback & Features",
    "Home in Android Auto" to "Playback & Features",
)

internal fun scPatch(
    name: String,
    description: String,
    default: Boolean = true,
    block: BytecodePatchBuilder.() -> Unit,
) = bytecodePatch(name = name, description = description, default = default) {
    compatibleWith(soundcloud)
    CATEGORIES[name]?.let { category(it) }
    dependsOn(originalInput)
    block()
}
