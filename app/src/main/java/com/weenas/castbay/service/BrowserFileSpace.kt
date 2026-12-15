package com.weenas.castbay.service

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Private, account-scoped storage. Owner IDs are server-derived pairwise hashes. */
internal class BrowserFileSpace(
    context: Context,
    private val availableBytes: (File) -> Long = { StatFs(it.absolutePath).availableBytes }
) : SQLiteOpenHelper(
    context.applicationContext, "browser_file_space.db", null, 1
) {
    private val root = File(context.applicationContext.filesDir, "browser-file-space")
    private val pending = mutableMapOf<String, Reservation>()

    data class Reservation(val id: String, val owner: String, val size: Long, val thumb: ByteArray, val file: File, val created: Long, var lastActivity: Long = created)
    data class Entry(val id: String, val name: String, val mime: String, val size: Long, val created: Long, val expiry: Long, val file: File, val thumbnail: File?) {
        fun json(): JSONObject = JSONObject().put("fileId", id).put("name", name).put("contentType", mime)
            .put("size", size).put("createdAt", created).put("expiresAt", expiry).put("hasThumbnail", thumbnail != null)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE files (id TEXT PRIMARY KEY, owner TEXT NOT NULL, name TEXT NOT NULL,
            mime TEXT NOT NULL, size INTEGER NOT NULL, created INTEGER NOT NULL, expiry INTEGER NOT NULL,
            thumbnail INTEGER NOT NULL, charged INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX files_owner ON files(owner)")
        db.execSQL("CREATE INDEX files_expiry ON files(expiry)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unsupported file space schema")

    init {
        root.mkdirs()
        // This instance is created once per receiver. Remove unfinished files from a previous process.
        val live = readableDatabase.rawQuery("SELECT owner,id,thumbnail FROM files", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) {
                    val owner = cursor.getString(0)
                    val id = cursor.getString(1)
                    if (owner.matches(OWNER) && isId(id)) {
                        val dir = File(root, owner)
                        add(File(dir, id).absolutePath)
                        if (cursor.getInt(2) != 0) add(File(dir, "$id.thumb").absolutePath)
                    }
                }
            }
        }
        // A process may stop between the rename and the database insert.
        root.walkBottomUp().filter { it.isFile && it.absolutePath !in live }.forEach { it.delete() }
    }

    @Synchronized
    fun reserve(owner: String, size: Long, thumbnail: ByteArray, now: Long = System.currentTimeMillis()): Reservation {
        require(owner.matches(OWNER) && size > 0 && size <= SPACE_LIMIT && thumbnail.size <= MAX_THUMB) { "invalid_metadata" }
        cleanup(now)
        val charge = size + thumbnail.size + METADATA_CHARGE
        val reservedOwner = pending.values.filter { it.owner == owner }.sumOf { it.size + it.thumb.size + METADATA_CHARGE }
        val reservedTotal = pending.values.sumOf { it.size + it.thumb.size + METADATA_CHARGE }
        val usedOwner = used(owner)
        val usedTotal = used(null)
        require(charge <= SPACE_LIMIT - usedOwner - reservedOwner) { "quota_exceeded" }
        require(charge <= TOTAL_LIMIT - usedTotal - reservedTotal) { "total_quota_exceeded" }
        val available = runCatching { availableBytes(root) }.getOrDefault(0L)
        require(available >= SAFETY_MARGIN + charge + reservedTotal) { "storage_low" }
        val id = UUID.randomUUID().toString()
        val dir = File(root, owner).apply { check(isDirectory || mkdirs()) { "storage_unavailable" } }
        val part = File(dir, "$id.part")
        check(part.createNewFile()) { "storage_unavailable" }
        return Reservation(id, owner, size, thumbnail.copyOf(), part, now).also { pending[id] = it }
    }

    @Synchronized
    fun commit(reservation: Reservation, name: String, mime: String): Entry {
        check(pending[reservation.id] === reservation) { "unknown_transfer" }
        check(reservation.file.length() == reservation.size) { "incomplete" }
        val finalFile = File(reservation.file.parentFile, reservation.id)
        val thumb = File(reservation.file.parentFile, "${reservation.id}.thumb")
        try {
            check(reservation.file.renameTo(finalFile)) { "write_failed" }
            if (reservation.thumb.isNotEmpty()) thumb.outputStream().use { it.write(reservation.thumb) }
            val expiry = reservation.created + DEFAULT_LIFETIME
            val values = ContentValues().apply {
                put("id", reservation.id); put("owner", reservation.owner); put("name", name)
                put("mime", mime); put("size", reservation.size); put("created", reservation.created)
                put("expiry", expiry); put("thumbnail", if (reservation.thumb.isEmpty()) 0 else 1)
                put("charged", reservation.size + reservation.thumb.size + METADATA_CHARGE)
            }
            writableDatabase.insertOrThrow("files", null, values)
            return Entry(reservation.id, name, mime, reservation.size, reservation.created, expiry, finalFile, thumb.takeIf { it.isFile })
        } catch (e: Exception) {
            finalFile.delete(); thumb.delete(); reservation.file.delete()
            throw e
        } finally { pending.remove(reservation.id) }
    }

    @Synchronized
    fun touch(reservation: Reservation) {
        check(pending[reservation.id] === reservation) { "unknown_transfer" }
        reservation.lastActivity = System.currentTimeMillis()
    }

    @Synchronized
    fun abort(reservation: Reservation) {
        if (pending.remove(reservation.id) != null) reservation.file.delete()
    }

    @Synchronized
    fun list(owner: String): List<Entry> {
        require(owner.matches(OWNER))
        cleanup(System.currentTimeMillis())
        return query(owner, null)
    }

    @Synchronized
    fun get(owner: String, id: String): Entry? {
        if (!owner.matches(OWNER) || !isId(id)) return null
        return query(owner, id).firstOrNull()?.takeIf { it.expiry > System.currentTimeMillis() && it.file.isFile }
    }

    @Synchronized
    fun delete(owner: String, id: String): Boolean {
        val entry = get(owner, id) ?: return false
        remove(owner, entry.id)
        return true
    }

    @Synchronized
    fun setExpiry(owner: String, id: String, expiry: Long): Boolean {
        val now = System.currentTimeMillis()
        if (expiry <= now || expiry > now + 365L * DAY || get(owner, id) == null) return false
        val values = ContentValues().apply { put("expiry", expiry) }
        return writableDatabase.update("files", values, "owner=? AND id=?", arrayOf(owner, id)) == 1
    }

    @Synchronized
    fun clear(owner: String? = null) {
        require(owner == null || owner.matches(OWNER))
        pending.values.filter { owner == null || it.owner == owner }.toList().forEach(::abort)
        val owners = if (owner != null) listOf(owner) else owners().map { it.first }
        for (key in owners) query(key, null).forEach { remove(key, it.id) }
    }

    @Synchronized
    fun owners(): List<Pair<String, Long>> = readableDatabase.rawQuery(
        "SELECT owner, SUM(charged) FROM files GROUP BY owner", null
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getLong(1)) } }

    @Synchronized
    fun quota(owner: String): JSONObject = JSONObject().put("used", used(owner)).put("limit", SPACE_LIMIT)
        .put("totalUsed", used(null)).put("totalLimit", TOTAL_LIMIT)

    @Synchronized
    fun cleanup(now: Long = System.currentTimeMillis()): Set<String> {
        pending.values.filter { now - it.lastActivity > 15 * 60_000L }.toList().forEach(::abort)
        val expired = readableDatabase.rawQuery("SELECT owner,id FROM files WHERE expiry<=?", arrayOf(now.toString())).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }
        expired.forEach { (owner, id) -> remove(owner, id) }
        return expired.mapTo(mutableSetOf()) { it.first }
    }

    private fun used(owner: String?): Long = readableDatabase.rawQuery(
        if (owner == null) "SELECT COALESCE(SUM(charged),0) FROM files" else "SELECT COALESCE(SUM(charged),0) FROM files WHERE owner=?",
        owner?.let { arrayOf(it) }
    ).use { c -> c.moveToFirst(); c.getLong(0) }

    private fun query(owner: String, id: String?): List<Entry> = readableDatabase.rawQuery(
        "SELECT id,name,mime,size,created,expiry,thumbnail FROM files WHERE owner=?" + (if (id != null) " AND id=?" else "") + " ORDER BY created DESC",
        if (id == null) arrayOf(owner) else arrayOf(owner, id)
    ).use { c -> buildList {
        while (c.moveToNext()) {
            val key = c.getString(0)
            if (!isId(key)) continue
            val dir = File(root, owner)
            add(Entry(key, c.getString(1), c.getString(2), c.getLong(3), c.getLong(4), c.getLong(5),
                File(dir, key), if (c.getInt(6) != 0) File(dir, "$key.thumb").takeIf { it.isFile } else null))
        }
    } }

    private fun remove(owner: String, id: String) {
        if (!owner.matches(OWNER) || !isId(id)) return
        writableDatabase.delete("files", "owner=? AND id=?", arrayOf(owner, id))
        File(File(root, owner), id).delete()
        File(File(root, owner), "$id.thumb").delete()
    }

    companion object {
        @Volatile private var instance: BrowserFileSpace? = null
        fun get(context: Context): BrowserFileSpace = instance ?: synchronized(this) {
            instance ?: BrowserFileSpace(context.applicationContext).also { instance = it }
        }
        const val DAY = 86_400_000L
        const val DEFAULT_LIFETIME = 7 * DAY
        const val SPACE_LIMIT = 200L * 1024 * 1024
        const val TOTAL_LIMIT = 2L * 1024 * 1024 * 1024
        const val SAFETY_MARGIN = 256L * 1024 * 1024
        const val MAX_THUMB = 8 * 1024
        const val METADATA_CHARGE = 4096L
        private val OWNER = Regex("[A-Za-z0-9_-]{40,64}")
        fun isId(id: String): Boolean = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
        fun checksum(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
