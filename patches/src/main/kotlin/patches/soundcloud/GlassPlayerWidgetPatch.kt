package patches.soundcloud

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import java.io.File
import patches.shared.uniqueMatch

private const val WIDGET_PKG = "Lcom/soundcloud/android/playback/widget/"
private const val PRESENTER = "${WIDGET_PKG}PlayerWidgetPresenter;"
private const val BUILDER = "${WIDGET_PKG}PlayerWidgetRemoteViewsBuilder;"
private const val WIDGET_ITEM = "${WIDGET_PKG}WidgetItem;"
private const val WIDGET_TRACK = "${WIDGET_PKG}WidgetItem\$Track;"
private const val PROVIDER = "${WIDGET_PKG}service/PlayerAppWidgetProvider;"
private const val GLASS_WIDGET = "Lnl/johninnl/soundcloud/GlassPlayerWidget;"

private val WIDGET_PLAYER_LAYOUT_XML = """<?xml version="1.0" encoding="utf-8"?>
<RelativeLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@id/widget_body"
    android:theme="@style/Theme.AppWidget.AppWidgetContainer"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:contentDescription="@string/widget_touch_to_open">

    <ImageView
        android:id="@+id/morphe_widget_bg"
        android:src="@drawable/morphe_widget_glass_fallback"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:importantForAccessibility="no"
        android:scaleType="fitXY" />

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:gravity="center_vertical"
        android:orientation="horizontal"
        android:paddingStart="12dp"
        android:paddingTop="8dp"
        android:paddingEnd="10dp"
        android:paddingBottom="8dp">

        <ImageView
            android:id="@id/icon"
            android:layout_width="@dimen/placeholder_64"
            android:layout_height="@dimen/placeholder_64"
            android:layout_marginEnd="12dp"
            android:importantForAccessibility="no"
            android:scaleType="centerCrop"
            android:src="@drawable/morphe_widget_art_fallback" />

        <LinearLayout
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_weight="1"
            android:gravity="center_vertical"
            android:orientation="vertical">

            <LinearLayout
                android:id="@id/text_layout"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:gravity="center_vertical"
                android:orientation="horizontal"
                android:paddingBottom="6dp">

                <TextView
                    android:id="@id/user_txt"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:ellipsize="end"
                    android:focusable="true"
                    android:fontFamily="sans-serif-medium"
                    android:maxWidth="115dp"
                    android:maxLines="1"
                    android:singleLine="true"
                    android:textColor="#FFF7F9FC"
                    android:textSize="13.5sp"
                    android:visibility="gone" />

                <TextView
                    android:id="@id/separator_txt"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginStart="5dp"
                    android:layout_marginEnd="5dp"
                    android:text="@string/bullet"
                    android:textColor="#80FFFFFF"
                    android:textSize="13sp"
                    android:visibility="gone" />

                <TextView
                    android:id="@id/title_txt"
                    android:layout_width="0dp"
                    android:layout_height="wrap_content"
                    android:layout_weight="1"
                    android:ellipsize="end"
                    android:focusable="true"
                    android:fontFamily="sans-serif"
                    android:maxLines="1"
                    android:singleLine="true"
                    android:textColor="#FFD4DCE8"
                    android:textSize="13.5sp" />
            </LinearLayout>

            <LinearLayout
                android:id="@id/button_layout"
                android:layout_width="match_parent"
                android:layout_height="44dp"
                android:gravity="center_vertical"
                android:orientation="horizontal">

                <FrameLayout
                    android:layout_width="0dp"
                    android:layout_height="match_parent"
                    android:layout_weight="1">

                    <ImageButton
                        android:id="@id/prev"
                        android:layout_width="40dp"
                        android:layout_height="40dp"
                        android:layout_gravity="center"
                        android:background="@drawable/morphe_widget_circle_btn"
                        android:contentDescription="@string/accessibility_previous"
                        android:padding="10dp"
                        android:scaleType="centerInside"
                        android:src="@drawable/morphe_ic_prev" />
                </FrameLayout>

                <FrameLayout
                    android:layout_width="0dp"
                    android:layout_height="match_parent"
                    android:layout_weight="1">

                    <ImageView
                        android:id="@+id/morphe_widget_btn_aura"
                        android:layout_width="42dp"
                        android:layout_height="42dp"
                        android:layout_gravity="center"
                        android:importantForAccessibility="no"
                        android:src="@drawable/morphe_widget_btn_aura" />

                    <ImageButton
                        android:id="@id/toggle_playback"
                        android:layout_width="40dp"
                        android:layout_height="40dp"
                        android:layout_gravity="center"
                        android:background="@drawable/morphe_widget_circle_btn"
                        android:contentDescription="@string/accessibility_play"
                        android:padding="10dp"
                        android:scaleType="centerInside"
                        android:src="@drawable/morphe_ic_play" />
                </FrameLayout>

                <FrameLayout
                    android:layout_width="0dp"
                    android:layout_height="match_parent"
                    android:layout_weight="1">

                    <ImageButton
                        android:id="@id/next"
                        android:layout_width="40dp"
                        android:layout_height="40dp"
                        android:layout_gravity="center"
                        android:background="@drawable/morphe_widget_circle_btn"
                        android:contentDescription="@string/accessibility_next"
                        android:padding="10dp"
                        android:scaleType="centerInside"
                        android:src="@drawable/morphe_ic_next" />
                </FrameLayout>

                <ImageView
                    android:id="@+id/morphe_widget_divider"
                    android:layout_width="1dp"
                    android:layout_height="22dp"
                    android:layout_marginStart="4dp"
                    android:layout_marginEnd="4dp"
                    android:importantForAccessibility="no"
                    android:src="@drawable/morphe_widget_divider" />

                <FrameLayout
                    android:layout_width="0dp"
                    android:layout_height="match_parent"
                    android:layout_weight="1">

                    <ImageButton
                        android:id="@id/btn_like"
                        android:layout_width="40dp"
                        android:layout_height="40dp"
                        android:layout_gravity="center"
                        android:background="@drawable/morphe_widget_like_ripple"
                        android:contentDescription="@string/accessibility_like_action"
                        android:padding="9dp"
                        android:scaleType="centerInside"
                        android:src="@drawable/morphe_ic_heart" />
                </FrameLayout>
            </LinearLayout>
        </LinearLayout>
    </LinearLayout>
</RelativeLayout>
""".trimIndent()

