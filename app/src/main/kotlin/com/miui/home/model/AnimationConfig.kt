package com.miui.home.model

import kotlin.math.roundToInt

/**
 * Custom app open/close spring curve parameters (18 percentage multipliers, default 100 = 1.0x)
 * plus global and open/close animation rate multipliers.
 * Compatible with AddedSeriesHomeCustomAnimationCurve2 clipboard format.
 */
data class AnimationCurveConfig(
    val openCenterXDamping: Int = 100,
    val openCenterXStiffness: Int = 100,
    val openCenterYDamping: Int = 100,
    val openCenterYStiffness: Int = 100,
    val openScaleDamping: Int = 100,
    val openScaleStiffness: Int = 100,
    val closeCenterXStartDamping: Int = 100,
    val closeCenterXStartStiffness: Int = 100,
    val closeCenterYStartDamping: Int = 100,
    val closeCenterYStartStiffness: Int = 100,
    val closeScaleStartDamping: Int = 100,
    val closeScaleStartStiffness: Int = 100,
    val closeCenterXEndDamping: Int = 100,
    val closeCenterXEndStiffness: Int = 100,
    val closeCenterYEndDamping: Int = 100,
    val closeCenterYEndStiffness: Int = 100,
    val closeScaleEndDamping: Int = 100,
    val closeScaleEndStiffness: Int = 100,
    val globalAnimRate: Int = 100,
    val openCloseAnimRate: Int = 100,
) {
    val hasCustomCurve: Boolean
        get() = openCenterXDamping != 100 || openCenterXStiffness != 100 ||
            openCenterYDamping != 100 || openCenterYStiffness != 100 ||
            openScaleDamping != 100 || openScaleStiffness != 100 ||
            closeCenterXStartDamping != 100 || closeCenterXStartStiffness != 100 ||
            closeCenterYStartDamping != 100 || closeCenterYStartStiffness != 100 ||
            closeScaleStartDamping != 100 || closeScaleStartStiffness != 100 ||
            closeCenterXEndDamping != 100 || closeCenterXEndStiffness != 100 ||
            closeCenterYEndDamping != 100 || closeCenterYEndStiffness != 100 ||
            closeScaleEndDamping != 100 || closeScaleEndStiffness != 100 ||
            openCloseAnimRate != 100

    val globalRateFactor: Float get() = globalAnimRate / 100f
    val openCloseRateFactor: Float get() = openCloseAnimRate / 100f

    fun exportClipboard(): String {
        val values = listOf(
            openCenterXDamping, openCenterXStiffness,
            openCenterYDamping, openCenterYStiffness,
            openScaleDamping, openScaleStiffness,
            closeCenterXStartDamping, closeCenterXStartStiffness,
            closeCenterYStartDamping, closeCenterYStartStiffness,
            closeScaleStartDamping, closeScaleStartStiffness,
            closeCenterXEndDamping, closeCenterXEndStiffness,
            closeCenterYEndDamping, closeCenterYEndStiffness,
            closeScaleEndDamping, closeScaleEndStiffness,
            0, 0, 0, 0,
        )
        return "$CLIPBOARD_PREFIX${values.joinToString(",")}$CLIPBOARD_SUFFIX"
    }

    fun toPreferenceMap(): Map<String, String> = mapOf(
        Preference.CURVE_OPEN_X_DAMPING to openCenterXDamping.toFloat().toString(),
        Preference.CURVE_OPEN_X_STIFFNESS to openCenterXStiffness.toFloat().toString(),
        Preference.CURVE_OPEN_Y_DAMPING to openCenterYDamping.toFloat().toString(),
        Preference.CURVE_OPEN_Y_STIFFNESS to openCenterYStiffness.toFloat().toString(),
        Preference.CURVE_OPEN_SCALE_DAMPING to openScaleDamping.toFloat().toString(),
        Preference.CURVE_OPEN_SCALE_STIFFNESS to openScaleStiffness.toFloat().toString(),
        Preference.CURVE_CLOSE_X_START_DAMPING to closeCenterXStartDamping.toFloat().toString(),
        Preference.CURVE_CLOSE_X_START_STIFFNESS to closeCenterXStartStiffness.toFloat().toString(),
        Preference.CURVE_CLOSE_Y_START_DAMPING to closeCenterYStartDamping.toFloat().toString(),
        Preference.CURVE_CLOSE_Y_START_STIFFNESS to closeCenterYStartStiffness.toFloat().toString(),
        Preference.CURVE_CLOSE_SCALE_START_DAMPING to closeScaleStartDamping.toFloat().toString(),
        Preference.CURVE_CLOSE_SCALE_START_STIFFNESS to closeScaleStartStiffness.toFloat().toString(),
        Preference.CURVE_CLOSE_X_END_DAMPING to closeCenterXEndDamping.toFloat().toString(),
        Preference.CURVE_CLOSE_X_END_STIFFNESS to closeCenterXEndStiffness.toFloat().toString(),
        Preference.CURVE_CLOSE_Y_END_DAMPING to closeCenterYEndDamping.toFloat().toString(),
        Preference.CURVE_CLOSE_Y_END_STIFFNESS to closeCenterYEndStiffness.toFloat().toString(),
        Preference.CURVE_CLOSE_SCALE_END_DAMPING to closeScaleEndDamping.toFloat().toString(),
        Preference.CURVE_CLOSE_SCALE_END_STIFFNESS to closeScaleEndStiffness.toFloat().toString(),
    )

    companion object {
        val Default = AnimationCurveConfig()
        const val CLIPBOARD_PREFIX = "AddedSeriesHomeCustomAnimationCurve2, Start ⇨"
        const val CLIPBOARD_SUFFIX = "⇦ End"
        const val PARAM_MIN = 10
        const val PARAM_MAX = 300

        /** Parses clipboard text in AddedSeriesHomeCustomAnimationCurve2 format (18 or 22 values). */
        fun parseClipboard(raw: String): AnimationCurveConfig? {
            val start = raw.indexOf(CLIPBOARD_PREFIX)
            val end = raw.indexOf(CLIPBOARD_SUFFIX)
            if (start < 0 || end <= start) return null
            val payload = raw.substring(start + CLIPBOARD_PREFIX.length, end).trim()
            val parts = payload.split(',').map { it.trim().toIntOrNull() ?: return null }
            if (parts.size < 18) return null
            fun clamp(index: Int) = parts[index].coerceIn(PARAM_MIN, PARAM_MAX)
            return AnimationCurveConfig(
                openCenterXDamping = clamp(0),
                openCenterXStiffness = clamp(1),
                openCenterYDamping = clamp(2),
                openCenterYStiffness = clamp(3),
                openScaleDamping = clamp(4),
                openScaleStiffness = clamp(5),
                closeCenterXStartDamping = clamp(6),
                closeCenterXStartStiffness = clamp(7),
                closeCenterYStartDamping = clamp(8),
                closeCenterYStartStiffness = clamp(9),
                closeScaleStartDamping = clamp(10),
                closeScaleStartStiffness = clamp(11),
                closeCenterXEndDamping = clamp(12),
                closeCenterXEndStiffness = clamp(13),
                closeCenterYEndDamping = clamp(14),
                closeCenterYEndStiffness = clamp(15),
                closeScaleEndDamping = clamp(16),
                closeScaleEndStiffness = clamp(17),
            )
        }
    }
}

