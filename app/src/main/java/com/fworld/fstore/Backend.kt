package com.fworld.fstore

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class SbEx(val code: Int, msg: String) : IOException(msg)

/** Всё каталожное содержимое одним пакетом (для экрана и фонового воркера). */
class Catalog(
    val users: List<User>,
    val apps: List<AppItem>,
    val reviews: List<Review>,
    val badges: List<BadgeDef>,
)

/**
 * Supabase как сервер: вход (Auth), таблицы (PostgREST) и файлы (Storage).
 * В приложении лежит только публичный publishable-ключ; права защищает RLS в базе.
 * Пути файлов в таблицах хранятся как «bucket/<uid>/имя».
 */
object Sb {
    val url: String = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val key: String = BuildConfig.SUPABASE_KEY
    val ready: Boolean get() = url.isNotBlank() && key.isNotBlank()

    private var sp: SharedPreferences? = null

    /** Сессия живёт в тех же настройках "fstore", что и имя пользователя (logout стирает всё разом). */
    fun init(ctx: Context) {
        if (sp == null) sp = ctx.applicationContext.getSharedPreferences("fstore", 0)
    }

    val uid: String get() = sp?.getString("uid", null) ?: ""
    val signedIn: Boolean get() = uid.isNotEmpty() && sp?.getString("refresh", null) != null

