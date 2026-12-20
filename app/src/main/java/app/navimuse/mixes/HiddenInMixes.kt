package app.navimuse.mixes

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Songs you hid from a Daily Mix ("Hide in this mix", like Spotify's): that mix never picks them
 * again. Kept by account and by mix, so a song hidden from one mix still plays in the others and
 * everywhere else. Settings → Daily Mixes brings them all back.
 */
object HiddenInMixes {
    /** account → mix → song ids. */
    private val hidden = HashMap<String, HashMap<String, LinkedHashSet<String>>>()
    private var file: File? = null

    fun init(context: Context) = initIn(context.applicationContext.filesDir)

    fun initIn(dir: File) = synchronized(this) {
        if (file != null) return@synchronized
        val f = File(dir, "daily-mix-hidden.json")
        file = f
        runCatching {
            if (!f.exists()) return@runCatching
            val o = JSONObject(f.readText())
            o.keys().forEach { account ->
                val mixes = o.getJSONObject(account)
                val byMix = HashMap<String, LinkedHashSet<String>>()
                mixes.keys().forEach { mix ->
                    val ids = mixes.getJSONArray(mix)
                    byMix[mix] = LinkedHashSet<String>().apply { for (i in 0 until ids.length()) add(ids.getString(i)) }
                }
                hidden[account] = byMix
            }
        }
    }

    fun hide(account: String, mix: String, songId: String) = synchronized(this) {
        if (hidden.getOrPut(account) { HashMap() }.getOrPut(mix) { LinkedHashSet() }.add(songId)) save()
    }

    /** Undo: [songId] can be in [mix] again. */
    fun unhide(account: String, mix: String, songId: String) = synchronized(this) {
        val songs = hidden[account]?.get(mix) ?: return@synchronized
        if (songs.remove(songId)) {
            if (songs.isEmpty()) hidden[account]?.remove(mix)
            save()
        }
    }

    fun isHidden(account: String, mix: String, songId: String): Boolean = synchronized(this) {
        hidden[account]?.get(mix)?.contains(songId) == true
    }

    /** The songs hidden from [account]'s [mix]. */
    fun hiddenIn(account: String, mix: String): Set<String> = synchronized(this) {
        hidden[account]?.get(mix)?.toSet().orEmpty()
    }

    /** How many songs [account] hid, in all its mixes. */
    fun count(account: String): Int = synchronized(this) { hidden[account]?.values?.sumOf { it.size } ?: 0 }

    /** Brings back every song [account] hid. */
    fun forget(account: String) = synchronized(this) {
        if (hidden.remove(account) != null) save()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            val o = JSONObject()
            hidden.forEach { (account, mixes) ->
                val m = JSONObject()
                mixes.forEach { (mix, ids) -> if (ids.isNotEmpty()) m.put(mix, JSONArray(ids.toList())) }
                o.put(account, m)
            }
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(f)
        }
    }
}
