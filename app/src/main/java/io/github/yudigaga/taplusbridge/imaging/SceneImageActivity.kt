package io.github.yudigaga.taplusbridge.imaging

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.yudigaga.taplusbridge.config.ConfigStore
import io.github.yudigaga.taplusbridge.config.RecognitionChannels
import io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle
import io.github.yudigaga.taplusbridge.ui.SettingsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import java.io.IOException

class ReceiveImageActivity : SceneImageActivity()

open class SceneImageActivity : ComponentActivity() {
    private class Session {
        val issued = SystemClock.elapsedRealtime()
        var image by mutableStateOf<ImageTickets.Image?>(null)
        var uri by mutableStateOf<Uri?>(null)
        var selection by mutableStateOf<ImageSelection?>(null)
        var ocrAllowed = false
        var pickerLease: ModuleProcessLifecycle.Lease? = null
    }

    private lateinit var session: Session
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        session.pickerLease?.close()
        session.pickerLease = null
        if (uri == null) finish() else accept(uri)
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val retained = lastCustomNonConfigurationInstance as? Session
        session = retained ?: Session()
        if (!authorized()) return
        if (retained == null) {
            when {
                savedInstanceState != null -> return fail("图片会话已过期，请重新选择")
                this is ReceiveImageActivity -> accept(SceneImageInput.sharedUri(this, intent))
                intent.action == PICK -> {
                    session.pickerLease = ModuleProcessLifecycle.acquire(300_000)
                    try { picker.launch(arrayOf("image/*")) }
                    catch (_: ActivityNotFoundException) { return fail("没有可用的图片选择器") }
                }
                else -> {
                    val image = ImageTickets.take(this, intent.getStringExtra("token"))
                        ?: return fail("图片已过期或来源不可用")
                    install(image)
                }
            }
        }
        if (isFinishing) return
        setContent {
            SettingsTheme {
                Scaffold(Modifier.fillMaxSize(), contentWindowInsets = WindowInsets(0, 0, 0, 0)) {
                    val uri = session.uri
                    val image = session.image
                    if (image != null) {
                        SceneImageScreen(this, image, requireNotNull(session.selection)) { session.selection = it }
                    } else if (uri != null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("正在读取图片…") }
                        LaunchedEffect(uri) { load(uri) }
                    }
                }
            }
        }
    }

    private fun accept(uri: Uri?) {
        if (!authorized()) return
        if (!SceneImageInput.readable(this, uri)) return fail("请分享或选择一张已授权的本地图片")
        session.uri = uri
    }

    private suspend fun load(uri: Uri) {
        val bitmap = try {
            runInterruptible(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { SceneImageInput.read(it) }
            }
        } catch (_: IOException) { null }
          catch (_: SecurityException) { null }
          catch (_: IllegalArgumentException) { null }
        if (bitmap == null) return fail("无法读取图片，请检查格式、授权和文件大小（最多 24 MB）")
        if (authorized()) install(ImageTickets.Image(bitmap, Float.NaN, Float.NaN, null))
    }

    private fun install(image: ImageTickets.Image) {
        val bitmap = image.bitmap()
        session.selection = ImageSelection.initial(bitmap.width, bitmap.height, image.x(), image.y())
        session.image = image
        session.ocrAllowed = ocrEnabled()
        session.uri = null
    }

    internal fun authorized(): Boolean {
        if (isFinishing || isDestroyed) return false
        if (SystemClock.elapsedRealtime() - session.issued < 300_000 &&
            ImageTickets.allowed(this, session.image?.source()) &&
            (session.image == null || session.ocrAllowed == ocrEnabled())) return true
        fail("图片会话已过期或当前设置不允许识别")
        return false
    }

    internal fun ocrEnabled(): Boolean {
        val config = ConfigStore(this)
        return session.image?.source()?.let { config.appPolicies().get(it).ocr() }
            ?: config.recognitionChannels().enabled(RecognitionChannels.Channel.OCR)
    }

    private fun fail(reason: String) {
        Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onResume() { super.onResume(); authorized() }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onRetainCustomNonConfigurationInstance(): Any = session

    override fun onDestroy() {
        if (!isChangingConfigurations) session.pickerLease?.close()
        super.onDestroy()
    }

    companion object {
        private const val PICK = "io.github.yudigaga.taplusbridge.PICK_SCENE_IMAGE"

        @JvmStatic fun pickIntent(context: Context): Intent =
            Intent(context, SceneImageActivity::class.java).setAction(PICK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        @JvmStatic @JvmOverloads
        fun intent(context: Context, bitmap: Bitmap, x: Float, y: Float, source: String? = null): Intent =
            Intent(context, SceneImageActivity::class.java)
                .putExtra("token", ImageTickets.issue(ImageTickets.Image(bitmap, x, y, source)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
