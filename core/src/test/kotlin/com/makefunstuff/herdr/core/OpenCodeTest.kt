package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.api.AgentSessionRef
import com.makefunstuff.herdr.core.chat.ChatItem
import com.makefunstuff.herdr.core.chat.OpenCode
import com.makefunstuff.herdr.core.chat.OpenCodeTranscript
import com.makefunstuff.herdr.core.chat.ToolState
import com.makefunstuff.herdr.core.chat.Transcript
import com.makefunstuff.herdr.core.chat.TranscriptFollower
import com.makefunstuff.herdr.core.hc.HcForeground
import com.makefunstuff.herdr.core.hc.HcMapping
import com.makefunstuff.herdr.core.hc.HcTerminal
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** OpenCode's chat, from rows shaped as OpenCode 2.4 (`session_message`, `session_part`) and 1.x (`message`, `part`) write them. */
class OpenCodeTest {
    @Test
    fun readsOpenCode2Messages() {
        val t = Transcript.forAgent("opencode")!!
        assertIs<OpenCodeTranscript>(t)
        listOf(
            """{"table":"session_message","id":"msg_1","type":"user","data":{"time":{"created":1796162068882},"text":"Read a.txt, then say hi","files":[{"mime":"image/png","name":"shot.png","uri":"media:ab"}]}}""",
            """{"table":"session_message","id":"msg_2","type":"assistant","data":{"time":{"created":1796162068895},"agent":"build","model":{"id":"claude-haiku-4-5","providerID":"anthropic","variant":"default"},"content":[""" +
                """{"type":"reasoning","text":"The user wants the file.","time":{"created":1}},""" +
                """{"type":"text","text":"Reading it."},""" +
                """{"type":"tool","id":"toolu_1","name":"read","state":{"status":"running","input":{"path":"/w/a.txt"},"metadata":{}},"time":{"created":1}}],""" +
                """"tokens":{"input":900,"output":20,"reasoning":0,"cache":{"read":9000,"write":100}}}}""",
            // The same message again, as OpenCode rewrites it while the turn streams: the tool came back.
            """{"table":"session_message","id":"msg_2","type":"assistant","data":{"time":{"created":1796162068895},"agent":"build","model":{"id":"claude-haiku-4-5","providerID":"anthropic"},"content":[""" +
                """{"type":"reasoning","text":"The user wants the file.","time":{"created":1}},""" +
                """{"type":"text","text":"Reading it."},""" +
                """{"type":"tool","id":"toolu_1","name":"read","state":{"status":"completed","input":{"path":"/w/a.txt"},"content":[{"type":"text","text":"1: hello"}]},"time":{"created":1}},""" +
                """{"type":"tool","id":"toolu_2","name":"edit","state":{"status":"error","input":{"path":"/w/a.txt","oldString":"hello","newString":"bye"},"error":{"type":"tool","message":"File changed since it was read"}},"time":{"created":1}}],""" +
                """"finish":"tool-calls"}}""",
            // Newer releases keep an assistant message's content in part rows, the message an empty envelope.
            """{"table":"session_message","id":"msg_3","type":"assistant","data":{"agent":"build","model":{"id":"claude-haiku-4-5","providerID":"anthropic"},"content":[]}}""",
            """{"table":"session_part","message":"msg_3","ordinal":0,"data":{"type":"tool","id":"toolu_3","name":"shell","state":{"status":"completed","input":{"command":"echo hi","description":"Say hi"},"content":[{"type":"text","text":"hi"}]},"time":{"created":1}}}""",
            """{"table":"session_part","message":"msg_3","ordinal":1,"data":{"type":"text","text":"Done: **hi**."}}""",
            """{"table":"session_message","id":"msg_4","type":"shell","data":{"shellID":"sh_1","command":"ls","status":"exited","exit":0,"output":{"output":"a.txt\n","cursor":6,"size":6,"truncated":false},"time":{"created":1}}}""",
            """{"table":"session_message","id":"msg_5","type":"system","data":{"text":"The available tools have changed.","time":{"created":1}}}""",
            """{"table":"session_message","id":"msg_6","type":"compaction","data":{"status":"completed","reason":"auto","summary":"…","time":{"created":1}}}""",
            """{"table":"session_message","id":"msg_7","type":"user","data":{"text":"stop that","time":{"created":1}}}""",
            """{"table":"session_message","id":"msg_8","type":"assistant","data":{"model":{"id":"claude-haiku-4-5","providerID":"anthropic"},"content":[{"type":"tool","id":"toolu_4","name":"shell","state":{"status":"running","input":{"command":"sleep 100"},"metadata":{}},"time":{"created":1}}],"finish":"error","error":{"type":"aborted","message":"Aborted"}}}""",
            """{"table":"session_message","id":"msg_9","type":"idle","data":{"outcome":"interrupted","time":{"created":1}}}""",
            "@@at 1796162069254",
            "not json",
        ).forEach(t::feed)
        val items = t.items()
        val user = items[0] as ChatItem.User
        assertEquals("Read a.txt, then say hi", user.text)
        assertEquals(1, user.images)
        assertEquals("The user wants the file.", (items[1] as ChatItem.Reasoning).text)
        assertEquals("Reading it.", (items[2] as ChatItem.Agent).text)
        val read = items[3] as ChatItem.Tool
        assertEquals("read", read.name)
        assertEquals("/w/a.txt", read.summary)
        assertEquals(ToolState.Done, read.state)
        assertEquals("1: hello", read.output)
        val edit = items[4] as ChatItem.Tool
        assertEquals(ToolState.Failed, edit.state)
        assertEquals("File changed since it was read", edit.output)
        assertEquals(1, edit.diffs.size)
        val shell = items[5] as ChatItem.Tool
        assertEquals("Say hi", shell.summary)
        assertEquals("hi", shell.output)
        assertEquals("Done: **hi**.", (items[6] as ChatItem.Agent).text)
        val typed = items[7] as ChatItem.Tool
        assertEquals("ls", typed.summary)
        assertEquals(ToolState.Done, typed.state)
        assertEquals("Conversation compacted", (items[8] as ChatItem.Notice).text)
        assertEquals("stop that", (items[9] as ChatItem.User).text)
        assertEquals(ToolState.Done, (items[10] as ChatItem.Tool).state)
        assertEquals("Interrupted", (items[11] as ChatItem.Notice).text)
        assertEquals(12, items.size)
        assertEquals("claude-haiku-4-5", t.use?.model)
        assertEquals(10_000L, t.use?.used)
    }

