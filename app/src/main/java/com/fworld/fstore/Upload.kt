@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.fworld.fstore

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import android.graphics.BitmapFactory
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val LIMIT_TEXT = "50 МБ"

private suspend fun copyApk(ctx: Context, uri: Uri): Result<Pair<File, String>> = withContext(Dispatchers.IO) {
    runCatching {
        var name = "app.apk"
        var size = -1L
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) name = c.getString(ni) ?: name
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
            }
        }
        require(name.lowercase().endsWith(".apk")) { "Выберите файл .apk" }
        require(size <= MAX_UPLOAD) { "APK больше $LIMIT_TEXT" }
        if (size > 0) {
            require(ctx.cacheDir.usableSpace > size + 50L * 1024 * 1024) { "Недостаточно свободного места на устройстве" }
        }
        val f = File(ctx.cacheDir, "upload.apk")
        var total = 0L
        ctx.contentResolver.openInputStream(uri)!!.use { i ->
            f.outputStream().use { o ->
                val b = ByteArray(65536)
                while (true) {
                    val n = i.read(b)
                    if (n < 0) break
                    total += n
                    require(total <= MAX_UPLOAD) { "APK больше $LIMIT_TEXT" }
                    o.write(b, 0, n)
                }
            }
        }
        f to name
    }
}

