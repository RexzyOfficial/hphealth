package com.rexzy.hphealth

import android.app.Activity
import android.app.ActivityManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var tv: TextView
    private lateinit var logTv: TextView
    private lateinit var boostPanel: LinearLayout
    private val boostButtons = mutableListOf<Button>()
    private var running = false
    private var showBoost = false
    private var busy = false

    private val script = """
        cd /sys/class/power_supply/battery
        for f in capacity temp voltage_now current_now battery_cycle health status; do
          echo "${'$'}f=${'$'}(cat ${'$'}f 2>/dev/null)"
        done
        for z in /sys/class/thermal/thermal_zone*; do
          echo "tz_${'$'}(cat ${'$'}z/type 2>/dev/null)=${'$'}(cat ${'$'}z/temp 2>/dev/null)"
        done
    """.trimIndent()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 72, 24, 0)
        }
        val tabMon = tabButton("Monitor") { setTab(false) }
        val tabBoost = tabButton("Boost") { setTab(true) }
        tabs.addView(tabMon, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(tabBoost, LinearLayout.LayoutParams(0, -2, 1f))

        tv = mono(17f)
        logTv = mono(14f).apply { text = "Pilih aksi di atas.\n" }

        boostPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = android.view.View.GONE
        }
        addBoost("Bersihin cache semua app", 60) {
            "rm -rf /data/data/*/cache/* /data/data/*/code_cache/* /sdcard/Android/data/*/cache/* 2>&1; echo selesai"
        }
        addBoost("Optimasi app (lama, maks 10 menit)", 600) { "cmd package compile -m speed-profile -a" }
        addBoost("TRIM storage", 120) { "sm fstrim; echo selesai" }
        addBoost("Animasi cepat 0.5x") {
            "settings put global window_animation_scale 0.5; " +
            "settings put global transition_animation_scale 0.5; " +
            "settings put global animator_duration_scale 0.5; echo selesai"
        }
        addBoost("Animasi normal 1x") {
            "settings put global window_animation_scale 1; " +
            "settings put global transition_animation_scale 1; " +
            "settings put global animator_duration_scale 1; echo selesai"
        }
        boostPanel.addView(logTv)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 48)
            addView(tv)
            addView(boostPanel)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#101418"))
            addView(tabs)
            addView(ScrollView(this@MainActivity).apply { addView(content) })
        }
        setContentView(root)
    }

    private fun mono(size: Float) = TextView(this).apply {
        textSize = size
        setTextColor(Color.WHITE)
        setPadding(24, 24, 24, 24)
        typeface = Typeface.MONOSPACE
    }

    private fun tabButton(label: String, onClick: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { onClick() } }

    private fun setTab(boost: Boolean) {
        showBoost = boost
        tv.visibility = if (boost) android.view.View.GONE else android.view.View.VISIBLE
        boostPanel.visibility = if (boost) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun addBoost(label: String, timeout: Long = 30, cmd: () -> String) {
        val b = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { runBoost(label, cmd(), timeout) }
        }
        boostButtons.add(b)
        boostPanel.addView(b)
    }

    private fun runBoost(label: String, cmd: String, timeout: Long) {
        if (busy) return
        busy = true
        boostButtons.forEach { it.isEnabled = false }
        val before = freeGb()
        logTv.text = "Jalan: $label ...\nJangan tutup app.\n"
        thread {
            val out = runSu(cmd, timeout).trim().ifEmpty { "(tanpa output)" }
            val after = freeGb()
            ui.post {
                logTv.text = "$label\n\n$out\n\nStorage sisa: %.2f GB -> %.2f GB".format(before, after)
                boostButtons.forEach { it.isEnabled = true }
                busy = false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        running = true
        loop()
    }

    override fun onPause() {
        super.onPause()
        running = false
    }

    private fun loop() {
        if (!running) return
        if (!showBoost) {
            thread {
                val text = buildReport()
                ui.post { tv.text = text }
            }
        }
        ui.postDelayed({ loop() }, 2000)
    }

    private fun runSu(cmd: String, timeoutSec: Long = 30): String {
        return try {
            val p = ProcessBuilder("su", "-c", "unset LD_PRELOAD LD_LIBRARY_PATH; $cmd")
                .redirectErrorStream(true).start()
            val sb = StringBuffer()
            val reader = thread {
                try { p.inputStream.bufferedReader().forEachLine { sb.appendLine(it) } } catch (_: Exception) {}
            }
            val done = p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) {
                p.destroyForcibly()
                sb.appendLine("\n[TIMEOUT ${timeoutSec}s] perintah dihentikan.")
            }
            reader.join(1000)
            sb.toString()
        } catch (e: Exception) {
            "Gagal: ${e.message}"
        }
    }

    private fun readSysfs(): Map<String, String> {
        val out = runSu(script)
        return out.lines().mapNotNull {
            val i = it.indexOf('=')
            if (i > 0) it.substring(0, i) to it.substring(i + 1).trim() else null
        }.toMap()
    }

    private fun freeGb(): Double =
        StatFs(Environment.getDataDirectory().path).availableBytes / 1073741824.0

    private fun buildReport(): String {
        val d = readSysfs()
        val sb = StringBuilder()
        sb.appendLine("== HP HEALTH ==\n")

        if (d.isEmpty()) {
            sb.appendLine("Akses root gagal / ditolak.")
            sb.appendLine("Kasih izin root di Magisk lalu buka ulang.\n")
        } else {
            val tempC = d["temp"]?.toDoubleOrNull()?.div(10)
            val volt = d["voltage_now"]?.toDoubleOrNull()?.div(1_000_000)
            val curRaw = d["current_now"]?.toDoubleOrNull()
            val cur = curRaw?.let { if (abs(it) > 20000) it / 1000 else it }
            val cyc = d["battery_cycle"]

            sb.appendLine("-- BATERAI --")
            sb.appendLine("Level   : ${d["capacity"] ?: "?"}%")
            sb.appendLine("Status  : ${d["status"] ?: "?"}")
            sb.appendLine("Health  : ${d["health"] ?: "?"}")
            sb.appendLine("Suhu    : ${tempC?.let { "%.1f".format(it) + "°C" + flag(it, 40.0, 45.0) } ?: "?"}")
            sb.appendLine("Voltase : ${volt?.let { "%.3f V".format(it) } ?: "?"}")
            sb.appendLine("Arus    : ${cur?.let { "%.0f mA".format(it) } ?: "?"}")
            sb.appendLine("Siklus  : ${cyc ?: "?"}${cyc?.toIntOrNull()?.let { if (it > 800) "  (sudah tinggi)" else "" } ?: ""}")
            sb.appendLine()

            sb.appendLine("-- SUHU --")
            d.filterKeys { it.startsWith("tz_") }.forEach { (k, v) ->
                val c = v.toDoubleOrNull()?.div(1000)
                sb.appendLine("%-8s: %s".format(k.removePrefix("tz_"), c?.let { "%.1f°C".format(it) + flag(it, 60.0, 75.0) } ?: "?"))
            }
            sb.appendLine()
        }

        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val totalMb = mi.totalMem / 1048576
        val usedMb = totalMb - mi.availMem / 1048576
        sb.appendLine("-- RAM --")
        sb.appendLine("Terpakai: $usedMb / $totalMb MB (${usedMb * 100 / totalMb}%)\n")

        val st = StatFs(Environment.getDataDirectory().path)
        sb.appendLine("-- STORAGE --")
        sb.appendLine("Sisa    : %.1f / %.1f GB".format(st.availableBytes / 1073741824.0, st.totalBytes / 1073741824.0))
        return sb.toString()
    }

    private fun flag(v: Double, warn: Double, hot: Double) =
        when { v >= hot -> "  !! PANAS"; v >= warn -> "  ! hangat"; else -> "" }
}