data class WallpaperZoomConfig(
    val disabled: Boolean = false,
    val folderZoom: Boolean = false,
    val shortcutZoom: Boolean = false,
    val unlockZoom: Boolean = false,
    val appZoomMul: Float = 1f,
    val recentZoomMul: Float = 1f,
    val zoomTime: Float = 1f,
    val zoomDamping: Float = 1f,
    val folderZoomMul: Float = 1f,
    val folderZoomTime: Float = 1f,
    val folderZoomDamping: Float = 1f,
    val unlockZoomMul: Float = 1f,
    val unlockZoomTime: Float = 1f,
    val unlockZoomDamping: Float = 1f,
) {
    /** Maps a base HyperOS zoomOut (1 = 1.0x home, 0 = 1.2x max zoom) by percentage multiplier. */
    fun zoomTarget(baseZoomOut: Float, multiplier: Float): Float {
        if (disabled) return 1f
        return (1f - (1f - baseZoomOut) * multiplier).coerceIn(0f, 1f)
    }

    companion object {
        val Default = WallpaperZoomConfig()
    }
}

data class UnlockPreset(
    val offsetX: Int,
    val offsetY: Int,
    val offsetZ: Int,
    val scalePercent: Int,
    val dampingPercent: Int,
    val stiffnessPercent: Int,
)