    @Test
    fun readsOpenCode1Messages() {
        val t = OpenCodeTranscript()
        listOf(
            """{"table":"message","id":"msg_a","data":{"role":"user","time":{"created":1},"agent":"build","model":{"providerID":"llama.cpp","modelID":"qwen3.8-27b"}}}""",
            """{"table":"part","id":"prt_1","message":"msg_a","data":{"type":"text","text":"what is in notes.md?"}}""",
            """{"table":"part","id":"prt_2","message":"msg_a","data":{"type":"text","text":"Called the Read tool with notes.md","synthetic":true}}""",
            """{"table":"part","id":"prt_3","message":"msg_a","data":{"type":"file","mime":"image/png","filename":"a.png","url":"data:…"}}""",
            """{"table":"message","id":"msg_b","data":{"parentID":"msg_a","role":"assistant","mode":"build","modelID":"qwen3.8-27b","providerID":"llama.cpp","tokens":{"input":5000,"output":40,"reasoning":0,"cache":{"read":0,"write":0}},"time":{"created":2}}}""",
            """{"table":"part","id":"prt_4","message":"msg_b","data":{"type":"step-start"}}""",
            """{"table":"part","id":"prt_5","message":"msg_b","data":{"type":"reasoning","text":"Look at the file.","time":{"start":2}}}""",
            """{"table":"part","id":"prt_6","message":"msg_b","data":{"type":"tool","tool":"read","callID":"call_1","state":{"status":"running","input":{"filePath":"/w/notes.md"},"time":{"start":2}}}}""",
            """{"table":"part","id":"prt_6","message":"msg_b","data":{"type":"tool","tool":"read","callID":"call_1","state":{"status":"completed","input":{"filePath":"/w/notes.md"},"output":"<file>\n1: buy milk\n</file>","title":"notes.md","time":{"start":2,"end":3}}}}""",
            """{"table":"part","id":"prt_7","message":"msg_b","data":{"type":"tool","tool":"bash","callID":"call_2","state":{"status":"error","input":{"command":"false"},"error":"exit 1","time":{"start":3,"end":4}}}}""",
            """{"table":"part","id":"prt_8","message":"msg_b","data":{"type":"text","text":"It says: buy milk."}}""",
            """{"table":"part","id":"prt_9","message":"msg_b","data":{"reason":"stop","type":"step-finish","tokens":{"input":5000,"output":40}}}""",
            """{"table":"message","id":"msg_c","data":{"role":"assistant","modelID":"qwen3.8-27b","error":{"name":"MessageAbortedError","data":{"message":"Aborted"}}}}""",
        ).forEach(t::feed)
        val items = t.items()
        val user = items[0] as ChatItem.User
        assertEquals("what is in notes.md?", user.text)
        assertEquals(1, user.images)
        assertEquals("Look at the file.", (items[1] as ChatItem.Reasoning).text)
        val read = items[2] as ChatItem.Tool
        assertEquals("call_1", read.id)
        assertEquals("/w/notes.md", read.summary)
        assertEquals(ToolState.Done, read.state)
        assertTrue(read.output!!.contains("buy milk"))
        assertEquals(ToolState.Failed, (items[3] as ChatItem.Tool).state)
        assertEquals("It says: buy milk.", (items[4] as ChatItem.Agent).text)
        assertEquals("Interrupted", (items[5] as ChatItem.Notice).text)
        assertEquals(6, items.size)
        assertEquals("qwen3.8-27b", t.use?.model)
        assertEquals(5000L, t.use?.used)
    }

