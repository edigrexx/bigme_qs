package uk.edhost.qsbutton

import android.content.ContentResolver
import android.content.SharedPreferences
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Пара «холодный / тёплый» в шагах ползунка (0..36). */
data class Light(val cold: Int, val warm: Int)

/** Свой пресет: фиксированный снимок яркости. */
data class UserPreset(val name: String, val light: Light)

/**
 * Режимы и ключи родного пункта управления (xMenu 1.1.3, прошивка 20260720). Он хранит яркость
 * каждого режима отдельно и ПРИМЕНЯЕТ её при каждом своём открытии, поэтому писать надо в те же ключи.
 */
object Stock {
    const val OFF = 0
    const val DAY = 1
    const val NIGHT = 2
    const val EVENING = 3
    const val MANUAL = 4

    private val KEYS = arrayOf("LightOff", "LightDay", "LightNight", "LightBed", "LightUser")

    /** Значения, которые ставит родная кнопка «Restore default». */
    val DEFAULTS = listOf(Light(0, 0), Light(24, 0), Light(20, 10), Light(15, 10), Light(24, 0))

    const val COLD_NODE = "/sys/devices/platform/11009000.i2c2/i2c-2/2-0036/lm3630a_cold_light"
    const val WARM_NODE = "/sys/devices/platform/11009000.i2c2/i2c-2/2-0036/lm3630a_warm_light"

    /** Шаг ползунка -> значение драйвера (LightUtils.warmLightBW). */
    val HW = intArrayOf(
        0, 10, 20, 30, 40, 50, 60, 70, 80, 90,
        102, 108, 114, 120, 126, 132, 138, 144, 150, 156,
        162, 168, 174, 175, 176, 177, 178, 179, 180, 181,
        182, 183, 184, 185, 186, 187, 188
    )
    val MAX = HW.size - 1

    fun nearestStep(hw: Int): Int = HW.indices.minByOrNull { abs(HW[it] - hw) } ?: 0

    fun readMode(cr: ContentResolver): Int =
        Settings.System.getInt(cr, "LightMode", DAY).coerceIn(OFF, MANUAL)

    fun readCurrent(cr: ContentResolver) = Light(
        step(cr, "ColdValue", DEFAULTS[DAY].cold), step(cr, "WarmValue", DEFAULTS[DAY].warm)
    )

    fun readMemory(cr: ContentResolver, mode: Int) = Light(
        step(cr, KEYS[mode] + "_Brightness", DEFAULTS[mode].cold),
        step(cr, KEYS[mode] + "_ColorTemp", DEFAULTS[mode].warm)
    )

    /** LightMode пишем последним: открытая родная панель по его изменению перечитывает память режима. */
    fun saveCommand(mode: Int, current: Light, memory: Map<Int, Light>): String {
        val values = LinkedHashMap<String, Int>()
        for ((m, light) in memory) {
            values[KEYS[m] + "_Brightness"] = light.cold
            values[KEYS[m] + "_ColorTemp"] = light.warm
        }
        values["ColdValue"] = current.cold
        values["WarmValue"] = current.warm
        values["screen_brightness_cold"] = HW[current.cold]
        values["screen_brightness_warm"] = HW[current.warm]
        values["LightMode"] = mode
        return values.entries.joinToString("; ") { "settings put system ${it.key} ${it.value}" }
    }

    private fun step(cr: ContentResolver, key: String, def: Int) =
        Settings.System.getInt(cr, key, def).coerceIn(0, MAX)
}

/** Свои пресеты. Для родной панели выбранный пресет — это режим «Ручной» с его значениями. */
class PresetStore(private val prefs: SharedPreferences) {

    val items: MutableList<UserPreset> = load()

    /** Номер выбранного пресета или -1. */
    var active: Int
        get() = prefs.getInt("active", -1)
        set(v) = prefs.edit().putInt("active", v).apply()

    /** Память «Ручного», отложенная на время, пока выбран пресет. */
    var manual: Light
        get() = Light(prefs.getInt("manual_cold", 0), prefs.getInt("manual_warm", 0))
        set(v) = prefs.edit().putInt("manual_cold", v.cold).putInt("manual_warm", v.warm).apply()

    fun save() {
        val json = JSONArray()
        for (p in items) {
            json.put(JSONObject().put("name", p.name).put("cold", p.light.cold).put("warm", p.light.warm))
        }
        prefs.edit().putString("presets", json.toString()).apply()
    }

    private fun load(): MutableList<UserPreset> {
        val list = ArrayList<UserPreset>()
        try {
            val json = JSONArray(prefs.getString("presets", "[]"))
            for (i in 0 until json.length()) {
                val o = json.getJSONObject(i)
                val light = Light(o.getInt("cold").coerceIn(0, Stock.MAX), o.getInt("warm").coerceIn(0, Stock.MAX))
                list.add(UserPreset(o.getString("name"), light))
            }
        } catch (_: Exception) {
        }
        return list
    }

    companion object {
        const val MAX = 6
    }
}
