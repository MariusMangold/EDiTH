package de.messplan.app.edithplus

import android.content.Context
import de.messplan.app.edithplus.engine.ParentLocation
import de.messplan.app.edithplus.engine.ScriptCatalog
import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.WeakHashMap

/** Voluntary, device-local observations of elapsed wall time from one particular instruction. */
object TimingHistory {
    private val catalogIds = WeakHashMap<ScriptCatalog, String>()

    @Synchronized
    fun key(catalog: ScriptCatalog, file: String, line: Int, caller: ParentLocation?): String {
        val revision = catalogIds.getOrPut(catalog) {
            val digest = MessageDigest.getInstance("SHA-256")
            val sink = object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            }
            DataOutputStream(DigestOutputStream(sink, digest)).use { data ->
                catalog.scripts.toSortedMap().forEach { (name, lines) ->
                    data.writeUTF(name)
                    data.writeInt(lines.size)
                    for (instruction in lines) {
                        val bytes = instruction.toByteArray(Charsets.UTF_8)
                        data.writeInt(bytes.size)
                        data.write(bytes)
                    }
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
        return "times:$revision:${file.length}:$file:$line:${caller?.line ?: 0}:${caller?.file.orEmpty()}"
    }

    private fun prefs(context: Context) = context.getSharedPreferences("timing-history", Context.MODE_PRIVATE)

    fun observedSeconds(context: Context, key: String): List<Long> =
        prefs(context).getString(key, null).orEmpty().split(",").mapNotNull { it.toLongOrNull() }.sorted()

    fun pendingLabel(context: Context): String? = prefs(context).getString("pending.label", null)

    fun earliestFinishAt(context: Context): Long? =
        prefs(context).getLong("pending.earliest", 0).takeIf { it > 0 }

    @Synchronized
    fun track(context: Context, key: String, label: String, observedAt: Long, minimumSeconds: Long = 0) {
        require(observedAt > 0 && observedAt <= System.currentTimeMillis())
        require(minimumSeconds >= 0)
        val store = prefs(context)
        if (store.contains("pending.key")) return
        val earliest = if (minimumSeconds > (Long.MAX_VALUE - observedAt) / 1000) Long.MAX_VALUE
                       else observedAt + 1000 * minimumSeconds
        store.edit().putString("pending.key", key).putString("pending.label", label)
            .putLong("pending.start", observedAt).putLong("pending.earliest", earliest).apply()
    }

    @Synchronized
    fun finish(context: Context, finishedAt: Long = System.currentTimeMillis()): Boolean {
        val store = prefs(context)
        val key = store.getString("pending.key", null) ?: return false
        val start = store.getLong("pending.start", 0)
        if (start <= 0 || start >= finishedAt || finishedAt < store.getLong("pending.earliest", start)) return false
        val elapsed = (finishedAt - start) / 1000
        val recent = store.getString(key, null).orEmpty().split(",").mapNotNull { it.toLongOrNull() }
        store.edit().putString(key, (recent.takeLast(30) + elapsed).joinToString(","))
            .remove("pending.key").remove("pending.label").remove("pending.start").remove("pending.earliest").apply()
        return true
    }

    @Synchronized
    fun forgetPending(context: Context) {
        prefs(context).edit().remove("pending.key").remove("pending.label")
            .remove("pending.start").remove("pending.earliest").apply()
    }
}
