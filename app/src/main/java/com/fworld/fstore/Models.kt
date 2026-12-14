package com.fworld.fstore

import org.json.JSONArray
import org.json.JSONObject

const val OWNER_ADMIN = "void_fworld"

fun JSONArray.objs(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

fun List<JSONObject>.toJsonArray(): JSONArray {
    val a = JSONArray()
    forEach { a.put(it) }
    return a
}

data class User(
    /** uid в Supabase Auth (папка файлов пользователя и ключ связей). */
    val id: String = "",
    val username: String,
    val name: String,
    val desc: String = "",
    val avatar: String = "",
    val salt: String = "",
    val hash: String = "",
    val role: String = "user",
    val banned: Boolean = false,
    val verified: Boolean = false,
    val glow: Boolean = false,
    val nameColor: String = "",
    val glowColor: String = "",
    val badges: List<String> = emptyList(),
    val friend: Boolean = false,
    val virus: Boolean = false,
    val updated: Long = 0L,
    /** Переливающийся ник и подсветка: два цвета, которые плавно перетекают друг в друга. */
    val shimmer: Boolean = false,
    val shimmerA: String = "",
    val shimmerB: String = "",
) {
    val isOwner: Boolean get() = role == "owner"
    val isAdmin: Boolean get() = isOwner || role == "admin"
    val isModerator: Boolean get() = isAdmin || role == "moderator"

    fun toJson(): JSONObject = JSONObject()
        .put("username", username)
        .put("name", name)
        .put("desc", desc)
        .put("avatar", avatar)
        .put("salt", salt)
        .put("hash", hash)
        .put("role", role)
        .put("banned", banned)
        .put("verified", verified)
        .put("glow", glow)
        .put("nameColor", nameColor)
        .put("glowColor", glowColor)
        .put("badges", JSONArray(badges))
        .put("friend", friend)
        .put("virus", virus)
        .put("updated", updated)
        .put("shimmer", shimmer)
        .put("shimmerA", shimmerA)
        .put("shimmerB", shimmerB)

    companion object {
        fun from(o: JSONObject): User {
            val b = o.optJSONArray("badges") ?: JSONArray()
            return User(
                username = o.optString("username"),
                name = o.optString("name"),
                desc = o.optString("desc"),
                avatar = o.optString("avatar"),
                salt = o.optString("salt"),
                hash = o.optString("hash"),
                role = o.optString("role", "user"),
                banned = o.optBoolean("banned"),
                verified = o.optBoolean("verified"),
                glow = o.optBoolean("glow"),
                nameColor = o.optString("nameColor"),
                glowColor = o.optString("glowColor"),
                badges = (0 until b.length()).map { b.getString(it) },
                friend = o.optBoolean("friend"),
                virus = o.optBoolean("virus"),
                updated = o.optLong("updated"),
                shimmer = o.optBoolean("shimmer"),
                shimmerA = o.optString("shimmerA"),
                shimmerB = o.optString("shimmerB"),
            )
        }
    }
}

data class PendingUpdate(
    val name: String,
    val version: String,
    val whatsNew: String,
    val icon: String,
    val apk: String,
    val size: Long,
    val time: Long,
    val parts: Int = 1,
    val shots: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("shots", JSONArray(shots))
        .put("name", name)
        .put("version", version)
        .put("whatsNew", whatsNew)
        .put("icon", icon)
        .put("apk", apk)
        .put("size", size)
        .put("time", time)
        .put("parts", parts)

    companion object {
        fun from(o: JSONObject) = PendingUpdate(
            o.optString("name"), o.optString("version"), o.optString("whatsNew"),
            o.optString("icon"), o.optString("apk"), o.optLong("size"), o.optLong("time"),
            o.optInt("parts", 1).coerceAtLeast(1),
            o.optJSONArray("shots").strings(),
        )
    }
}

/** Список строк из JSON-массива (null → пусто). */
fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }

