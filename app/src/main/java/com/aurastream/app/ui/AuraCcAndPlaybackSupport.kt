package com.aurastream.app.ui

import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.CcTextSize
import com.aurastream.app.data.StreamQualityMode
import com.aurastream.app.data.VideoScaleMode
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.ui.screens.DEFAULT_CC_BG_OPACITY
import com.aurastream.app.ui.screens.DEFAULT_CC_LANDSCAPE_POS_X
import com.aurastream.app.ui.screens.DEFAULT_CC_LANDSCAPE_POS_Y
import com.aurastream.app.ui.screens.clampCcBgOpacity
import kotlin.math.abs

/**
 * Pure playback, caption, and settings helpers extracted from AuraViewModel
 * to keep state mutations concise, readable, and directly unit-testable.
 *
 * This App Created by AAA. All rights reserved.
 */
internal object AuraCcAndPlaybackSupport {

    fun videoScaleToastLabel(mode: VideoScaleMode): String = when (mode) {
        VideoScaleMode.FIT -> "Framing: Original"
        VideoScaleMode.SHORTS -> "Framing: Smart"
        VideoScaleMode.FILL -> "Framing: Fill Full Screen"
    }

    fun resolvePreferHevcForQualityMode(
        mode: StreamQualityMode,
        currentPreferHevc: Boolean
    ): Boolean = when (mode) {
        StreamQualityMode.HIGH -> true
        StreamQualityMode.DATA_SAVER -> false
        StreamQualityMode.AUTO -> currentPreferHevc
    }

    fun applyCcTransformToState(
        cur: AuraUiState,
        x: Float,
        y: Float,
        scale: Float
    ): Pair<AuraUiState, Boolean> {
        val (safeX, safeY) = VoiceSubtitleEngine.clampCcPosition(x, y)
        val safeScale = VoiceSubtitleEngine.clampCcTextScale(scale)
        val derivedSize = VoiceSubtitleEngine.nearestCcTextSize(safeScale)
        val changed = abs(cur.ccPosX - safeX) >= 0.001f ||
            abs(cur.ccPosY - safeY) >= 0.001f ||
            abs(cur.ccTextScale - safeScale) >= 0.003f ||
            cur.ccTextSize != derivedSize
        if (!changed) return cur to false
        return cur.copy(
            ccPosX = safeX,
            ccPosY = safeY,
            ccTextScale = safeScale,
            ccTextSize = derivedSize
        ) to true
    }

    fun applyCcEditorDraftToState(
        cur: AuraUiState,
        style: CcStyle,
        x: Float,
        y: Float,
        scale: Float,
        bgOpacity: Float = cur.ccBgOpacity,
        landscapeX: Float = cur.ccPosXLandscape,
        landscapeY: Float = cur.ccPosYLandscape
    ): Pair<AuraUiState, Boolean> {
        val (safeX, safeY) = VoiceSubtitleEngine.clampCcPosition(x, y)
        val (safeLx, safeLy) = VoiceSubtitleEngine.clampCcPosition(landscapeX, landscapeY)
        val safeScale = VoiceSubtitleEngine.clampCcTextScale(scale)
        val safeOpacity = clampCcBgOpacity(bgOpacity)
        val derivedSize = VoiceSubtitleEngine.nearestCcTextSize(safeScale)
        val changed = !cur.ccEnabled ||
            cur.ccStyle != style ||
            abs(cur.ccPosX - safeX) >= 0.001f ||
            abs(cur.ccPosY - safeY) >= 0.001f ||
            abs(cur.ccPosXLandscape - safeLx) >= 0.001f ||
            abs(cur.ccPosYLandscape - safeLy) >= 0.001f ||
            abs(cur.ccTextScale - safeScale) >= 0.003f ||
            abs(cur.ccBgOpacity - safeOpacity) >= 0.008f ||
            cur.ccTextSize != derivedSize
        if (!changed) return cur to false
        return cur.copy(
            ccEnabled = true,
            ccStyle = style,
            ccPosX = safeX,
            ccPosY = safeY,
            ccPosXLandscape = safeLx,
            ccPosYLandscape = safeLy,
            ccTextScale = safeScale,
            ccBgOpacity = safeOpacity,
            ccTextSize = derivedSize
        ) to true
    }

