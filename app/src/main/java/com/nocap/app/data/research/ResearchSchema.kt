package com.nocap.app.data.research

/** SQL shared by the Android helper and real-SQLite migration tests. */
internal object ResearchSchema {
    const val VERSION = 2
    private const val CREATE_HEADS = "CREATE TABLE IF NOT EXISTS highlight_heads(id TEXT PRIMARY KEY, version INTEGER NOT NULL, deleted INTEGER NOT NULL)"

    val createStatements = listOf(
        "CREATE TABLE records(kind TEXT NOT NULL, id TEXT NOT NULL, payload TEXT NOT NULL, version INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(kind,id))",
        "CREATE TABLE pending(kind TEXT NOT NULL, id TEXT NOT NULL, operation TEXT NOT NULL, conflicted INTEGER NOT NULL DEFAULT 0, attempted INTEGER NOT NULL DEFAULT 0, remote TEXT, PRIMARY KEY(kind,id))",
        "CREATE TABLE metadata(id INTEGER PRIMARY KEY CHECK(id=1), cursor INTEGER NOT NULL)",
        "INSERT INTO metadata VALUES(1,0)",
        CREATE_HEADS
    )

    fun upgradeStatements(oldVersion: Int, newVersion: Int): List<String> {
        require(oldVersion in 1..newVersion && newVersion <= VERSION)
        return if (oldVersion < 2 && newVersion >= 2) listOf(
            CREATE_HEADS,
            // Research owns this cursor; SyncEngine's cursor is in another DB.
            "UPDATE metadata SET cursor=0 WHERE id=1"
        ) else emptyList()
    }
}