private val WIDGET_EMPTY_LAYOUT_XML = """<?xml version="1.0" encoding="utf-8"?>
<RelativeLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@id/empty_view"
    android:theme="@style/Theme.AppWidget.AppWidgetContainer"
    android:layout_width="match_parent"
    android:layout_height="match_parent">

    <ImageView
        android:id="@+id/morphe_widget_empty_bg"
        android:src="@drawable/morphe_widget_glass_fallback"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:importantForAccessibility="no"
        android:scaleType="fitXY" />

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:gravity="center_vertical"
        android:orientation="horizontal"
        android:paddingStart="12dp"
        android:paddingTop="8dp"
        android:paddingEnd="16dp"
        android:paddingBottom="8dp">

        <ImageView
            android:id="@id/logo"
            android:layout_width="@dimen/placeholder_64"
            android:layout_height="@dimen/placeholder_64"
            android:layout_marginEnd="14dp"
            android:importantForAccessibility="no"
            android:scaleType="centerCrop"
            android:src="@drawable/morphe_widget_art_fallback" />

        <TextView
            android:id="@id/text_prompt"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_weight="1"
            android:ellipsize="end"
            android:fontFamily="sans-serif-medium"
            android:maxLines="1"
            android:text="@string/widget_touch_to_open"
            android:textColor="#FFF5F7FA"
            android:textSize="15sp" />
    </LinearLayout>
</RelativeLayout>
""".trimIndent()
private val DRAWABLES: Map<String, String> = mapOf(
    "morphe_widget_glass_fallback.xml" to """<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
    <corners android:radius="26dp" />
    <gradient
        android:angle="315"
        android:startColor="#D81B2130"
        android:centerColor="#D8141822"
        android:endColor="#D81B182C" />
    <stroke android:width="1.2dp" android:color="#38FFFFFF" />
</shape>
""".trimIndent(),
    "morphe_widget_art_fallback.xml" to """<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
    <corners android:radius="14dp" />
    <solid android:color="#CC1D2230" />
    <stroke android:width="1dp" android:color="#2EFFFFFF" />
</shape>
""".trimIndent(),
    "morphe_widget_circle_btn.xml" to """<?xml version="1.0" encoding="utf-8"?>
<ripple xmlns:android="http://schemas.android.com/apk/res/android" android:color="#40FFFFFF">
    <item>
        <shape android:shape="oval">
            <gradient
                android:angle="270"
                android:startColor="#30FFFFFF"
                android:endColor="#14FFFFFF" />
            <stroke android:width="1dp" android:color="#44FFFFFF" />
        </shape>
    </item>
</ripple>
""".trimIndent(),
    "morphe_widget_like_ripple.xml" to """<?xml version="1.0" encoding="utf-8"?>
<ripple xmlns:android="http://schemas.android.com/apk/res/android" android:color="#38FFFFFF">
    <item android:id="@android:id/mask">
        <shape android:shape="oval">
            <solid android:color="#FFFFFFFF" />
        </shape>
    </item>
</ripple>
""".trimIndent(),
    "morphe_widget_btn_aura.xml" to """<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="oval">
    <solid android:color="#48FFFFFF" />
</shape>
""".trimIndent(),
    "morphe_widget_divider.xml" to """<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
    <gradient
        android:angle="270"
        android:startColor="#00FFFFFF"
        android:centerColor="#55FFFFFF"
        android:endColor="#00FFFFFF" />
</shape>
""".trimIndent(),
    "morphe_ic_prev.xml" to """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
    <path android:fillColor="#FFFFFFFF" android:pathData="M6,6h2.2v12H6zM17.5,6.4c0,-0.4 -0.45,-0.65 -0.8,-0.42L8.9,11.58c-0.3,0.2 -0.3,0.64 0,0.84l7.8,5.6c0.35,0.23 0.8,-0.02 0.8,-0.42V6.4z" />
</vector>
""".trimIndent(),
    "morphe_ic_next.xml" to """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
    <path android:fillColor="#FFFFFFFF" android:pathData="M15.8,6H18v12h-2.2zM6.5,6.4c0,-0.4 0.45,-0.65 0.8,-0.42l7.8,5.6c0.3,0.2 0.3,0.64 0,0.84l-7.8,5.6c-0.35,0.23 -0.8,-0.02 -0.8,-0.42V6.4z" />
</vector>
""".trimIndent(),
    "morphe_ic_play.xml" to """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
    <path android:fillColor="#FFFFFFFF" android:pathData="M8,5.8c0,-0.45 0.5,-0.72 0.88,-0.48l10.2,6.2c0.36,0.22 0.36,0.74 0,0.96l-10.2,6.2C8.5,18.92 8,18.65 8,18.2V5.8z" />
</vector>
""".trimIndent(),
    "morphe_ic_pause.xml" to """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
    <path android:fillColor="#FFFFFFFF" android:pathData="M7.5,6h3c0.55,0 1,0.45 1,1v10c0,0.55 -0.45,1 -1,1h-3c-0.55,0 -1,-0.45 -1,-1V7c0,-0.55 0.45,-1 1,-1zM13.5,6h3c0.55,0 1,0.45 1,1v10c0,0.55 -0.45,1 -1,1h-3c-0.55,0 -1,-0.45 -1,-1V7c0,-0.55 0.45,-1 1,-1z" />
</vector>
""".trimIndent(),
    "morphe_ic_heart.xml" to """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
    <path
        android:fillColor="#00000000"
        android:strokeColor="#FFFFFFFF"
        android:strokeWidth="1.8"
        android:strokeLineJoin="round"
        android:strokeLineCap="round"
        android:pathData="M12,20.3c-0.25,0 -0.5,-0.08 -0.7,-0.25C7.1,16.5 3.5,13.4 3.5,9.3C3.5,6.4 5.7,4.2 8.5,4.2c1.55,0 2.95,0.75 3.5,1.9c0.55,-1.15 1.95,-1.9 3.5,-1.9c2.8,0 5,2.2 5,5.1c0,4.1 -3.6,7.2 -7.8,10.75C12.5,20.22 12.25,20.3 12,20.3z" />
</vector>
""".trimIndent(),
    "morphe_ic_heart_active.xml" to """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M12,20.3c-0.25,0 -0.5,-0.08 -0.7,-0.25C7.1,16.5 3.5,13.4 3.5,9.3C3.5,6.4 5.7,4.2 8.5,4.2c1.55,0 2.95,0.75 3.5,1.9c0.55,-1.15 1.95,-1.9 3.5,-1.9c2.8,0 5,2.2 5,5.1c0,4.1 -3.6,7.2 -7.8,10.75C12.5,20.22 12.25,20.3 12,20.3z" />
</vector>
""".trimIndent(),
)

