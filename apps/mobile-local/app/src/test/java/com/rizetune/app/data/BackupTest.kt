package com.rizetune.app.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupTest {
    private val good = """{"app":"rizetune-local-android","version":1,
        "likes":[{"id":12,"at":1765000000000}],
        "playlists":[{"id":1,"name":"Noite","createdAt":1765000000000,"entries":[{"e":1765000000000000,"t":12}]}],
        "plays":[{"t":12,"at":1765000000000,"ms":180000}]}"""

    @Test fun aValidBackupPasses() {
        validateBackup(JSONObject(good))
        // pre-rename backups and missing sections are fine
        validateBackup(JSONObject("""{"app":"radio-morioh-local-android"}"""))
    }

    @Test fun anotherAppsFileIsRefused() {
        val e = assertThrows(IllegalArgumentException::class.java) { validateBackup(JSONObject("""{"app":"something-else","likes":[]}""")) }
        assertEquals("arquivo de backup inválido", e.message)
    }

    @Test fun brokenEntriesAreRefusedBeforeAnythingIsWritten() {
        val cases = listOf(
            """{"app":"rizetune-local","likes":[{"at":1}]}""",                                  // like without id
            """{"app":"rizetune-local","likes":[12]}""",                                        // not an object
            """{"app":"rizetune-local","playlists":[{"id":1,"name":"x"}]}""",                   // no entries
            """{"app":"rizetune-local","playlists":[{"id":1,"name":"x","entries":[{"e":1}]}]}""", // entry without track
            """{"app":"rizetune-local","plays":[{"t":"abc","at":1,"ms":1}]}""",                  // track id not a number
            """{"app":"rizetune-local","plays":[{"t":1,"at":1}]}""",                             // no played ms
        )
        for (c in cases) {
            val e = assertThrows(c, IllegalArgumentException::class.java) { validateBackup(JSONObject(c)) }
            assertEquals("arquivo de backup corrompido", e.message)
        }
    }
}
