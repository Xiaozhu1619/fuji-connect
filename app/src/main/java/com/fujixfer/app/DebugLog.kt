package com.fujixfer.app

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Diagnostic log. Two levels:
 * - {@link #add}: the readable lines, kept in memory (last 600, for the short views) and in the SQLite table of
 *   [LogStore] (with their kind and an error mark, for the "Registro tecnico" screen: filters, survives a restart),
 *   and in the file;
 * - {@link #detail}: everything else (each command to the camera with its answer and time, network changes,
 *   viewer actions), in the file only.
 * The file (filesDir/logs, rotated every minute) survives a crash or a restart of the app, and
 * {@link #export} turns the recent ones into one text file to share. Only the last 2 hours are kept:
 * older rows and files are removed automatically. Every file line carries, after the clock,
 * the seconds since the phone joined the camera's Wi-Fi ("w+18.07"), to line events up with the 18.1 s drop.
 */
object DebugLog {
    private class Entry(val ts: Long, val text: String)

    private const val MAX = 600
    private const val MAX_FILE = 8L * 1024 * 1024
    /** Log retention: only the last 2 hours, older lines and files are overwritten/removed. */
    private const val KEEP_WINDOW_MS = LogStore.KEEP_WINDOW_MS
    /** New file this often, so the cutoff can drop old files without touching recent lines. */
    private const val FILE_SPAN_MS = 60_000L
    private const val PRUNE_EVERY_MS = 60_000L
    private val lines = ArrayDeque<Entry>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
    private val fileFmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
    private val queue = LinkedBlockingQueue<String>()
    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fujixfer-log").apply { isDaemon = true } }
    @Volatile private var dir: File? = null
    @Volatile private var file: File? = null
    private var fileStartedAt = 0L
    private var lastPruneAt = 0L
    @Volatile private var store: LogStore? = null
    private val pending = LinkedBlockingQueue<LogRow>()
    private var insertedSincePrune = 0
    /** Kind of the last line: a line whose words say nothing (a detail of the one before) takes it. */
    @Volatile private var lastKind = LogKind.APP

    /** Grows each time new rows reach the table: the log screen asks again when it changes. */
    @Volatile var revision = 0
        private set

    /** When the phone joined the camera's Wi-Fi (System.currentTimeMillis), 0 = not joined. Set by the service. */
    @Volatile var wifiJoinedAt = 0L

    fun init(context: Context) {
        if (dir != null) return
        synchronized(this) {
            if (dir != null) return
            val now = System.currentTimeMillis()
            val d = File(context.filesDir, "logs").apply { mkdirs() }
            dir = d
            store = LogStore(context)
            file = newFile(d, now)
            fileStartedAt = now
            lastPruneAt = now
            pruneFiles(now)
            writer.execute {
                try {
                    store?.prune(now)
                } catch (e: Exception) {
                    Log.w("FujiTransfer", "清理日志失败：${e.message}")
                }
            }
            writer.scheduleWithFixedDelay({ flush() }, 1, 1, TimeUnit.SECONDS)
        }
        val v = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        detail("应用启动：Fuji Connect $v，${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    }

    private fun newFile(d: File, now: Long = System.currentTimeMillis()) =
        File(d, "registro-" + synchronized(fileFmt) { fileFmt.format(Date(now)) } + ".txt")

    /** Removes log files older than the 2-hour window; the current file is replaced once it falls out of it. */
    private fun pruneFiles(now: Long) {
        val d = dir ?: return
        val cutoff = now - KEEP_WINDOW_MS
        val current = file
        if (current != null && current.exists() && current.lastModified() < cutoff) {
            file = newFile(d, now)
            fileStartedAt = now
        }
        val keep = file
        d.listFiles { f -> f.isFile && f.name.startsWith("registro-") }?.forEach { f ->
            if (f != keep && f.lastModified() < cutoff) f.delete()
        }
    }

    private fun stamp(now: Long = System.currentTimeMillis()): String {
        val clock = synchronized(fmt) { fmt.format(Date(now)) }
        val w = wifiJoinedAt
        return if (w > 0 && now >= w) "$clock w+" + String.format(Locale.ROOT, "%.2f", (now - w) / 1000.0) else clock
    }

    /**
     * A readable line: screen, table and file. The kind and the error mark come from the words of the message
     * unless the caller says them ([LogKind.guess], [LogKind.looksLikeError]).
     */
    fun add(message: String, kind: LogKind? = null, error: Boolean = false) {
        val now = System.currentTimeMillis()
        val s = stamp(now)
        val line = s.substringBefore(" w+") + " " + message // the screen keeps the plain clock
        synchronized(lines) {
            lines.addLast(Entry(now, line))
            while (lines.size > MAX || lines.first().ts < now - KEEP_WINDOW_MS) lines.removeFirst()
        }
        val k = kind ?: LogKind.guess(message) ?: lastKind
        lastKind = k
        pending.add(LogRow(0, now, k, error || LogKind.looksLikeError(message), message.startsWith(" "), message.trim()))
        queue.add("$s $message")
        Log.d("FujiTransfer", message)
    }

    /** A detailed line: file only (the screen stays readable). */
    fun detail(message: String) {
        queue.add(stamp() + " · " + message)
    }

    /** Writes what is waiting to the table and the file (once a second, and before an export). */
    @Synchronized
    fun flush() {
        val now = System.currentTimeMillis()
        pruneIfDue(now)
        flushRows()
        val f = file ?: return
        if (queue.isEmpty()) return
        val batch = ArrayList<String>(queue.size)
        queue.drainTo(batch)
        try {
            var target = f
            if (now - fileStartedAt >= FILE_SPAN_MS || target.length() > MAX_FILE) {
                dir?.let {
                    target = newFile(it, now)
                    file = target
                    fileStartedAt = now
                }
            }
            target.appendText(batch.joinToString("\n", postfix = "\n"))
            if (target.length() > MAX_FILE) dir?.let {
                file = newFile(it, now)
                fileStartedAt = now
            }
        } catch (e: Exception) {
            Log.w("FujiTransfer", "写入日志文件失败：${e.message}")
        }
    }

    /** Runs at most once a minute while the app is alive, even with no new lines. */
    private fun pruneIfDue(now: Long) {
        if (now - lastPruneAt < PRUNE_EVERY_MS) return
        lastPruneAt = now
        try {
            store?.prune(now)
        } catch (e: Exception) {
            Log.w("FujiTransfer", "清理日志数据库失败：${e.message}")
        }
        pruneFiles(now)
    }

    private fun flushRows() {
        val st = store ?: return
        if (pending.isEmpty()) return
        val batch = ArrayList<LogRow>(pending.size)
        pending.drainTo(batch)
        try {
            st.insert(batch)
            revision++
            insertedSincePrune += batch.size
            if (insertedSincePrune > 2000) {
                insertedSincePrune = 0
                st.prune()
            }
        } catch (e: Exception) {
            Log.w("FujiTransfer", "写入日志数据库失败：${e.message}")
        }
    }

    /** The newest [limit] lines of the table that match, oldest first; call it off the main thread. */
    fun rows(kind: LogKind?, errorsOnly: Boolean, limit: Int): List<LogRow> {
        flush()
        return try {
            store?.query(kind, errorsOnly, limit).orEmpty()
        } catch (e: Exception) {
            Log.w("FujiTransfer", "读取日志数据库失败：${e.message}")
            emptyList()
        }
    }

    /**
     * The recent log files (this start of the app and the ones before, oldest first, up to 20 MB) in one text
     * file under cache/share, with a header; null if there is nothing to export.
     */
    fun export(context: Context, header: String): File? {
        flush()
        val cutoff = System.currentTimeMillis() - KEEP_WINDOW_MS
        val files = dir?.listFiles { f -> f.name.startsWith("registro-") && f.lastModified() >= cutoff }
            ?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) return null
        val chosen = ArrayList<File>()
        var total = 0L
        for (f in files.reversed()) {
            if (total + f.length() > 20L * 1024 * 1024 && chosen.isNotEmpty()) break
            chosen.add(0, f)
            total += f.length()
        }
        val out = File(File(context.cacheDir, "share").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() } // only the last export is kept
        }, "fuji-transfer-registro-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".txt")
        return try {
            out.bufferedWriter().use { w ->
                w.write(header)
                w.write("\n")
                for (f in chosen) {
                    w.write("\n===== ${f.name} =====\n")
                    f.bufferedReader().use { r -> r.copyTo(w) }
                }
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    fun text(): String = synchronized(lines) {
        val cutoff = System.currentTimeMillis() - KEEP_WINDOW_MS
        while (lines.isNotEmpty() && lines.first().ts < cutoff) lines.removeFirst()
        lines.joinToString("\n") { it.text }
    }

    fun isEmpty(): Boolean = text().isEmpty()

    /** Empties the screen's lines and the table; the file keeps everything (a marker shows where). */
    fun clear() {
        synchronized(lines) { lines.clear() }
        pending.clear()
        try {
            store?.clear()
        } catch (e: Exception) {
            Log.w("FujiTransfer", "清空日志数据库失败：${e.message}")
        }
        revision++
        detail("用户已清空屏幕日志")
    }

    fun hex(b: ByteArray?, max: Int = 32): String {
        if (b == null) return "null"
        val s = b.take(max).joinToString(" ") { "%02x".format(it) }
        return if (b.size > max) "$s … (${b.size} B)" else "$s (${b.size} B)"
    }

    /** First 8 hex digits of a UUID, enough to recognise Fuji characteristics in the log. */
    fun short(uuid: String): String = uuid.take(8).uppercase(Locale.ROOT)
}


