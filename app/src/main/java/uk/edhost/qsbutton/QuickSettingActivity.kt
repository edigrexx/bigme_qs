package uk.edhost.qsbutton

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.DataOutputStream
import kotlin.math.abs

/**
 * V2 «Quick Setting»: то же управление подсветкой, что и «Шторка» (TriggerActivity),
 * плюс сверху быстрые переключатели Wi-Fi и Bluetooth (тап — вкл/выкл, удержание — настройки).
 * Старый вариант (TriggerActivity) оставлен без изменений как запасной.
 */
class QuickSettingActivity : Activity() {

    private var su: Process? = null
    private var suOut: DataOutputStream? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var coldBar: SeekBar
    private lateinit var warmBar: SeekBar
    private lateinit var coldThumb: ValueThumb
    private lateinit var warmThumb: ValueThumb
    private val presetViews = ArrayList<TextView>()

    private lateinit var wifiIcon: ImageView
    private lateinit var wifiText: TextView
    private lateinit var btIcon: ImageView
    private lateinit var btText: TextView
    private lateinit var rotateIcon: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)

        if (!hasRoot()) {
            Toast.makeText(this, getString(R.string.no_root), Toast.LENGTH_LONG).show()
            finish()
            return
        }

        setContentView(buildUi())

        setBar(coldBar, coldThumb, COLD_NODE, nearestIndex(readNode(COLD_NODE)), persist = false)
        setBar(warmBar, warmThumb, WARM_NODE, nearestIndex(readNode(WARM_NODE)), persist = false)
        highlightPreset()
        refreshConnectivity()
    }

    // ---------- UI ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { finish() }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(20), dp(14), dp(20), dp(22))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(3), Color.BLACK)
                cornerRadius = dp(24).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM
                setMargins(dp(10), dp(10), dp(10), dp(10))
            }
        }

        // Хват сверху.
        card.addView(View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.BLACK); cornerRadius = dp(3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(12)
            }
        })

        // Ряд Wi-Fi / Bluetooth.
        card.addView(connectivityRow())

        // Пресеты 3 + 2.
        card.addView(presetRow(0, 3))
        card.addView(presetRow(3, 5))

        // Тёплый (солнце) сверху, Холодный (луна) снизу — как в оригинале.
        warmBar = makeBar()
        warmThumb = warmBar.tag as ValueThumb
        card.addView(sliderRow(R.drawable.ic_sun, warmBar, warmThumb, WARM_NODE))

        coldBar = makeBar()
        coldThumb = coldBar.tag as ValueThumb
        card.addView(sliderRow(R.drawable.ic_moon, coldBar, coldThumb, COLD_NODE))

        root.addView(card)
        return root
    }

    // ----- connectivity row -----

    private fun connectivityRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(8))
        }

        val wifi = pill(R.drawable.ic_wifi_off, getString(R.string.label_wifi), { toggleWifi() }, { openSettings(Settings.ACTION_WIFI_SETTINGS) })
        wifiIcon = wifi.second; wifiText = wifi.third
        (wifi.first.layoutParams as LinearLayout.LayoutParams).apply { rightMargin = dp(7) }

        val bt = pill(R.drawable.ic_bt_off, getString(R.string.label_bt), { toggleBt() }, { openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) })
        btIcon = bt.second; btText = bt.third
        (bt.first.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = dp(7); rightMargin = dp(7) }

        row.addView(wifi.first)
        row.addView(bt.first)
        row.addView(rotatePill())
        return row
    }

    /** Компактная плашка «только иконка» для авто-поворота (тап = вкл/выкл, удержание = настройки экрана). */
    private fun rotatePill(): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = resources.getDrawable(R.drawable.pill_round, null)
            isClickable = true
            isLongClickable = true
            contentDescription = getString(R.string.label_rotate)
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
            setOnClickListener { toggleRotate() }
            setOnLongClickListener { openSettings(Settings.ACTION_DISPLAY_SETTINGS); true }
        }
        rotateIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_rotate_off)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        }
        container.addView(rotateIcon)
        return container
    }

    /** Плашка: фон-капсула + иконка + название со стрелкой. Тап = onTap, удержание = onHold. */
    private fun pill(iconRes: Int, label: String, onTap: () -> Unit, onHold: () -> Unit): Triple<View, ImageView, TextView> {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = resources.getDrawable(R.drawable.pill_round, null)
            isClickable = true
            isLongClickable = true
            setPadding(dp(8), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
            setOnClickListener { onTap() }
            setOnLongClickListener { onHold(); true }
        }
        val icon = ImageView(this).apply {
            setImageResource(iconRes)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        }
        val text = TextView(this).apply {
            text = label
            setTextColor(Color.BLACK)
            textSize = 14f
            maxLines = 2
            gravity = Gravity.CENTER_VERTICAL
            setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_next, 0)
            compoundDrawablePadding = dp(4)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(6) }
        }
        container.addView(icon)
        container.addView(text)
        return Triple(container, icon, text)
    }

    private fun presetRow(from: Int, to: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }
        for (i in from until from + 3) {
            if (i < to && i < PRESETS.size) {
                val p = PRESETS[i]
                val chip = TextView(this).apply {
                    text = getString(p.label)
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTextColor(Color.BLACK)
                    compoundDrawablePadding = dp(2)
                    setCompoundDrawablesWithIntrinsicBounds(0, p.iconNormal, 0, 0)
                    isClickable = true
                    setPadding(dp(2), dp(8), dp(2), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { applyPreset(p) }
                }
                presetViews.add(chip)
                row.addView(chip)
            } else {
                row.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                })
            }
        }
        return row
    }

    private fun sliderRow(iconRes: Int, bar: SeekBar, thumb: ValueThumb, node: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        row.addView(ImageView(this).apply { setImageResource(iconRes) })
        row.addView(stepButton(R.drawable.ic_minus) { setBar(bar, thumb, node, bar.progress - 1) })
        bar.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(bar)
        row.addView(stepButton(R.drawable.ic_plus) { setBar(bar, thumb, node, bar.progress + 1) })
        return row
    }

    private fun stepButton(iconRes: Int, onClick: () -> Unit): View = ImageView(this).apply {
        setImageResource(iconRes)
        isClickable = true
        setPadding(dp(10), dp(10), dp(10), dp(10))
        setOnClickListener { onClick() }
    }

    private fun makeBar(): SeekBar = SeekBar(this).apply {
        max = WARM_LIGHT_BW.size - 1
        val t = ValueThumb()
        tag = t
        progressDrawable = makeTrack()
        thumb = t
        thumbOffset = 0
        setBackgroundColor(Color.TRANSPARENT)
        minimumHeight = dp(50)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    t.value = progress
                    sb.invalidate()
                    val node = if (sb === coldBar) COLD_NODE else WARM_NODE
                    writeNode(node, WARM_LIGHT_BW[progress])
                    highlightPreset()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {
                persistSettings(coldBar.progress, warmBar.progress)
            }
        })
    }

    private fun makeTrack(): LayerDrawable {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE; cornerRadius = dp(2).toFloat(); setColor(Color.BLACK)
        }
        val fillShape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE; cornerRadius = dp(4).toFloat(); setColor(Color.BLACK)
        }
        val fill = ClipDrawable(fillShape, Gravity.LEFT, ClipDrawable.HORIZONTAL)
        val layer = LayerDrawable(arrayOf<Drawable>(bg, fill))
        layer.setId(0, android.R.id.background)
        layer.setId(1, android.R.id.progress)
        layer.setLayerHeight(0, dp(3)); layer.setLayerGravity(0, Gravity.CENTER_VERTICAL)
        layer.setLayerHeight(1, dp(8)); layer.setLayerGravity(1, Gravity.CENTER_VERTICAL)
        return layer
    }

    private fun setBar(bar: SeekBar, thumb: ValueThumb, node: String, idx: Int, persist: Boolean = true) {
        val v = idx.coerceIn(0, WARM_LIGHT_BW.size - 1)
        bar.progress = v
        thumb.value = v
        bar.invalidate()
        writeNode(node, WARM_LIGHT_BW[v])
        if (persist) persistSettings(coldBar.progress, warmBar.progress)
        highlightPreset()
    }

    private fun applyPreset(p: Preset) {
        if (!p.applies) return
        setBar(coldBar, coldThumb, COLD_NODE, p.cold, persist = false)
        setBar(warmBar, warmThumb, WARM_NODE, p.warm, persist = false)
        persistSettings(p.cold, p.warm)
        highlightPreset()
    }

    private fun highlightPreset() {
        val cold = coldBar.progress
        val warm = warmBar.progress
        var matched = PRESETS.indexOfFirst { it.applies && it.cold == cold && it.warm == warm }
        if (matched == -1) matched = PRESETS.indexOfFirst { !it.applies }
        for (i in presetViews.indices) {
            val sel = i == matched
            presetViews[i].setCompoundDrawablesWithIntrinsicBounds(
                0, if (sel) PRESETS[i].iconChecked else PRESETS[i].iconNormal, 0, 0
            )
            presetViews[i].setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private inner class ValueThumb : Drawable() {
        var value: Int = 0
        private val size = dp(26)
        private val ring = dp(2).toFloat()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = ring
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textAlign = Paint.Align.CENTER
            textSize = dp(13).toFloat(); typeface = Typeface.DEFAULT_BOLD
        }
        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size
        override fun draw(canvas: Canvas) {
            val b = bounds
            val cx = b.exactCenterX(); val cy = b.exactCenterY()
            val r = size / 2f - ring
            canvas.drawCircle(cx, cy, r, fill)
            canvas.drawCircle(cx, cy, r, stroke)
            val ty = cy - (text.descent() + text.ascent()) / 2f
            canvas.drawText(value.toString(), cx, ty, text)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    // ---------- connectivity logic (root) ----------

    private fun toggleWifi() {
        val on = readGlobal("wifi_on") != "0"
        suExec("svc wifi ${if (on) "disable" else "enable"}")
        handler.postDelayed({ refreshConnectivity() }, 1500)
    }

    private fun toggleBt() {
        val on = readGlobal("bluetooth_on") != "0"
        suExec("svc bluetooth ${if (on) "disable" else "enable"}")
        handler.postDelayed({ refreshConnectivity() }, 1500)
    }

    private fun toggleRotate() {
        val on = readSystem("accelerometer_rotation") == "1"
        suExec("settings put system accelerometer_rotation ${if (on) 0 else 1}")
        handler.postDelayed({ refreshConnectivity() }, 400)
    }

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
        finish()
    }

    private fun refreshConnectivity() {
        val wifiOn = readGlobal("wifi_on") != "0"
        wifiIcon.setImageResource(if (wifiOn) R.drawable.ic_wifi_on else R.drawable.ic_wifi_off)
        wifiText.text = if (wifiOn) (wifiSsid() ?: getString(R.string.label_wifi)) else getString(R.string.label_wifi)

        val btOn = readGlobal("bluetooth_on") != "0"
        btIcon.setImageResource(if (btOn) R.drawable.ic_bt_on else R.drawable.ic_bt_off)
        btText.text = getString(R.string.label_bt)

        val rotateOn = readSystem("accelerometer_rotation") == "1"
        rotateIcon.setImageResource(if (rotateOn) R.drawable.ic_rotate_on else R.drawable.ic_rotate_off)
    }

    private fun readGlobal(key: String): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "settings get global $key"))
            val s = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            s
        } catch (e: Exception) {
            "0"
        }
    }

    private fun readSystem(key: String): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "settings get system $key"))
            val s = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            s
        } catch (e: Exception) {
            "0"
        }
    }

    /** Имя текущей Wi-Fi-сети из dumpsys (или null). */
    private fun wifiSsid(): String? {
        return try {
            val p = Runtime.getRuntime().exec(
                arrayOf("su", "-c", "dumpsys wifi | grep -m1 'mWifiInfo SSID:'")
            )
            val line = p.inputStream.bufferedReader().readText()
            p.waitFor()
            val start = line.indexOf('"')
            val end = line.indexOf('"', start + 1)
            if (start in 0 until end) {
                val ssid = line.substring(start + 1, end)
                if (ssid.isBlank() || ssid.contains("unknown", true)) null else ssid
            } else null
        } catch (e: Exception) {
            null
        }
    }

    // ---------- root ----------

    private fun hasRoot(): Boolean {
        return try {
            su = Runtime.getRuntime().exec("su")
            suOut = DataOutputStream(su!!.outputStream)
            suOut!!.writeBytes("id\n")
            suOut!!.flush()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun suExec(cmd: String) {
        val out = suOut ?: return
        try {
            out.writeBytes("$cmd\n")
            out.flush()
        } catch (_: Exception) {}
    }

    private fun writeNode(node: String, value: Int) {
        suExec("echo $value > $node")
    }

    private fun persistSettings(coldIdx: Int, warmIdx: Int) {
        val out = suOut ?: return
        val coldHw = WARM_LIGHT_BW[coldIdx]
        val warmHw = WARM_LIGHT_BW[warmIdx]
        try {
            out.writeBytes("settings put system ColdValue $coldIdx\n")
            out.writeBytes("settings put system WarmValue $warmIdx\n")
            out.writeBytes("settings put system screen_brightness_cold $coldHw\n")
            out.writeBytes("settings put system screen_brightness_warm $warmHw\n")
            out.writeBytes("settings put system LightMode 4\n")
            out.flush()
        } catch (_: Exception) {}
    }

    private fun readNode(node: String): Int {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat $node"))
            val s = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            s.toIntOrNull() ?: 0
        } catch (e: Exception) {
            0
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        try {
            suOut?.writeBytes("exit\n")
            suOut?.flush()
            suOut?.close()
        } catch (_: Exception) {}
        try { su?.destroy() } catch (_: Exception) {}
    }

    companion object {
        private const val COLD_NODE =
            "/sys/devices/platform/11009000.i2c2/i2c-2/2-0036/lm3630a_cold_light"
        private const val WARM_NODE =
            "/sys/devices/platform/11009000.i2c2/i2c-2/2-0036/lm3630a_warm_light"

        private val WARM_LIGHT_BW = intArrayOf(
            0, 10, 20, 30, 40, 50, 60, 70, 80, 90,
            102, 108, 114, 120, 126, 132, 138, 144, 150, 156,
            162, 168, 174, 175, 177, 178, 178, 179, 180, 181,
            182, 183, 184, 185, 186, 187, 188
        )

        private fun nearestIndex(hw: Int): Int {
            var best = 0
            var bestDiff = Int.MAX_VALUE
            for (i in WARM_LIGHT_BW.indices) {
                val d = abs(WARM_LIGHT_BW[i] - hw)
                if (d < bestDiff) { bestDiff = d; best = i }
            }
            return best
        }

        private data class Preset(
            val label: Int, val iconNormal: Int, val iconChecked: Int,
            val cold: Int, val warm: Int, val applies: Boolean = true
        )

        private val PRESETS = listOf(
            Preset(R.string.preset_off, R.drawable.ic_off, R.drawable.ic_off_on, 0, 0),
            Preset(R.string.preset_day, R.drawable.ic_day, R.drawable.ic_day_on, 22, 0),
            Preset(R.string.preset_night, R.drawable.ic_night, R.drawable.ic_night_on, 20, 10),
            Preset(R.string.preset_evening, R.drawable.ic_bed, R.drawable.ic_bed_on, 15, 10),
            Preset(R.string.preset_manual, R.drawable.ic_manual, R.drawable.ic_manual_on, -1, -1, applies = false)
        )
    }
}
