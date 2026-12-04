package net.oxog.phonebox.deskpanel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import org.json.JSONObject

/** The widget uses the paired connection and sends only configured shortcut IDs or catalog app IDs. */
internal object ShortcutWidgetLink {
    fun list(context: Context): List<WidgetShortcut> {
        val link = AgentLink(context.applicationContext)
        val computer = link.activePc() ?: error("No paired computer")
        val config = readObject(link.requestWidget(computer.id, "GET", "/api/config"))
            ?: error("Computer offline")
        val shortcuts = config.getJSONObject("config").getJSONArray("shortcuts")
        val apps = runCatching { readObject(link.requestWidget(computer.id, "GET", "/api/apps")) }.getOrNull()
        return buildList {
            for (index in 0 until shortcuts.length()) {
                val item = shortcuts.optJSONObject(index) ?: continue
                val id = item.optString("id").takeIf(::validId) ?: continue
                add(WidgetShortcut(id, item.optString("label").ifBlank { id }, item.optString("icon"),
                    computer.id, picture = item.optString("iconRev").takeUnless { it == "null" }.orEmpty()))
            }
            val installed = apps?.takeIf { it.optBoolean("canOpen") }?.optJSONArray("apps")
            if (installed != null) for (index in 0 until installed.length()) {
                val item = installed.optJSONObject(index) ?: continue
                val id = item.optString("id").takeIf(::validId) ?: continue
                val label = item.optString("name").takeIf { it.isNotBlank() } ?: continue
                add(WidgetShortcut(id, label, "▣", computer.id, "app"))
            }
        }.distinctBy { it.kind to it.id }
    }

    private fun readObject(reply: AgentLink.Reply?): JSONObject? =
        reply?.body?.bufferedReader()?.use { if (reply.code in 200..299) JSONObject(it.readText()) else null }

    fun icon(context: Context, shortcut: WidgetShortcut): Bitmap? {
        if (!validId(shortcut.id) || shortcut.computerId.isBlank()) return null
        val id = Uri.encode(shortcut.id)
        val path = when {
            shortcut.kind == "app" -> "/api/apps/icon?id=$id"
            shortcut.kind == "shortcut" && shortcut.picture.isNotBlank() -> "/api/shortcuts/icon?id=$id"
            else -> return null
        }
        val reply = AgentLink(context.applicationContext).requestWidget(shortcut.computerId, "GET", path) ?: return null
        val bytes = reply.body.use { input ->
            if (reply.code != 200 || reply.contentType?.startsWith("image/") != true) return null
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 512 * 1024) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth !in 1..4096 || options.outHeight !in 1..4096) return null
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 128) options.inSampleSize *= 2
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    fun run(context: Context, shortcut: WidgetShortcut): Boolean {
        if (!validId(shortcut.id) || shortcut.computerId.isBlank()) return false
        val link = AgentLink(context.applicationContext)
        val id = Uri.encode(shortcut.id)
        val path = when (shortcut.kind) {
            "app" -> "/api/apps/open?id=$id"
            "shortcut" -> "/api/run/$id"
            else -> return false
        }
        val reply = link.requestWidget(shortcut.computerId, "POST", path) ?: return false
        return reply.body.use { reply.code in 200..299 }
    }

    private fun validId(id: String): Boolean =
        id.isNotBlank() && id.length <= 256 && id != "." && id != ".." && id.none { it.isISOControl() || it in "/\\%" }
}