    @Test
    fun herdrCoreFindsTheSessionFromTheCommandLineOrTheFolder() {
        fun terminal(argv: List<String>, cwd: String = "/w/app") = HcTerminal(
            address = "t3", argv = argv, cwd = cwd,
            foreground = HcForeground(argv = argv, cwd = cwd, name = "opencode.exe", pid = 42),
        )
        assertEquals(AgentSessionRef("opencode", "id", "ses_1a2B", "herdr-core"), HcMapping.sessionOf(terminal(listOf("opencode", "-s", "ses_1a2B"))))
        assertEquals(AgentSessionRef("opencode", "id", "ses_9", "herdr-core"), HcMapping.sessionOf(terminal(listOf("opencode", "--session=ses_9"))))
        assertEquals(AgentSessionRef("opencode", OpenCode.CWD, "/w/app", "herdr-core"), HcMapping.sessionOf(terminal(listOf("opencode"))))
        assertNull(HcMapping.sessionOf(terminal(listOf("opencode"), cwd = "")))
        assertNull(HcMapping.sessionOf(terminal(listOf("opencode")).copy(address = "rohan/t3")))
        // Qwen Code names its session by its process, as Claude Code does.
        val qwen = HcTerminal(address = "t4", foreground = HcForeground(argv = listOf("qwen"), cwd = "/w", name = "qwen", pid = 77))
        assertEquals(AgentSessionRef("qwen", "pid", "77", "herdr-core"), HcMapping.sessionOf(qwen))
    }
}

/** [OpenCode.READ] on a database made here, shaped as OpenCode's (needs `sqlite3` or Python to make it; skipped without). */
class OpenCodeFollowTest {
    private val v2 = """
        CREATE TABLE session_v2 (id text PRIMARY KEY, project_id text NOT NULL, parent_id text, slug text NOT NULL, directory text NOT NULL, title text, version text NOT NULL, time_created integer NOT NULL, time_updated integer NOT NULL, time_archived integer);
        CREATE TABLE session_message (id text PRIMARY KEY, session_id text NOT NULL, type text NOT NULL, seq integer NOT NULL, time_created integer NOT NULL, time_updated integer NOT NULL, data text NOT NULL);
        CREATE TABLE session_part (message_id text NOT NULL, session_id text NOT NULL, ordinal integer NOT NULL, type text NOT NULL, call_id text, time_created integer NOT NULL, time_updated integer NOT NULL, data text NOT NULL, PRIMARY KEY(message_id, ordinal));
        CREATE TABLE session (id text PRIMARY KEY, project_id text NOT NULL, parent_id text, slug text NOT NULL, directory text NOT NULL, title text NOT NULL, version text NOT NULL, time_created integer NOT NULL, time_updated integer NOT NULL);
        CREATE TABLE message (id text PRIMARY KEY, session_id text NOT NULL, time_created integer NOT NULL, time_updated integer NOT NULL, data text NOT NULL);
        CREATE TABLE part (id text PRIMARY KEY, message_id text NOT NULL, session_id text NOT NULL, time_created integer NOT NULL, time_updated integer NOT NULL, data text NOT NULL);
        PRAGMA journal_mode = WAL;
    """.trimIndent()