    fun isCustomCcLayout(cur: AuraUiState): Boolean {
        val customScale = abs(cur.ccTextScale - VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE) > 0.015f
        val customPortrait = abs(cur.ccPosX - VoiceSubtitleEngine.DEFAULT_CC_POS_X) > 0.015f ||
            abs(cur.ccPosY - VoiceSubtitleEngine.DEFAULT_CC_POS_Y) > 0.015f
        val customLandscape = abs(cur.ccPosXLandscape - DEFAULT_CC_LANDSCAPE_POS_X) > 0.015f ||
            abs(cur.ccPosYLandscape - DEFAULT_CC_LANDSCAPE_POS_Y) > 0.015f
        val customOpacity = abs(cur.ccBgOpacity - DEFAULT_CC_BG_OPACITY) > 0.02f
        return customScale || customPortrait || customLandscape || customOpacity
    }

    fun formatCcSummary(cur: AuraUiState, includeCoords: Boolean): String {
        val scalePct = kotlin.math.round(cur.ccTextScale * 100f).toInt()
        val bgPct = kotlin.math.round(cur.ccBgOpacity * 100f).toInt()
        val base = if (abs(cur.ccBgOpacity - DEFAULT_CC_BG_OPACITY) > 0.02f) {
            "Size $scalePct% · Bg $bgPct%"
        } else {
            "Size $scalePct%"
        }
        return if (includeCoords) {
            val posXPct = kotlin.math.round(cur.ccPosX * 100f).toInt()
            val posYPct = kotlin.math.round(cur.ccPosY * 100f).toInt()
            "$base · ($posXPct%, $posYPct%)"
        } else {
            "$base · Custom layout"
        }
    }

    fun resetCcOrientationTransformState(
        cur: AuraUiState,
        isLandscape: Boolean
    ): Pair<AuraUiState, Boolean> {
        return if (isLandscape) {
            val changed = abs(cur.ccPosXLandscape - DEFAULT_CC_LANDSCAPE_POS_X) >= 0.001f ||
                abs(cur.ccPosYLandscape - DEFAULT_CC_LANDSCAPE_POS_Y) >= 0.001f ||
                abs(cur.ccTextScale - VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE) >= 0.003f ||
                cur.ccTextSize != CcTextSize.MEDIUM
            if (!changed) cur to false
            else cur.copy(
                ccPosXLandscape = DEFAULT_CC_LANDSCAPE_POS_X,
                ccPosYLandscape = DEFAULT_CC_LANDSCAPE_POS_Y,
                ccTextScale = VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE,
                ccTextSize = CcTextSize.MEDIUM
            ) to true
        } else {
            val changed = abs(cur.ccPosX - VoiceSubtitleEngine.DEFAULT_CC_POS_X) >= 0.001f ||
                abs(cur.ccPosY - VoiceSubtitleEngine.DEFAULT_CC_POS_Y) >= 0.001f ||
                abs(cur.ccTextScale - VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE) >= 0.003f ||
                cur.ccTextSize != CcTextSize.MEDIUM
            if (!changed) cur to false
            else cur.copy(
                ccPosX = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
                ccPosY = VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
                ccTextScale = VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE,
                ccTextSize = CcTextSize.MEDIUM
            ) to true
        }
    }

    fun resetCcTransformState(cur: AuraUiState): Pair<AuraUiState, Boolean> {
        val changed = abs(cur.ccPosX - VoiceSubtitleEngine.DEFAULT_CC_POS_X) >= 0.001f ||
            abs(cur.ccPosY - VoiceSubtitleEngine.DEFAULT_CC_POS_Y) >= 0.001f ||
            abs(cur.ccPosXLandscape - DEFAULT_CC_LANDSCAPE_POS_X) >= 0.001f ||
            abs(cur.ccPosYLandscape - DEFAULT_CC_LANDSCAPE_POS_Y) >= 0.001f ||
            abs(cur.ccTextScale - VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE) >= 0.003f ||
            abs(cur.ccBgOpacity - DEFAULT_CC_BG_OPACITY) >= 0.008f ||
            cur.ccTextSize != CcTextSize.MEDIUM
        if (!changed) return cur to false
        return cur.copy(
            ccPosX = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
            ccPosY = VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
            ccPosXLandscape = DEFAULT_CC_LANDSCAPE_POS_X,
            ccPosYLandscape = DEFAULT_CC_LANDSCAPE_POS_Y,
            ccTextScale = VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE,
            ccBgOpacity = DEFAULT_CC_BG_OPACITY,
            ccTextSize = CcTextSize.MEDIUM
        ) to true
    }

    fun isSleepTimerOptionSelected(optionMinutes: Int, remainingSec: Int): Boolean {
        if (remainingSec <= 0) return optionMinutes == 0
        val remainingMin = (remainingSec + 59) / 60
        return when (optionMinutes) {
            0 -> false
            15 -> remainingMin in 1..15
            30 -> remainingMin in 16..30
            60 -> remainingMin > 30
            else -> remainingMin == optionMinutes
        }
    }
}
