package com.nocap.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.nocap.app.data.research.ResearchRepository
import com.nocap.app.data.auth.CloudAuthRepository
import com.nocap.app.data.sync.Profiles
import com.nocap.app.domain.model.AuthState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ResearchRepositoryInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var profile: String
    private lateinit var dbName: String
    @Before fun setUp() = runBlocking {
        // EbookApplication starts restoring authentication asynchronously. Wait
        // for its initial guest transition before selecting our isolated fake
        // profile, otherwise startup can correctly switch it back to LOCAL.
        val auth=withTimeout(15_000) { CloudAuthRepository.getInstance(context).authState.first { it != AuthState.Loading } }
        assumeTrue("Run this test using the isolated, signed-out QA package",auth == AuthState.Guest)
        profile="ACCOUNT:test-${UUID.randomUUID()}"
        Profiles.select(profile)
        dbName="research_${Profiles.key(profile)}.db"
    }

    @Test fun profileSwitchRejectsMutationForPreviousAccount() = runBlocking {
        val repo=ResearchRepository(context,profile)
        repo.createTopic("Local")
        Profiles.select(Profiles.LOCAL)
        assertTrue(runCatching { repo.createTopic("Wrong account") }.isFailure)
        Profiles.select(profile)
        assertEquals(listOf("Local"),repo.snapshot().topics.map { it.name })
    }
    @After fun cleanUp() { if (::dbName.isInitialized) { Profiles.select(Profiles.LOCAL); context.deleteDatabase(dbName) } }

    @Test fun createAddAndRemovePreserveOriginalNoteIdentity() = runBlocking {
        val repo=ResearchRepository(context,profile)
        repo.createTopic("An ninh mạng")
        val topic=repo.snapshot().topics.single()
        repo.addNote(topic.id,"note-1")
        repo.addNote(topic.id,"note-1")
        assertEquals(1,repo.snapshot().memberships.size)
        repo.removeNote(topic.id,"note-1")
        val after=repo.snapshot()
        assertEquals(1,after.topics.size)
        assertTrue(after.memberships.isEmpty())
        repo.renameTopic(topic.id,"Bảo mật")
        assertEquals("Bảo mật",repo.snapshot().topics.single().name)
    }

    @Test fun acceptingServerConflictRewindsOnlyResearchCursor() = runBlocking {
        val repo=ResearchRepository(context,profile)
        repo.createTopic("Local")
        val topic=repo.snapshot().topics.single()
        val server=JSONObject().put("id",topic.id).put("name","Server").put("created_at",1).put("updated_at",2)
        val current=JSONObject().put("payload",server).put("version",3).put("deleted",0)
        val raw=context.openOrCreateDatabase(dbName,Context.MODE_PRIVATE,null)
        raw.execSQL("UPDATE metadata SET cursor=30 WHERE id=1")
        raw.execSQL("UPDATE pending SET conflicted=1,remote=? WHERE id=?",arrayOf(current.toString(),topic.id))
        raw.close()
        repo.acceptServerConflicts()
        assertEquals("Server",repo.snapshot().topics.single().name)
        assertEquals(0,repo.snapshot().conflicts)
        val verify=SQLiteDatabase.openDatabase(context.getDatabasePath(dbName).path,null,SQLiteDatabase.OPEN_READONLY)
        verify.rawQuery("SELECT cursor FROM metadata WHERE id=1",null).use { assertTrue(it.moveToFirst()); assertEquals(0L,it.getLong(0)) }
        verify.close()
    }

    @Test fun researchUpgradePreservesPendingEditsAndReplaysOnlyResearchFeed() = runBlocking {
        val legacy=context.openOrCreateDatabase(dbName,Context.MODE_PRIVATE,null)
        legacy.execSQL("CREATE TABLE records(kind TEXT NOT NULL, id TEXT NOT NULL, payload TEXT NOT NULL, version INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(kind,id))")
        legacy.execSQL("CREATE TABLE pending(kind TEXT NOT NULL, id TEXT NOT NULL, operation TEXT NOT NULL, conflicted INTEGER NOT NULL DEFAULT 0, attempted INTEGER NOT NULL DEFAULT 0, remote TEXT, PRIMARY KEY(kind,id))")
        legacy.execSQL("CREATE TABLE metadata(id INTEGER PRIMARY KEY CHECK(id=1), cursor INTEGER NOT NULL)")
        legacy.execSQL("INSERT INTO metadata VALUES(1,42)")
        val id=UUID.randomUUID().toString()
        val payload=JSONObject().put("id",id).put("name","Chưa đồng bộ").put("created_at",1).put("updated_at",1)
        legacy.execSQL("INSERT INTO records VALUES('knowledge_topics',?,?,0,0)",arrayOf(id,payload.toString()))
        legacy.execSQL("INSERT INTO pending(kind,id,operation,attempted) VALUES('knowledge_topics',?,'{}',1)",arrayOf(id))
        legacy.version=1
        legacy.close()
        val repo=ResearchRepository(context,profile)
        val snapshot=repo.snapshot()
        assertEquals("Chưa đồng bộ",snapshot.topics.single().name)
        assertEquals(1,snapshot.pending)
        val read=SQLiteDatabase.openDatabase(context.getDatabasePath(dbName).path,null,SQLiteDatabase.OPEN_READONLY)
        read.rawQuery("SELECT cursor FROM metadata WHERE id=1",null).use { assertTrue(it.moveToFirst()); assertEquals(0L,it.getLong(0)) }
        read.rawQuery("SELECT attempted FROM pending WHERE id=?",arrayOf(id)).use { assertTrue(it.moveToFirst()); assertEquals(1,it.getInt(0)) }
        read.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name='highlight_heads'",null).use { assertTrue(it.moveToFirst()); assertEquals(1,it.getInt(0)) }
        read.close()
    }
}
