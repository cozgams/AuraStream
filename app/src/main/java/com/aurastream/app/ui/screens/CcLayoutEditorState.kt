package com.aurastream.app.ui.screens

import androidx.compose.runtime.Immutable
import androidx.media3.ui.AspectRatioFrameLayout
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.VideoScaleMode
import com.aurastream.app.data.VoiceSubtitleEngine
import kotlin.math.abs

internal const val DEFAULT_CC_BG_OPACITY = 0.80f
internal const val MIN_CC_BG_OPACITY = 0.0f
internal const val MAX_CC_BG_OPACITY = 1.0f
internal const val DEFAULT_CC_LANDSCAPE_POS_X = 0.50f
internal const val DEFAULT_CC_LANDSCAPE_POS_Y = 0.86f
private const val MAX_CC_HISTORY_SIZE = 40

internal enum class CcEditorSample(val label: String, val text: String) {
    SHORT("Short", "Stay right here."),
    TWO_LINE("2-Line", "Tell me the truth.\nI will wait right here."),
    DIALOGUE("Chat", "- Are you ready?\n- Let's go now.")
}

internal enum class CcEditorTab {
    STYLE,
    SIZE,
    BACKDROP,
    POSITION
}

internal enum class CcOrientationProfile {
    PORTRAIT,
    LANDSCAPE
}

internal enum class CcLayoutPreset(
    val label: String,
    val portraitX: Float,
    val portraitY: Float,
    val landscapeX: Float,
    val landscapeY: Float
) {
    DEFAULT(
        label = "Default",
        portraitX = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
        portraitY = VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
        landscapeX = DEFAULT_CC_LANDSCAPE_POS_X,
        landscapeY = DEFAULT_CC_LANDSCAPE_POS_Y
    ),
    BOTTOM_SAFE(
        label = "Bottom",
        portraitX = 0.50f,
        portraitY = 0.88f,
        landscapeX = 0.50f,
        landscapeY = 0.90f
    ),
    ABOVE_TITLE(
        label = "Above Title",
        portraitX = 0.50f,
        portraitY = 0.66f,
        landscapeX = 0.50f,
        landscapeY = 0.72f
    ),
    UPPER_THIRD(
        label = "Upper",
        portraitX = 0.50f,
        portraitY = 0.24f,
        landscapeX = 0.50f,
        landscapeY = 0.20f
    )
}

