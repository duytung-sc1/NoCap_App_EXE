package com.nocap.app.data.folders

import android.content.Context
import com.nocap.app.BuildConfig
import com.nocap.app.core.datastore.DevicePreferencesDataStore
import com.nocap.app.data.auth.CloudAuthRepository
import com.nocap.app.data.sync.Profiles
import com.nocap.app.domain.model.AuthState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Independent server snapshot; never advances the Android sync cursor. */
class LibraryFolderRepository(private val context: Context) {
    data class Folder(val id: String, val name: String, val parentId: String?)
    data class Location(val bookId: String, val folderId: String?, val version: Long, val deleted: Boolean)
    data class Snapshot(val folders: Map<String, Folder>, val locations: Map<String, Location>, val tombstones: Map<String, Long>)
    private data class Session(val profile: String, val token: String, val device: String)
    private val client = OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS).build()

    private fun current(s: Session) { requireExpectedProfile(s.profile, Profiles.active.value) }
    private suspend fun session(profile: String): Session {
        requireExpectedProfile(profile, Profiles.active.value)
        check(profile.startsWith("ACCOUNT:")) { "Đăng nhập để xem thư mục đồng bộ" }
        val auth = CloudAuthRepository.getInstance(context)
        val state = auth.authState.first { it != AuthState.Loading }
        val user = when (state) { is AuthState.Authenticated -> state.user; is AuthState.RequiresEmailVerification -> state.user; else -> null }
        check(user != null && profile == "ACCOUNT:${user.uid}") { "Phiên đăng nhập đã thay đổi" }
        val token = auth.getIdToken(false) ?: error("Phiên đăng nhập đã hết hạn")
        val s = Session(profile, token, DevicePreferencesDataStore(context).getOrCreateInstallationId())
        current(s)
        val me = request(s, "/api/v1/me")
        check("ACCOUNT:${me.getString("id")}" == profile) { "Phiên đăng nhập không khớp" }
        current(s)
        return s
    }
    private suspend fun request(s: Session, path: String, body: JSONObject? = null): JSONObject {
        current(s)
        val builder = Request.Builder().url("${BuildConfig.BACKEND_BASE_URL}$path")
            .header("Authorization", "Bearer ${s.token}").header("X-NoCap-Device", s.device)
        if (body != null) builder.post(body.toString().toRequestBody("application/json".toMediaType()))
        return awaitFolderJson(client.newCall(builder.build())) { current(s) }
    }
    private suspend fun load(s: Session): Snapshot {
        val folders = mutableMapOf<String, Folder>()
        val locations = mutableMapOf<String, Location>()
        val tombstones = mutableMapOf<String, Long>()
        val versions = mutableMapOf<Pair<String, String>, Long>()
        var cursor = 0L
        do {
            coroutineContext.ensureActive()
            val page = request(s, "/api/v1/sync/changes?cursor=$cursor&limit=100&webLibrary=1")
            val changes = page.getJSONArray("changes")
            for (i in 0 until changes.length()) {
                val c = changes.getJSONObject(i)
                val kind = c.getString("kind")
                if (kind != "library_folders" && kind != "book_folder_locations") continue
                val id = c.getString("id")
                val version = c.getLong("version")
                val key = kind to id
                if ((versions[key] ?: -1L) >= version) continue
                versions[key] = version
                val deleted = c.getInt("deleted") == 1
                val p = c.getJSONObject("payload")
                if (kind == "library_folders") {
                    if (deleted) folders.remove(id)
                    else if (p.optString("id") == id) folders[id] = Folder(id, p.optString("name"), nullableString(p, "parent_id"))
                } else {
                    // Tombstones can have an empty payload. Keep identity and version for safe recreation.
                    val bookId = p.optString("book_id").takeIf { it.isNotBlank() }
                    if (!deleted) tombstones.remove(id)
                    if (bookId != null && locationId(bookId) == id) {
                        locations[bookId] = Location(bookId, nullableString(p, "folder_id"), version, deleted)
                    } else if (deleted) {
                        locations.entries.firstOrNull { locationId(it.key) == id }?.let { (book, old) ->
                            locations[book] = old.copy(folderId = null, version = version, deleted = true)
                        }
                        tombstones[id] = version
                    }
                }
            }
            val next = page.getLong("cursor")
            check(next >= cursor) { "Con trỏ đồng bộ không hợp lệ" }
            val more = page.getBoolean("hasMore")
            check(!more || next > cursor) { "Không thể tiếp tục đồng bộ thư mục" }
            cursor = next
        } while (more)
        return Snapshot(folders, locations, tombstones)
    }
    private suspend fun read(s: Session): Snapshot = load(s)
    suspend fun fetch(expectedProfile: String): Snapshot = withContext(Dispatchers.IO) { read(session(expectedProfile)) }

    suspend fun move(expectedProfile: String, bookId: String, folderId: String?): Snapshot = withContext(Dispatchers.IO) {
        require(bookId.isNotBlank() && bookId.length <= 512 && bookId.none { it.isISOControl() })
        val s = session(expectedProfile)
        val before = read(s)
        check(folderId == null || before.folders.containsKey(folderId)) { "Thư mục đích không còn tồn tại" }
        val id = locationId(bookId)
        val plan = planMove(before, bookId)
        val payload = JSONObject().put("id", id).put("book_id", bookId)
            .put("folder_id", folderId ?: JSONObject.NULL).put("updated_at", System.currentTimeMillis())
        val op = JSONObject().put("opId", UUID.randomUUID().toString()).put("kind", "book_folder_locations")
            .put("id", id).put("baseVersion", plan.version).put("deleted", false).put("payload", payload)
        if (plan.recreate) op.put("recreate", true)
        current(s)
        val receipt = request(s, "/api/v1/sync/push", JSONObject().put("operations", JSONArray().put(op)))
            .getJSONArray("receipts").getJSONObject(0)
        check(receipt.getString("status") == "APPLIED") { "Tài liệu chưa được chuyển; hãy tải lại và thử lại" }
        val after = read(s)
        check(folderId == null || after.folders.containsKey(folderId)) { "Thư mục đích vừa bị xóa; hãy tải lại" }
        check(after.locations[bookId]?.let { !it.deleted && it.folderId == folderId } == true) { "Chưa xác nhận được vị trí; hãy tải lại" }
        after
    }
    companion object {
        internal fun requireExpectedProfile(expected: String, active: String) {
            check(expected == active) { "Tài khoản đã thay đổi; vui lòng mở lại thư mục" }
        }
        data class MovePlan(val version: Long, val recreate: Boolean)
        fun planMove(snapshot: Snapshot, bookId: String): MovePlan {
            val old = snapshot.locations[bookId]
            val tombstone = snapshot.tombstones[locationId(bookId)]
            return MovePlan(old?.version ?: tombstone ?: 0L, old?.deleted == true || tombstone != null)
        }
        fun locationId(bookId: String): String {
            val key = bookId.toByteArray(Charsets.UTF_8).joinToString("") { "%02X".format(it) }
            return UUID.nameUUIDFromBytes("nocap-sync-v1:book_folder_locations:$key".toByteArray(Charsets.UTF_8)).toString()
        }
        private fun nullableString(p: JSONObject, key: String): String? = if (p.isNull(key)) null else p.optString(key).takeIf { it.isNotBlank() }
    }
}
