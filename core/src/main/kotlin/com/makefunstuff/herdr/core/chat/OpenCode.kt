package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.api.AgentSessionRef
import kotlinx.serialization.json.JsonObject

/**
 * OpenCode's chat. OpenCode writes no transcript file: its sessions are rows of one SQLite database
 * (`opencode.db` in `${XDG_DATA_HOME:-~/.local/share}/opencode`, on Windows too). OpenCode 2 keeps a
 * session's messages in `session_message` (one row per message, its `data` a tagged JSON object) and,
 * for newer releases, an assistant message's content in `session_part` rows; OpenCode 1.x kept them in
 * `message` and `part` (a message's role and model in `message`, each text, reasoning and tool call a
 * `part`). [OpenCode.READ] follows the session's rows on the machine and prints each new or changed one
 * as a JSON line, which [OpenCodeTranscript] reads; OpenCode's own server is never asked.
 */
object OpenCode {
    const val AGENT = "opencode"

    /** The ref kind for "the newest session started in this folder". */
    const val CWD = "cwd"

    /** Messages read back when the chat opens; older ones are left out, as a long transcript's start is. */
    const val MESSAGES = 400

    /** Lines starting with this are the reader's own: the newest change it read up to, and the folder's newest session. */
    const val AT = "@@at "
    const val NEWEST = "@@newest "

    /** How far behind the clock the reader asks from again (SQL), in case a write lands in a millisecond it read. */
    private const val SETTLED = "cast(strftime('%s', 'now') as integer) * 1000 - 2000"

    /**
     * Where a herdr-core agent's conversation is: the session named on its command line (`-s ses_…`,
     * `--session ses_…`), else the newest one started in its folder. OpenCode 2's TUI talks to a
     * background service, which holds the database for every TUI, so the process alone can't name its
     * session as Claude Code's and codex's do. Two OpenCodes in one folder show the one used last when
     * the chat opens; after that, only a session started later that is then used takes over.
     */
    fun sessionOf(argv: List<String>, cwd: String): AgentSessionRef? {
        argv.forEachIndexed { i, a ->
            val id = when {
                a == "-s" || a == "--session" -> argv.getOrNull(i + 1)
                a.startsWith("--session=") -> a.removePrefix("--session=")
                a.startsWith("-s=") -> a.removePrefix("-s=")
                else -> null
            }
            if (id != null && SESSION.matches(id)) return AgentSessionRef(AGENT, "id", id, "herdr-core")
        }
        return cwd.takeIf { it.isNotBlank() }?.let { AgentSessionRef(AGENT, CWD, it, "herdr-core") }
    }

    private val SESSION = Regex("ses_[A-Za-z0-9]+")