data class UnlockConfig(
    val style: String = "default",
    val rate: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val offsetZ: Float = 0f,
    val scale: Float = 1f,
    val damping: Float = 1f,
    val stiffness: Float = 1f,
    val iconBlurStrength: Float = 1f,
    val withBlur: Boolean = false,
    val blurStyle: String = "wallpaper",
    val blurRadius: Float = 1f,
    val blurTime: Float = 1f,
    val blurDamping: Float = .90f,
    val dimMul: Float = .90f,
) {
    val globalBlur: Boolean get() = withBlur && blurStyle == "global"
    val wallpaperBlur: Boolean get() = withBlur && blurStyle == "wallpaper"

    companion object {
        val Default = UnlockConfig()
        val presets: Map<String, UnlockPreset> = mapOf(
            "default" to UnlockPreset(0, 0, 0, 100, 100, 100),
            "fly_bounce" to UnlockPreset(0, 0, 0, 1, 85, 85),
            "pop_out" to UnlockPreset(0, -150, 160, 100, 160, 30),
            "float_out" to UnlockPreset(0, -20, 100, 100, 90, 85),
        )

        fun presetFor(style: String): UnlockPreset = presets[style] ?: presets.getValue("default")
    }
}

data class IconTouchConfig(
    val disableIconScale: Boolean = false,
    val disableIconMask: Boolean = false,
    val disableFolderScale: Boolean = false,
    val disableFolderMask: Boolean = false,
    val thirdPartyMaskFix: Boolean = false,
) {
    companion object {
        val Default = IconTouchConfig()
    }
}

internal fun HomeState.readAnimationCurve(): AnimationCurveConfig = AnimationCurveConfig(
    openCenterXDamping = floatSetting(Preference.CURVE_OPEN_X_DAMPING).roundToInt(),
    openCenterXStiffness = floatSetting(Preference.CURVE_OPEN_X_STIFFNESS).roundToInt(),
    openCenterYDamping = floatSetting(Preference.CURVE_OPEN_Y_DAMPING).roundToInt(),
    openCenterYStiffness = floatSetting(Preference.CURVE_OPEN_Y_STIFFNESS).roundToInt(),
    openScaleDamping = floatSetting(Preference.CURVE_OPEN_SCALE_DAMPING).roundToInt(),
    openScaleStiffness = floatSetting(Preference.CURVE_OPEN_SCALE_STIFFNESS).roundToInt(),
    closeCenterXStartDamping = floatSetting(Preference.CURVE_CLOSE_X_START_DAMPING).roundToInt(),
    closeCenterXStartStiffness = floatSetting(Preference.CURVE_CLOSE_X_START_STIFFNESS).roundToInt(),
    closeCenterYStartDamping = floatSetting(Preference.CURVE_CLOSE_Y_START_DAMPING).roundToInt(),
    closeCenterYStartStiffness = floatSetting(Preference.CURVE_CLOSE_Y_START_STIFFNESS).roundToInt(),
    closeScaleStartDamping = floatSetting(Preference.CURVE_CLOSE_SCALE_START_DAMPING).roundToInt(),
    closeScaleStartStiffness = floatSetting(Preference.CURVE_CLOSE_SCALE_START_STIFFNESS).roundToInt(),
    closeCenterXEndDamping = floatSetting(Preference.CURVE_CLOSE_X_END_DAMPING).roundToInt(),
    closeCenterXEndStiffness = floatSetting(Preference.CURVE_CLOSE_X_END_STIFFNESS).roundToInt(),
    closeCenterYEndDamping = floatSetting(Preference.CURVE_CLOSE_Y_END_DAMPING).roundToInt(),
    closeCenterYEndStiffness = floatSetting(Preference.CURVE_CLOSE_Y_END_STIFFNESS).roundToInt(),
    closeScaleEndDamping = floatSetting(Preference.CURVE_CLOSE_SCALE_END_DAMPING).roundToInt(),
    closeScaleEndStiffness = floatSetting(Preference.CURVE_CLOSE_SCALE_END_STIFFNESS).roundToInt(),
    globalAnimRate = floatSetting(Preference.ANIM_GLOBAL_RATE).roundToInt(),
    openCloseAnimRate = floatSetting(Preference.CURVE_OPEN_CLOSE_RATE).roundToInt(),
)