internal val glassPlayerWidgetResourcePatch = resourcePatch {
    dependsOn(originalInput)
    execute {
        val playerLayoutPath = "res/layout/widget_player.xml"
        if (!get(playerLayoutPath).isFile) {
            throw PatchException("SoundCloud $playerLayoutPath not found")
        }
        get(playerLayoutPath, false).writeText(WIDGET_PLAYER_LAYOUT_XML)

        val emptyLayoutPath = "res/layout/widget_empty_player.xml"
        if (get(emptyLayoutPath).isFile) {
            get(emptyLayoutPath, false).writeText(WIDGET_EMPTY_LAYOUT_XML)
        }

        // Qualified variants (layout-v31, layout-land, ...) would otherwise keep the stock look on some devices.
        get("res", false).listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("layout-") }
            ?.forEach { dir ->
                val player = File(dir, "widget_player.xml")
                if (player.isFile) player.writeText(WIDGET_PLAYER_LAYOUT_XML)
                val empty = File(dir, "widget_empty_player.xml")
                if (empty.isFile) empty.writeText(WIDGET_EMPTY_LAYOUT_XML)
            }

        for ((fileName, xml) in DRAWABLES) {
            val out = get("res/drawable/$fileName", false)
            out.parentFile.mkdirs()
            out.writeText(xml)
        }
    }
}