    private val JSON = "application/json".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.MINUTES)
        .readTimeout(5, TimeUnit.MINUTES)
        .build()

    // ---------- сессия ----------

    private val mutex = Mutex()

    private fun nowSec() = System.currentTimeMillis() / 1000

    private fun save(j: JSONObject, username: String? = null) {
        val e = sp?.edit() ?: return
        e.putString("access", j.getString("access_token"))
        e.putString("refresh", j.getString("refresh_token"))
        e.putLong("exp", nowSec() + j.optLong("expires_in", 3600))
        j.optJSONObject("user")?.optString("id")?.takeIf { it.isNotBlank() }?.let { e.putString("uid", it) }
        if (username != null) e.putString("user", username)
        e.apply()
    }

    /** Действующий токен пользователя (обновляется заранее) или null, если не вошли. */
    private suspend fun token(): String? {
        val p = sp ?: return null
        val access = p.getString("access", null) ?: return null
        if (p.getLong("exp", 0) - 60 > nowSec()) return access
        val refresh = p.getString("refresh", null) ?: return null
        return mutex.withLock {
            if (p.getLong("exp", 0) - 60 > nowSec()) return@withLock p.getString("access", null)
            try {
                val j = withContext(Dispatchers.IO) {
                    authCall("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refresh))
                }
                save(j)
                j.getString("access_token")
            } catch (e: SbEx) {
                // Токен обновления отозван — считаем, что вышли.
                if (e.code in 400..401) p.edit().clear().apply()
                null
            }
        }
    }

    // ---------- HTTP ----------

    private fun errText(code: Int, body: String): String {
        val j = try { JSONObject(body) } catch (_: Exception) { null }
        val m = j?.let {
            it.optString("message").ifBlank { it.optString("msg") }
                .ifBlank { it.optString("error_description") }.ifBlank { it.optString("error") }
        } ?: ""
        return when {
            m.contains("Invalid login credentials", true) -> "Неверное имя или пароль"
            m.contains("already registered", true) || m.contains("duplicate key", true) -> "Это имя уже занято"
            m.contains("row-level security", true) -> "Нет прав на это действие"
            m.isNotBlank() -> m
            else -> "Сервер ответил $code"
        }
    }

    private fun exec(rq: Request): String = client.newCall(rq).execute().use { r ->
        val body = r.body?.string() ?: ""
        if (!r.isSuccessful) throw SbEx(r.code, errText(r.code, body))
        body
    }

    private fun req(u: String): Request.Builder = Request.Builder().url(u).header("apikey", key)

    private suspend fun authed(u: String): Request.Builder {
        val b = req(u)
        token()?.let { b.header("Authorization", "Bearer $it") }
        return b
    }

    private fun authCall(path: String, body: JSONObject): JSONObject =
        JSONObject(exec(req(url + path).post(body.toString().toRequestBody(JSON)).build()))

    fun eq(col: String, v: String) = "$col=eq.${Uri.encode(v)}"

    // ---------- вход ----------

    private fun email(un: String) = "$un@${BuildConfig.AUTH_DOMAIN}"

    /** Регистрация. Возвращает id нового пользователя. */
    suspend fun signUp(un: String, pw: String, name: String): String = withContext(Dispatchers.IO) {
        val j = authCall(
            "/auth/v1/signup",
            JSONObject().put("email", email(un)).put("password", pw)
                .put("data", JSONObject().put("username", un).put("name", name)),
        )
        if (!j.has("access_token")) {
            throw SbEx(0, "В Supabase включено подтверждение почты: выключите «Confirm email» (Authentication → Providers → Email)")
        }
        save(j, un)
        j.getJSONObject("user").getString("id")
    }

    suspend fun signIn(un: String, pw: String) = withContext(Dispatchers.IO) {
        val j = authCall(
            "/auth/v1/token?grant_type=password",
            JSONObject().put("email", email(un)).put("password", pw),
        )
        save(j, un)
    }

    fun signOut() {
        sp?.edit()?.clear()?.apply()
    }

    // ---------- таблицы ----------

    suspend fun select(table: String, query: String = "select=*"): JSONArray = withContext(Dispatchers.IO) {
        JSONArray(exec(authed("$url/rest/v1/$table?$query").get().build()))
    }

    /** upsertOn = столбцы конфликта; ignoreDup = не трогать существующую строку. */
    suspend fun insert(table: String, row: JSONObject, upsertOn: String? = null, ignoreDup: Boolean = false) {
        withContext(Dispatchers.IO) {
            val q = if (upsertOn != null) "?on_conflict=$upsertOn" else ""
            val pref = when {
                upsertOn == null -> "return=minimal"
                ignoreDup -> "resolution=ignore-duplicates,return=minimal"
                else -> "resolution=merge-duplicates,return=minimal"
            }
            exec(authed("$url/rest/v1/$table$q").header("Prefer", pref).post(row.toString().toRequestBody(JSON)).build())
        }
    }

    suspend fun patch(table: String, filter: String, row: JSONObject) {
        withContext(Dispatchers.IO) {
            exec(authed("$url/rest/v1/$table?$filter").header("Prefer", "return=minimal").patch(row.toString().toRequestBody(JSON)).build())
        }
    }

    suspend fun delete(table: String, filter: String) {
        withContext(Dispatchers.IO) {
            exec(authed("$url/rest/v1/$table?$filter").delete().build())
        }
    }

    suspend fun rpc(fn: String, args: JSONObject): String = withContext(Dispatchers.IO) {
        exec(authed("$url/rest/v1/rpc/$fn").post(args.toString().toRequestBody(JSON)).build())
    }

    /** Каталог целиком: пользователи, приложения, отзывы, бейджи. */
    suspend fun catalog(): Catalog = coroutineScope {
        val u = async { select("profiles", "select=*&order=created_at.asc") }
        val a = async { select("apps", "select=*&order=created_at.desc") }
        val r = async { select("reviews", "select=*") }
        val b = async { select("badges", "select=*") }
        val users = u.await().objs().map { userFromRow(it) }
        val names = users.associate { it.id to it.username }
        Catalog(
            users,
            a.await().objs().map { appFromRow(it, names) },
            r.await().objs().map { reviewFromRow(it, names) },
            b.await().objs().map { badgeFromRow(it) },
        )
    }

    // ---------- файлы ----------

    private fun enc(path: String) = path.split("/").joinToString("/") { Uri.encode(it) }

    val publicPrefix: String get() = "$url/storage/v1/object/public/"

    /** Публичная ссылка на файл; v — «версия» для сброса кэша картинок. */
    fun fileUrl(path: String, v: Long = 0L): String =
        publicPrefix + enc(path) + (if (v > 0) "?v=$v" else "")

    private fun ctype(path: String) = when {
        path.endsWith(".png") -> "image/png"
        path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
        else -> "application/octet-stream"
    }

    suspend fun upload(path: String, bytes: ByteArray) {
        withContext(Dispatchers.IO) {
            exec(
                authed("$url/storage/v1/object/${enc(path)}").header("x-upsert", "true")
                    .post(bytes.toRequestBody(ctype(path).toMediaType())).build(),
            )
        }
    }

    /** Загружает [length] байт файла [file] с позиции [offset] как один объект (часть APK/песни). */
    suspend fun uploadFile(path: String, file: File, offset: Long, length: Long, onProgress: (Float) -> Unit) {
        withContext(Dispatchers.IO) {
            exec(
                authed("$url/storage/v1/object/${enc(path)}").header("x-upsert", "true")
                    .post(RangeBody(file, offset, length, onProgress)).build(),
            )
        }
    }

    /** Удаляет файлы; ошибки (нет файла, нет прав) тихо игнорируются. */
    suspend fun remove(vararg paths: String) {
        for (p in paths) {
            if (p.isBlank()) continue
            try {
                withContext(Dispatchers.IO) { exec(authed("$url/storage/v1/object/${enc(p)}").delete().build()) }
            } catch (_: Exception) {
            }
        }
    }

    /** Склеивает части файла в [out]. */
    suspend fun download(paths: List<String>, out: File, total: Long, onProgress: (Float) -> Unit) =
        withContext(Dispatchers.IO) {
            var done = 0L
            var lastPct = -1
            out.outputStream().buffered(65536).use { o ->
                for (p in paths) {
                    client.newCall(Request.Builder().url(fileUrl(p)).build()).execute().use { r ->
                        if (!r.isSuccessful) throw SbEx(r.code, "файл не найден")
                        val ins = r.body!!.byteStream()
                        val buf = ByteArray(65536)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            done += n
                            val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else 0
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct / 100f)
                            }
                        }
                    }
                }
            }
        }
}

