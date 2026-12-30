package app.navimuse.net

import org.json.JSONArray
import org.json.JSONObject

/** A music library on the server. */
data class NavidromeLibrary(val id: Int, val name: String)

/** A new account to create: [name] is how it's shown (the username when blank). */
data class NewAccount(val userName: String, val password: String, val name: String = "", val isAdmin: Boolean = false)

/** Navidrome's own API's requests and answers, kept apart so they can be tested. */
object NavidromeApi {
    /** The new account, as Navidrome's Users page sends it. [libraryIds] are also given straight away where the server takes them. */
    fun newUser(a: NewAccount, libraryIds: List<Int> = emptyList()): JSONObject = JSONObject()
        .put("userName", a.userName.trim())
        .put("name", a.name.trim().ifBlank { a.userName.trim() })
        .put("password", a.password)
        .put("isAdmin", a.isAdmin)
        .apply { if (libraryIds.isNotEmpty() && !a.isAdmin) put("libraryIds", JSONArray(libraryIds)) }

    /** What's wrong with a new account before it's sent, or null when it's fine. */
    fun check(a: NewAccount): String? = when {
        a.userName.isBlank() -> "Give it a username."
        a.userName.trim().any { it.isWhitespace() } -> "A username can't have spaces."
        a.password.isEmpty() -> "Give it a password."
        else -> null
    }

    /** Letters and digits that can't be mixed up when read off a screen (no 0/O, 1/l/I). */
    private const val CLEAR = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    /** A password that's easy to read out: three groups of four, like "h7Kq-Mx3p-T9wd". */
    fun makePassword(random: java.util.Random = java.security.SecureRandom()): String =
        (1..3).joinToString("-") { (1..4).map { CLEAR[random.nextInt(CLEAR.length)] }.joinToString("") }

    fun libraryIds(ids: List<Int>): JSONObject = JSONObject().put("libraryIds", JSONArray(ids))

    fun id(json: String): String? =
        runCatching { JSONObject(json).optString("id") }.getOrNull()?.takeIf { it.isNotBlank() && it != "null" }

    fun libraries(json: String): List<NavidromeLibrary> {
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            if (!o.has("id")) return@mapNotNull null
            NavidromeLibrary(o.optInt("id"), o.optString("name").ifBlank { "Library ${o.optInt("id")}" })
        }
    }

    /** The usernames in Navidrome's list of accounts, A to Z. */
    fun userNames(json: String): List<String> {
        val a = JSONArray(json)
        return (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.optString("userName")?.takeIf { it.isNotBlank() && it != "null" }
        }.sortedBy { it.lowercase() }
    }

    /**
     * What a refused request says, in words: Navidrome answers like
     * {"errors": {"userName": "ra.validation.unique"}} or {"error": "…"}.
     */
    fun problem(json: String): String? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        o.optJSONObject("errors")?.let { errors ->
            val field = errors.keys().asSequence().firstOrNull() ?: return@let
            val what = errors.optString(field)
            return when {
                field == "userName" && what.contains("unique") -> "That username is taken."
                field == "userName" -> "That username won't do."
                field == "password" -> "That password won't do."
                else -> "Navidrome turned it down ($field)."
            }
        }
        return o.optString("error").takeIf { it.isNotBlank() && it != "null" }
    }
}
