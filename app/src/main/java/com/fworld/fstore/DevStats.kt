@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.fworld.fstore

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val DAY = 86_400_000L

private fun isoUtc(ms: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

/**
 * Статистика разработчика: скачивания (всего и по дням), рейтинг, кто и что написал в отзывах,
 * открытые темы форума — по каждому своему приложению или игре.
 */
@Composable
fun DevStatsScreen(vm: StoreVM, onBack: () -> Unit, onOpenApp: (String) -> Unit, onForum: (String) -> Unit) {
    val me = vm.me
    val mine = vm.apps.filter { me != null && it.owner == me.username }
    val ids = mine.map { it.id }
    var days by remember { mutableStateOf<Map<String, IntArray>>(emptyMap()) }
    var daysNote by remember { mutableStateOf<String?>(null) }
    var openThreads by remember { mutableStateOf<Map<String, Int>?>(null) }

    LaunchedEffect(ids) {
        if (ids.isEmpty()) return@LaunchedEffect
        val list = ids.joinToString(",")
        val now = System.currentTimeMillis()
        try {
            val rows = Sb.select(
                "downloads",
                "select=app_id,created_at&app_id=in.($list)&created_at=gte.${isoUtc(now - 13 * DAY)}&limit=5000",
            )
            val m = HashMap<String, IntArray>()
            rows.objs().forEach { o ->
                val t = tsMs(o.optString("created_at"))
                if (t > 0) {
                    val idx = 13 - ((now - t) / DAY).toInt()
                    if (idx in 0..13) m.getOrPut(o.optString("app_id")) { IntArray(14) }[idx]++
                }
            }
            days = m
            daysNote = null
        } catch (e: Exception) {
            daysNote = "График по дням появится после выполнения supabase/migrations/003_forum_meta.sql"
        }
        openThreads = try {
            val m = HashMap<String, Int>()
            Sb.select("forum_threads", "select=app_id,closed&app_id=in.($list)&limit=2000").objs().forEach { o ->
                if (!o.optBoolean("closed")) m[o.optString("app_id")] = (m[o.optString("app_id")] ?: 0) + 1
            }
            m
        } catch (e: Exception) {
            null
        }
    }

    val myReviews = vm.reviews.filter { it.appId in ids }
    val total = mine.sumOf { DownloadStats.count(it.id) }
    val avg = if (myReviews.isEmpty()) null else myReviews.sumOf { it.stars }.toDouble() / myReviews.size

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            colors = glassBarColors(),
            title = { Text("Статистика") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
        )
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = listPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (me == null) {
                item { Text("Войдите в профиль, чтобы увидеть статистику.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                return@LazyColumn
            }
            if (mine.isEmpty()) {
                item {
                    Text(
                        "У вас пока нет приложений или игр. Опубликуйте первое во вкладке «Загрузить» — здесь появятся скачивания, отзывы и оценки.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                return@LazyColumn
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatTile("Приложений", "${mine.size}", Modifier.weight(1f))
                        StatTile("Скачали", "$total", Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatTile("Отзывов", "${myReviews.size}", Modifier.weight(1f))
                        StatTile("Средняя оценка", avg?.let { String.format("%.1f", it) } ?: "—", Modifier.weight(1f))
                    }
                }
            }
            items(mine, key = { it.id }) { a ->
                AppStatsCard(
                    vm = vm,
                    a = a,
                    perDay = days[a.id],
                    daysNote = daysNote,
                    openThreads = openThreads?.get(a.id),
                    forumKnown = openThreads != null,
                    onOpenApp = { onOpenApp(a.id) },
                    onForum = { onForum(a.id) },
                )
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AppStatsCard(
    vm: StoreVM,
    a: AppItem,
    perDay: IntArray?,
    daysNote: String?,
    openThreads: Int?,
    forumKnown: Boolean,
    onOpenApp: () -> Unit,
    onForum: () -> Unit,
) {
    val revs = vm.reviews.filter { it.appId == a.id }.sortedByDescending { it.time }
    val avg = if (revs.isEmpty()) null else revs.sumOf { it.stars }.toDouble() / revs.size
    var all by remember(a.id) { mutableStateOf(false) }
    val week = perDay?.takeLast(7)?.sum() ?: 0
    Card(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(a, 52.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "v${a.version}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusTag(a.status)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Скачали", "${DownloadStats.count(a.id)}", Modifier.weight(1f))
                StatTile("За 7 дней", if (perDay != null) "$week" else "—", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Оценка", avg?.let { String.format("%.1f", it) } ?: "—", Modifier.weight(1f))
                StatTile("Отзывов", "${revs.size}", Modifier.weight(1f))
            }

            Text("Скачивания за 14 дней", style = MaterialTheme.typography.titleSmall)
            if (perDay != null) {
                DownloadsChart(perDay)
            } else {
                // Нет ни одной записи за 14 дней или таблица ещё без дат.
                DownloadsChart(IntArray(14))
            }
            Text(
                daysNote ?: "Дни считаются с момента включения статистики; общее число выше учитывает все скачивания.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (revs.isNotEmpty()) {
                Text("Оценки", style = MaterialTheme.typography.titleSmall)
                for (star in 5 downTo 1) {
                    val n = revs.count { it.stars == star }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("$star", Modifier.width(14.dp), style = MaterialTheme.typography.labelMedium)
                        LinearProgressIndicator(
                            progress = { n.toFloat() / revs.size },
                            modifier = Modifier.weight(1f).height(8.dp),
                        )
                        Text("$n", Modifier.width(28.dp), style = MaterialTheme.typography.labelMedium)
                    }
                }

                Text("Кто и что написал", style = MaterialTheme.typography.titleSmall)
                val shown = if (all) revs else revs.take(4)
                shown.forEach { r ->
                    val author = vm.users.find { it.username == r.user }
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Avatar(author, 30.dp)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    NameLine(author, r.user, MaterialTheme.typography.labelLarge)
                                    Text(
                                        fmtDate(r.time),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StarsRow(r.stars, 14.dp)
                            }
                            if (r.text.isNotBlank()) Text(r.text, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (r.reply.isBlank()) "Без ответа — ответить можно на странице приложения" else "Вы ответили",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (r.reply.isBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                if (revs.size > 4) {
                    TextButton(onClick = { all = !all }) { Text(if (all) "Свернуть" else "Показать все (${revs.size})") }
                }
            } else {
                Text("Отзывов пока нет.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenApp) { Text("Открыть страницу") }
                FilledTonalButton(onClick = onForum) {
                    Icon(Icons.Default.Forum, null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            !forumKnown -> "Форум"
                            openThreads == null || openThreads == 0 -> "Форум: тем нет"
                            else -> "Форум: открыто $openThreads"
                        },
                    )
                }
            }
        }
    }
}

/** Столбики скачиваний по дням, справа — «сегодня». */
@Composable
private fun DownloadsChart(values: IntArray) {
    val max = (values.maxOrNull() ?: 0).coerceAtLeast(1)
    val bar = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(90.dp)) {
            val n = values.size
            val gap = 6.dp.toPx()
            val w = (size.width - gap * (n - 1)) / n
            for (i in 0 until n) {
                val x = i * (w + gap)
                drawRoundRect(track, Offset(x, 0f), Size(w, size.height), CornerRadius(w / 3))
                val h = size.height * values[i] / max
                if (values[i] > 0) {
                    drawRoundRect(bar, Offset(x, size.height - h), Size(w, h), CornerRadius(w / 3))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("14 дн. назад", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("макс. $max/день", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("сегодня", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