internal fun HomeState.readWallpaperZoom(): WallpaperZoomConfig = WallpaperZoomConfig(
    disabled = enabled(Preference.WALLPAPER_ZOOM_DISABLE),
    folderZoom = enabled(Preference.WALLPAPER_ZOOM_FOLDER),
    shortcutZoom = enabled(Preference.WALLPAPER_ZOOM_SHORTCUT),
    unlockZoom = enabled(Preference.WALLPAPER_ZOOM_UNLOCK),
    appZoomMul = floatSetting(Preference.WALLPAPER_ZOOM_APP_MUL) / 100f,
    recentZoomMul = floatSetting(Preference.WALLPAPER_ZOOM_RECENT_MUL) / 100f,
    zoomTime = floatSetting(Preference.WALLPAPER_ZOOM_TIME) / 100f,
    zoomDamping = floatSetting(Preference.WALLPAPER_ZOOM_DAMPING) / 100f,
    folderZoomMul = floatSetting(Preference.WALLPAPER_ZOOM_FOLDER_MUL) / 100f,
    folderZoomTime = floatSetting(Preference.WALLPAPER_ZOOM_FOLDER_TIME) / 100f,
    folderZoomDamping = floatSetting(Preference.WALLPAPER_ZOOM_FOLDER_DAMPING) / 100f,
    unlockZoomMul = floatSetting(Preference.WALLPAPER_ZOOM_UNLOCK_MUL) / 100f,
    unlockZoomTime = floatSetting(Preference.WALLPAPER_ZOOM_UNLOCK_TIME) / 100f,
    unlockZoomDamping = floatSetting(Preference.WALLPAPER_ZOOM_UNLOCK_DAMPING) / 100f,
)

internal fun HomeState.readUnlockConfig(): UnlockConfig = UnlockConfig(
    style = get(Preference.UNLOCK_STYLE),
    rate = floatSetting(Preference.UNLOCK_RATE) / 100f,
    offsetX = floatSetting(Preference.UNLOCK_OFFSET_X),
    offsetY = floatSetting(Preference.UNLOCK_OFFSET_Y),
    offsetZ = floatSetting(Preference.UNLOCK_OFFSET_Z),
    scale = floatSetting(Preference.UNLOCK_SCALE) / 100f,
    damping = floatSetting(Preference.UNLOCK_DAMPING) / 100f,
    stiffness = floatSetting(Preference.UNLOCK_STIFFNESS) / 100f,
    iconBlurStrength = floatSetting(Preference.UNLOCK_ICON_BLUR) / 40f,
    withBlur = enabled(Preference.UNLOCK_WITH_BLUR),
    blurStyle = get(Preference.UNLOCK_BLUR_STYLE),
    blurRadius = floatSetting(Preference.UNLOCK_BLUR_RADIUS) / 100f,
    blurTime = floatSetting(Preference.UNLOCK_BLUR_TIME) / 100f,
    blurDamping = floatSetting(Preference.UNLOCK_BLUR_DAMPING) / 100f,
    dimMul = floatSetting(Preference.UNLOCK_DIM_MUL) / 100f,
)

internal fun HomeState.readIconTouchConfig(): IconTouchConfig = IconTouchConfig(
    disableIconScale = enabled(Preference.TOUCH_DISABLE_ICON_SCALE),
    disableIconMask = enabled(Preference.TOUCH_DISABLE_ICON_MASK),
    disableFolderScale = enabled(Preference.TOUCH_DISABLE_FOLDER_SCALE),
    disableFolderMask = enabled(Preference.TOUCH_DISABLE_FOLDER_MASK),
    thirdPartyMaskFix = enabled(Preference.TOUCH_THIRD_PARTY_MASK_FIX),
)
