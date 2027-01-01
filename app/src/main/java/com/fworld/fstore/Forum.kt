@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.fworld.fstore

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

data class ForumThread(
    val id: String,
    val appId: String,
    val author: String, // uuid профиля
    val kind: String, // idea | bug | question
    val title: String,
    val closed: Boolean,
    val created: Long,
    val updated: Long,
)

data class ForumPost(
    val id: String,
    val threadId: String,
    val author: String, // uuid профиля
    val body: String,
    val time: Long,
)

/** Форум приложения: идеи, баги и вопросы разработчику. Таблицы создаёт supabase/migrations/003_forum_meta.sql. */
object ForumRepo {
    private fun thread(o: JSONObject) = ForumThread(
        o.optString("id"), o.optString("app_id"), o.optString("author"),
        o.optString("kind", "idea"), o.optString("title"), o.optBoolean("closed"),
        tsMs(o.optString("created_at")), tsMs(o.optString("updated_at")),
    )

    private fun post(o: JSONObject) = ForumPost(
        o.optString("id"), o.optString("thread_id"), o.optString("author"),
        o.optString("body"), tsMs(o.optString("created_at")),
    )

    suspend fun threads(appId: String): List<ForumThread> =
        Sb.select("forum_threads", "select=*&${Sb.eq("app_id", appId)}&order=updated_at.desc&limit=200").objs().map { thread(it) }

    suspend fun posts(threadId: String): List<ForumPost> =
        Sb.select("forum_posts", "select=*&${Sb.eq("thread_id", threadId)}&order=created_at.asc&limit=500").objs().map { post(it) }

    suspend fun create(appId: String, uid: String, kind: String, title: String, body: String) {
        val id = UUID.randomUUID().toString()
        Sb.insert(
            "forum_threads",
            JSONObject().put("id", id).put("app_id", appId).put("author", uid).put("kind", kind).put("title", title),
        )
        Sb.insert("forum_posts", JSONObject().put("thread_id", id).put("author", uid).put("body", body))
    }

    suspend fun reply(threadId: String, uid: String, body: String) {
        Sb.insert("forum_posts", JSONObject().put("thread_id", threadId).put("author", uid).put("body", body))
    }

    suspend fun setClosed(threadId: String, closed: Boolean) {
        Sb.rpc("set_thread_closed", JSONObject().put("p_id", threadId).put("p_closed", closed))
    }

    suspend fun deleteThread(id: String) = Sb.delete("forum_threads", Sb.eq("id", id))
    suspend fun deletePost(id: String) = Sb.delete("forum_posts", Sb.eq("id", id))
}

private fun friendly(e: Exception): String {
    val m = e.message.orEmpty()
    return if (m.contains("forum_") || m.contains("schema cache")) {
        "Форум ещё не включён в базе: выполните supabase/migrations/003_forum_meta.sql"
    } else m.ifBlank { "Ошибка" }
}

private fun fmtTime(t: Long): String =
    java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t))

private class KindDef(val key: String, val label: String, val icon: ImageVector)

private val KINDS = listOf(
    KindDef("idea", "Идея", Icons.Default.Lightbulb),
    KindDef("bug", "Баг", Icons.Default.BugReport),
    KindDef("question", "Вопрос", Icons.Default.QuestionAnswer),
)

private fun kindOf(key: String) = KINDS.firstOrNull { it.key == key } ?: KINDS[0]