    /**
     * The shell script that follows a session ($1 kind: [CWD], `pid` (its folder), else anything naming
     * the `ses_…` id, such as classic herdr's `id` from its OpenCode integration; $2 its value) until the app
     * closes the channel. It prints `@@rows <cut> <database>` (`cut` 1 when older messages were left
     * out) or `@@missing`, then the session's rows, then every second the rows changed since, newest
     * last. It reads with whatever the machine has: `sqlite3`, Python, else the Bun inside OpenCode's
     * own binary (`BUN_BE_BUN=1`, which Git Bash on Windows can run where neither of the others is).
     * For a folder, it stops when a session started after the followed one is used after it, so the
     * app follows that one instead.
     */
    internal val READ = """
        kind="${'$'}1"; value="${'$'}2"
        data="${'$'}{XDG_DATA_HOME:-${'$'}HOME/.local/share}/opencode"
        db="${'$'}data/opencode.db"
        case "${'$'}{OPENCODE_DB:-}" in
          ""|":memory:") ;;
          /*|[A-Za-z]:*) db="${'$'}OPENCODE_DB" ;;
          *) db="${'$'}data/${'$'}OPENCODE_DB" ;;
        esac
        native="${'$'}db"
        if command -v cygpath >/dev/null 2>&1; then native=${'$'}(cygpath -m "${'$'}db"); fi
        [ -f "${'$'}db" ] || { echo "@@missing"; exit 0; }
        q_sqlite3() { sqlite3 -readonly -batch -noheader "${'$'}db" "${'$'}1" 2>/dev/null; }
        q_python() {
          "${'$'}py" -c 'import sqlite3, sys, pathlib
        sys.stdout.reconfigure(encoding="utf-8")
        c = sqlite3.connect(pathlib.Path(sys.argv[1]).resolve().as_uri() + "?mode=ro", uri=True)
        for r in c.execute(sys.argv[2]): print(r[0])' "${'$'}native" "${'$'}1" 2>/dev/null
        }
        q_bun() {
          BUN_BE_BUN=1 opencode -e 'const { Database } = require("bun:sqlite")
        const d = new Database(process.argv[1], { readonly: true })
        for (const r of d.query(process.argv[2]).values()) console.log(r[0])' "${'$'}native" "${'$'}1" 2>/dev/null </dev/null
        }
        # The JSON functions too: a sqlite3 built without them would pass "select 1" and then fail every read.
        q=""; probe="select json_valid('{}')"
        if command -v sqlite3 >/dev/null 2>&1 && [ "${'$'}(q_sqlite3 "${'$'}probe")" = 1 ]; then q=q_sqlite3; fi
        if [ -z "${'$'}q" ]; then
          for py in python3 python; do
            command -v "${'$'}py" >/dev/null 2>&1 && [ "${'$'}(q_python "${'$'}probe" | tr -d '\r')" = 1 ] && q=q_python && break
          done
        fi
        if [ -z "${'$'}q" ] && command -v opencode >/dev/null 2>&1 && [ "${'$'}(q_bun "${'$'}probe" | tr -d '\r')" = 1 ]; then q=q_bun; fi
        [ -n "${'$'}q" ] || { echo "@@missing"; exit 0; }
        tables=" ${'$'}(${'$'}q "select group_concat(name, ' ') from sqlite_master where type = 'table'" | tr -d '\r') "
        has() { case "${'$'}tables" in *" ${'$'}1 "*) return 0 ;; esac; return 1; }
        # A folder ([CWD], or a process's), else the session id in the value (an id, or a path naming one).
        newer=""; dir=""; sid=""
        case "${'$'}kind" in
          $CWD) dir="${'$'}value" ;;
          pid)
            dir=${'$'}(readlink "/proc/${'$'}value/cwd" 2>/dev/null)
            [ -n "${'$'}dir" ] || dir=${'$'}(lsof -a -p "${'$'}value" -d cwd -Fn 2>/dev/null | sed -n 's/^n//p' | head -n 1) ;;
          *) sid=${'$'}(printf '%s' "${'$'}value" | grep -o 'ses_[A-Za-z0-9]*' | head -n 1) ;;
        esac
        if [ -n "${'$'}dir" ]; then
          dir=${'$'}(printf '%s' "${'$'}dir" | tr '\\' '/')
          if command -v cygpath >/dev/null 2>&1; then dir=${'$'}(cygpath -m "${'$'}dir"); fi
          case "${'$'}dir" in ?*/) dir="${'$'}{dir%/}" ;; esac
          dir=${'$'}(printf '%s' "${'$'}dir" | sed "s/'/''/g")
          # Compared with the stored folder's slashes turned forward too, and on Windows (a drive letter)
          # without regard to case, so `C:\Users\x\proj` matches `c:/Users/x/proj`.
          # This scans the session table, as no index covers replace(directory, …); that is meant: a plain
          # `directory = …` would miss a Windows folder stored with backslashes.
          same="replace(directory, char(92), '/') = '${'$'}dir'"
          case "${'$'}dir" in [A-Za-z]:*) same="${'$'}same collate nocase" ;; esac
          started=""
          has session_v2 && started="select id, time_created, time_updated from session_v2 where parent_id is null and ${'$'}same"
          has session && started="${'$'}{started:+${'$'}started union all }select id, time_created, time_updated from session where parent_id is null and ${'$'}same"
          [ -n "${'$'}started" ] || { echo "@@missing"; exit 0; }
          sid=${'$'}(${'$'}q "select id from (${'$'}started) order by time_updated desc limit 1" | tr -d '\r')
          # Followed until a session started after this one is used after it. A session started before
          # it never takes over, so two OpenCodes in one folder don't make the chat flip back and forth.
          case "${'$'}sid" in *[!A-Za-z0-9_]*) sid="" ;; esac
          newer="select id from (${'$'}started) s, (select time_created as c, time_updated as u from (${'$'}started) where id = '${'$'}sid') f
            where s.time_created > f.c and s.time_updated > f.u order by s.time_created desc limit 1"
        fi
        case "${'$'}sid" in ses_*) ;; *) echo "@@missing"; exit 0 ;; esac
        case "${'$'}sid" in *[!A-Za-z0-9_]*) echo "@@missing"; exit 0 ;; esac
        store=""
        if has session_message && [ -n "${'$'}(${'$'}q "select 1 from session_v2 where id = '${'$'}sid'")" ]; then store=2
        elif has message && [ -n "${'$'}(${'$'}q "select 1 from session where id = '${'$'}sid'")" ]; then store=1
        fi
        [ -n "${'$'}store" ] || { echo "@@missing"; exit 0; }
        # The rows changed since ${'$'}last (each as g, k1, k2, line: g and the keys order them, messages before
        # their parts), the newest change, and the folder's newest session. ${'$'}last stays two seconds behind
        # the clock, so a row written in the same millisecond as one read is not missed; the rows of those
        # two seconds come again, and the reader skips what it has.
        if [ "${'$'}store" = 2 ]; then
          floor="(select max(seq) from session_message where session_id = '${'$'}sid') - $MESSAGES"
          cut=${'$'}(${'$'}q "select count(*) > $MESSAGES from session_message where session_id = '${'$'}sid'" | tr -d '\r')
          rows() {
            echo "select 0 as g, seq as k1, -1 as k2, json_object('table', 'session_message', 'id', id, 'type', type, 'data', case when json_valid(data) then json(data) end) as line
              from session_message where session_id = '${'$'}sid' and seq > ${'$'}floor and time_updated > ${'$'}last"
            has session_part && echo "union all select 0, m.seq, p.ordinal, json_object('table', 'session_part', 'message', p.message_id, 'ordinal', p.ordinal, 'data', case when json_valid(p.data) then json(p.data) end)
              from session_part p join session_message m on m.id = p.message_id
              where p.session_id = '${'$'}sid' and m.session_id = '${'$'}sid' and m.seq > ${'$'}floor and p.time_updated > ${'$'}last"
            echo "union all select 1, 0, 0, '$AT' || min(coalesce(max(time_updated), ${'$'}last), $SETTLED) from session_message where session_id = '${'$'}sid'"
            has session_part && echo "union all select 1, 0, 0, '$AT' || min(coalesce(max(time_updated), ${'$'}last), $SETTLED) from session_part where session_id = '${'$'}sid'"
          }
        else
          recent="select id from message where session_id = '${'$'}sid' order by time_created desc, id desc limit $MESSAGES"
          cut=${'$'}(${'$'}q "select count(*) > $MESSAGES from message where session_id = '${'$'}sid'" | tr -d '\r')
          rows() {
            echo "select 0 as g, time_created as k1, id || ' ' as k2, json_object('table', 'message', 'id', id, 'data', case when json_valid(data) then json(data) end) as line
              from message where session_id = '${'$'}sid' and id in (${'$'}recent) and time_updated > ${'$'}last
              union all select 0, m.time_created, m.id || ' ' || p.id, json_object('table', 'part', 'id', p.id, 'message', p.message_id, 'data', case when json_valid(p.data) then json(p.data) end)
              from part p join message m on m.id = p.message_id
              where p.session_id = '${'$'}sid' and p.message_id in (${'$'}recent) and p.time_updated > ${'$'}last
              union all select 1, 0, 0, '$AT' || min(coalesce(max(time_updated), ${'$'}last), $SETTLED) from message where session_id = '${'$'}sid'
              union all select 1, 0, 0, '$AT' || min(coalesce(max(time_updated), ${'$'}last), $SETTLED) from part where session_id = '${'$'}sid'"
          }
        fi
        echo "@@rows ${'$'}{cut:-0} ${'$'}db"
        # When the app closes the channel, stop the loop; a newer session in the folder ends it too. (A
        # background job's stdin is /dev/null unless it is handed the channel's.)
        exec 3<&0
        ( cat <&3 > /dev/null; kill ${'$'}${'$'} 2>/dev/null ) > /dev/null 2>&1 &
        exec 3<&-
        # A tick every second while rows come, slower once the session is quiet; Python and Bun take longer to start.
        last=0; quiet=0; busy=1
        [ "${'$'}q" = q_sqlite3 ] || busy=2
        while :; do
          sql="${'$'}(rows)"
          [ -n "${'$'}newer" ] && sql="${'$'}sql union all select 2, 0, 0, '$NEWEST' || coalesce((${'$'}newer), '')"
          out=${'$'}(${'$'}q "select line from (${'$'}sql) order by g, k1, k2" | tr -d '\r')
          quiet=${'$'}((quiet + 1))
          if [ -n "${'$'}out" ]; then
            printf '%s\n' "${'$'}out" | grep -v '^@@' | grep -q . && quiet=0
            printf '%s\n' "${'$'}out" | grep -v '^@@'
            at=${'$'}(printf '%s\n' "${'$'}out" | sed -n 's/^$AT//p' | sort -n | tail -n 1)
            [ -n "${'$'}at" ] && last="${'$'}at"
            now=${'$'}(printf '%s\n' "${'$'}out" | sed -n 's/^$NEWEST//p')
            [ -n "${'$'}now" ] && [ "${'$'}now" != "${'$'}sid" ] && exit 0
          fi
          if [ "${'$'}quiet" -ge 10 ]; then sleep 3; else sleep "${'$'}busy"; fi
        done
    """.trimIndent()
}

