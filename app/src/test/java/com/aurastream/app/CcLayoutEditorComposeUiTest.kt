package com.aurastream.app

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.performTouchInput
import com.aurastream.app.ui.screens.CcLayoutEditorScreen
import com.aurastream.app.ui.screens.CinemaVideoScrubber
import com.aurastream.app.ui.theme.AuraStreamTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CcLayoutEditorComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun buildTestVm(tag: String): AuraViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, accountKey = "${tag}_${System.nanoTime()}")
        repo.saveVaultState(PersistedVaultState())
        return AuraViewModel(repo)
    }

    @Test
    fun ccLayoutEditor_presetUndoRedoAndSavePersistToViewModel() {
        val vm = buildTestVm("cc_ui_save")
        var closed = false

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            AuraStreamTheme {
                CcLayoutEditorScreen(
                    config = SubScreen.CcLayoutEditor(),
                    uiState = state,
                    viewModel = vm,
                    onClose = { closed = true }
                )
            }
        }

        composeRule.onNodeWithTag("cc_layout_editor_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("cc_editor_undo").assertIsNotEnabled()
        composeRule.onNodeWithTag("cc_editor_redo").assertIsNotEnabled()

        // Expand HUD controls dock (starts collapsed so video preview fills the screen)
        composeRule.onNodeWithTag("cc_editor_panel_toggle").performClick()

        // Apply Upper preset + High Contrast style
        composeRule.onNodeWithTag("cc_editor_preset_upper_third").performScrollTo().performClick()
        composeRule.onNodeWithTag("cc_editor_style_high_contrast").performScrollTo().performClick()
        composeRule.onNodeWithTag("cc_editor_undo").assertIsEnabled()

        // Undo reverts style, redo restores it
        composeRule.onNodeWithTag("cc_editor_undo").performClick()
        composeRule.onNodeWithTag("cc_editor_redo").assertIsEnabled()
        composeRule.onNodeWithTag("cc_editor_redo").performClick()

        // Save persists changes and closes editor
        composeRule.onNodeWithTag("cc_editor_save").performClick()
        composeRule.waitForIdle()

        assertTrue(closed)
        assertEquals(CcStyle.HIGH_CONTRAST, vm.uiState.value.ccStyle)
        assertEquals(0.24f, vm.uiState.value.ccPosY, 0.01f)
    }

    @Test
    fun ccLayoutEditor_unsavedCancelShowsStackedDiscardDialogAndKeepEditingStaysOpen() {
        val vm = buildTestVm("cc_ui_discard")
        var closed = false

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            AuraStreamTheme {
                CcLayoutEditorScreen(
                    config = SubScreen.CcLayoutEditor(),
                    uiState = state,
                    viewModel = vm,
                    onClose = { closed = true }
                )
            }
        }

        // Expand HUD dock, switch orientation, apply preset, and toggle sample text
        composeRule.onNodeWithTag("cc_editor_panel_toggle").performClick()
        composeRule.onNodeWithTag("cc_editor_orientation_landscape").performScrollTo().performClick()
        composeRule.onNodeWithTag("cc_editor_preset_bottom_safe").performScrollTo().performClick()
        composeRule.onNodeWithTag("cc_editor_sample_short").performScrollTo().performClick()

        // Collapse and re-expand HUD dock
        composeRule.onNodeWithTag("cc_editor_panel_toggle").performClick()
        composeRule.onNodeWithTag("cc_editor_panel_toggle").performClick()

        // Tapping Cancel with unsaved edits opens the discard confirmation dialog
        composeRule.onNodeWithTag("cc_editor_cancel").performClick()
        composeRule.onNodeWithTag("cc_editor_dialog_save_exit").assertIsDisplayed()
        composeRule.onNodeWithTag("cc_editor_dialog_keep").assertIsDisplayed()
        composeRule.onNodeWithTag("cc_editor_dialog_discard").assertIsDisplayed()

        // Keep Editing keeps editor open
        composeRule.onNodeWithTag("cc_editor_dialog_keep").performClick()
        assertFalse(closed)

        // Cancel -> Discard closes without saving landscape preset
        composeRule.onNodeWithTag("cc_editor_cancel").performClick()
        composeRule.onNodeWithTag("cc_editor_dialog_discard").performClick()
        composeRule.waitForIdle()

        assertTrue(closed)
        assertEquals(0.86f, vm.uiState.value.ccPosYLandscape, 0.01f)
    }

    @Test
    fun scrubber_cancelledDragInvokesCancelWithoutSpuriousSeek() {
        var showScrubber by mutableStateOf(true)
        var endCalled = false
        var cancelCalled = false

        composeRule.setContent {
            AuraStreamTheme {
                if (showScrubber) {
                    CinemaVideoScrubber(
                        positionSec = 10,
                        bufferedSec = 40,
                        durationSec = 120,
                        isScrubbing = true,
                        isExpanded = true,
                        accentColor = Color.Cyan,
                        onScrubStart = {},
                        onScrubChange = {},
                        onScrubEnd = { endCalled = true },
                        onScrubCancel = { cancelCalled = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("test_scrubber")
                    )
                }
            }
        }

        // Start drag and dispose scrubber before lifting finger (simulates swipe/lock/PiP mid-scrub)
        composeRule.onNodeWithTag("test_scrubber").performTouchInput {
            down(Offset(width * 0.2f, height * 0.5f))
            moveBy(Offset(width * 0.3f, 0f))
        }
        composeRule.runOnIdle { showScrubber = false }
        composeRule.waitForIdle()

        assertFalse("Cancelled drag must not fire a spurious seek", endCalled)
        assertTrue("Cancelled drag must invoke onScrubCancel", cancelCalled)
    }
}
