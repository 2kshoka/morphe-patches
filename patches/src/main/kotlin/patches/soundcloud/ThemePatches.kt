package patches.soundcloud

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.Option
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.stringOption
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import patches.shared.uniqueMatch

// Theme patches ported from V4n1X/morphe-patches (AMOLED derived from Hoo-dles/morphe-patches).

private val HEX_COLOR_REGEX = Regex("^#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
private var amoledBgColorOption: Option<String>? = null

private fun normalizeHexColor(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (!HEX_COLOR_REGEX.matches(trimmed)) return "#FF000000"
    return if (trimmed.length == 7) {
        "#FF${trimmed.substring(1).uppercase()}"
    } else {
        trimmed.uppercase()
    }
}

private fun parseArgbColor(normalizedHex: String): Int =
    java.lang.Long.parseLong(normalizedHex.substring(1), 16).toInt()

/** Inserts [smali] right before the method's final instruction (its return). */
private fun MutableMethod.addInstructionsToEnd(smali: String) =
    addInstructions(instructions.count() - 1, smali)

/** First element in the list whose [attribute] equals [value], or null. */
private fun NodeList.findElementByAttributeValue(attribute: String, value: String): Element? {
    for (index in 0 until length) {
        val element = item(index) as? Element ?: continue
        if (element.getAttribute(attribute) == value) return element
    }
    return null
}

private val amoledBottomBarPatch = bytecodePatch {
    dependsOn(originalInput)
    execute {
        val colorInt = parseArgbColor(normalizeHexColor(amoledBgColorOption?.value))
        Fingerprint(
            definingClass = "Lcom/soundcloud/android/ui/components/navigations/BottomTabBarRestyle;",
            name = "<init>",
            parameters = listOf("Landroid/content/Context;", "Landroid/util/AttributeSet;", "I"),
        ).uniqueMatch().method.addInstructionsToEnd(
            """
                const p1, $colorInt
                invoke-virtual {p0, p1}, Landroid/view/View;->setBackgroundColor(I)V
            """.trimIndent(),
        )
    }
}

@Suppress("unused")
val amoledPatch = resourcePatch(
    name = "AMOLED dark theme",
    description = "Changes dark theme surfaces, the bottom navigation bar, and the mini-player footer to true black (#000000) or a chosen hex color while preserving SoundCloud orange accents.",
    default = true,
) {
    compatibleWith(soundcloud)
    category(INTERFACE)
    dependsOn(originalInput, amoledBottomBarPatch)

    amoledBgColorOption = stringOption(
        key = "darkBackgroundColor",
        default = "#000000",
        values = mapOf(
            "Pure black (AMOLED)" to "#000000",
            "Charcoal" to "#121212",
            "Midnight blue" to "#0B1020",
            "Deep violet" to "#130D1F",
            "Dark emerald" to "#0A1714",
            "Warm espresso" to "#18110E",
        ),
        title = "Dark theme background color",
        description = "Hex color (#RRGGBB or #AARRGGBB) for dark theme surfaces, dialogs, bottom navigation bar, and mini-player footer.",
        required = true,
    ) { it != null && HEX_COLOR_REGEX.matches(it.trim()) }

    execute {
        val trueBlack = "@color/blackOT"
        val normalizedHex = normalizeHexColor(amoledBgColorOption?.value)
        val isDefaultBlack = normalizedHex == "#FF000000"
        val surfaceColor = if (isDefaultBlack) trueBlack else normalizedHex
        val dialogColor = if (isDefaultBlack) "#000000" else normalizedHex

        // Background surface colors
        document("res/values/colors.xml").use { document ->
            val colors = document.getElementsByTagName("color")
            listOf(
                "dark_mode_surface",
                "design_dark_default_color_background",
                "design_dark_default_color_surface",
            ).forEach { colors.findElementByAttributeValue("name", it)?.textContent = surfaceColor }

            colors.findElementByAttributeValue("name", "dialog_dark")?.textContent = dialogColor

            // Only override base @color/black when using true black so light-mode black text/icons stay untouched.
            if (isDefaultBlack) {
                colors.findElementByAttributeValue("name", "black")?.textContent = "#000000"
            }
        }

        // The player also selects a separate drawable on dark surfaces.
        // Older releases may only include the default variant.
        listOf("bth_footer_shape", "bth_footer_shape_dark_surfaces").forEach { name ->
            val path = "res/drawable/$name.xml"
            if (name.endsWith("dark_surfaces") && !get(path).isFile) return@forEach

            document(path).use { document ->
                val shapes = document.getElementsByTagName("shape")
                for (index in 0 until shapes.length) {
                    val shape = shapes.item(index) as Element
                    val gradients = shape.getElementsByTagName("gradient")
                    while (gradients.length > 0) shape.removeChild(gradients.item(0))
                    val solid = shape.getElementsByTagName("solid").item(0) as? Element
                        ?: document.createElement("solid").also { shape.appendChild(it) }
                    solid.setAttribute("android:color", surfaceColor)
                }
            }
        }
    }
}