/**
 * OpenCode's session rows, as [OpenCode.READ] prints them: `{"table": …, "data": …}` with the row's
 * ids. A row changes as OpenCode streams into it, so it is read again whole, replacing what it showed.
 */
class OpenCodeTranscript : Transcript() {
    /** OpenCode 1.x: each message's role, which its parts don't carry; and a user message's texts and pictures by part. */
    private val roles = HashMap<String, String>()
    private val asked = HashMap<String, LinkedHashMap<String, String>>()
    private val pictures = HashMap<String, MutableSet<String>>()

    /** A digest of each row as last read: the reader sends a row again for a while after it changed. */
    private val seen = HashMap<String, String>()

    override fun read(obj: JsonObject) {
        val data = obj.obj("data") ?: return
        // Unambiguous as OpenCode's ids (`msg_…`, `prt_…`) hold no `/` and an ordinal is a number.
        val key = listOf("table", "id", "message", "ordinal").joinToString("/") { obj[it]?.toString().orEmpty() }
        val sum = digest(obj.toString())
        if (seen.put(key, sum) == sum) return
        when (obj.str("table")) {
            "session_message" -> message(obj.str("id") ?: return, obj.str("type") ?: data.str("type") ?: return, data)
            "session_part" -> content(obj.str("message") ?: return, obj["ordinal"].toString(), data)
            "message" -> legacyMessage(obj.str("id") ?: return, data)
            "part" -> legacyPart(obj.str("id") ?: return, obj.str("message") ?: return, data)
        }
    }

