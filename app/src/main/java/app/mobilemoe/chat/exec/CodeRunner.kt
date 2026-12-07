package app.mobilemoe.chat.exec

import android.annotation.SuppressLint
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import app.mobilemoe.chat.data.CodeRunStatus
import app.mobilemoe.chat.data.LocalCodeRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

/**
 * Pure helpers (no Android types) so they can be unit-tested on the JVM.
 */
internal object CodeRunnerLogic {
    const val MAX_OUTPUT_CHARS = 20_000

    private val JS_NAMES = setOf("javascript", "js")
    private val PY_NAMES = setOf("python", "py", "python3")
    private val SQL_NAMES = setOf("sql", "sqlite")

    /** "js" | "python" | "sql", or null when the language cannot be run. */
    fun normalizeLang(lang: String): String? {
        val l = lang.trim().lowercase()
        return when {
            l in JS_NAMES -> "js"
            l in PY_NAMES -> "python"
            l in SQL_NAMES -> "sql"
            else -> null
        }
    }

    /** [text] as a double-quoted JS string literal (also valid JSON). */
    fun jsQuote(text: String): String {
        val sb = StringBuilder(text.length + 2)
        sb.append('"')
        for (c in text) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                '<' -> sb.append("\\u003c")
                else -> {
                    if (c < ' ') {
                        sb.append(String.format("\\u%04x", c.code))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /**
     * JavaScript that runs [code] in an async function (so `await` works), captures console output and
     * reports it once through `Android.onDone(text)`. A single expression also prints its value.
     */
    fun jsProgram(code: String): String {
        val q = jsQuote(code)
        return "(function(){" +
            "var out=[];" +
            "function s(a){try{if(typeof a==='string')return a;if(a instanceof Error)return String(a.stack||a);" +
            "var j=JSON.stringify(a,null,2);return j===undefined?String(a):j}catch(e){return String(a)}}" +
            "function log(){out.push(Array.prototype.map.call(arguments,s).join(' '))}" +
            "var con={log:log,info:log,warn:log,error:log,debug:log};" +
            "var done=false;" +
            "function finish(){if(done)return;done=true;Android.onDone(out.join('\\n'))}" +
            "var AF=Object.getPrototypeOf(async function(){}).constructor;" +
            "var fn;" +
            "try{fn=new AF('console','print','alert','return ('+" + q + "+'\\n)')}" +
            "catch(e1){try{fn=new AF('console','print','alert'," + q + ")}" +
            "catch(e2){out.push('SyntaxError: '+e2.message);finish();return}}" +
            "Promise.resolve().then(function(){return fn(con,log,log)})" +
            ".then(function(r){if(r!==undefined)out.push('=> '+s(r))}," +
            "function(e){out.push('Error: '+(e&&e.stack?e.stack:e))})" +
            ".then(finish)" +
            "})()"
    }

    fun cap(text: String, max: Int = MAX_OUTPUT_CHARS): String =
        if (text.length <= max) {
            text
        } else {
            text.substring(0, max) + "\n…（输出太长，已截断 ${text.length - max} 个字符）"
        }

    /** Splits SQL at `;` outside quotes and comments (comments are dropped). */
    fun splitSql(sql: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        val none = '\u0000'
        var quote = none
        var i = 0
        val n = sql.length
        while (i < n) {
            val c = sql[i]
            if (quote != none) {
                cur.append(c)
                if (c == quote) {
                    if (i + 1 < n && sql[i + 1] == quote) {
                        cur.append(sql[i + 1])
                        i++
                    } else {
                        quote = none
                    }
                }
            } else if (c == '\'' || c == '"' || c == '`') {
                quote = c
                cur.append(c)
            } else if (c == '-' && i + 1 < n && sql[i + 1] == '-') {
                while (i < n && sql[i] != '\n') i++
                continue
            } else if (c == '/' && i + 1 < n && sql[i + 1] == '*') {
                val end = sql.indexOf("*/", i + 2)
                i = if (end < 0) n else end + 2
                continue
            } else if (c == ';') {
                val s = cur.toString().trim()
                if (s.isNotEmpty()) out.add(s)
                cur.setLength(0)
            } else {
                cur.append(c)
            }
            i++
        }
        val last = cur.toString().trim()
        if (last.isNotEmpty()) out.add(last)
        return out
    }

    /** Plain-text table for query results. [totalRows] may exceed rows.size when the caller capped the rows. */
    fun formatTable(
        columns: List<String>,
        rows: List<List<String>>,
        totalRows: Int = rows.size,
        maxRows: Int = 200,
        maxColWidth: Int = 40
    ): String {
        if (columns.isEmpty()) return ""
        val shown = if (rows.size > maxRows) rows.subList(0, maxRows) else rows

        fun cell(s: String): String {
            val one = s.replace('\n', ' ').replace('\r', ' ')
            return if (one.length > maxColWidth) one.substring(0, maxColWidth - 1) + "…" else one
        }

        val widths = IntArray(columns.size) { cell(columns[it]).length }
        for (r in shown) {
            for (i in columns.indices) {
                if (i < r.size) widths[i] = maxOf(widths[i], cell(r[i]).length)
            }
        }

        fun line(cells: List<String>): String {
            val sb = StringBuilder()
            for (i in columns.indices) {
                if (i > 0) sb.append(" | ")
                val v = if (i < cells.size) cell(cells[i]) else ""
                sb.append(v)
                if (i < columns.size - 1) {
                    for (k in 0 until (widths[i] - v.length)) sb.append(' ')
                }
            }
            return sb.toString()
        }

        val sb = StringBuilder()
        sb.append(line(columns)).append('\n')
        sb.append("-".repeat(maxOf(widths.sum() + 3 * (columns.size - 1), 1))).append('\n')
        for (r in shown) sb.append(line(r)).append('\n')
        sb.append("(").append(totalRows).append(" 行")
        if (totalRows > shown.size) sb.append("，只显示前 ").append(shown.size).append(" 行")
        sb.append(")\n")
        return sb.toString()
    }
}

/**
 * Runs code from reply code blocks, one block at a time, in a sandbox:
 *  - JavaScript: a throw-away WebView (async/await works, console.* is captured).
 *  - Python: Pyodide in a WebView, when its core files are in assets/pyodide/ (the interpreter keeps its
 *    variables between runs; [reset] clears them). EXPERIMENTAL: not tested on a device.
 *  - SQL: an in-memory SQLite database that lives until [reset] or the process ends.
 * There is no network permission and no file access. Runs have time limits; output is capped.
 */
class CodeRunner(private val context: Context) {
    private val gate = Mutex()
    private val pythonInstalledFlag: Boolean by lazy { checkPython() }

    fun supports(lang: String): Boolean = CodeRunnerLogic.normalizeLang(lang) != null

    fun pythonInstalled(): Boolean = pythonInstalledFlag

    /** Call on the dedicated chat runner so manual Python variables are isolated. */
    internal suspend fun runRequestedPython(code: String, snapshot: String? = null): LocalCodeRun = gate.withLock {
        try {
            val guard = withContext(Dispatchers.IO) {
                context.assets.open("local_python.py").bufferedReader().use { it.readText() }
            }
            val raw = runPython(code, guard, snapshot)
            val execution = runCatching { LocalCodeRun.fromJson(JSONObject(raw)) }.getOrNull()
            execution ?: LocalCodeRun(CodeRunStatus.FAILED, CodeRunnerLogic.cap(raw, 4000))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LocalCodeRun(CodeRunStatus.FAILED, "Python 运行时无法启动：" + (e.message ?: e.javaClass.simpleName))
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { resetPyNow() }
        }
    }

    /** Main-safe. Always returns text to show under the code block. */
    suspend fun run(lang: String, code: String): String = gate.withLock {
        val text = try {
            when (CodeRunnerLogic.normalizeLang(lang)) {
                "python" -> runPython(code)
                "sql" -> runSql(code)
                "js" -> runJs(code)
                else -> "不支持运行 $lang 代码。"
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            "（运行失败：" + (e.message ?: e.javaClass.simpleName) + "）"
        }
        CodeRunnerLogic.cap(text)
    }

    /** Forgets state: the Python interpreter's variables / the SQL database. */
    suspend fun reset(lang: String) {
        gate.withLock {
            when (CodeRunnerLogic.normalizeLang(lang)) {
                "python" -> withContext(Dispatchers.Main) { resetPyNow() }
                "sql" -> withContext(Dispatchers.IO) { resetSql() }
                else -> {}
            }
        }
    }

    // ------------------------------------------------------------------ shared WebView plumbing

    private val issues = ArrayList<String>()

    private fun recordIssue(text: String) {
        synchronized(issues) {
            issues.add(text)
            if (issues.size > 12) issues.removeAt(0)
        }
    }

    private fun diagnostics(): String {
        val lines = synchronized(issues) { ArrayList(issues) }
        return if (lines.isEmpty()) "" else "\n\n诊断信息：\n" + lines.joinToString("\n")
    }

    private val quietChrome = object : WebChromeClient() {
        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.confirm()
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult?
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
            if (consoleMessage != null && consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                recordIssue("脚本错误：" + consoleMessage.message())
            }
            return true
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newSandboxView(): WebView {
        val wv = WebView(context)
        val s = wv.settings
        s.javaScriptEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        // the app now has the INTERNET permission (model download): code run here must stay offline
        s.blockNetworkLoads = true
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportMultipleWindows(false)
        wv.webChromeClient = quietChrome
        return wv
    }

    // ------------------------------------------------------------------ JavaScript

    private suspend fun runJs(code: String): String = withContext(Dispatchers.Main) {
        val result = withTimeoutOrNull(JS_TIMEOUT_MS) {
            val wv = newSandboxView()
            try {
                val loaded = CompletableDeferred<Unit>()
                val done = CompletableDeferred<String>()
                wv.addJavascriptInterface(JsBridge(done), "Android")
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        loaded.complete(Unit)
                    }
                }
                wv.loadDataWithBaseURL(null, "<html><body></body></html>", "text/html", "utf-8", null)
                loaded.await()
                wv.evaluateJavascript(CodeRunnerLogic.jsProgram(code), null)
                done.await()
            } finally {
                wv.destroy()
            }
        }
        result ?: "（运行超过 ${JS_TIMEOUT_MS / 1000} 秒，已终止）"
    }

    /** Called by the JavaScript wrapper when the code (including promises) has finished. */
    inner class JsBridge(private val done: CompletableDeferred<String>) {
        @JavascriptInterface
        fun onDone(text: String) {
            done.complete(text)
        }
    }

    // ------------------------------------------------------------------ SQL (in-memory SQLite)

    private var sqlDb: SQLiteDatabase? = null

    private suspend fun runSql(code: String): String = withContext(Dispatchers.IO) {
        val db = sqlDb ?: SQLiteDatabase.create(null).also { sqlDb = it }
        val sb = StringBuilder()
        for (stmt in CodeRunnerLogic.splitSql(code)) {
            val head = stmt.trimStart().lowercase()
            try {
                if (head.startsWith("select") || head.startsWith("with") || head.startsWith("pragma") ||
                    head.startsWith("explain") || head.startsWith("values")
                ) {
                    val cursor = db.rawQuery(stmt, null)
                    try {
                        sb.append(readCursor(cursor))
                    } finally {
                        cursor.close()
                    }
                } else {
                    db.execSQL(stmt)
                    sb.append("OK：").append(head.substringBefore(' ').uppercase()).append('\n')
                }
            } catch (e: Exception) {
                sb.append("错误：").append(e.message ?: e.javaClass.simpleName).append('\n')
                break
            }
        }
        if (sb.isEmpty()) "（没有语句）" else sb.toString()
    }

    private fun readCursor(c: Cursor): String {
        val cols = c.columnNames.toList()
        val rows = ArrayList<List<String>>()
        var total = 0
        while (c.moveToNext()) {
            if (total < SQL_ROW_LIMIT) {
                val row = ArrayList<String>(cols.size)
                for (i in cols.indices) {
                    val v = when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> "NULL"
                        Cursor.FIELD_TYPE_BLOB -> "<blob>"
                        else -> c.getString(i) ?: "NULL"
                    }
                    row.add(v)
                }
                rows.add(row)
            }
            total++
        }
        return CodeRunnerLogic.formatTable(cols, rows, total)
    }

    private fun resetSql() {
        try {
            sqlDb?.close()
        } catch (e: Exception) {
            // ignore
        }
        sqlDb = null
    }

    // ------------------------------------------------------------------ Python (Pyodide)

    private var pyView: WebView? = null
    private var pyReady: CompletableDeferred<Unit>? = null
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    private val nextId = AtomicInteger(1)

    private fun checkPython(): Boolean = try {
        val names = context.assets.list("pyodide")
        names != null && names.contains("pyodide.js") && names.contains("pyodide.asm.wasm")
    } catch (e: Exception) {
        false
    }

    private suspend fun runPython(code: String, guard: String? = null, snapshot: String? = null): String = withContext(Dispatchers.Main) {
        if (!pythonInstalled()) {
            return@withContext "Python 运行时（Pyodide）还没有安装。\n" +
                "把 Pyodide 核心文件放进 app/src/main/assets/pyodide/ 后重新构建（GitHub Actions 会自动下载，详见 README）。"
        }
        try {
            val ready = ensurePyView()
            val loadedInTime = withTimeoutOrNull(PY_LOAD_TIMEOUT_MS) {
                ready.await()
                true
            }
            if (loadedInTime == null) {
                val detail = diagnostics()
                resetPyNow()
                return@withContext "Python 运行时加载超时（首次加载需要几秒到几十秒）。" + detail
            }
            val id = nextId.getAndIncrement()
            val d = CompletableDeferred<String>()
            pending[id] = d
            val extra = if (guard == null) "" else "," + CodeRunnerLogic.jsQuote(guard) +
                (snapshot?.let { "," + CodeRunnerLogic.jsQuote(it) } ?: "")
            pyView?.evaluateJavascript("runPy(" + id + "," + CodeRunnerLogic.jsQuote(code) + extra + ")", null)
            val out = withTimeoutOrNull(PY_RUN_TIMEOUT_MS) { d.await() }
            if (out == null) {
                pending.remove(id)
                resetPyNow()
                return@withContext "（运行超过 ${PY_RUN_TIMEOUT_MS / 1000} 秒，已终止；Python 解释器已重置）"
            }
            return@withContext out
        } catch (e: CancellationException) {
            resetPyNow()
            throw e
        } catch (e: Exception) {
            val detail = diagnostics()
            resetPyNow()
            return@withContext "Python 运行时出错：" + (e.message ?: e.javaClass.simpleName) + detail
        }
    }

    private fun ensurePyView(): CompletableDeferred<Unit> {
        val existing = pyReady
        if (pyView != null && existing != null) return existing
        synchronized(issues) { issues.clear() }
        val ready = CompletableDeferred<Unit>()
        pyReady = ready
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
        val wv = newSandboxView()
        wv.addJavascriptInterface(Bridge(ready), "Android")
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                recordIssue("加载失败：" + request.url)
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                recordIssue("HTTP " + errorResponse.statusCode + "：" + request.url)
            }
        }
        pyView = wv
        wv.loadUrl("https://appassets.androidplatform.net/assets/pyodide_runner.html")
        return ready
    }

    private fun resetPyNow() {
        try {
            pyView?.destroy()
        } catch (e: Exception) {
            // ignore
        }
        pyView = null
        pyReady = null
        for (d in pending.values) d.complete("（已终止）")
        pending.clear()
    }

    /** Called by assets/pyodide_runner.html (on a WebView background thread). */
    inner class Bridge(private val ready: CompletableDeferred<Unit>) {
        @JavascriptInterface
        fun onReady() {
            ready.complete(Unit)
        }

        @JavascriptInterface
        fun onFail(msg: String) {
            ready.completeExceptionally(RuntimeException(msg))
        }

        @JavascriptInterface
        fun onResult(id: Int, text: String) {
            pending.remove(id)?.complete(text)
        }
    }

    companion object {
        private const val JS_TIMEOUT_MS = 8_000L
        private const val PY_LOAD_TIMEOUT_MS = 60_000L
        private const val PY_RUN_TIMEOUT_MS = 20_000L
        private const val SQL_ROW_LIMIT = 1_000
    }
}
