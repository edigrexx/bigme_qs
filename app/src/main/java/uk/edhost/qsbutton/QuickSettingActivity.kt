package uk.edhost.qsbutton

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Context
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
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputFilter
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * «Quick Setting»: подсветка (режимы, ползунки, свои пресеты) и переключатели Wi-Fi / Bluetooth /
 * автоповорота (тап — вкл/выкл, удержание — настройки).
 *
 * Режимы делят память с родным пунктом управления: ползунок меняет яркость выбранного режима.
 * Свои пресеты фиксированы: ползунок их не трогает, а переводит в «Ручной».
 */
class QuickSettingActivity : Activity() {

    private lateinit var root: RootShell
    private lateinit var store: PresetStore
    private val handler = Handler(Looper.getMainLooper())

    private var mode = Stock.DAY
    private var current = Light(0, 0)
    private val memory = Array(Stock.DEFAULTS.size) { Stock.DEFAULTS[it] }
    private val unsaved = sortedSetOf<Int>()
    private var touched = false

    private lateinit var coldBar: SeekBar
    private lateinit var warmBar: SeekBar
    private val modeViews = ArrayList<TextView>()
    private lateinit var presetBox: LinearLayout

    private lateinit var wifiIcon: ImageView
    private lateinit var wifiText: TextView
    private lateinit var btIcon: ImageView
    private lateinit var btText: TextView
    private lateinit var rotateIcon: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)

        root = RootShell()
        store = PresetStore(getSharedPreferences("presets", Context.MODE_PRIVATE))
        loadState()

        setContentView(buildUi())
        showLight()
        refreshSelection()
        refreshConnectivity()
        checkHardware()
    }

    // ---------- состояние подсветки ----------

    private fun loadState() {
        mode = Stock.readMode(contentResolver)
        current = Stock.readCurrent(contentResolver)
        for (m in memory.indices) memory[m] = Stock.readMemory(contentResolver, m)

        // Пресет ещё выбран, только если с тех пор ничего не меняли в родной панели.
        val preset = store.items.getOrNull(store.active)
        if (mode != Stock.MANUAL || preset?.light != current) {
            // Там ушли с пресета в другой режим: возвращаем «Ручному» его собственную память.
            if (preset != null && memory[Stock.MANUAL] == preset.light) remember(Stock.MANUAL, store.manual)
            store.active = -1
        }

        if (mode == Stock.OFF) {
            // «Выключена», но свет горит: в родной панели в этом режиме двигали ползунок.
            if (current != Stock.DEFAULTS[Stock.OFF]) mode = Stock.MANUAL
        } else {
            // Память режима разошлась с тем, что горит (так делала версия 1.0): верим тому, что горит.
            remember(mode, current)
        }
    }

    /** Проверяет root и сверяет ползунки с тем, что реально выставлено в драйвере. */
    private fun checkHardware() {
        root.query("id -u; cat ${Stock.COLD_NODE} ${Stock.WARM_NODE}") { out ->
            if (isFinishing || isDestroyed) return@query
            if (out.firstOrNull()?.trim() != "0") {
                Toast.makeText(this, getString(R.string.no_root), Toast.LENGTH_LONG).show()
                finish()
                return@query
            }
            if (unsaved.isNotEmpty()) save()
            val cold = out.getOrNull(1)?.trim()?.toIntOrNull()
            val warm = out.getOrNull(2)?.trim()?.toIntOrNull()
            // 0/0 при ненулевых настройках — экран только что проснулся, свет ещё не зажёгся.
            if (!touched && cold != null && warm != null && cold + warm > 0) {
                val real = Light(Stock.nearestStep(cold), Stock.nearestStep(warm))
                if (real != current) {
                    current = real
                    showLight()
                }
            }
        }
    }

    private fun remember(m: Int, light: Light) {
        if (memory[m] == light) return
        memory[m] = light
        unsaved.add(m)
    }

    private fun selectMode(m: Int) {
        if (store.active != -1) {
            store.active = -1
            remember(Stock.MANUAL, store.manual)
        }
        // «Выключена» всегда значит 0/0, даже если родная панель запомнила для неё другое.
        if (m == Stock.OFF) remember(m, Stock.DEFAULTS[m])
        mode = m
        applyLight(memory[m])
    }

    private fun selectPreset(index: Int) {
        if (store.active == -1) store.manual = memory[Stock.MANUAL]
        store.active = index
        mode = Stock.MANUAL
        val light = store.items[index].light
        remember(Stock.MANUAL, light)
        applyLight(light)
    }

    /** Ползунок или −/+. Запись настроек — отдельно, по отпусканию (save). */
    private fun adjust(light: Light) {
        if (light == current) return
        touched = true
        store.active = -1
        if (mode == Stock.OFF) mode = Stock.MANUAL
        remember(mode, light)
        writeLight(light)
        showLight()
        refreshSelection()
    }

    private fun applyLight(light: Light) {
        touched = true
        writeLight(light)
        showLight()
        refreshSelection()
        save()
    }

    private fun writeLight(light: Light) {
        current = light
        root.exec("echo ${Stock.HW[light.cold]} > ${Stock.COLD_NODE}; echo ${Stock.HW[light.warm]} > ${Stock.WARM_NODE}")
    }

    private fun save() {
        root.exec(Stock.saveCommand(mode, current, unsaved.associateWith { memory[it] }))
        unsaved.clear()
    }

    private fun confirmReset() {
        dialog()
            .setMessage(R.string.reset_confirm)
            .setPositiveButton(R.string.reset) { _, _ ->
                val presetActive = store.active != -1
                if (presetActive) store.manual = Stock.DEFAULTS[Stock.MANUAL]
                for (m in memory.indices) {
                    if (!(presetActive && m == Stock.MANUAL)) remember(m, Stock.DEFAULTS[m])
                }
                applyLight(memory[mode])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- свои пресеты ----------

    private fun addPreset() {
        val existing = store.items.indexOfFirst { it.light == current }
        if (existing != -1) {
            Toast.makeText(this, getString(R.string.preset_exists, store.items[existing].name), Toast.LENGTH_SHORT).show()
            selectPreset(existing)
            return
        }
        val name = (1..PresetStore.MAX + 1).map { getString(R.string.preset_name, it) }
            .first { n -> store.items.none { it.name == n } }
        store.items.add(UserPreset(name, current))
        store.save()
        selectPreset(store.items.size - 1)
    }

    private fun editPreset(index: Int) {
        val preset = store.items[index]
        val actions = ArrayList<Pair<String, () -> Unit>>()
        if (preset.light != current) {
            actions.add(getString(R.string.preset_overwrite, current.cold, current.warm) to {
                store.items[index] = preset.copy(light = current)
                store.save()
                selectPreset(index)
            })
        }
        actions.add(getString(R.string.preset_rename) to { renamePreset(index) })
        actions.add(getString(R.string.preset_delete) to { deletePreset(index) })
        dialog()
            .setTitle(preset.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    private fun renamePreset(index: Int) {
        val edit = EditText(this).apply {
            setText(store.items[index].name)
            setTextColor(Color.BLACK)
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(20))
            selectAll()
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(edit)
        }
        val d = dialog()
            .setTitle(R.string.preset_rename)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = edit.text.toString().trim()
                if (name.isNotEmpty()) {
                    store.items[index] = store.items[index].copy(name = name)
                    store.save()
                    refreshSelection()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        d.show()
        edit.requestFocus()
    }

    /** Яркость не меняем: если удалили выбранный пресет, его значения остаются в «Ручном». */
    private fun deletePreset(index: Int) {
        val active = store.active
        store.items.removeAt(index)
        store.save()
        store.active = if (active == index) -1 else if (active > index) active - 1 else active
        refreshSelection()
    }

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)

    // ---------- UI ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val frame = FrameLayout(this).apply {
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

        // Режимы: 3 + 2 и сброс, как в родной панели.
        card.addView(modeRow(0, 3))
        card.addView(modeRow(3, 5))

        // Холодный (солнце) сверху, тёплый (термометр) снизу — как в родной панели.
        coldBar = makeBar { adjust(current.copy(cold = it)) }
        card.addView(sliderRow(R.drawable.ic_sun, coldBar) { adjust(current.copy(cold = (current.cold + it).coerceIn(0, Stock.MAX))) })
        warmBar = makeBar { adjust(current.copy(warm = it)) }
        card.addView(sliderRow(R.drawable.ic_warmth, warmBar) { adjust(current.copy(warm = (current.warm + it).coerceIn(0, Stock.MAX))) })

        presetBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        card.addView(presetBox)

        // В альбомной ориентации карточка выше экрана — пусть прокручивается.
        frame.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(card)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM
                setMargins(dp(10), dp(10), dp(10), dp(10))
            }
        })
        return frame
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

    private fun modeRow(from: Int, to: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }
        for (m in from until to) {
            val chip = modeChip(getString(MODES[m].label), MODES[m].iconNormal) { selectMode(m) }
            modeViews.add(chip)
            row.addView(chip)
        }
        if (to == MODES.size) row.addView(modeChip(getString(R.string.reset), R.drawable.ic_reset) { confirmReset() })
        return row
    }

    private fun modeChip(label: String, iconRes: Int, onTap: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(Color.BLACK)
        compoundDrawablePadding = dp(2)
        setCompoundDrawablesWithIntrinsicBounds(0, iconRes, 0, 0)
        isClickable = true
        setPadding(dp(2), dp(8), dp(2), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onTap() }
    }

    private fun rebuildPresets() {
        presetBox.removeAllViews()

        presetBox.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(2), 0, dp(2), dp(6))
            addView(caption(getString(R.string.my_presets), 14f).apply {
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (store.items.isNotEmpty()) addView(caption(getString(R.string.my_presets_hint), 12f))
        })

        if (store.items.isEmpty()) {
            presetBox.addView(presetTile(getString(R.string.preset_add_first), null, false).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
                setOnClickListener { addPreset() }
            })
            return
        }

        val tiles = ArrayList<View>()
        store.items.forEachIndexed { i, p ->
            tiles.add(presetTile(p.name, "${p.light.cold} / ${p.light.warm}", i == store.active).apply {
                setOnClickListener { selectPreset(i) }
                setOnLongClickListener { editPreset(i); true }
            })
        }
        if (tiles.size < PresetStore.MAX) {
            tiles.add(presetTile(getString(R.string.preset_add), null, false).apply { setOnClickListener { addPreset() } })
        }
        for (rowTiles in tiles.chunked(3)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 3) {
                row.addView(rowTiles.getOrNull(col) ?: View(this), LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    setMargins(if (col == 0) 0 else dp(4), dp(3), if (col == 2) 0 else dp(4), dp(3))
                })
            }
            presetBox.addView(row)
        }
    }

    private fun presetTile(title: String, values: String?, selected: Boolean): LinearLayout {
        val fg = if (selected) Color.WHITE else Color.BLACK
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(6), 0, dp(6), 0)
            background = GradientDrawable().apply {
                setColor(if (selected) Color.BLACK else Color.WHITE)
                setStroke(dp(1), Color.BLACK)
                cornerRadius = dp(10).toFloat()
            }
            addView(caption(title, 13f, fg).apply {
                gravity = Gravity.CENTER
                if (values != null) setTypeface(null, Typeface.BOLD)
            })
            if (values != null) addView(caption(values, 12f, fg).apply { gravity = Gravity.CENTER })
        }
    }

    private fun caption(label: String, size: Float, color: Int = Color.BLACK) = TextView(this).apply {
        text = label
        textSize = size
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun sliderRow(iconRes: Int, bar: SeekBar, onStep: (Int) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        row.addView(ImageView(this).apply { setImageResource(iconRes) })
        row.addView(stepButton(R.drawable.ic_minus) { onStep(-1); save() })
        bar.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(bar)
        row.addView(stepButton(R.drawable.ic_plus) { onStep(1); save() })
        return row
    }

    private fun stepButton(iconRes: Int, onClick: () -> Unit): View = ImageView(this).apply {
        setImageResource(iconRes)
        isClickable = true
        setPadding(dp(10), dp(10), dp(10), dp(10))
        setOnClickListener { onClick() }
    }

    private fun makeBar(onDrag: (Int) -> Unit): SeekBar = SeekBar(this).apply {
        max = Stock.MAX
        progressDrawable = makeTrack()
        thumb = ValueThumb()
        thumbOffset = 0
        setBackgroundColor(Color.TRANSPARENT)
        minimumHeight = dp(50)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) onDrag(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) = save()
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

    private fun showLight() {
        for ((bar, step) in listOf(coldBar to current.cold, warmBar to current.warm)) {
            bar.progress = step
            (bar.thumb as ValueThumb).value = step
            bar.invalidate()
        }
    }

    /** Подсвечивает выбранный режим или пресет. E-ink не любит лишних перерисовок, поэтому только при смене. */
    private fun refreshSelection() {
        val shown = Triple(mode, store.active, store.items.toList())
        if (shown == shownSelection) return
        shownSelection = shown
        modeViews.forEachIndexed { m, view ->
            val sel = store.active == -1 && m == mode
            view.setCompoundDrawablesWithIntrinsicBounds(0, if (sel) MODES[m].iconChecked else MODES[m].iconNormal, 0, 0)
            view.setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
        }
        rebuildPresets()
    }
    private var shownSelection: Triple<Int, Int, List<UserPreset>>? = null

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
        root.exec("svc wifi ${if (wifiOn()) "disable" else "enable"}")
        refreshLater(1500, 5000)
    }

    private fun toggleBt() {
        root.exec("svc bluetooth ${if (btOn()) "disable" else "enable"}")
        refreshLater(1500, 4000)
    }

    private fun toggleRotate() {
        root.exec("settings put system accelerometer_rotation ${if (rotateOn()) 0 else 1}")
        refreshLater(400)
    }

    private fun refreshLater(vararg delays: Long) {
        for (d in delays) handler.postDelayed({ refreshConnectivity() }, d)
    }

    private fun wifiOn() = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled

    private fun btOn() = BluetoothAdapter.getDefaultAdapter()?.isEnabled == true

    private fun rotateOn() = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
        finish()
    }

    private fun refreshConnectivity() {
        val wifi = wifiOn()
        wifiIcon.setImageResource(if (wifi) R.drawable.ic_wifi_on else R.drawable.ic_wifi_off)
        if (wifi) showSsid() else wifiText.text = getString(R.string.label_wifi)
        btIcon.setImageResource(if (btOn()) R.drawable.ic_bt_on else R.drawable.ic_bt_off)
        rotateIcon.setImageResource(if (rotateOn()) R.drawable.ic_rotate_on else R.drawable.ic_rotate_off)
    }

    /** Имя сети берём из dumpsys: обычным приложениям Android отдаёт его только с доступом к геолокации. */
    private fun showSsid() {
        root.query("dumpsys wifi | grep -m1 'mWifiInfo SSID:'") { out ->
            if (isDestroyed) return@query
            val ssid = out.firstOrNull().orEmpty().substringAfter('"', "").substringBefore('"')
            wifiText.text = if (ssid.isBlank() || !wifiOn()) getString(R.string.label_wifi) else ssid
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        root.close()
    }

    private class Mode(val label: Int, val iconNormal: Int, val iconChecked: Int)

    private companion object {
        /** Порядок совпадает с номерами режимов в Stock. */
        val MODES = listOf(
            Mode(R.string.preset_off, R.drawable.ic_off, R.drawable.ic_off_on),
            Mode(R.string.preset_day, R.drawable.ic_day, R.drawable.ic_day_on),
            Mode(R.string.preset_night, R.drawable.ic_night, R.drawable.ic_night_on),
            Mode(R.string.preset_evening, R.drawable.ic_bed, R.drawable.ic_bed_on),
            Mode(R.string.preset_manual, R.drawable.ic_manual, R.drawable.ic_manual_on)
        )
    }
}