    /** Runs [sql] on [db], or returns false when this machine has nothing to run it with. */
    private fun sql(db: File, sql: String): Boolean {
        val runner = when {
            has("sqlite3") -> listOf("sqlite3", db.absolutePath, sql)
            has("python3") -> listOf("python3", "-c", "import sqlite3, sys\nc = sqlite3.connect(sys.argv[1])\nc.executescript(sys.argv[2])\nc.commit()", db.absolutePath, sql)
            else -> return false
        }
        val p = ProcessBuilder(runner).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0, out)
        return true
    }

    private fun has(program: String) = ProcessBuilder("sh", "-c", "command -v $program").start().waitFor() == 0

    private class Follow(ref: AgentSessionRef, data: File) {
        val process: Process = ProcessBuilder("sh", "-c", TranscriptFollower.command(ref)).also {
            it.environment()["XDG_DATA_HOME"] = data.absolutePath
            it.environment().remove("OPENCODE_DB")
        }.start()
        private val reader = process.inputStream.bufferedReader()
        fun line(): String? = reader.readLine()
        fun close(): Boolean {
            process.outputStream.close()
            return process.waitFor(5, TimeUnit.SECONDS)
        }
    }

    private fun message(id: String, session: String, seq: Int, type: String, at: Long, data: String) =
        "INSERT INTO session_message VALUES ('$id', '$session', '$type', $seq, $at, $at, '$data');"

    @Test
    fun followsASessionsRowsAndStopsWithTheChannel() {
        val data = kotlin.io.path.createTempDirectory("data").toFile()
        val db = File(data, "opencode").apply { mkdirs() }.resolve("opencode.db")
        if (!sql(db, v2)) return
        sql(
            db,
            """
            INSERT INTO session_v2 VALUES ('ses_A1', 'p', NULL, 's', '/w/it''s', 't', '2.4.3', 1000, 1000, NULL);
            INSERT INTO session_v2 VALUES ('ses_Sub', 'p', 'ses_A1', 's', '/w/it''s', 't', '2.4.3', 1000, 5000, NULL);
            ${message("msg_1", "ses_A1", 1, "user", 1000, """{"text":"hello","time":{"created":1000}}""")}
            ${message("msg_2", "ses_A1", 2, "assistant", 1001, """{"model":{"id":"m"},"content":[]}""")}
            INSERT INTO session_part VALUES ('msg_2', 'ses_A1', 0, 'text', NULL, 1002, 1002, '{"type":"text","text":"hi there"}');
            ${message("msg_x", "ses_Sub", 1, "user", 5000, """{"text":"a subagent prompt"}""")}
            """.trimIndent(),
        )
        // Classic herdr's OpenCode integration reports the id; anything else naming it works too.
        val refs = listOf(
            AgentSessionRef("opencode", "id", "ses_A1", "herdr:opencode"),
            AgentSessionRef("opencode", "path", "/somewhere/ses_A1.json"),
            AgentSessionRef("opencode", OpenCode.CWD, "/w/it's/"),
        )
        for (ref in refs) {
            val f = Follow(ref, data)
            try {
                val header = f.line()!!
                assertTrue(header.startsWith("@@rows 0 ") && header.endsWith("opencode.db"), header)
                val t = OpenCodeTranscript()
                repeat(3) { t.feed(f.line()!!) }
                assertEquals(listOf("hello", "hi there"), t.items().map { (it as? ChatItem.User)?.text ?: (it as ChatItem.Agent).text })
                // A new message and a change to an old one come in the next round, nothing else again.
                sql(db, message("msg_3", "ses_A1", 3, "user", 9000, """{"text":"more"}""") + " UPDATE session_part SET data = '{\"type\":\"text\",\"text\":\"hi again\"}', time_updated = 9001;")
                val next = listOf(f.line()!!, f.line()!!)
                assertTrue(next.any { "\"more\"" in it } && next.any { "hi again" in it }, next.toString())
                sql(db, "DELETE FROM session_message WHERE id = 'msg_3'; UPDATE session_part SET data = '{\"type\":\"text\",\"text\":\"hi there\"}', time_updated = 1002;")
            } finally {
                assertTrue(f.close(), "the reader kept running after its channel closed")
            }
        }
        val gone = Follow(AgentSessionRef("opencode", "id", "ses_Nope"), data)
        assertEquals("@@missing", gone.line())
        gone.close()
        val elsewhere = Follow(AgentSessionRef("opencode", OpenCode.CWD, "/w/other"), data)
        assertEquals("@@missing", elsewhere.line())
        elsewhere.close()
    }

    @Test
    fun aNewerSessionInTheFolderEndsTheStream() {
        val data = kotlin.io.path.createTempDirectory("data").toFile()
        val db = File(data, "opencode").apply { mkdirs() }.resolve("opencode.db")
        if (!sql(db, v2)) return
        sql(db, "INSERT INTO session_v2 VALUES ('ses_A', 'p', NULL, 's', '/w', 't', '2.4.3', 1, 1, NULL); " + message("msg_1", "ses_A", 1, "user", 1, """{"text":"one"}"""))
        val f = Follow(AgentSessionRef("opencode", OpenCode.CWD, "/w"), data)
        try {
            f.line()
            assertTrue("\"one\"" in f.line()!!)
            sql(db, "INSERT INTO session_v2 VALUES ('ses_B', 'p', NULL, 's', '/w', 't', '2.4.3', 2, 2, NULL);")
            assertNull(f.line(), "the stream should end so the app follows the new session")
        } finally {
            f.close()
        }
    }

    @Test
    fun anOlderSessionUsedAgainDoesNotTakeTheChatBack() {
        val data = kotlin.io.path.createTempDirectory("data").toFile()
        val db = File(data, "opencode").apply { mkdirs() }.resolve("opencode.db")
        if (!sql(db, v2)) return
        sql(
            db,
            "INSERT INTO session_v2 VALUES ('ses_A', 'p', NULL, 's', '/w', 't', '2.4.3', 1, 1, NULL); " +
                "INSERT INTO session_v2 VALUES ('ses_B', 'p', NULL, 's', '/w', 't', '2.4.3', 2, 2, NULL); " +
                message("msg_1", "ses_B", 1, "user", 2, """{"text":"in B"}"""),
        )
        val f = Follow(AgentSessionRef("opencode", OpenCode.CWD, "/w"), data)
        try {
            f.line()
            assertTrue("in B" in f.line()!!)
            // The other OpenCode in this folder, started earlier, is used: the chat stays on B.
            sql(db, "UPDATE session_v2 SET time_updated = 50 WHERE id = 'ses_A';")
            Thread.sleep(3_000)
            assertTrue(f.process.isAlive, "the stream ended for a session started before the one it follows")
            sql(db, message("msg_2", "ses_B", 2, "user", 60, """{"text":"still B"}"""))
            assertTrue("still B" in f.line()!!)
        } finally {
            f.close()
        }
    }

    @Test
    fun matchesAWindowsFolderWrittenWithBackslashes() {
        val data = kotlin.io.path.createTempDirectory("data").toFile()
        val db = File(data, "opencode").apply { mkdirs() }.resolve("opencode.db")
        if (!sql(db, v2)) return
        sql(db, """INSERT INTO session_v2 VALUES ('ses_W', 'p', NULL, 's', 'C:\Users\Me\Proj', 't', '2.2.2', 1, 1, NULL); """ + message("msg_1", "ses_W", 1, "user", 1, """{"text":"on windows"}"""))
        for (cwd in listOf("c:/Users/Me/Proj/", """C:\Users\Me\Proj""")) {
            val f = Follow(AgentSessionRef("opencode", OpenCode.CWD, cwd), data)
            try {
                assertTrue(f.line()!!.startsWith("@@rows "), cwd)
                assertTrue("on windows" in f.line()!!, cwd)
            } finally {
                f.close()
            }
        }
    }

    @Test
    fun aRowThatIsNotJsonDoesNotStallTheChat() {
        val data = kotlin.io.path.createTempDirectory("data").toFile()
        val db = File(data, "opencode").apply { mkdirs() }.resolve("opencode.db")
        if (!sql(db, v2)) return
        sql(
            db,
            "INSERT INTO session_v2 VALUES ('ses_J', 'p', NULL, 's', '/w', 't', '2.4.3', 1, 1, NULL); " +
                message("msg_1", "ses_J", 1, "user", 1, "not json") +
                message("msg_2", "ses_J", 2, "user", 2, """{"text":"after it"}"""),
        )
        val f = Follow(AgentSessionRef("opencode", "id", "ses_J"), data)
        try {
            f.line()
            val t = OpenCodeTranscript()
            repeat(2) { t.feed(f.line()!!) }
            assertEquals(listOf("after it"), t.items().map { (it as ChatItem.User).text })
        } finally {
            f.close()
        }
    }

    @Test
    fun findsTheSessionInAProcesssFolder() {
        val data = kotlin.io.path.createTempDirectory("data").toFile()
        val db = File(data, "opencode").apply { mkdirs() }.resolve("opencode.db")
        if (!sql(db, v2)) return
        val work = kotlin.io.path.createTempDirectory("work").toFile().canonicalFile
        sql(db, "INSERT INTO session_v2 VALUES ('ses_P', 'p', NULL, 's', '${work.path}', 't', '2.4.3', 1, 1, NULL); " + message("msg_1", "ses_P", 1, "user", 1, """{"text":"from the pid"}"""))
        val agent = ProcessBuilder("sleep", "30").directory(work).start()
        val f = Follow(AgentSessionRef("opencode", "pid", agent.pid().toString()), data)
        try {
            assertTrue(f.line()!!.startsWith("@@rows "))
            assertTrue("from the pid" in f.line()!!)
        } finally {
            f.close()
            agent.destroy()
        }
    }

    @Test
    fun readsOpenCode1Rows() {
        val data = kotlin.io.path.createTempDirectory("data").toFile()
        val db = File(data, "opencode").apply { mkdirs() }.resolve("opencode.db")
        if (!sql(db, v2.lines().filter { "session_v2" !in it && "session_message" !in it && "session_part" !in it }.joinToString("\n"))) return
        sql(
            db,
            """
            INSERT INTO session VALUES ('ses_Old', 'p', NULL, 's', '/w', 't', '1.19.2', 1, 3);
            INSERT INTO message VALUES ('msg_a', 'ses_Old', 1, 1, '{"role":"user"}');
            INSERT INTO message VALUES ('msg_b', 'ses_Old', 2, 3, '{"role":"assistant","modelID":"m"}');
            INSERT INTO part VALUES ('prt_2', 'msg_a', 'ses_Old', 1, 1, '{"type":"text","text":"question"}');
            INSERT INTO part VALUES ('prt_3', 'msg_b', 'ses_Old', 2, 3, '{"type":"text","text":"answer"}');
            """.trimIndent(),
        )
        val f = Follow(AgentSessionRef("opencode", OpenCode.CWD, "/w"), data)
        try {
            assertTrue(f.line()!!.startsWith("@@rows 0 "))
            val t = OpenCodeTranscript()
            repeat(4) { t.feed(f.line()!!) }
            assertEquals(listOf("question", "answer"), t.items().map { (it as? ChatItem.User)?.text ?: (it as ChatItem.Agent).text })
        } finally {
            assertTrue(f.close())
        }
    }
}

