package uk.edhost.qsbutton

import android.os.Handler
import android.os.Looper
import java.io.BufferedReader
import java.io.BufferedWriter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Один процесс su на всё время жизни панели. Вся работа идёт в фоновом потоке, чтобы окно
 * открывалось сразу, а не ждало root. Команды выполняются строго по порядку.
 */
class RootShell {

    private val ui = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private var process: Process? = null
    private var input: BufferedWriter? = null
    private var output: BufferedReader? = null

    init {
        submit {
            val p = ProcessBuilder("su").redirectErrorStream(true).start()
            process = p
            input = p.outputStream.bufferedWriter()
            output = p.inputStream.bufferedReader()
        }
    }

    fun exec(cmd: String) = submit { send(cmd) }

    /** Выполняет cmd и отдаёт её вывод в UI-поток. Нет root — придёт пустой список. */
    fun query(cmd: String, onResult: (List<String>) -> Unit) = submit {
        val lines = ArrayList<String>()
        try {
            send("echo $BEGIN; $cmd; echo $END")
            var started = false
            while (true) {
                val line = output?.readLine() ?: break
                if (line == END) break
                if (started) lines.add(line) else if (line == BEGIN) started = true
            }
        } catch (_: Exception) {
        }
        ui.post { onResult(lines) }
    }

    /** Даёт уже отправленным командам доработать (иначе последние настройки могли бы не записаться). */
    fun close() {
        submit {
            send("exit")
            process?.waitFor()
        }
        io.shutdown()
        ui.removeCallbacksAndMessages(null)
    }

    private fun send(cmd: String) {
        input?.apply { write(cmd); newLine(); flush() }
    }

    private fun submit(job: () -> Unit) {
        if (io.isShutdown) return
        io.execute { try { job() } catch (_: Exception) {} }
    }

    private companion object {
        const val BEGIN = "__qs_begin__"
        const val END = "__qs_end__"
    }
}
