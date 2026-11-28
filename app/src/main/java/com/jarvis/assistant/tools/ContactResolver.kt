package com.jarvis.assistant.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.core.content.ContextCompat
import com.jarvis.assistant.router.FuzzyMatcher

/** Looks up phone numbers by (fuzzy) contact name. Read-only; never modifies contacts. */
class ContactResolver(private val context: Context) {

    data class Entry(val name: String, val number: String, val type: Int, val primary: Boolean)

    data class Match(val name: String, val number: String, val label: String, val score: Double)

    private var cache: List<Entry> = emptyList()
    private var cacheTime = 0L

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Background thread. Returns the best match or null. */
    fun find(query: String): Match? {
        val entries = load()
        if (entries.isEmpty()) return null
        val byName = entries.groupBy { it.name }
        val best = FuzzyMatcher.best(query, byName.keys, threshold = 0.66) { it } ?: return null
        val numbers = byName.getValue(best.first)
        val pick = numbers.firstOrNull { it.primary }
            ?: numbers.firstOrNull { it.type == Phone.TYPE_MOBILE }
            ?: numbers.first()
        val label = when (pick.type) {
            Phone.TYPE_MOBILE -> "mobile"
            Phone.TYPE_HOME -> "home"
            Phone.TYPE_WORK -> "work"
            else -> "phone"
        }
        return Match(best.first, pick.number, label, best.second)
    }

    @Synchronized
    private fun load(): List<Entry> {
        if (!hasPermission()) return emptyList()
        val now = SystemClock.elapsedRealtime()
        if (cache.isNotEmpty() && now - cacheTime < 60_000) return cache
        val out = ArrayList<Entry>()
        val projection = arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.IS_SUPER_PRIMARY)
        context.contentResolver.query(Phone.CONTENT_URI, projection, null, null, null)?.use { c ->
            val iName = c.getColumnIndex(Phone.DISPLAY_NAME)
            val iNum = c.getColumnIndex(Phone.NUMBER)
            val iType = c.getColumnIndex(Phone.TYPE)
            val iPrim = c.getColumnIndex(Phone.IS_SUPER_PRIMARY)
            while (c.moveToNext()) {
                val name = c.getString(iName) ?: continue
                val number = c.getString(iNum) ?: continue
                out += Entry(name, number, c.getInt(iType), c.getInt(iPrim) != 0)
            }
        }
        cache = out
        cacheTime = now
        return out
    }
}
