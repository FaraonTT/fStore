package com.fworld.fstore

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Сколько скриншотов можно прикрепить к приложению. */
const val MAX_SHOTS = 6

fun slug(s: String): String {
    val r = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    return r.ifBlank { "app" }.take(30)
}

private fun randomSalt(): String {
    val b = ByteArray(12)
    SecureRandom().nextBytes(b)
    return b.joinToString("") { "%02x".format(it) }
}

private fun hashPw(pw: String, salt: String): String {
    val spec = PBEKeySpec(pw.toCharArray(), salt.toByteArray(), 30000, 256)
    return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
        .encoded.joinToString("") { "%02x".format(it) }
}

data class DownloadItem(
    val appId: String,
    val name: String,
    val version: String,
    val size: Long,
    val time: Long,
    val file: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("appId", appId).put("name", name).put("version", version)
        .put("size", size).put("time", time).put("file", file)

    companion object {
        fun from(o: JSONObject) = DownloadItem(
            o.optString("appId"), o.optString("name"), o.optString("version"),
            o.optLong("size"), o.optLong("time"), o.optString("file"),
        )
    }
}

data class ActiveDownload(val name: String, val version: String, val progress: Float)

class StoreVM(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("fstore", 0)

    /** Настройки и загрузки живут отдельно от сессии: logout не должен их стирать. */
    private val sp = app.getSharedPreferences("fstore_settings", 0)

    var themeMode by mutableStateOf(sp.getInt("theme", 0)); private set          // 0 системная, 1 светлая, 2 тёмная
    var amoled by mutableStateOf(sp.getBoolean("amoled", false)); private set
    var dynamicColor by mutableStateOf(sp.getBoolean("dynamic", true)); private set
    var uiAlpha by mutableStateOf(sp.getFloat("alpha", 0.88f)); private set
    var animations by mutableStateOf(sp.getBoolean("anim", true)); private set

    /** Вкладка главной по умолчанию: 0 #fworld, 1 Проверенные, 2 Все, 3 Непроверенные. */
    var homeTab by mutableStateOf(sp.getInt("homeSub", 0).coerceIn(0, 3)); private set

    // @JvmName: у delegated-свойств с private set есть JVM-метод setX, он конфликтовал бы с этими функциями.
    @JvmName("applyThemeMode")
    fun setThemeMode(v: Int) { themeMode = v; sp.edit().putInt("theme", v).apply() }

    @JvmName("applyAmoled")
    fun setAmoled(v: Boolean) { amoled = v; sp.edit().putBoolean("amoled", v).apply() }

    @JvmName("applyDynamicColor")
    fun setDynamicColor(v: Boolean) { dynamicColor = v; sp.edit().putBoolean("dynamic", v).apply() }

    @JvmName("applyUiAlpha")
    fun setUiAlpha(v: Float) { uiAlpha = v; sp.edit().putFloat("alpha", v).apply() }

    @JvmName("applyAnimations")
    fun setAnimations(v: Boolean) { animations = v; sp.edit().putBoolean("anim", v).apply() }

    @JvmName("applyHomeTab")
    fun setHomeTab(v: Int) { homeTab = v; sp.edit().putInt("homeSub", v).apply() }

    // ---------- downloads (внутри приложения) ----------

    private val dlDir: File get() = File(getApplication<Application>().filesDir, "downloads").apply { mkdirs() }

    var downloads by mutableStateOf(listOf<DownloadItem>()); private set
    var active by mutableStateOf(mapOf<String, ActiveDownload>()); private set
    private val dlJobs = mutableMapOf<String, Job>()

    fun downloadFile(d: DownloadItem): File = File(dlDir, d.file)

    private fun loadDownloads() {
        val raw = sp.getString("downloads", null) ?: return
        downloads = try {
            JSONArray(raw).objs().map { DownloadItem.from(it) }.filter { File(dlDir, it.file).exists() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveDownloads() {
        sp.edit().putString("downloads", downloads.map { it.toJson() }.toJsonArray().toString()).apply()
    }

    fun download(appId: String, name: String, version: String, apk: String, parts: Int, size: Long) {
        if (active.containsKey(apk)) {
            message = "Уже скачивается: $name"
            return
        }
        val ctx = getApplication<Application>()
        if (AppPrefs.wifiOnly && !Notifier.onWifi(ctx)) {
            message = "Включён режим «Только Wi-Fi». Подключитесь к Wi-Fi или выключите его в настройках."
            return
        }
        active = active + (apk to ActiveDownload(name, version, 0f))
        Notifier.downloadStarted(ctx, name)
        val job = viewModelScope.launch {
            val fname = "${slug(name)}-${slug(version)}-${System.currentTimeMillis().toString(36)}.apk"
            val out = File(dlDir, fname)
            var ok = false
            try {
                Sb.download(apkParts(apk, parts), out, size) { p ->
                    active = active + (apk to ActiveDownload(name, version, p))
                }
                // Проверка целостности: размер файла должен совпасть с размером при загрузке.
                if (size > 0 && out.length() != size) {
                    throw IOException("файл повреждён при скачивании (размер не совпал), попробуйте ещё раз")
                }
                downloads = listOf(DownloadItem(appId, name, version, out.length(), System.currentTimeMillis(), fname)) + downloads
                saveDownloads()
                ok = true
                Notifier.downloadDone(ctx, name)
                if (AppPrefs.autoInstall) installApk(ctx, out)
                message = "Скачано: $name — файл в «Загрузки» на главной"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Ошибка скачивания: ${e.message}"
            } finally {
                if (!ok) out.delete()
                active = active - apk
                dlJobs.remove(apk)
            }
        }
        dlJobs[apk] = job
    }

    fun download(a: AppItem) = download(a.id, a.name, a.version, a.apk, a.parts, a.size)

    /**
     * Любая ссылка на APK из каталога (кнопка «Скачать» у приложения, у администратора на проверке)
     * обрабатывается внутри приложения: файл качается в «Загрузки», браузер не открывается.
     * Возвращает true, если ссылка наша и обработана.
     */
    fun downloadByUrl(url: String): Boolean {
        val prefix = Sb.publicPrefix
        if (!url.startsWith(prefix)) return false
        val path = Uri.decode(url.removePrefix(prefix).substringBefore('?'))
        if (!path.endsWith(".apk")) return false
        val a = apps.find { it.apk == path }
        if (a != null) {
            download(a)
            return true
        }
        val owner = apps.firstOrNull { it.pending?.apk == path }
        val p = owner?.pending
        if (owner != null && p != null) {
            download(owner.id, p.name, p.version, p.apk, p.parts, p.size)
            return true
        }
        message = "Файл не найден в каталоге"
        return true
    }

    fun cancelDownload(apk: String) {
        dlJobs[apk]?.cancel()
    }

    fun deleteDownload(d: DownloadItem) {
        File(dlDir, d.file).delete()
        downloads = downloads - d
        saveDownloads()
    }

    fun clearDownloads() {
        downloads.forEach { File(dlDir, it.file).delete() }
        downloads = emptyList()
        saveDownloads()
    }

    var users by mutableStateOf(listOf<User>()); private set
    var apps by mutableStateOf(listOf<AppItem>()); private set
    var reviews by mutableStateOf(listOf<Review>()); private set
    var badges by mutableStateOf(listOf<BadgeDef>()); private set
    var me by mutableStateOf<User?>(null); private set
    var loading by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var progress by mutableStateOf(0f); private set
    var stage by mutableStateOf(""); private set
    var message by mutableStateOf<String?>(null)

    init {
        Sb.init(app)
        loadDownloads()
        refresh()
    }

    private suspend fun loadAll() {
        val c = Sb.catalog()
        users = c.users
        apps = c.apps
        reviews = c.reviews
        badges = c.badges
        syncMe()
        RatingCache.update(reviews)
        // Новый релиз → уведомление (первый запуск только запоминает текущие версии).
        ReleaseWatch.process(getApplication(), apps)
        ReviewWatch.process(getApplication(), apps, reviews)
    }

    private fun syncMe() {
        val name = prefs.getString("user", null)
        if (name == null || !Sb.signedIn) { me = null; return }
        val u = users.find { it.username == name }
        if (u != null && !u.banned) {
            me = u
        } else {
            if (u?.banned == true) message = "Аккаунт заблокирован"
            me = null
            Sb.signOut()
        }
    }

    fun refresh() {
        viewModelScope.launch {
            loading = true
            try {
                loadAll()
            } catch (e: Exception) {
                message = "Нет связи с сервером: ${e.message}"
            } finally {
                loading = false
            }
        }
    }

    private fun act(stageText: String, onOk: () -> Unit = {}, block: suspend () -> Unit) {
        if (!Sb.ready) {
            message = "Сервер не настроен: в сборке нет SUPABASE_URL и SUPABASE_KEY"
            return
        }
        viewModelScope.launch {
            busy = true
            stage = stageText
            progress = 0f
            try {
                block()
                loadAll()
                onOk()
            } catch (e: Exception) {
                message = e.message ?: "Ошибка"
            } finally {
                busy = false
            }
        }
    }

    // ---------- accounts ----------

    fun register(username: String, name: String, desc: String, pw: String, avatar: ByteArray?, onOk: () -> Unit) =
        act("Создаю аккаунт…", onOk) {
            val un = username.trim().lowercase()
            require(Regex("^[a-z0-9_]{3,20}$").matches(un)) { "Имя пользователя: 3–20 символов, a–z, 0–9 и _" }
            require(pw.length >= 8) { "Пароль — минимум 8 символов" }
            require(name.isNotBlank()) { "Введите имя" }
            val uid = Sb.signUp(un, pw, name.trim())
            var path = ""
            if (avatar != null) {
                path = "avatars/$uid/avatar.png"
                Sb.upload(path, avatar)
            }
            if (path.isNotEmpty() || desc.isNotBlank()) {
                Sb.patch("profiles", Sb.eq("id", uid), JSONObject().put("descr", desc.trim()).put("avatar", path))
            }
        }

    fun login(username: String, pw: String, onOk: () -> Unit) = act("Вхожу…", onOk) {
        Sb.signIn(username.trim().lowercase(), pw)
    }

    fun logout() {
        Sb.signOut()
        me = null
    }

    fun updateProfile(name: String, desc: String, avatar: ByteArray?, onOk: () -> Unit) =
        act("Сохраняю профиль…", onOk) {
            val m = me ?: error("Нужен вход")
            require(name.isNotBlank()) { "Введите имя" }
            var path = m.avatar
            if (avatar != null) {
                path = "avatars/${m.id}/avatar.png"
                Sb.upload(path, avatar)
            }
            Sb.patch(
                "profiles", Sb.eq("id", m.id),
                JSONObject().put("name", name.trim()).put("descr", desc.trim()).put("avatar", path),
            )
        }

    // ---------- apps ----------

    private suspend fun cleanup(vararg paths: String) = Sb.remove(*paths)

    private suspend fun cleanupApk(path: String, parts: Int) {
        if (path.isBlank()) return
        cleanup(*apkParts(path, parts).toTypedArray())
    }

    /** Грузит APK частями по 25 МБ (на файл в хранилище есть лимит). Возвращает число частей. */
    private suspend fun uploadApk(path: String, apk: File): Int {
        val total = apk.length()
        require(total <= MAX_UPLOAD) { "APK больше 300 МБ" }
        val parts = apkPartCount(total)
        val names = apkParts(path, parts)
        val done = mutableListOf<String>()
        try {
            names.forEachIndexed { i, p ->
                if (parts > 1) stage = "Загружаю APK… часть ${i + 1} из $parts"
                val off = i * APK_PART
                val len = minOf(APK_PART, total - off)
                Sb.uploadFile(p, apk, off, len) { progress = (i + it) / parts }
                done += p
            }
        } catch (e: Exception) {
            cleanup(*done.toTypedArray())
            throw e
        }
        return parts
    }

    /** Грузит скриншоты и возвращает их пути. При ошибке убирает уже загруженные. */
    private suspend fun uploadShots(dir: String, key: String, shots: List<ByteArray>): List<String> {
        val done = mutableListOf<String>()
        try {
            shots.take(MAX_SHOTS).forEachIndexed { i, b ->
                stage = "Загружаю скриншоты… ${i + 1} из ${minOf(shots.size, MAX_SHOTS)}"
                val p = "$dir/$key-shot${i + 1}.jpg"
                Sb.upload(p, b)
                done += p
            }
        } catch (e: Exception) {
            cleanup(*done.toTypedArray())
            throw e
        }
        return done
    }

    fun submitNew(
        name: String, version: String, shortDesc: String, desc: String,
        icon: ByteArray, shots: List<ByteArray>, apk: File, onOk: () -> Unit,
    ) = act("Загружаю иконку…", onOk) {
        val m = me ?: error("Нужен вход")
        require(name.isNotBlank() && version.isNotBlank()) { "Заполните название и версию" }
        val id = slug(name) + "-" + System.currentTimeMillis().toString(36)
        val iconPath = "icons/${m.id}/$id.png"
        val apkPath = "apks/${m.id}/$id-${slug(version)}.apk"
        val size = apk.length()
        Sb.upload(iconPath, icon)
        val shotPaths = uploadShots("shots/${m.id}", id, shots)
        stage = "Загружаю APK…"
        val parts = try {
            uploadApk(apkPath, apk)
        } catch (e: Exception) {
            cleanup(iconPath, *shotPaths.toTypedArray())
            throw e
        }
        try {
            Sb.insert(
                "apps",
                JSONObject()
                    .put("id", id).put("owner", m.id).put("name", name.trim()).put("version", version.trim())
                    .put("short_desc", shortDesc.trim()).put("descr", desc.trim())
                    .put("icon", iconPath).put("apk", apkPath).put("size", size).put("parts", parts)
                    .put("shots", JSONArray(shotPaths)),
            )
        } catch (e: Exception) {
            cleanupApk(apkPath, parts)
            cleanup(iconPath, *shotPaths.toTypedArray())
            throw e
        }
        apk.delete()
    }

    fun submitUpdate(
        appId: String, name: String, version: String, whatsNew: String,
        icon: ByteArray?, shots: List<ByteArray>, apk: File, onOk: () -> Unit,
    ) = act("Загружаю обновление…", onOk) {
        val m = me ?: error("Нужен вход")
        val a = apps.find { it.id == appId && it.owner == m.username } ?: error("Приложение не найдено")
        require(name.isNotBlank() && version.isNotBlank()) { "Заполните название и версию" }
        val ts = System.currentTimeMillis()
        var iconPath = ""
        if (icon != null) {
            iconPath = "icons/${m.id}/$appId-icon-$ts.png"
            Sb.upload(iconPath, icon)
        }
        val apkPath = "apks/${m.id}/$appId-${slug(version)}-$ts.apk"
        val size = apk.length()
        val shotPaths = uploadShots("shots/${m.id}", "$appId-$ts", shots)
        stage = "Загружаю APK…"
        val parts = try {
            uploadApk(apkPath, apk)
        } catch (e: Exception) {
            cleanup(iconPath, *shotPaths.toTypedArray())
            throw e
        }
        val p = PendingUpdate(name.trim(), version.trim(), whatsNew.trim(), iconPath, apkPath, size, ts, parts, shotPaths)
        Sb.patch("apps", Sb.eq("id", appId), JSONObject().put("pending", p.toJson()))
        a.pending?.let { cleanupApk(it.apk, it.parts); cleanup(it.icon, *it.shots.toTypedArray()) }
        apk.delete()
    }

    fun approve(id: String) = act("Одобряю…") {
        val m = me ?: error("Нужен вход")
        check(m.isModerator) { "Нет прав" }
        val a = apps.find { it.id == id }
        val p = a?.pending
        Sb.rpc("approve_app", JSONObject().put("p_id", id))
        // Обновление заменило файлы — старые больше не нужны.
        if (a != null && p != null) {
            cleanupApk(a.apk, a.parts)
            if (p.icon.isNotBlank()) cleanup(a.icon)
            if (p.shots.isNotEmpty()) cleanup(*a.shots.toTypedArray())
        }
    }

    fun reject(id: String) = act("Отклоняю…") {
        val m = me ?: error("Нужен вход")
        check(m.isModerator) { "Нет прав" }
        val p = apps.find { it.id == id }?.pending
        Sb.rpc("reject_app", JSONObject().put("p_id", id))
        if (p != null) {
            cleanupApk(p.apk, p.parts)
            cleanup(p.icon, *p.shots.toTypedArray())
        }
    }

    fun setFworld(id: String, on: Boolean) = act("Сохраняю…") {
        val m = me ?: error("Нужен вход")
        check(m.isOwner) { "Только владелец может выдавать бейдж #fworld" }
        Sb.rpc("set_fworld", JSONObject().put("p_id", id).put("p_on", on))
    }

    fun deleteApp(id: String, onOk: () -> Unit = {}) = act("Удаляю…", onOk) {
        val a = apps.find { it.id == id } ?: error("Приложение не найдено")
        val m = me ?: error("Нужен вход")
        check(m.isAdmin || m.username == a.owner) { "Нет прав" }
        Sb.delete("apps", Sb.eq("id", id)) // отзывы и счётчик скачиваний удаляются каскадом
        cleanupApk(a.apk, a.parts)
        a.pending?.let { cleanupApk(it.apk, it.parts); cleanup(it.icon, *it.shots.toTypedArray()) }
        cleanup(a.icon, *a.shots.toTypedArray())
    }

    // ---------- reviews ----------

    fun submitReview(appId: String, stars: Int, text: String, onOk: () -> Unit) = act("Отправляю отзыв…", onOk) {
        val m = me ?: error("Нужен вход")
        require(stars in 1..5) { "Поставьте оценку от 1 до 5" }
        Sb.insert(
            "reviews",
            JSONObject().put("app_id", appId).put("user_id", m.id).put("stars", stars).put("body", text.trim().take(1000)),
            upsertOn = "app_id,user_id",
        )
    }

    fun reply(reviewId: String, text: String, onOk: () -> Unit) = act("Отправляю ответ…", onOk) {
        val m = me ?: error("Нужен вход")
        val r = reviews.find { it.id == reviewId } ?: error("Отзыв не найден")
        val a = apps.find { it.id == r.appId } ?: error("Приложение не найдено")
        check(a.owner == m.username || m.isAdmin) { "Отвечать может только разработчик" }
        Sb.rpc("reply_review", JSONObject().put("p_id", reviewId).put("p_text", text.trim()))
    }

    // ---------- admin ----------

    fun adminEditUser(un: String, ownerOnly: Boolean = false, f: (User) -> User) = act("Сохраняю…") {
        val m = me ?: error("Нужен вход")
        check(m.isAdmin) { "Нет прав" }
        check(!ownerOnly || m.isOwner) { "Только владелец" }
        val cur = users.find { it.username == un } ?: error("Пользователь не найден")
        check(!cur.isOwner || m.isOwner) { "Нельзя менять владельца" }
        Sb.patch("profiles", Sb.eq("username", un), f(cur).toRow())
    }

    fun createBadge(
        name: String, desc: String, kind: String, value: String, image: ByteArray?, onOk: () -> Unit,
    ) = act("Создаю бейдж…", onOk) {
        val m = me ?: error("Нужен вход")
        check(m.isOwner) { "Только владелец" }
        require(name.isNotBlank()) { "Введите название бейджа" }
        val id = "b" + System.currentTimeMillis().toString(36)
        var v = value.trim()
        if (kind == "image") {
            require(image != null) { "Выберите фото" }
            v = "icons/${m.id}/badge-$id.png"
            Sb.upload(v, image)
        } else {
            require(v.isNotBlank()) { "Выберите иконку или цвет" }
        }
        Sb.insert("badges", BadgeDef(id, name.trim(), desc.trim(), kind, v).toRow())
    }

    fun deleteBadge(id: String) = act("Удаляю бейдж…") {
        val m = me ?: error("Нужен вход")
        check(m.isOwner) { "Только владелец" }
        val img = badges.find { it.id == id }?.takeIf { it.kind == "image" }?.value ?: ""
        Sb.delete("badges", Sb.eq("id", id))
        cleanup(img)
    }
}
