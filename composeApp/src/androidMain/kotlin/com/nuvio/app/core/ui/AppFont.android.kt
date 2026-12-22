package com.nuvio.app.core.ui

import android.content.Context
import android.content.SharedPreferences
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import com.nuvio.app.features.player.isSupportedSubtitleFont
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android interface font: picked bytes are copied into app storage. */
internal actual object AppFontStorage {
    private const val preferencesName = "nuvio_interface_font"
    private const val nameKey = "interface_font_name"
    private const val fileName = "app-font"

    private var preferences: SharedPreferences? = null
    private var filesDir: File? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        filesDir = context.filesDir
    }

    private fun fontFile(): File? = filesDir?.let { File(it, "interface-font/$fileName") }

    actual fun installedName(): String? {
        val file = fontFile()?.takeIf { it.isFile } ?: return null
        return preferences?.getString(nameKey, null)?.takeIf { it.isNotBlank() } ?: "Custom"
    }

    actual fun loadFamily(): FontFamily? {
        val file = fontFile()?.takeIf { it.isFile && it.length() in 12..MaxAppFontBytes.toLong() }
            ?: return null
        val bytes = file.readBytes()
        val name = preferences?.getString(nameKey, null).orEmpty()
        // Stored name has no extension; validate against a synthetic one.
        if (!isSupportedSubtitleFont("$name.ttf", bytes) &&
            !isSupportedSubtitleFont("$name.otf", bytes)
        ) {
            return null
        }
        return FontFamily(Font("app-font", bytes))
    }

    actual fun install(name: String, bytes: ByteArray, path: String?) {
        val file = fontFile() ?: error("Storage unavailable")
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "$fileName.tmp")
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(file)) {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }
        preferences?.edit()
            ?.putString(nameKey, name.substringBeforeLast('.').take(80))
            ?.apply()
    }

    actual fun remove() {
        fontFile()?.delete()
        preferences?.edit()?.remove(nameKey)?.apply()
    }
}

@Composable
internal actual fun rememberAppFontFilePicker(onResult: (Result<PickedFontFile>) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: error("Missing font name")
                    val bytes = requireNotNull(resolver.openInputStream(uri)).use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= MaxAppFontBytes) { "Font is larger than 10 MB" }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    PickedFontFile(name, bytes)
                }
            }
            latestResult.value(result)
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}
