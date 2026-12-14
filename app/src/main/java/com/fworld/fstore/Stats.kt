package com.fworld.fstore

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * Счётчик скачиваний приложений (таблица downloads в Supabase).
 * Одно скачивание = один аккаунт: первичный ключ (app_id, user_id) не даёт накрутить счётчик.
 */
object DownloadStats {
    /** appId → сколько разных аккаунтов скачали. */
    var counts by mutableStateOf<Map<String, Int>>(emptyMap()); private set

    /** Приложения, которые уже засчитаны текущему пользователю. */
    var mine by mutableStateOf<Set<String>>(emptySet()); private set

    fun count(appId: String): Int = counts[appId] ?: 0

    fun counted(appId: String): Boolean = appId in mine

    suspend fun load(username: String?) {
        val rows = try {
            Sb.select("downloads", "select=app_id,user_id")
        } catch (e: Exception) {
            return
        }
        val uid = Sb.uid
        val map = mutableMapOf<String, Int>()
        val own = mutableSetOf<String>()
        rows.objs().forEach { o ->
            val id = o.optString("app_id")
            if (id.isBlank()) return@forEach
            map[id] = (map[id] ?: 0) + 1
            if (username != null && uid.isNotEmpty() && o.optString("user_id") == uid) own += id
        }
        counts = map
        mine = own
    }

    /** +1 скачивание, но не больше одного раза на аккаунт. */
    suspend fun tick(appId: String, username: String) {
        val uid = Sb.uid
        if (appId.isBlank() || username.isBlank() || uid.isEmpty() || appId in mine) return
        try {
            Sb.insert(
                "downloads",
                JSONObject().put("app_id", appId).put("user_id", uid),
                upsertOn = "app_id,user_id", ignoreDup = true,
            )
        } catch (e: Exception) {
            return
        }
        counts = counts + (appId to (count(appId) + 1))
        mine = mine + appId
    }
}

/** «1 234» → «1,2 тыс»: короткая подпись для значка. */
fun fmtCount(n: Int): String = when {
    n >= 1_000_000 -> String.format("%.1f млн", n / 1_000_000f)
    n >= 1_000 -> String.format("%.1f тыс", n / 1_000f)
    else -> n.toString()
}

/** Средние оценки приложений для значка на карточке (обновляется при загрузке каталога). */
object RatingCache {
    var avg by androidx.compose.runtime.mutableStateOf(mapOf<String, Float>())
        private set

    fun update(reviews: List<Review>) {
        avg = reviews.groupBy { it.appId }.mapValues { e -> e.value.sumOf { it.stars }.toFloat() / e.value.size }
    }
}