@Composable
fun UploadScreen(vm: StoreVM, target: String?, onTarget: (String?) -> Unit, onGoProfile: () -> Unit) {
    val me = vm.me
    if (me == null) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Default.Lock, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Text(
                "Загрузка доступна только для залогиненных пользователей",
                style = MaterialTheme.typography.titleMedium,
            )
            Button(onClick = onGoProfile) { Text("Войти или зарегистрироваться") }
        }
        return
    }

    var kind by rememberSaveable { mutableStateOf(0) }
    if (kind == 1) {
        MusicUploadScreen(vm, kind) { kind = it }
        return
    }

    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mine = vm.apps.filter { it.owner == me.username }
    val update = target != null

    var name by rememberSaveable(target) { mutableStateOf("") }
    var version by rememberSaveable(target) { mutableStateOf("") }
    var shortDesc by rememberSaveable(target) { mutableStateOf("") }
    var desc by rememberSaveable(target) { mutableStateOf("") }
    var whatsNew by rememberSaveable(target) { mutableStateOf("") }
    var icon by remember(target) { mutableStateOf<ByteArray?>(null) }
    val shots = remember(target) { mutableStateListOf<ByteArray>() }
    var apk by remember(target) { mutableStateOf<Pair<File, String>?>(null) }
    var apkError by remember(target) { mutableStateOf<String?>(null) }

    // Страница приложения: категория, подкатегория, теги, ссылка и баннер.
    var category by rememberSaveable(target) { mutableStateOf("app") }
    var sub by rememberSaveable(target) { mutableStateOf("") }
    var tagsRaw by rememberSaveable(target) { mutableStateOf("") }
    var link by rememberSaveable(target) { mutableStateOf("") }
    var banner by remember(target) { mutableStateOf<ByteArray?>(null) }
    var savingMeta by remember(target) { mutableStateOf(false) }
    val linkClean = cleanLink(link)
    val linkError = link.isNotBlank() && linkClean == null
    val metaNow = AppMeta(linkClean ?: "", category, sub, parseTags(tagsRaw))

    LaunchedEffect(target) {
        mine.find { it.id == target }?.let { a ->
            name = a.name
            val m = MetaRepo.of(a.id)
            category = m.category
            sub = m.subcategory
            tagsRaw = m.tags.joinToString(", ")
            link = m.link
        }
    }

    val apkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            copyApk(ctx, uri)
                .onSuccess { apk = it; apkError = null }
                .onFailure { apk = null; apkError = it.message ?: "Не удалось прочитать файл" }
        }
    }

    val shotLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        val room = MAX_SHOTS - shots.size
        uris.take(room.coerceAtLeast(0)).forEach { u -> loadShot(ctx, u)?.let { shots.add(it) } }
        if (uris.size > room) vm.message = "Максимум скриншотов: $MAX_SHOTS"
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            // нижний отступ, чтобы кнопка не пряталась за плавающим доком
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp + LocalBottomPad.current),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Загрузить", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.heightIn(min = 64.dp))
        KindSwitch(kind) { kind = it }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = !update,
                onClick = { onTarget(null) },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
            ) { Text("Новое приложение") }
            SegmentedButton(
                selected = update,
                onClick = { onTarget(mine.firstOrNull()?.id) },
                enabled = mine.isNotEmpty(),
                shape = SegmentedButtonDefaults.itemShape(1, 2),
            ) { Text("Обновление") }
        }

        if (update) {
            Text("Какое приложение обновляем?", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                mine.forEach { a ->
                    FilterChip(
                        selected = a.id == target,
                        onClick = { onTarget(a.id) },
                        label = { Text(a.name) },
                    )
                }
            }
        }

        OutlinedButton(onClick = { apkLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Android, null)
            Spacer(Modifier.width(8.dp))
            Text(apk?.let { "${it.second} · ${fmtSize(it.first.length())}" } ?: "Выбрать APK (до $LIMIT_TEXT)")
        }
        apkError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        OutlinedTextField(
            value = name, onValueChange = { name = it }, label = { Text("Имя приложения") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = version, onValueChange = { version = it }, label = { Text("Версия приложения") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        if (update) {
            OutlinedTextField(
                value = whatsNew, onValueChange = { whatsNew = it }, label = { Text("Что нового?") },
                minLines = 3, modifier = Modifier.fillMaxWidth(),
            )
        } else {
            OutlinedTextField(
                value = shortDesc, onValueChange = { shortDesc = it.take(100) },
                label = { Text("Краткое описание") },
                supportingText = { Text("${shortDesc.length}/100") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = desc, onValueChange = { desc = it }, label = { Text("Описание") },
                minLines = 4, modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ImagePicker(icon, { icon = it }, 88.dp, round = false, label = "Иконка")
            Text(
                if (update) "Иконка (необязательно — оставь пустой, чтобы не менять)" else "Иконка приложения",
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (update) "Скриншоты (необязательно — новые заменят старые)" else "Скриншоты (необязательно)",
                style = MaterialTheme.typography.titleSmall,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(shots.toList()) { i, b ->
                    val bmp = remember(b) { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }
                    Box(Modifier.height(140.dp).aspectRatio(9f / 16f).clip(RoundedCornerShape(14.dp))) {
                        if (bmp != null) Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f))
                                .clickable { shots.removeAt(i) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.Close, "Убрать", Modifier.size(16.dp), tint = androidx.compose.ui.graphics.Color.White)
                        }
                    }
                }
                if (shots.size < MAX_SHOTS) item {
                    Box(
                        Modifier
                            .height(140.dp)
                            .aspectRatio(9f / 16f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer)
                            .clickable { shotLauncher.launch("image/*") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.AddPhotoAlternate, null)
                            Text("${shots.size}/$MAX_SHOTS", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }

        // ---------- Страница приложения: категория, теги, ссылка, баннер ----------
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Страница приложения", style = MaterialTheme.typography.titleMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("app" to "Приложение", "game" to "Игра").forEachIndexed { i, (key, label) ->
                        SegmentedButton(
                            selected = category == key,
                            onClick = {
                                category = key
                                if (sub !in subsFor(key)) sub = ""
                            },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) { Text(label) }
                    }
                }
                Text("Подкатегория", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    subsFor(category).forEach { s ->
                        FilterChip(
                            selected = sub == s,
                            onClick = { sub = if (sub == s) "" else s },
                            label = { Text(s) },
                        )
                    }
                }
                OutlinedTextField(
                    value = tagsRaw,
                    onValueChange = { tagsRaw = it.take(120) },
                    label = { Text("Теги через запятую") },
                    supportingText = { Text("${parseTags(tagsRaw).size}/8 · например: фото, утилиты, офлайн") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it.take(200) },
                    label = { Text("Ссылка (необязательно)") },
                    placeholder = { Text("https://t.me/ваш_канал") },
                    singleLine = true,
                    isError = linkError,
                    supportingText = { Text(if (linkError) "Нужна ссылка вида https://…" else "Например, ваш Telegram-канал или сайт") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Баннер (необязательно)", style = MaterialTheme.typography.labelLarge)
                BannerPicker(
                    banner,
                    if (update) appBannerPath(me.id, target!!) else "",
                    mine.find { it.id == target }?.updated ?: 0L,
                    { banner = it },
                    "Баннер приложения",
                )
                if (!MetaRepo.available) {
                    Text(
                        "Ссылка, подкатегория и теги заработают после выполнения SQL-миграции 003 (см. README).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (update) {
                    OutlinedButton(
                        enabled = !savingMeta && !linkError && !vm.busy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val id = target ?: return@OutlinedButton
                            savingMeta = true
                            scope.launch {
                                try {
                                    MetaRepo.save(id, metaNow, me.id, banner)
                                    banner = null
                                    vm.message = "Страница приложения обновлена"
                                } catch (e: Exception) {
                                    vm.message = e.message ?: "Не удалось сохранить"
                                } finally {
                                    savingMeta = false
                                }
                            }
                        },
                    ) { Text(if (savingMeta) "Сохраняю…" else "Сохранить только страницу (без нового APK)") }
                }
            }
        }

        val ready = apk != null && name.isNotBlank() && version.isNotBlank() &&
            (update || icon != null) && !vm.busy && !linkError
        if (vm.busy) {
            Text(vm.stage, style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
        } else {
            Button(
                enabled = ready,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val f = apk!!.first
                    // Значения запоминаем до отправки: после успеха поля формы очищаются.
                    val metaSnap = metaNow
                    val bannerSnap = banner
                    val nameSnap = name.trim()
                    if (update) {
                        val appId = target!!
                        vm.submitUpdate(appId, name, version, whatsNew, icon, shots.toList(), f) {
                            version = ""; whatsNew = ""; icon = null; apk = null; shots.clear(); banner = null
                            vm.message = "Обновление отправлено на проверку"
                            scope.launch {
                                try {
                                    MetaRepo.save(appId, metaSnap, me.id, bannerSnap)
                                } catch (e: Exception) {
                                    vm.message = e.message ?: "Страница приложения не сохранена"
                                }
                            }
                        }
                    } else {
                        vm.submitNew(name, version, shortDesc, desc, icon!!, shots.toList(), f) {
                            name = ""; version = ""; shortDesc = ""; desc = ""; icon = null; apk = null; shots.clear()
                            tagsRaw = ""; link = ""; sub = ""; category = "app"; banner = null
                            vm.message = "Приложение отправлено на проверку"
                            if (!metaSnap.isEmpty || bannerSnap != null) {
                                // Новое приложение уже в каталоге (вызов идёт после обновления списка).
                                val id = vm.apps
                                    .filter { it.owner == me.username && it.name == nameSnap }
                                    .maxByOrNull { it.created }?.id
                                if (id != null) {
                                    scope.launch {
                                        try {
                                            MetaRepo.save(id, metaSnap, me.id, bannerSnap)
                                        } catch (e: Exception) {
                                            vm.message = e.message ?: "Страница приложения не сохранена"
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
            ) {
                Icon(Icons.Default.CloudUpload, null)
                Spacer(Modifier.width(8.dp))
                Text(if (update) "Отправить обновление на проверку" else "Отправить на проверку")
            }
        }
    }
}