data class AppItem(
    val id: String,
    val owner: String,
    val name: String,
    val version: String,
    val shortDesc: String,
    val desc: String,
    val whatsNew: String = "",
    val icon: String,
    val apk: String,
    val size: Long,
    val status: String = "pending",
    val fworld: Boolean = false,
    val created: Long,
    val updated: Long,
    val pending: PendingUpdate? = null,
    val parts: Int = 1,
    /** Скриншоты: пути к картинкам в репозитории. */
    val shots: List<String> = emptyList(),
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("id", id)
            .put("owner", owner)
            .put("name", name)
            .put("version", version)
            .put("shortDesc", shortDesc)
            .put("desc", desc)
            .put("whatsNew", whatsNew)
            .put("icon", icon)
            .put("apk", apk)
            .put("size", size)
            .put("status", status)
            .put("fworld", fworld)
            .put("created", created)
            .put("updated", updated)
            .put("parts", parts)
            .put("shots", JSONArray(shots))
        if (pending != null) o.put("pending", pending.toJson())
        return o
    }

    companion object {
        fun from(o: JSONObject) = AppItem(
            id = o.optString("id"),
            owner = o.optString("owner"),
            name = o.optString("name"),
            version = o.optString("version"),
            shortDesc = o.optString("shortDesc"),
            desc = o.optString("desc"),
            whatsNew = o.optString("whatsNew"),
            icon = o.optString("icon"),
            apk = o.optString("apk"),
            size = o.optLong("size"),
            status = o.optString("status", "pending"),
            fworld = o.optBoolean("fworld"),
            created = o.optLong("created"),
            updated = o.optLong("updated"),
            pending = o.optJSONObject("pending")?.let { PendingUpdate.from(it) },
            parts = o.optInt("parts", 1).coerceAtLeast(1),
            shots = o.optJSONArray("shots").strings(),
        )
    }
}

data class Review(
    val id: String,
    val appId: String,
    val user: String,
    val stars: Int,
    val text: String,
    val time: Long,
    val reply: String = "",
    val replyTime: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("appId", appId)
        .put("user", user)
        .put("stars", stars)
        .put("text", text)
        .put("time", time)
        .put("reply", reply)
        .put("replyTime", replyTime)

    companion object {
        fun from(o: JSONObject) = Review(
            o.optString("id"), o.optString("appId"), o.optString("user"), o.optInt("stars"),
            o.optString("text"), o.optLong("time"), o.optString("reply"), o.optLong("replyTime"),
        )
    }
}

/**
 * Бейдж. kind: icon — векторная иконка (value = ключ из BADGE_ICONS), color — цветная точка,
 * image — картинка. Старый kind "emoji" остаётся в данных, но рисуется векторной иконкой (эмодзи в интерфейсе нет).
 */
data class BadgeDef(
    val id: String,
    val name: String,
    val desc: String,
    val kind: String,
    val value: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("desc", desc)
        .put("kind", kind)
        .put("value", value)

    companion object {
        fun from(o: JSONObject) = BadgeDef(
            o.optString("id"), o.optString("name"), o.optString("desc"),
            o.optString("kind", "icon"), o.optString("value"),
        )
    }
}

val SYS_OWNER = BadgeDef("sys_owner", "#fworld", "Создатель fStore", "icon", "premium")
val SYS_ADMIN = BadgeDef("sys_admin", "Админ", "Администратор fStore", "icon", "shield")
val SYS_MODERATOR = BadgeDef("sys_moderator", "Модератор", "Проверяет приложения в fStore", "icon", "search")
val SYS_FRIEND = BadgeDef("sys_friend", "Друг #fworld", "Верифицированный друг #fworld", "icon", "heart")
val SYS_VIRUS = BadgeDef("sys_virus", "Вирусня...", "Этот пользователь замечен в распространении вредоносных приложений", "icon", "bug")
val SYS_FWORLD_APP = BadgeDef("sys_fworld_app", "#fworld", "Приложение с бейджем от #fworld", "icon", "spark")

/** Галочка «#fworld Верификация» — не бейдж: она рисуется рядом с ником владельца (см. NameLine). */
fun userBadges(u: User, all: List<BadgeDef>): List<BadgeDef> = buildList {
    if (u.isOwner) add(SYS_OWNER) else if (u.role == "admin") add(SYS_ADMIN) else if (u.role == "moderator") add(SYS_MODERATOR)
    if (u.friend) add(SYS_FRIEND)
    if (u.virus) add(SYS_VIRUS)
    u.badges.mapNotNull { id -> all.find { it.id == id } }.forEach { add(it) }
}