    private fun digest(line: String): String =
        java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(line.toByteArray()))

    private fun message(id: String, type: String, data: JsonObject) {
        when (type) {
            "user" -> {
                val text = data.str("text")?.trim().orEmpty()
                val images = data.arr("files")?.count { (it as? JsonObject)?.str("mime")?.startsWith("image/") == true } ?: 0
                if ((text.isNotEmpty() || images > 0) && !isInjected(text)) put(ChatItem.User(id, text, images))
            }
            "assistant" -> {
                data.obj("model")?.str("id")?.takeIf { it.isNotBlank() }?.let { model(it) }
                usage(data.obj("tokens"))
                data.arr("content")?.forEachIndexed { i, c -> (c as? JsonObject)?.let { content(id, i.toString(), it) } }
                data.obj("error")?.let { error(id, it.str("type") == "aborted", it.str("message")) }
            }
            "model-switched" -> data.obj("model")?.str("id")?.takeIf { it.isNotBlank() }?.let { model(it) }
            "shell" -> {
                val state = when (data.str("status")) {
                    "running" -> ToolState.Running
                    "exited" -> if ((data["exit"]?.str() ?: data["exit"]?.toString())?.toDoubleOrNull()?.let { it != 0.0 } == true) ToolState.Failed else ToolState.Done
                    else -> ToolState.Failed
                }
                val output = data.obj("output")?.str("output")?.ifBlank { null }?.let { clip(stripAnsi(it)) }
                put(ChatItem.Tool(id, "shell", data.str("command").orEmpty(), output = output, state = state))
            }
            "compaction" -> when (data.str("status")) {
                "completed" -> put(ChatItem.Notice(id, "Conversation compacted"))
                "failed" -> put(ChatItem.Notice(id, "Compacting failed"))
            }
            // The session went idle: nothing still runs.
            "idle" -> if (data.str("outcome") != "succeeded") settleTools()
        }
    }

    /** One piece of an assistant message: its words, its reasoning or a tool call. */
    private fun content(message: String, index: String, c: JsonObject) {
        when (c.str("type")) {
            "text" -> c.str("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { put(ChatItem.Agent("$message/$index", it)) }
            "reasoning" -> thought("$message/$index", c.str("text"))
            "tool" -> {
                val state = c.obj("state") ?: JsonObject(emptyMap())
                val status = state.str("status")
                val output = when (status) {
                    "error" -> state.obj("error")?.str("message") ?: textOf(state["content"])
                    else -> textOf(state["content"])
                }
                tool(c.str("id") ?: "$message/$index", c.str("name").orEmpty(), state.obj("input"), status, output)
            }
        }
    }

    private fun tool(id: String, name: String, input: JsonObject?, status: String?, output: String?) {
        val args = input ?: JsonObject(emptyMap())
        val state = when (status) {
            "completed" -> ToolState.Done
            "error" -> ToolState.Failed
            else -> ToolState.Running
        }
        put(
            ChatItem.Tool(
                id, name, ToolSummary.of(name, args), ToolSummary.detail(args),
                output?.ifBlank { null }?.let(::clip), state, EditCalls.of(name, args).orEmpty(),
            ),
        )
    }

    /** What the last request filled: what it sent and what the provider had cached of it. */
    private fun usage(tokens: JsonObject?) {
        tokens ?: return
        val cache = tokens.obj("cache")
        filled(tokens.count("input") + (cache?.count("read") ?: 0) + (cache?.count("write") ?: 0))
    }

    private fun error(id: String, aborted: Boolean, message: String?) {
        if (aborted) {
            settleTools()
            put(ChatItem.Notice("$id/error", "Interrupted"))
        } else {
            message?.trim()?.takeIf { it.isNotEmpty() }?.let { put(ChatItem.Notice("$id/error", it)) }
        }
    }

    private fun legacyMessage(id: String, data: JsonObject) {
        val role = data.str("role") ?: return
        roles[id] = role
        if (role != "assistant") return
        data.str("modelID")?.takeIf { it.isNotBlank() }?.let { model(it) }
        usage(data.obj("tokens"))
        data.obj("error")?.let { e ->
            error(id, e.str("name") == "MessageAbortedError", e.obj("data")?.str("message") ?: e.str("message") ?: e.str("name"))
        }
    }

    private fun legacyPart(id: String, message: String, p: JsonObject) {
        val user = roles[message] == "user"
        when (p.str("type")) {
            // OpenCode adds the files a message names as synthetic text; the human didn't type it.
            "text" -> if (!p.bool("synthetic") && !p.bool("ignored")) {
                val text = p.str("text").orEmpty()
                if (user) asked(message) { it[id] = text } else text.trim().takeIf { it.isNotEmpty() }?.let { put(ChatItem.Agent(id, it)) }
            }
            "file" -> if (user && p.str("mime")?.startsWith("image/") == true) {
                pictures.getOrPut(message) { mutableSetOf() } += id
                asked(message) {}
            }
            "reasoning" -> thought(id, p.str("text"))
            "tool" -> {
                val state = p.obj("state") ?: JsonObject(emptyMap())
                val status = state.str("status")
                val output = if (status == "error") state.str("error") else state.str("output")
                tool(p.str("callID") ?: id, p.str("tool").orEmpty(), state.obj("input"), status, output)
            }
            "compaction" -> put(ChatItem.Notice(id, "Conversation compacted"))
        }
    }

    /** A user message's words and pictures, gathered from its parts into one item. */
    private fun asked(message: String, change: (LinkedHashMap<String, String>) -> Unit) {
        val texts = asked.getOrPut(message) { LinkedHashMap() }
        change(texts)
        val text = texts.values.joinToString("\n").trim()
        val images = pictures[message]?.size ?: 0
        if ((text.isNotEmpty() || images > 0) && !isInjected(text)) put(ChatItem.User(message, text, images))
    }
}
