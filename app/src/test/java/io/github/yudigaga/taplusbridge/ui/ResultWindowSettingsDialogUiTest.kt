package io.github.yudigaga.taplusbridge.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.basic.Scaffold

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResultWindowSettingsDialogUiTest {
    @get:Rule val compose = createComposeRule()

    private val open = mutableStateOf(true)
    private val saved = mutableListOf<ResultWindowSettings>()
    private var dismissals = 0

    @Test fun cancelDiscardsTheGestureChange() {
        showDialog()
        compose.onNodeWithText("单击小窗打开").performClick()
        compose.onNodeWithText("长按正常打开").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("小窗设置").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(emptyList<ResultWindowSettings>(), saved)
            assertEquals(1, dismissals)
            open.value = true
        }
        compose.onNodeWithText("单击正常打开，长按小窗打开").assertIsDisplayed()
    }

    @Test fun confirmSavesTheChosenGestureOnce() {
        showDialog()
        compose.onNodeWithText("单击小窗打开").performClick()
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("小窗设置").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(ResultWindowSettings(true)), saved)
            assertEquals(1, dismissals)
        }
    }

    @Test fun saveFailureKeepsTheDraftInTheDialog() {
        showDialog { throw IllegalStateException("小窗设置保存失败，请重试") }
        compose.onNodeWithText("单击小窗打开").performClick()
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("小窗设置保存失败，请重试").assertIsDisplayed()
        compose.onNodeWithText("长按正常打开").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, dismissals) }
    }

    private fun showDialog(onSave: (ResultWindowSettings) -> Unit = { saved.add(it) }) {
        compose.setContent {
            SettingsTheme {
                Scaffold {
                    if (open.value) ResultWindowSettingsDialog(
                        initial = ResultWindowSettings.defaults(),
                        onSave = onSave,
                        onDismiss = {
                            dismissals++
                            open.value = false
                        },
                    )
                }
            }
        }
    }
}
