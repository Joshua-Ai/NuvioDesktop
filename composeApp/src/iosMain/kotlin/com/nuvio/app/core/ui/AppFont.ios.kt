package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.uikit.LocalUIViewController
import com.nuvio.app.features.player.isSupportedSubtitleFont
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerMode
import platform.UIKit.UIDocumentPickerViewController
import platform.darwin.NSObject
import platform.posix.SEEK_END
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.rename
import platform.posix.rewind

/** iOS interface font: picked bytes are copied into app storage. */
@OptIn(ExperimentalForeignApi::class)
internal actual object AppFontStorage {
    private const val nameKey = "interface_font_name"
    private val directory get() = "${NSHomeDirectory()}/Library/Application Support/interface-font"
    private val filePath get() = "$directory/app-font"

    actual fun installedName(): String? {
        if (!NSFileManager.defaultManager.fileExistsAtPath(filePath)) return null
        return NSUserDefaults.standardUserDefaults.stringForKey(nameKey)
            ?.takeIf { it.isNotBlank() } ?: "Custom"
    }

    actual fun loadFamily(): FontFamily? {
        val bytes = readAppFontFile(filePath) ?: return null
        val name = NSUserDefaults.standardUserDefaults.stringForKey(nameKey).orEmpty()
        if (!isSupportedSubtitleFont("$name.ttf", bytes) &&
            !isSupportedSubtitleFont("$name.otf", bytes)
        ) {
            return null
        }
        val data = Data.makeFromBytes(bytes)
        try {
            requireNotNull(FontMgr.default.makeFromData(data)).close()
        } finally {
            data.close()
        }
        return FontFamily(Font(identity = "app-font", data = bytes))
    }

    actual fun install(name: String, bytes: ByteArray, path: String?) {
        check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
        val temporary = "$filePath.tmp"
        val file = requireNotNull(fopen(temporary, "wb"))
        try {
            bytes.usePinned {
                check(fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file).toInt() == bytes.size)
            }
        } finally {
            fclose(file)
        }
        check(rename(temporary, filePath) == 0)
        NSUserDefaults.standardUserDefaults.setObject(
            name.substringBeforeLast('.').take(80),
            forKey = nameKey,
        )
    }

    actual fun remove() {
        NSFileManager.defaultManager.removeItemAtPath(filePath, null)
        NSUserDefaults.standardUserDefaults.removeObjectForKey(nameKey)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun readAppFontFile(path: String): ByteArray? {
    val file = fopen(path, "rb") ?: return null
    return try {
        if (fseek(file, 0, SEEK_END) != 0) return null
        val size = ftell(file)
        if (size !in 12..MaxAppFontBytes.toLong()) return null
        rewind(file)
        ByteArray(size.toInt()).also { bytes ->
            bytes.usePinned {
                check(fread(it.addressOf(0), 1.convert(), size.convert(), file).toLong() == size)
            }
        }
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun rememberAppFontFilePicker(onResult: (Result<PickedFontFile>) -> Unit): () -> Unit {
    val presenter = LocalUIViewController.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val delegate = remember {
        object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL ?: return
                scope.launch {
                    val result = withContext(Dispatchers.Default) {
                        val accessed = url.startAccessingSecurityScopedResource()
                        try {
                            runCatching {
                                PickedFontFile(
                                    url.lastPathComponent.orEmpty(),
                                    requireNotNull(readAppFontFile(requireNotNull(url.path))) {
                                        "Could not read font"
                                    },
                                )
                            }
                        } finally {
                            if (accessed) url.stopAccessingSecurityScopedResource()
                        }
                    }
                    latestResult.value(result)
                }
            }
        }
    }
    return {
        val picker = UIDocumentPickerViewController(
            documentTypes = listOf("public.font", "public.data"),
            inMode = UIDocumentPickerMode.UIDocumentPickerModeImport,
        )
        picker.delegate = delegate
        picker.allowsMultipleSelection = false
        presenter.presentViewController(picker, true, null)
    }
}