/** Every OpenCode session on this machine through the reader and the parser (`HERDR_LIVE_LOCAL=1`). */
class LiveOpenCodeTest {
    @Test
    fun readsEveryLocalSession() {
        if (System.getenv("HERDR_LIVE_LOCAL") != "1") return
        val db = File(System.getProperty("user.home"), ".local/share/opencode/opencode.db")
        if (!db.isFile) return
        val ids = ProcessBuilder("sqlite3", "-readonly", db.absolutePath, "select id from session_v2 union select id from session")
            .start().inputStream.bufferedReader().readLines()
        for (id in ids) {
            val p = ProcessBuilder("sh", "-c", TranscriptFollower.command(AgentSessionRef("opencode", "id", id))).start()
            val t = OpenCodeTranscript()
            val reader = p.inputStream.bufferedReader()
            val header = reader.readLine()
            val lines = generateSequence { if (reader.ready() || waitReady(reader)) reader.readLine() else null }.toList()
            p.outputStream.close()
            p.waitFor(5, TimeUnit.SECONDS)
            lines.forEach(t::feed)
            val items = t.items()
            println("$id $header: ${lines.size} rows, ${items.size} items (${items.groupingBy { it::class.simpleName }.eachCount()}), ${t.use}")
        }
    }

    private fun waitReady(reader: java.io.BufferedReader): Boolean {
        val until = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < until) if (reader.ready()) return true else Thread.sleep(20)
        return false
    }
}