private class RangeBody(
    private val file: File,
    private val offset: Long,
    private val length: Long,
    private val onProgress: (Float) -> Unit,
) : RequestBody() {
    override fun contentType() = "application/octet-stream".toMediaType()
    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        val buf = ByteArray(65536)
        val total = length.coerceAtLeast(1L)
        var done = 0L
        file.inputStream().use { ins ->
            var skipped = 0L
            while (skipped < offset) {
                val k = ins.skip(offset - skipped)
                if (k <= 0) break
                skipped += k
            }
            while (done < length) {
                val n = ins.read(buf, 0, minOf(buf.size.toLong(), length - done).toInt())
                if (n <= 0) break
                sink.write(buf, 0, n)
                done += n
                onProgress(done.toFloat() / total)
            }
        }
    }
}

// ---------- строки таблиц ⇄ модели приложения ----------

/** Время из PostgREST («2026-12-13T14:00:00.123+00:00», всегда UTC) → миллисекунды. */
fun tsMs(s: String?): Long {
    if (s.isNullOrBlank() || s == "null" || s.length < 19) return 0L
    return try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val base = f.parse(s.substring(0, 19))!!.time
        val frac = Regex("""\.(\d{1,6})""").find(s)?.groupValues?.get(1)?.padEnd(3, '0')?.take(3)?.toLong() ?: 0L
        base + frac
    } catch (_: Exception) {
        0L
    }
}

fun userFromRow(o: JSONObject) = User(
    id = o.optString("id"),
    username = o.optString("username"),
    name = o.optString("name"),
    desc = o.optString("descr"),
    avatar = o.optString("avatar"),
    role = o.optString("role", "user"),
    banned = o.optBoolean("banned"),
    verified = o.optBoolean("verified"),
    glow = o.optBoolean("glow"),
    nameColor = o.optString("name_color"),
    glowColor = o.optString("glow_color"),
    badges = o.optJSONArray("badges").strings(),
    friend = o.optBoolean("friend"),
    virus = o.optBoolean("virus"),
    updated = tsMs(o.optString("updated_at")),
    shimmer = o.optBoolean("shimmer"),
    shimmerA = o.optString("shimmer_a"),
    shimmerB = o.optString("shimmer_b"),
)

/** Поля профиля, которые может менять администратор (остальные защищены триггером в базе). */
fun User.toRow(): JSONObject = JSONObject()
    .put("name", name).put("descr", desc).put("avatar", avatar).put("role", role)
    .put("banned", banned).put("verified", verified).put("glow", glow)
    .put("name_color", nameColor).put("glow_color", glowColor)
    .put("shimmer", shimmer).put("shimmer_a", shimmerA).put("shimmer_b", shimmerB)
    .put("badges", JSONArray(badges)).put("friend", friend).put("virus", virus)

fun appFromRow(o: JSONObject, names: Map<String, String>) = AppItem(
    id = o.optString("id"),
    owner = names[o.optString("owner")] ?: "",
    name = o.optString("name"),
    version = o.optString("version"),
    shortDesc = o.optString("short_desc"),
    desc = o.optString("descr"),
    whatsNew = o.optString("whats_new"),
    icon = o.optString("icon"),
    apk = o.optString("apk"),
    size = o.optLong("size"),
    status = o.optString("status", "pending"),
    fworld = o.optBoolean("fworld"),
    created = tsMs(o.optString("created_at")),
    updated = tsMs(o.optString("updated_at")),
    pending = o.optJSONObject("pending")?.let { PendingUpdate.from(it) },
    parts = o.optInt("parts", 1).coerceAtLeast(1),
    shots = o.optJSONArray("shots").strings(),
)

fun reviewFromRow(o: JSONObject, names: Map<String, String>) = Review(
    id = o.optString("id"),
    appId = o.optString("app_id"),
    user = names[o.optString("user_id")] ?: "",
    stars = o.optInt("stars"),
    text = o.optString("body"),
    time = tsMs(o.optString("created_at")),
    reply = o.optString("reply"),
    replyTime = tsMs(o.optString("reply_at")),
)

fun badgeFromRow(o: JSONObject) = BadgeDef(
    o.optString("id"), o.optString("name"), o.optString("descr"),
    o.optString("kind", "icon"), o.optString("value"),
)

fun BadgeDef.toRow(): JSONObject = JSONObject()
    .put("id", id).put("name", name).put("descr", desc).put("kind", kind).put("value", value)
