package io.github.yudigaga.taplusbridge.ui

import android.content.ClipboardManager
import android.content.Intent
import android.provider.CalendarContract
import android.provider.Settings
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yudigaga.taplusbridge.recognition.SceneEntities
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SceneEntityCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun copiesAndOpensOnlyOnAuthorizedClicks() {
        val app = RuntimeEnvironment.getApplication()
        val clipboard = app.getSystemService(ClipboardManager::class.java)!!
        clipboard.clearPrimaryClip()
        val entry = SceneEntities.extract("https://pan.baidu.com/s/1Example 提取码：aB29 解压密码：Example!").single()
        val opened = mutableListOf<String>()
        var current = false
        compose.setContent {
            SettingsTheme {
                SceneEntityCard(entry, authorized = { current }) { opened.add(it) }
            }
        }
        compose.onNodeWithText("复制提取码").performClick()
        compose.onNodeWithText("打开链接").performClick()
        compose.runOnIdle {
            assertTrue(opened.isEmpty())
            assertFalse(clipboard.hasPrimaryClip())
            assertNull(Shadows.shadowOf(app).nextStartedActivity)
            current = true
        }
        compose.onNodeWithText("复制提取码").performClick()
        compose.runOnIdle { assertEquals("aB29", clipboard.primaryClip!!.getItemAt(0).text) }
        compose.onNodeWithText("复制解压密码").performClick()
        compose.runOnIdle { assertEquals("Example!", clipboard.primaryClip!!.getItemAt(0).text) }
        compose.onNodeWithText("复制组合").performClick()
        compose.runOnIdle { assertEquals(entry.combined(), clipboard.primaryClip!!.getItemAt(0).text) }
        compose.onNodeWithText("打开链接").performClick()
        compose.runOnIdle {
            assertEquals(listOf(entry.url()), opened)
            assertNull(Shadows.shadowOf(app).nextStartedActivity)
        }
    }

    @Test fun systemActionsUseDraftsAndNeverOpenFilesOrResolveAddresses() {
        fun intent(text: String) = sceneIntent(SceneEntities.extract(text).single())
        assertEquals(Intent.ACTION_DIAL, intent("13800000000")!!.action)
        assertEquals("tel:13800000000", intent("138 0000 0000")!!.dataString)
        assertEquals(Intent.ACTION_SENDTO, intent("demo@example.org")!!.action)
        assertEquals("geo", intent("地址：北京市海淀区示例路1号")!!.scheme)
        assertEquals("geo:31.2304,121.4737", intent("31.2304,121.4737")!!.dataString)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent("io.example.demo")!!.action)
        val calendar = intent("2028年2月29日")!!
        assertEquals(Intent.ACTION_INSERT, calendar.action)
        assertTrue(calendar.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false))
        val files = intent("/storage/emulated/0/Download/demo.zip")!!
        assertEquals(Intent.ACTION_OPEN_DOCUMENT,files.action)
        assertNull(files.data)
        val hint = files.getParcelableExtra<android.net.Uri>(android.provider.DocumentsContract.EXTRA_INITIAL_URI)
        assertEquals("primary:Download",android.provider.DocumentsContract.getDocumentId(hint!!))
        assertNull(intent("/storage/emulated/0/Android/data/private/doc.txt"))
        assertNull(intent("/data/local/tmp/demo.zip"))
        assertNull(intent("192.0.2.1"))
    }
}