@Immutable
internal data class CcLayoutDraft(
    val style: CcStyle = CcStyle.STUDIO,
    val scale: Float = VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE,
    val bgOpacity: Float = DEFAULT_CC_BG_OPACITY,
    val portraitX: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
    val portraitY: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
    val landscapeX: Float = DEFAULT_CC_LANDSCAPE_POS_X,
    val landscapeY: Float = DEFAULT_CC_LANDSCAPE_POS_Y
) {
    fun positionFor(profile: CcOrientationProfile): Pair<Float, Float> {
        return when (profile) {
            CcOrientationProfile.PORTRAIT -> portraitX to portraitY
            CcOrientationProfile.LANDSCAPE -> landscapeX to landscapeY
        }
    }

    fun withPosition(profile: CcOrientationProfile, x: Float, y: Float): CcLayoutDraft {
        val (safeX, safeY) = VoiceSubtitleEngine.clampCcPosition(x, y)
        return when (profile) {
            CcOrientationProfile.PORTRAIT -> copy(portraitX = safeX, portraitY = safeY)
            CcOrientationProfile.LANDSCAPE -> copy(landscapeX = safeX, landscapeY = safeY)
        }
    }

    fun withPreset(preset: CcLayoutPreset, profile: CcOrientationProfile): CcLayoutDraft {
        return when (profile) {
            CcOrientationProfile.PORTRAIT -> {
                val (sx, sy) = VoiceSubtitleEngine.clampCcPosition(preset.portraitX, preset.portraitY)
                copy(portraitX = sx, portraitY = sy)
            }
            CcOrientationProfile.LANDSCAPE -> {
                val (sx, sy) = VoiceSubtitleEngine.clampCcPosition(preset.landscapeX, preset.landscapeY)
                copy(landscapeX = sx, landscapeY = sy)
            }
        }
    }

    fun matchesPreset(preset: CcLayoutPreset, profile: CcOrientationProfile): Boolean {
        val (px, py) = positionFor(profile)
        val (tx, ty) = when (profile) {
            CcOrientationProfile.PORTRAIT -> preset.portraitX to preset.portraitY
            CcOrientationProfile.LANDSCAPE -> preset.landscapeX to preset.landscapeY
        }
        return abs(px - tx) < 0.012f && abs(py - ty) < 0.012f
    }

    val isCoverHardsubsActive: Boolean
        get() = style != CcStyle.CINEMA && bgOpacity >= 0.98f

    fun withCoverHardsubsToggle(profile: CcOrientationProfile): CcLayoutDraft {
        return if (isCoverHardsubsActive) {
            copy(bgOpacity = DEFAULT_CC_BG_OPACITY)
        } else {
            val nextStyle = if (style == CcStyle.CINEMA) CcStyle.STUDIO else style
            val (curX, curY) = positionFor(profile)
            val isStillAtDefaultY = abs(curY - VoiceSubtitleEngine.DEFAULT_CC_POS_Y) < 0.015f
            val base = copy(style = nextStyle, bgOpacity = MAX_CC_BG_OPACITY)
            if (profile == CcOrientationProfile.PORTRAIT && isStillAtDefaultY) {
                base.withPosition(profile, curX, 0.86f)
            } else {
                base
            }
        }
    }

    fun differsFrom(other: CcLayoutDraft): Boolean {
        return style != other.style ||
            abs(scale - other.scale) >= 0.004f ||
            abs(bgOpacity - other.bgOpacity) >= 0.008f ||
            abs(portraitX - other.portraitX) >= 0.002f ||
            abs(portraitY - other.portraitY) >= 0.002f ||
            abs(landscapeX - other.landscapeX) >= 0.002f ||
            abs(landscapeY - other.landscapeY) >= 0.002f
    }

    companion object {
        fun normalized(
            style: CcStyle,
            scale: Float,
            bgOpacity: Float,
            portraitX: Float,
            portraitY: Float,
            landscapeX: Float,
            landscapeY: Float
        ): CcLayoutDraft {
            val (px, py) = VoiceSubtitleEngine.clampCcPosition(portraitX, portraitY)
            val (lx, ly) = VoiceSubtitleEngine.clampCcPosition(landscapeX, landscapeY)
            return CcLayoutDraft(
                style = style,
                scale = VoiceSubtitleEngine.clampCcTextScale(scale),
                bgOpacity = clampCcBgOpacity(bgOpacity),
                portraitX = px,
                portraitY = py,
                landscapeX = lx,
                landscapeY = ly
            )
        }
    }
}

/**
 * Pure immutable undo/redo history stack for CC Layout Studio edits.
 * Caps stack depth at [MAX_CC_HISTORY_SIZE] so continuous edits stay lightweight on phones.
 */
@Immutable
internal data class CcLayoutHistory(
    val undoStack: List<CcLayoutDraft> = emptyList(),
    val current: CcLayoutDraft,
    val redoStack: List<CcLayoutDraft> = emptyList()
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun commit(next: CcLayoutDraft): CcLayoutHistory {
        if (!next.differsFrom(current)) return this
        val nextUndo = (undoStack + current).let { list ->
            if (list.size > MAX_CC_HISTORY_SIZE) list.takeLast(MAX_CC_HISTORY_SIZE) else list
        }
        return CcLayoutHistory(
            undoStack = nextUndo,
            current = next,
            redoStack = emptyList()
        )
    }

    fun undo(): CcLayoutHistory {
        val previous = undoStack.lastOrNull() ?: return this
        return CcLayoutHistory(
            undoStack = undoStack.dropLast(1),
            current = previous,
            redoStack = listOf(current) + redoStack.take(MAX_CC_HISTORY_SIZE - 1)
        )
    }

    fun redo(): CcLayoutHistory {
        val next = redoStack.firstOrNull() ?: return this
        return CcLayoutHistory(
            undoStack = (undoStack + current).takeLast(MAX_CC_HISTORY_SIZE),
            current = next,
            redoStack = redoStack.drop(1)
        )
    }
}

internal fun clampCcBgOpacity(opacity: Float): Float {
    if (!opacity.isFinite()) return DEFAULT_CC_BG_OPACITY
    return opacity.coerceIn(MIN_CC_BG_OPACITY, MAX_CC_BG_OPACITY)
}

internal fun nudgeCcPosition(x: Float, y: Float, dx: Float, dy: Float): Pair<Float, Float> {
    return VoiceSubtitleEngine.clampCcPosition(x + dx, y + dy)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun resolveEditorResizeMode(mode: VideoScaleMode): Int {
    return when (mode) {
        VideoScaleMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        VideoScaleMode.SHORTS -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        VideoScaleMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }
}
