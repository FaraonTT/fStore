package com.fworld.fstore

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import org.json.JSONArray
import java.io.ByteArrayOutputStream

/**
 * Дополнительные поля страницы приложения: ссылка разработчика, категория, подкатегория и теги.
 * Лежат в отдельных колонках apps (supabase/migrations/003_forum_meta.sql) и читаются отдельным запросом,
 * поэтому без миграции приложение работает как раньше — просто без этих полей.
 */
data class AppMeta(
    val link: String = "",
    val category: String = "app", // app | game
    val subcategory: String = "",
    val tags: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = link.isBlank() && subcategory.isBlank() && tags.isEmpty() && category == "app"
}

val APP_SUBS = listOf(
    "Инструменты", "Общение", "Музыка и видео", "Фото", "Образование",
    "Продуктивность", "Безопасность", "Для разработчиков", "Другое",
)
val GAME_SUBS = listOf(
    "Экшен", "Аркады", "Головоломки", "Приключения", "Гонки",
    "Симуляторы", "Стратегии", "Ролевые", "Казуальные", "Другое",
)

fun subsFor(category: String): List<String> = if (category == "game") GAME_SUBS else APP_SUBS
fun categoryLabel(category: String): String = if (category == "game") "Игра" else "Приложение"

/** «#фото, утилиты  инструмент» → [фото, утилиты, инструмент]: до 8 тегов по 24 символа. */
fun parseTags(raw: String): List<String> =
    raw.split(',', ';', '\n', ' ')
        .map { it.trim().trimStart('#').lowercase() }
        .filter { it.isNotEmpty() }
        .map { it.take(24) }
        .distinct()
        .take(8)

/** Пустая строка — ссылки нет. null — ссылка некорректная (нужен https://…). */
fun cleanLink(raw: String): String? {
    val s = raw.trim()
    if (s.isEmpty()) return ""
    if (s.length > 200 || s.any { it.isWhitespace() }) return null
    if (!s.startsWith("https://", ignoreCase = true) || s.length < 12) return null
    return s
}

fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

// ---------- Баннеры ----------
// Файлы лежат в уже существующих бакетах, поэтому новых прав в Supabase не нужно:
// баннер профиля — avatars/<uid>/banner.jpg, баннер приложения — shots/<uid>/<appId>-banner.jpg.

fun profileBannerPath(uid: String) = "avatars/$uid/banner.jpg"
fun appBannerPath(ownerUid: String, appId: String) = "shots/$ownerUid/$appId-banner.jpg"

/** Баннер 3:1 из выбранной картинки: JPEG 1080×360. */
fun loadBanner(ctx: Context, uri: Uri): ByteArray? {
    return try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var s = 1
        while (opts.outWidth / s > 2400 || opts.outHeight / s > 2400) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
            ?: return null
        var w = bmp.width
        var h = w / 3
        if (h > bmp.height) {
            h = bmp.height
            w = h * 3
        }
        val crop = Bitmap.createBitmap(bmp, (bmp.width - w) / 2, (bmp.height - h) / 2, w, h)
        val scaled = Bitmap.createScaledBitmap(crop, 1080, 360, true)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
        out.toByteArray()
    } catch (e: Exception) {
        null
    }
}

/**
 * Баннер из хранилища. Если файла нет (баннер не загружали), при fallback = true рисуется
 * градиентная заглушка, при fallback = false блок исчезает.
 */
@Composable
fun Banner(
    path: String,
    version: Long,
    height: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    fallback: Boolean = true,
) {
    var failed by remember(path, version) { mutableStateOf(false) }
    if (failed && !fallback) return
    val cs = MaterialTheme.colorScheme
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(Brush.linearGradient(listOf(cs.primaryContainer, cs.tertiaryContainer))),
    ) {
        if (!failed && path.isNotBlank()) {
            AsyncImage(
                model = Sb.fileUrl(path, version),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Выбор баннера: показывает выбранную картинку, а до выбора — текущий баннер из хранилища. */
@Composable
fun BannerPicker(
    bytes: ByteArray?,
    existingPath: String,
    version: Long,
    onPick: (ByteArray) -> Unit,
    label: String = "Баннер",
) {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) loadBanner(ctx, uri)?.let(onPick)
    }
    val bmp = remember(bytes) { bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(3f)
            .clip(RoundedCornerShape(20.dp))
            .clickable { launcher.launch("image/*") },
    ) {
        if (bmp != null) {
            Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Banner(existingPath, version, 400.dp, Modifier.fillMaxSize(), RoundedCornerShape(20.dp), fallback = true)
        }
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f),
            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.AddPhotoAlternate, null, tint = MaterialTheme.colorScheme.primary)
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