@Suppress("unused")
val glassPlayerWidgetPatch = bytecodePatch(
    name = "Glass player widget",
    description = "Redesigns SoundCloud's home screen player widget with dark glassmorphism, rounded artwork, minimalist controls, and adaptive colors extracted from the current track cover.",
    default = true,
) {
    compatibleWith(soundcloud)
    dependsOn(originalInput, glassPlayerWidgetResourcePatch)
    extendWith("extensions/soundcloud.mpe")

    execute {
        val presenterClass = classDefBy(PRESENTER)
        val ctxField = presenterClass.fields.singleOrNull { it.type == "Landroid/content/Context;" }?.name
            ?: throw PatchException("SoundCloud PlayerWidgetPresenter Context field changed")
        val mgrField = presenterClass.fields.singleOrNull { it.type == "Landroid/appwidget/AppWidgetManager;" }?.name
            ?: throw PatchException("SoundCloud PlayerWidgetPresenter AppWidgetManager field changed")
        val itemField = presenterClass.fields.singleOrNull { it.type == WIDGET_ITEM }?.name
            ?: throw PatchException("SoundCloud PlayerWidgetPresenter WidgetItem field changed")
        val builderField = presenterClass.fields.singleOrNull { it.type == BUILDER }?.name
            ?: throw PatchException("SoundCloud PlayerWidgetPresenter RemoteViewsBuilder field changed")

        val builderClass = classDefBy(BUILDER)
        val bitmapField = builderClass.fields.singleOrNull { it.type == "Landroid/graphics/Bitmap;" }?.name
            ?: throw PatchException("SoundCloud PlayerWidgetRemoteViewsBuilder Bitmap field changed")
        val playingField = builderClass.fields.singleOrNull { it.type == "Ljava/lang/Boolean;" }?.name
            ?: throw PatchException("SoundCloud PlayerWidgetRemoteViewsBuilder Boolean field changed")

        val trackClass = classDefBy(WIDGET_TRACK)
        val likedField = trackClass.fields.singleOrNull { it.type == "Z" }?.name
            ?: throw PatchException("SoundCloud WidgetItem.Track liked field changed")

        val getUrnInvoke = if (AccessFlags.INTERFACE.isSet(classDefBy(WIDGET_ITEM).accessFlags)) {
            "invoke-interface"
        } else {
            "invoke-virtual"
        }

        // 1. Decorate every RemoteViews update right before AppWidgetManager.updateAppWidget(...)
        val pushMethod = Fingerprint(
            definingClass = PRESENTER,
            returnType = "V",
            parameters = listOf("Landroid/widget/RemoteViews;"),
        ).uniqueMatch().method
        val regCount = pushMethod.implementation?.registerCount ?: 0
        if (regCount < 5) {
            throw PatchException("SoundCloud PlayerWidgetPresenter push method has too few registers ($regCount)")
        }

        pushMethod.addInstructionsWithLabels(
            0,
            """
                iget-object v0, p0, $PRESENTER->$builderField:$BUILDER
                if-eqz v0, :morphe_no_builder
                iget-object v1, v0, $BUILDER->$bitmapField:Landroid/graphics/Bitmap;
                iget-object v2, v0, $BUILDER->$playingField:Ljava/lang/Boolean;
                goto :morphe_set_media
                :morphe_no_builder
                const/4 v1, 0x0
                const/4 v2, 0x0
                :morphe_set_media
                invoke-static {v1, v2}, $GLASS_WIDGET->prepareMedia(Landroid/graphics/Bitmap;Ljava/lang/Boolean;)V
                iget-object v0, p0, $PRESENTER->$itemField:$WIDGET_ITEM
                if-eqz v0, :morphe_empty_item
                instance-of v1, v0, $WIDGET_TRACK
                if-eqz v1, :morphe_not_track
                move-object v2, v0
                check-cast v2, $WIDGET_TRACK
                iget-boolean v2, v2, $WIDGET_TRACK->$likedField:Z
                if-eqz v2, :morphe_item_key
                const/4 v1, 0x3
                goto :morphe_item_key
                :morphe_not_track
                const/4 v1, 0x0
                :morphe_item_key
                ${getUrnInvoke} {v0}, ${WIDGET_ITEM}->getUrn()Lcom/soundcloud/android/foundation/domain/Urn;
                move-result-object v0
                if-nez v0, :morphe_urn_present
                const/4 v0, 0x0
                goto :morphe_set_track
                :morphe_urn_present
                invoke-virtual {v0}, Ljava/lang/Object;->toString()Ljava/lang/String;
                move-result-object v0
                goto :morphe_set_track
                :morphe_empty_item
                const/4 v0, 0x0
                const/4 v1, 0x4
                :morphe_set_track
                invoke-static {v0, v1}, $GLASS_WIDGET->prepareTrack(Ljava/lang/String;I)V
                iget-object v0, p0, $PRESENTER->$ctxField:Landroid/content/Context;
                iget-object v1, p0, $PRESENTER->$mgrField:Landroid/appwidget/AppWidgetManager;
                invoke-static {v0, v1, p1}, $GLASS_WIDGET->decorate(Landroid/content/Context;Landroid/appwidget/AppWidgetManager;Landroid/widget/RemoteViews;)V
            """.trimIndent(),
        )

        val providerClass = mutableClassDefBy(PROVIDER)

        // 2. Clean up caches and pending transition callbacks when the last widget is removed.
        val existingOnDisabled = providerClass.methods.firstOrNull { method ->
            method.name == "onDisabled" &&
                method.parameterTypes.map { type -> type.toString() } == listOf("Landroid/content/Context;")
        }
        if (existingOnDisabled != null) {
            existingOnDisabled.addInstructions(0, "invoke-static {}, $GLASS_WIDGET->clear()V")
        } else {
            val onDisabledMethod = ImmutableMethod(
                providerClass.type,
                "onDisabled",
                listOf(ImmutableMethodParameter("Landroid/content/Context;", null, null)),
                "V",
                AccessFlags.PUBLIC.value,
                null,
                null,
                MutableMethodImplementation(2),
            ).toMutable()
            onDisabledMethod.addInstructions(
                0,
                """
                    invoke-super {p0, p1}, Landroid/appwidget/AppWidgetProvider;->onDisabled(Landroid/content/Context;)V
                    invoke-static {}, $GLASS_WIDGET->clear()V
                    return-void
                """.trimIndent(),
            )
            providerClass.methods.add(onDisabledMethod)
        }

        // 3. Re-render glass background cleanly when the user resizes the widget on the launcher.
        if (providerClass.methods.none { it.name == "onAppWidgetOptionsChanged" }) {
            val optionsMethod = ImmutableMethod(
                providerClass.type,
                "onAppWidgetOptionsChanged",
                listOf(
                    ImmutableMethodParameter("Landroid/content/Context;", null, null),
                    ImmutableMethodParameter("Landroid/appwidget/AppWidgetManager;", null, null),
                    ImmutableMethodParameter("I", null, null),
                    ImmutableMethodParameter("Landroid/os/Bundle;", null, null),
                ),
                "V",
                AccessFlags.PUBLIC.value,
                null,
                null,
                MutableMethodImplementation(7),
            ).toMutable()
            optionsMethod.addInstructions(
                0,
                """
                    invoke-super {p0, p1, p2, p3, p4}, Landroid/appwidget/AppWidgetProvider;->onAppWidgetOptionsChanged(Landroid/content/Context;Landroid/appwidget/AppWidgetManager;ILandroid/os/Bundle;)V
                    invoke-static {p1, p3, p4}, $GLASS_WIDGET->onOptionsChanged(Landroid/content/Context;ILandroid/os/Bundle;)V
                    const/4 v0, 0x1
                    new-array v0, v0, [I
                    const/4 v1, 0x0
                    aput p3, v0, v1
                    invoke-virtual {p0, p1, p2, v0}, ${PROVIDER}->onUpdate(Landroid/content/Context;Landroid/appwidget/AppWidgetManager;[I)V
                    return-void
                """.trimIndent(),
            )
            providerClass.methods.add(optionsMethod)
        }
    }
}