@Composable
private fun KindTag(key: String) {
    val k = kindOf(key)
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when (key) {
        "bug" -> cs.errorContainer to cs.onErrorContainer
        "question" -> cs.secondaryContainer to cs.onSecondaryContainer
        else -> cs.tertiaryContainer to cs.onTertiaryContainer
    }
    Surface(shape = RoundedCornerShape(50), color = bg, contentColor = fg) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(k.icon, null, Modifier.size(14.dp))
            Text(k.label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Форум приложения: список тем и чат внутри темы (обновляется сам, пока экран открыт). */
@Composable
fun ForumScreen(vm: StoreVM, appId: String, onBack: () -> Unit) {
    val app = vm.apps.find { it.id == appId }
    if (app == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val me = vm.me
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var threads by remember { mutableStateOf<List<ForumThread>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf(0) } // 0 все, 1 идеи, 2 баги, 3 вопросы
    var creating by remember { mutableStateOf(false) }

    suspend fun reload() {
        try {
            threads = ForumRepo.threads(appId)
            error = null
        } catch (e: Exception) {
            error = friendly(e)
        }
    }
    LaunchedEffect(appId) {
        while (true) {
            reload()
            delay(12_000)
        }
    }
    BackHandler(enabled = open != null) { open = null }

    val scope = rememberCoroutineScope()
    val current = threads?.find { it.id == open }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            colors = glassBarColors(),
            title = { Text("Форум · ${app.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = { if (open != null) open = null else onBack() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                }
            },
        )
        if (current != null) {
            ThreadView(vm, app, current, onBack = { open = null }, onChanged = { scope.launch { reload() } })
        } else {
            val list = threads
            val shown = when (filter) {
                1 -> list?.filter { it.kind == "idea" }
                2 -> list?.filter { it.kind == "bug" }
                3 -> list?.filter { it.kind == "question" }
                else -> list
            }
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = listPadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Здесь можно написать разработчику @${app.owner}: предложить идею, сообщить о баге или задать вопрос.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (me != null) {
                            Button(onClick = { creating = true }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Add, null)
                                Spacer(Modifier.width(8.dp))
                                Text("Новая тема")
                            }
                        } else {
                            Text("Войдите в профиль, чтобы писать на форуме.", color = MaterialTheme.colorScheme.primary)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Все", "Идеи", "Баги", "Вопросы").forEachIndexed { i, t ->
                                FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(t) })
                            }
                        }
                    }
                }
                val err = error
                if (err != null) {
                    item { Text(err, color = MaterialTheme.colorScheme.error) }
                } else if (shown == null) {
                    item { Text("Загружаю…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else if (shown.isEmpty()) {
                    item { Text("Тем пока нет. Напишите первым!", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                items(shown ?: emptyList(), key = { it.id }) { t ->
                    val author = vm.users.find { it.id == t.author }
                    Card(
                        onClick = { open = t.id },
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KindTag(t.kind)
                                if (t.closed) {
                                    Icon(Icons.Default.Lock, "Закрыта", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                "@${author?.username ?: "?"} · ${fmtTime(t.updated)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    if (creating && me != null) {
        NewThreadDialog(
            onDismiss = { creating = false },
            onCreate = { kind, title, body ->
                scope.launch {
                    try {
                        ForumRepo.create(appId, me.id, kind, title, body)
                        creating = false
                        reload()
                    } catch (e: Exception) {
                        vm.message = friendly(e)
                    }
                }
            },
        )
    }
}

@Composable
private fun NewThreadDialog(onDismiss: () -> Unit, onCreate: (String, String, String) -> Unit) {
    var kind by remember { mutableStateOf("idea") }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    val ok = title.trim().length in 3..80 && body.trim().isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новая тема") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KINDS.forEach { k ->
                        FilterChip(
                            selected = kind == k.key,
                            onClick = { kind = k.key },
                            label = { Text(k.label) },
                            leadingIcon = { Icon(k.icon, null, Modifier.size(18.dp)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(80) },
                    label = { Text("Заголовок") },
                    singleLine = true,
                    supportingText = { Text("${title.length}/80") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it.take(1000) },
                    label = { Text(if (kind == "bug") "Что случилось и как повторить" else "Сообщение") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(kind, title.trim(), body.trim()) }, enabled = ok) { Text("Создать") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun ThreadView(vm: StoreVM, app: AppItem, t: ForumThread, onBack: () -> Unit, onChanged: () -> Unit) {
    val me = vm.me
    val isOwner = me != null && me.username == app.owner
    val canModerate = isOwner || me?.isAdmin == true
    val canClose = canModerate || (me != null && me.id == t.author)
    var posts by remember(t.id) { mutableStateOf<List<ForumPost>>(emptyList()) }
    var closed by remember(t.id) { mutableStateOf(t.closed) }
    var text by remember(t.id) { mutableStateOf("") }
    var sending by remember(t.id) { mutableStateOf(false) }
    var err by remember(t.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    suspend fun load() {
        try {
            posts = ForumRepo.posts(t.id)
            err = null
        } catch (e: Exception) {
            err = friendly(e)
        }
    }
    LaunchedEffect(t.id) {
        while (true) {
            load()
            delay(6_000)
        }
    }
    // Новое сообщение — прокручиваем к нему (нулевой элемент — шапка темы).
    LaunchedEffect(posts.size) {
        if (posts.isNotEmpty()) listState.animateScrollToItem(posts.size)
    }

    fun send() {
        val body = text.trim()
        if (body.isEmpty() || me == null || sending) return
        sending = true
        scope.launch {
            try {
                ForumRepo.reply(t.id, me.id, body)
                text = ""
                load()
            } catch (e: Exception) {
                err = friendly(e)
            } finally {
                sending = false
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            KindTag(t.kind)
            Spacer(Modifier.weight(1f))
            if (canClose) {
                IconButton(onClick = {
                    scope.launch {
                        try {
                            ForumRepo.setClosed(t.id, !closed)
                            closed = !closed
                            onChanged()
                        } catch (e: Exception) {
                            err = friendly(e)
                        }
                    }
                }) {
                    Icon(if (closed) Icons.Default.LockOpen else Icons.Default.Lock, if (closed) "Открыть тему" else "Закрыть тему")
                }
            }
            if (canModerate || (me != null && me.id == t.author)) {
                IconButton(onClick = {
                    scope.launch {
                        try {
                            ForumRepo.deleteThread(t.id)
                            onChanged()
                            onBack()
                        } catch (e: Exception) {
                            err = friendly(e)
                        }
                    }
                }) { Icon(Icons.Default.Delete, "Удалить тему", tint = MaterialTheme.colorScheme.error) }
            }
        }
        LazyColumn(
            Modifier.weight(1f),
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(t.title, style = MaterialTheme.typography.titleLarge)
                    if (closed) {
                        Text("Тема закрыта", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                    }
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            items(posts, key = { it.id }) { p ->
                val mine = me != null && me.id == p.author
                val author = vm.users.find { it.id == p.author }
                val isDev = author != null && author.username == app.owner
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (!mine) {
                        Avatar(author, 32.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Surface(
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = if (mine) 20.dp else 6.dp, bottomEnd = if (mine) 6.dp else 20.dp),
                        color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.widthIn(max = 300.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                NameLine(author, "@?", MaterialTheme.typography.labelLarge)
                                if (isDev) Tag("Разработчик", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
                            }
                            Text(p.body)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    fmtTime(p.time),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (mine || canModerate) {
                                    IconButton(
                                        onClick = { scope.launch { runCatching { ForumRepo.deletePost(p.id) }; load() } },
                                        modifier = Modifier.size(28.dp),
                                    ) { Icon(Icons.Default.Delete, "Удалить сообщение", Modifier.size(16.dp)) }
                                }
                            }
                        }
                    }
                }
            }
        }
        when {
            me == null -> Text(
                "Войдите в профиль, чтобы писать в теме.",
                Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            closed && !canModerate -> Text(
                "Тема закрыта: новые сообщения недоступны.",
                Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(1000) },
                    placeholder = { Text("Сообщение") },
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { send() }, enabled = text.isNotBlank() && !sending) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Отправить", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
