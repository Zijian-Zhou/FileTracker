@file:OptIn(ExperimentalMaterial3Api::class)

package com.filelocker.ui

import android.content.Context
import android.graphics.Bitmap
import com.filelocker.R
import com.filelocker.core.Msg
import androidx.compose.ui.res.stringResource
import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface Preview {
    class Text(val text: String) : Preview
    class Img(val bmp: Bitmap) : Preview
    class None(val reason: String) : Preview
}

private fun loadPreview(ctx: Context, file: File, rel: String, sizeText: String): Preview {
    if (!file.exists()) return Preview.None(ctx.getString(R.string.pv_lost))
    if (file.length() == 0L) return Preview.None(ctx.getString(R.string.pv_empty))
    val ext = rel.substringAfterLast('.', "").lowercase()
    if (ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val sample = (maxOf(bounds.outWidth, bounds.outHeight) / 1600).coerceAtLeast(1)
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        return if (bmp != null) Preview.Img(bmp) else Preview.None(ctx.getString(R.string.pv_decode))
    }
    val buf = ByteArray(64 * 1024)
    val n = file.inputStream().use { it.read(buf) }.coerceAtLeast(0)
    if ((0 until minOf(n, 8192)).any { buf[it] == 0.toByte() }) return Preview.None(ctx.getString(R.string.pv_binary, sizeText))
    val text = String(buf, 0, n, Charsets.UTF_8)
    return Preview.Text(if (file.length() > n) text + "\n" + ctx.getString(R.string.pv_truncated) else text)
}

@Composable
fun BackupViewer(file: File, rel: String, onOpenExternal: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var preview by remember(file) { mutableStateOf<Preview?>(null) }
    LaunchedEffect(file) {
        preview = withContext(Dispatchers.IO) {
            runCatching { loadPreview(ctx, file, rel, Formatter.formatFileSize(ctx, file.length())) }
                .getOrElse { Preview.None(Msg.text(ctx, ctx.getString(R.string.pv_failed, Msg.text(ctx, it.message)))) }
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(rel.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            when (val p = preview) {
                null -> CircularProgressIndicator()
                is Preview.Text -> Box(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer { Text(p.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
                is Preview.Img -> Image(p.bmp.asImageBitmap(), rel, Modifier.heightIn(max = 420.dp))
                is Preview.None -> Text(p.reason)
            }
        },
        confirmButton = { TextButton(onClick = onOpenExternal) { Text(stringResource(R.string.open_external)) } },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}
