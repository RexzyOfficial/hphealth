package com.rexzy.hphealth

import android.app.Activity
import android.app.ActivityManager
import android.graphics.Color
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var tv: TextView
    private var running = false

    // Satu kali `su`, baca semua file sysfs sekaligus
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
        tv = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            setPadding(48, 96, 48, 48)
            gravity = Gravity.START
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val root = LinearLayout(this).apply {
            setBackgroundColor(Color.parseColor("#101418"))
            addView(ScrollView(this@MainActivity).apply { addView(tv) })
        }
        setContentView(root)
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
        thread {
            val text = buildReport()
            ui.post { tv.text = text }
        }
        ui.postDelayed({ loop() }, 2000)
    }

    private fun readSysfs(): Map<String, String> {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", script))
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out.lines().mapNotNull {
                val i = it.indexOf('=')
                if (i > 0) it.substring(0, i) to it.substring(i + 1).trim() else null
            }.toMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private fun buildReport(): String {
        val d = readSysfs()
        val sb = StringBuilder()
        sb.appendLine("== HP HEALTH ==\n")

        if (d.isEmpty()) {
            sb.appendLine("Akses root gagal / ditolak.")
            sb.appendLine("Kasih izin root di Magisk lalu buka ulang.\n")
        } else {
            val cap = d["capacity"]
            val tempC = d["temp"]?.toDoubleOrNull()?.div(10)
            val volt = d["voltage_now"]?.toDoubleOrNull()?.div(1_000_000)
            val curRaw = d["current_now"]?.toDoubleOrNull()
            val cur = curRaw?.let { if (abs(it) > 20000) it / 1000 else it }
            val cyc = d["battery_cycle"]

            sb.appendLine("-- BATERAI --")
            sb.appendLine("Level   : ${cap ?: "?"}%")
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
        val totalGb = st.totalBytes / 1073741824.0
        val freeGb = st.availableBytes / 1073741824.0
        sb.appendLine("-- STORAGE --")
        sb.appendLine("Sisa    : %.1f / %.1f GB".format(freeGb, totalGb))
        return sb.toString()
    }

    private fun flag(v: Double, warn: Double, hot: Double) =
        when { v >= hot -> "  !! PANAS"; v >= warn -> "  ! hangat"; else -> "" }
}
