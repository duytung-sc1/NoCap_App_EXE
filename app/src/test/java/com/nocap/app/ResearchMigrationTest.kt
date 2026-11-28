package com.nocap.app

import com.nocap.app.data.research.ResearchSchema
import org.junit.Assert.*
import org.junit.Test
import java.sql.DriverManager

class ResearchMigrationTest {
    @Test fun versionOneUpgradePreservesDirtyAndConflictedOperations() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use { s ->
                // Genuine v1 fixture, including the separately owned legacy cursor.
                s.execute("CREATE TABLE records(kind TEXT NOT NULL, id TEXT NOT NULL, payload TEXT NOT NULL, version INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(kind,id))")
                s.execute("CREATE TABLE pending(kind TEXT NOT NULL, id TEXT NOT NULL, operation TEXT NOT NULL, conflicted INTEGER NOT NULL DEFAULT 0, attempted INTEGER NOT NULL DEFAULT 0, remote TEXT, PRIMARY KEY(kind,id))")
                s.execute("CREATE TABLE metadata(id INTEGER PRIMARY KEY CHECK(id=1), cursor INTEGER NOT NULL)")
                s.execute("INSERT INTO metadata VALUES(1,42)")
                s.execute("ATTACH DATABASE ':memory:' AS legacy")
                s.execute("CREATE TABLE legacy.sync_control(id INTEGER PRIMARY KEY, cursor INTEGER NOT NULL, fetch_cursor INTEGER NOT NULL)")
                s.execute("INSERT INTO legacy.sync_control VALUES(1,81,91)")
            }
            val payload="""{"id":"topic-id","name":"An ninh mạng","created_at":1,"updated_at":2}"""
            val operation="""{"opId":"once-only-op-id","kind":"knowledge_topics","id":"topic-id","baseVersion":4,"deleted":false,"payload":$payload}"""
            val remote="""{"version":7,"deleted":0,"payload":{"name":"Remote"}}"""
            db.prepareStatement("INSERT INTO records VALUES(?,?,?,?,?)").use { s ->
                s.setString(1,"knowledge_topics"); s.setString(2,"topic-id"); s.setString(3,payload); s.setInt(4,4); s.setInt(5,0); s.executeUpdate()
            }
            db.prepareStatement("INSERT INTO pending VALUES(?,?,?,?,?,?)").use { s ->
                s.setString(1,"knowledge_topics"); s.setString(2,"topic-id"); s.setString(3,operation); s.setInt(4,1); s.setInt(5,1); s.setString(6,remote); s.executeUpdate()
            }
            db.autoCommit=false
            ResearchSchema.upgradeStatements(1,2).forEach { sql -> db.createStatement().use { it.execute(sql) } }
            db.commit()
            db.createStatement().use { s ->
                s.executeQuery("SELECT kind,id,payload,version,deleted FROM records").use { r ->
                    assertTrue(r.next()); assertEquals("knowledge_topics",r.getString(1)); assertEquals("topic-id",r.getString(2)); assertEquals(payload,r.getString(3)); assertEquals(4,r.getInt(4)); assertEquals(0,r.getInt(5)); assertFalse(r.next())
                }
                s.executeQuery("SELECT operation,conflicted,attempted,remote FROM pending").use { r ->
                    assertTrue(r.next()); assertEquals(operation,r.getString(1)); assertEquals(1,r.getInt(2)); assertEquals(1,r.getInt(3)); assertEquals(remote,r.getString(4)); assertFalse(r.next())
                }
                s.executeQuery("SELECT cursor FROM metadata WHERE id=1").use { r -> assertTrue(r.next()); assertEquals(0,r.getInt(1)) }
                s.executeQuery("SELECT cursor,fetch_cursor FROM legacy.sync_control WHERE id=1").use { r -> assertTrue(r.next()); assertEquals(81,r.getInt(1)); assertEquals(91,r.getInt(2)) }
                s.execute("INSERT INTO highlight_heads(id,version,deleted) VALUES('remote-id',9,1)")
                s.executeQuery("SELECT version,deleted FROM highlight_heads WHERE id='remote-id'").use { r -> assertTrue(r.next()); assertEquals(9,r.getInt(1)); assertEquals(1,r.getInt(2)) }
            }
        }
    }
}
