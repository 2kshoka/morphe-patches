package patches.soundcloud

import app.morphe.patcher.patch.BytecodePatchBuilder
import app.morphe.patcher.patch.bytecodePatch

internal fun scPatch(
    categoryName: String,
    name: String,
    description: String,
    default: Boolean = true,
    block: BytecodePatchBuilder.() -> Unit,
) = bytecodePatch(name = name, description = description, default = default) {
    compatibleWith(soundcloud)
    category(categoryName)
    dependsOn(originalInput)
    block()
}