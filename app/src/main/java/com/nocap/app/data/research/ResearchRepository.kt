package com.nocap.app.data.research

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.nocap.app.BuildConfig
import com.nocap.app.core.database.AppDatabase
import com.nocap.app.core.datastore.DevicePreferencesDataStore
import com.nocap.app.data.auth.CloudAuthRepository
import com.nocap.app.data.sync.Profiles
import com.nocap.app.domain.model.AuthState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.TimeUnit

data class KnowledgeTopic(val id: String, val name: String)
data class TopicMembership(val id: String, val topicId: String, val annotationId: String, val addedAt: Long)
data class ResearchSnapshot(val topics: List<KnowledgeTopic>, val memberships: List<TopicMembership>, val pending: Int, val conflicts: Int)

/** An account-scoped, independent research feed. Never advances the legacy sync cursor.
 * The separate outbox stores the exact idempotent operation before sending it. */
class ResearchRepository(context: Context, private val profile: String) {
    private val context = context.applicationContext
    private val helper = Helper(this.context, profile)
    private val db get() = helper.writableDatabase
    private fun active() = check(Profiles.active.value == profile) { "Tài khoản đã thay đổi" }

    private class Helper(context: Context, profile: String) : SQLiteOpenHelper(context, "research_${Profiles.key(profile)}.db", null, ResearchSchema.VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            ResearchSchema.createStatements.forEach { db.execSQL(it) }
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            ResearchSchema.upgradeStatements(oldVersion,newVersion).forEach { db.execSQL(it) }
        }
    }

    private fun snapshotUnsafe(): ResearchSnapshot {
        val topics = mutableListOf<KnowledgeTopic>()
        val members = mutableListOf<TopicMembership>()
        db.rawQuery("SELECT kind,id,payload FROM records WHERE deleted=0 AND kind IN ('knowledge_topics','topic_annotations')", null).use { c ->
            while (c.moveToNext()) {
                val kind = c.getString(0); val id = c.getString(1); val p = JSONObject(c.getString(2))
                if (kind == "knowledge_topics") topics.add(KnowledgeTopic(id, p.optString("name")))
                else members.add(TopicMembership(id, p.optString("topic_id"), p.optString("annotation_id"), p.optLong("added_at")))
            }
        }
        val counts = db.rawQuery("SELECT COUNT(*),COALESCE(SUM(conflicted),0) FROM pending", null).use { c -> c.moveToFirst(); c.getInt(0) to c.getInt(1) }
        return ResearchSnapshot(topics.sortedBy { it.name.lowercase() }, members.sortedWith(compareByDescending<TopicMembership> { it.addedAt }.thenBy { it.id }), counts.first, counts.second)
    }

    suspend fun snapshot(): ResearchSnapshot = withContext(Dispatchers.IO) { mutex.withLock { active(); snapshotUnsafe() } }

    private fun mutate(kind: String, id: String, payload: JSONObject, deleted: Boolean = false) {
        val previous = db.rawQuery("SELECT version,deleted FROM records WHERE kind=? AND id=?", arrayOf(kind,id)).use { c -> if(c.moveToFirst()) c.getLong(0) to (c.getInt(1) != 0) else 0L to false }
        check(!previous.second || deleted) { "Dữ liệu đã bị xóa, hãy tạo lại mục mới" }
        val oldPending = db.rawQuery("SELECT operation,conflicted,attempted FROM pending WHERE kind=? AND id=?", arrayOf(kind,id)).use { c -> if(c.moveToFirst()) Triple(c.getString(0),c.getInt(1),c.getInt(2)) else null }
        check(oldPending?.second != 1) { "Mục này đang xung đột đồng bộ; chưa thể thay đổi" }
        check(oldPending?.third != 1) { "Hãy đồng bộ lại trước khi chỉnh sửa mục này" }
        // Each row can have one persisted operation. The lock ensures it is never edited during an upload.
        val opId = oldPending?.first?.let { JSONObject(it).getString("opId") } ?: UUID.randomUUID().toString()
        val operation = JSONObject().put("opId",opId).put("kind",kind).put("id",id).put("baseVersion",previous.first).put("deleted",deleted).put("payload",payload)
        db.execSQL("INSERT OR REPLACE INTO records(kind,id,payload,version,deleted) VALUES(?,?,?,?,?)", arrayOf<Any>(kind,id,payload.toString(),previous.first,if(deleted) 1 else 0))
        if (profile != Profiles.LOCAL) db.execSQL("INSERT OR REPLACE INTO pending(kind,id,operation,conflicted) VALUES(?,?,?,0)", arrayOf(kind,id,operation.toString()))
    }

    suspend fun createTopic(rawName: String) = withContext(Dispatchers.IO) { mutex.withLock {
        active(); val name = Normalizer.normalize(rawName.trim(), Normalizer.Form.NFC)
        require(name.isNotEmpty() && name.length <= 120 && name.none { it.code < 32 || it.code == 127 }) { "Tên chủ đề phải có từ 1 đến 120 ký tự" }
        require(snapshotUnsafe().topics.none { it.name.equals(name, ignoreCase = true) }) { "Chủ đề đã tồn tại" }
        val id=UUID.randomUUID().toString(); val now=System.currentTimeMillis()
        db.beginTransaction(); try { mutate("knowledge_topics",id,JSONObject().put("id",id).put("name",name).put("created_at",now).put("updated_at",now)); db.setTransactionSuccessful() } finally { db.endTransaction() }
    } }

    suspend fun renameTopic(topicId: String, rawName: String) = withContext(Dispatchers.IO) { mutex.withLock {
        active(); val name=Normalizer.normalize(rawName.trim(),Normalizer.Form.NFC)
        require(name.isNotEmpty() && name.length<=120 && name.none { it.code<32 || it.code==127 }) { "Tên chủ đề phải có từ 1 đến 120 ký tự" }
        require(snapshotUnsafe().topics.none { it.id!=topicId && it.name.equals(name,ignoreCase=true) }) { "Chủ đề đã tồn tại" }
        val payload=db.rawQuery("SELECT payload FROM records WHERE kind='knowledge_topics' AND id=? AND deleted=0",arrayOf(topicId)).use { c -> if(c.moveToFirst()) JSONObject(c.getString(0)) else null } ?: error("Chủ đề không còn tồn tại")
        payload.put("name",name).put("updated_at",maxOf(System.currentTimeMillis(),payload.optLong("created_at")))
        db.beginTransaction(); try { mutate("knowledge_topics",topicId,payload); db.setTransactionSuccessful() } finally { db.endTransaction() }
    } }

    suspend fun addNote(topicId: String, annotationId: String) = withContext(Dispatchers.IO) { mutex.withLock {
        active(); val current=snapshotUnsafe(); check(current.topics.any { it.id==topicId }) { "Chủ đề không còn tồn tại" }
        if(current.memberships.none { it.topicId==topicId && it.annotationId==annotationId }) {
            val id=UUID.randomUUID().toString(); val p=JSONObject().put("id",id).put("topic_id",topicId).put("annotation_id",annotationId).put("added_at",System.currentTimeMillis())
            db.beginTransaction(); try { mutate("topic_annotations",id,p); db.setTransactionSuccessful() } finally { db.endTransaction() }
        }
    } }

    suspend fun removeNote(topicId: String, annotationId: String) = withContext(Dispatchers.IO) { mutex.withLock {
        active(); val current=snapshotUnsafe(); check(current.topics.any { it.id==topicId }) { "Chủ đề không còn tồn tại" }
        db.beginTransaction(); try {
            current.memberships.filter { it.topicId==topicId && it.annotationId==annotationId }.forEach { m ->
                val payload=JSONObject().put("id",m.id).put("topic_id",topicId).put("annotation_id",annotationId).put("added_at",m.addedAt)
                mutate("topic_annotations",m.id,payload,true)
            }; db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    } }

    /** Only called after the user explicitly accepts discarding conflicting local edits. */
    suspend fun acceptServerConflicts() = withContext(Dispatchers.IO) { mutex.withLock {
        active()
        val conflicts=db.rawQuery("SELECT kind,id,remote FROM pending WHERE conflicted=1",null).use { c ->
            buildList { while(c.moveToNext()) add(Triple(c.getString(0),c.getString(1),if(c.isNull(2)) null else c.getString(2))) }
        }
        db.beginTransaction(); try {
            for((kind,id,remote) in conflicts) {
                if(remote==null || remote=="null") db.execSQL("DELETE FROM records WHERE kind=? AND id=?",arrayOf(kind,id))
                else { val current=JSONObject(remote); db.execSQL("INSERT OR REPLACE INTO records(kind,id,payload,version,deleted) VALUES(?,?,?,?,?)",arrayOf<Any>(kind,id,current.getJSONObject("payload").toString(),current.getLong("version"),current.getInt("deleted"))) }
                db.execSQL("DELETE FROM pending WHERE kind=? AND id=? AND conflicted=1",arrayOf(kind,id))
            }
            // Re-read the independent feed, including any newer server updates
            // that arrived while a local conflict protected this record.
            db.execSQL("UPDATE metadata SET cursor=0 WHERE id=1")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    } }

    /** On conflict, retain both the local edit and its outbox entry for explicit resolution. */
    suspend fun sync() = withContext(Dispatchers.IO) { mutex.withLock {
        active(); if (profile==Profiles.LOCAL) return@withLock
        val auth=CloudAuthRepository.getInstance(context)
        val state=auth.authState.first { it != AuthState.Loading }
        val user=when(state) { is AuthState.Authenticated -> state.user; is AuthState.RequiresEmailVerification -> state.user; else -> null }
        check(user!=null && profile=="ACCOUNT:${user.uid}") { "Vui lòng đăng nhập lại" }
        val token=auth.getIdToken(false) ?: error("Phiên đăng nhập hết hạn")
        val device=DevicePreferencesDataStore(context).getOrCreateInstallationId()
        suspend fun request(path: String, body: JSONObject? = null): JSONObject {
            active()
            val req=Request.Builder().url("${BuildConfig.BACKEND_BASE_URL}$path").header("Authorization","Bearer $token").header("X-NoCap-Device",device)
                .method(if(body==null) "GET" else "POST",body?.toString()?.toRequestBody("application/json".toMediaType())).build()
            return awaitResearchJson(client.newCall(req)) { active() }
        }
        check("ACCOUNT:${request("/api/v1/me").getString("id")}"==profile) { "Phiên đăng nhập không khớp" }
        suspend fun pullResearch() {
            var more: Boolean
            do {
                val cursor=db.rawQuery("SELECT cursor FROM metadata WHERE id=1",null).use { c -> c.moveToFirst(); c.getLong(0) }
                val page=request("/api/v1/sync/changes?cursor=$cursor&limit=100&webResearch=1")
                val next=page.getLong("cursor"); val pageHasMore=page.getBoolean("hasMore")
                check(next>=cursor && (!pageHasMore || next>cursor)) { "Không thể tiếp tục đồng bộ chủ đề" }
                db.beginTransaction(); try {
                    val changes=page.getJSONArray("changes")
                    for(i in 0 until changes.length()) {
                        val c=changes.getJSONObject(i); val kind=c.getString("kind"); val id=c.getString("id")
                        if(kind=="highlights") {
                            val old=db.rawQuery("SELECT version FROM highlight_heads WHERE id=?",arrayOf(id)).use { if(it.moveToFirst()) it.getLong(0) else -1L }
                            if(c.getLong("version")>old) db.execSQL("INSERT OR REPLACE INTO highlight_heads(id,version,deleted) VALUES(?,?,?)",arrayOf<Any>(id,c.getLong("version"),c.getInt("deleted")))
                            continue
                        }
                        // The legacy SyncEngine has its own independent feed.
                        if(kind !in researchKinds) continue
                        val pending=db.rawQuery("SELECT 1 FROM pending WHERE kind=? AND id=?",arrayOf(kind,id)).use { it.moveToFirst() }
                        val existing=db.rawQuery("SELECT version FROM records WHERE kind=? AND id=?",arrayOf(kind,id)).use { if(it.moveToFirst()) it.getLong(0) else -1L }
                        if(shouldApplyResearchChange(pending,existing,c.getLong("version"))) db.execSQL("INSERT OR REPLACE INTO records(kind,id,payload,version,deleted) VALUES(?,?,?,?,?)",arrayOf<Any>(kind,id,c.getJSONObject("payload").toString(),c.getLong("version"),c.getInt("deleted")))
                    }
                    db.execSQL("UPDATE metadata SET cursor=? WHERE id=1",arrayOf(next)); db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                more=pageHasMore
            } while(more)
        }
        pullResearch()
        val operations=db.rawQuery("SELECT operation,attempted FROM pending WHERE conflicted=0 ORDER BY rowid",null).use { c -> buildList { while(c.moveToNext()) add(JSONObject(c.getString(0)) to (c.getInt(1)!=0)) } }
        var deferredMissingNotes=false
        for((op,attempted) in operations) {
            // Do not push topic deletions: server-side atomic reference checks
            // are required to avoid racing with a new membership/exam plan.
            if(op.getString("kind")=="knowledge_topics" && op.getBoolean("deleted")) {
                val topicId=op.getString("id")
                val remote=db.rawQuery("SELECT payload,version,deleted FROM records WHERE kind='knowledge_topics' AND id=?",arrayOf(topicId)).use { c ->
                    if(c.moveToFirst()) JSONObject().put("payload",JSONObject(c.getString(0))).put("version",c.getLong(1)).put("deleted",0).toString() else null
                }
                db.execSQL("UPDATE pending SET conflicted=1,remote=? WHERE kind=? AND id=?",arrayOf<Any?>(remote,op.getString("kind"),topicId)); continue
            }
            if(op.getString("kind")=="topic_annotations" && !op.getBoolean("deleted")) {
                val topicId=op.getJSONObject("payload").getString("topic_id")
                val deleted=db.rawQuery("SELECT deleted FROM records WHERE kind='knowledge_topics' AND id=?",arrayOf(topicId)).use { c -> c.moveToFirst() && c.getInt(0)!=0 }
                if(shouldBlockOrphanMembership(attempted,deleted)) { db.execSQL("UPDATE pending SET conflicted=1,remote=NULL WHERE kind=? AND id=?",arrayOf(op.getString("kind"),op.getString("id"))); continue }
                if(!attempted) {
                    val noteId=op.getJSONObject("payload").getString("annotation_id")
                    val local=AppDatabase.getInstance(context,profile).highlightDao().getHighlightById(noteId)!=null
                    active()
                    val remotelyDeleted=db.rawQuery("SELECT deleted FROM highlight_heads WHERE id=?",arrayOf(researchHighlightRemoteId(noteId))).use { c -> c.moveToFirst() && c.getInt(0)!=0 }
                    if(shouldDeferMissingAnnotation(false,local,remotelyDeleted)) { deferredMissingNotes=true; continue }
                }
            }
            // Freeze before sending: a network failure must not allow a different
            // operation payload to reuse an already submitted idempotency key.
            db.execSQL("UPDATE pending SET attempted=1 WHERE kind=? AND id=?",arrayOf(op.getString("kind"),op.getString("id")))
            val receipts=request("/api/v1/sync/push",JSONObject().put("operations",JSONArray().put(op))).getJSONArray("receipts")
            check(receipts.length()==1 && receipts.getJSONObject(0).getString("opId")==op.getString("opId")) { "Máy chủ chưa xác nhận đồng bộ" }
            val receipt=receipts.getJSONObject(0); val kind=op.getString("kind"); val id=op.getString("id")
            db.beginTransaction(); try {
                if(receipt.getString("status")=="APPLIED") {
                    val current=receipt.getJSONObject("current")
                    // Replay receipts return the *current* server record, which
                    // may already include a later edit from another device.
                    db.execSQL("UPDATE records SET payload=?,version=?,deleted=? WHERE kind=? AND id=?",arrayOf<Any>(current.getJSONObject("payload").toString(),current.getLong("version"),current.getInt("deleted"),kind,id))
                    db.execSQL("DELETE FROM pending WHERE kind=? AND id=?",arrayOf(kind,id))
                } else {
                    check(receipt.getString("status")=="CONFLICT") { "Phản hồi đồng bộ không hợp lệ" }
                    db.execSQL("UPDATE pending SET conflicted=1,remote=? WHERE kind=? AND id=?",arrayOf<Any?>(receipt.optJSONObject("current")?.toString(),kind,id))
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        pullResearch()
        check(!deferredMissingNotes) { "Một ghi chú đang chờ thêm không còn khả dụng; đồng bộ ghi chú hoặc gỡ ghi chú đó khỏi chủ đề" }
    } }

    companion object {
        private val researchKinds=setOf("knowledge_topics","topic_annotations","annotation_links","exam_plans","review_attempts")
        private val mutex=Mutex()
        private val client=OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS).callTimeout(45,TimeUnit.SECONDS).build()
    }
}
