package com.fworld.fstore

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Ссылка, категория, подкатегория и теги приложений. Читаются отдельным запросом, а сохраняются
 * через функцию set_app_meta (владелец приложения или админ) — см. supabase/migrations/003_forum_meta.sql.
 */
object MetaRepo {
    var map by mutableStateOf(mapOf<String, AppMeta>()); private set

    /** false, пока в базе не выполнена миграция 003: тогда поля просто не показываются. */
    var available by mutableStateOf(true); private set

    fun of(id: String): AppMeta = map[id] ?: AppMeta()

    suspend fun refresh() {
        try {
            val rows = Sb.select("apps", "select=id,link,category,subcategory,tags")
            map = rows.objs().associate { o ->
                o.optString("id") to AppMeta(
                    link = o.optString("link"),
                    category = o.optString("category").ifBlank { "app" },
                    subcategory = o.optString("subcategory"),
                    tags = o.optJSONArray("tags").strings(),
                )
            }
            available = true
        } catch (e: Exception) {
            available = false
        }
    }

    /** Сохраняет поля страницы приложения и (если выбран) баннер. */
    suspend fun save(appId: String, meta: AppMeta, ownerUid: String?, banner: ByteArray?) {
        if (banner != null && ownerUid != null) Sb.upload(appBannerPath(ownerUid, appId), banner)
        if (!available && meta.isEmpty) return
        try {
            Sb.rpc(
                "set_app_meta",
                JSONObject()
                    .put("p_id", appId)
                    .put("p_link", meta.link)
                    .put("p_category", meta.category)
                    .put("p_sub", meta.subcategory)
                    .put("p_tags", JSONArray(meta.tags)),
            )
        } catch (e: Exception) {
            val m = e.message.orEmpty()
            if (m.contains("set_app_meta") || m.contains("schema cache")) {
                throw IOException("В базе нет полей ссылки и тегов: выполните supabase/migrations/003_forum_meta.sql")
            }
            throw e
        }
        refresh()
    }
}
