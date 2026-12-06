package com.wardiyati.pro

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

data class ScheduledAlertItem(
    val id: String,
    val atMillis: Long,
    val title: String,
    val kind: String,
    val mode: String,
    val repeatMs: Long
)

object AlertScheduler {
    private const val PREFS_NAME = "wardiyati_pro_prefs"
    private const val KEY_EVENTS_JSON = "scheduled_events_json"
    private const val KEY_NATIVE_CFG = "native_schedule_cfg_json"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveNativeConfig(context: Context, cfgJson: String) {
        try {
            prefs(context).edit().putString(KEY_NATIVE_CFG, cfgJson).apply()
            rebuildNativeSchedule(context)
        } catch (_: Exception) {
        }
    }

    fun saveEventsJson(context: Context, jsonStr: String): Boolean {
        return try {
            prefs(context).edit().putString(KEY_EVENTS_JSON, jsonStr).apply()
            rebuildNativeSchedule(context)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun rebuildNativeSchedule(context: Context) {
        val now = System.currentTimeMillis()
        val combined = mutableListOf<ScheduledAlertItem>()

        val raw = prefs(context).getString(KEY_EVENTS_JSON, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                var at = obj.optLong("at", 0L)
                val wall = obj.optJSONObject("wall")
                if (wall != null) {
                    val cal = Calendar.getInstance().apply {
                        set(Calendar.YEAR, wall.optInt("y"))
                        set(Calendar.MONTH, wall.optInt("mo"))
                        set(Calendar.DAY_OF_MONTH, wall.optInt("day"))
                        set(Calendar.HOUR_OF_DAY, wall.optInt("h"))
                        set(Calendar.MINUTE, wall.optInt("mi"))
                        set(Calendar.SECOND, wall.optInt("sec", 0))
                        set(Calendar.MILLISECOND, wall.optInt("ms", 0))
                    }
                    at = cal.timeInMillis
                }
                if (at > 0L) {
                    combined.add(
                        ScheduledAlertItem(
                            id = obj.optString("id", "ev_$i"),
                            atMillis = at,
                            title = obj.optString("title", "تنبيه الورديات برو"),
                            kind = obj.optString("kind", "shift"),
                            mode = obj.optString("mode", "both"),
                            repeatMs = obj.optLong("repeatMs", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        val cfgRaw = prefs(context).getString(KEY_NATIVE_CFG, "") ?: ""
        if (cfgRaw.isNotBlank()) {
            try {
                val cfg = JSONObject(cfgRaw)
                val master = cfg.optBoolean("master", true)
                if (master) {
                    val cityIdx = cfg.optInt("cityIndex", 0).coerceIn(0, PrayerTimesEngine.cities.lastIndex)
                    val city = PrayerTimesEngine.cities[cityIdx]
                    val adhanOn = cfg.optBoolean("adhan", true)
                    val prePrayerOn = cfg.optBoolean("prePrayer", false)
                    val salawatOn = cfg.optBoolean("salawat", true)
                    val salawatRate = cfg.optInt("salawatRate", 1).coerceIn(1, 32)
                    val salawatPeriod = cfg.optString("salawatPeriod", "allDay")

                    val cal = Calendar.getInstance(TimeZone.getTimeZone("Africa/Cairo"))
                    for (dayOffset in 0..7) {
                        val dayCal = (cal.clone() as Calendar).apply {
                            add(Calendar.DAY_OF_YEAR, dayOffset)
                        }
                        val y = dayCal.get(Calendar.YEAR)
                        val m1 = dayCal.get(Calendar.MONTH) + 1
                        val d = dayCal.get(Calendar.DAY_OF_MONTH)
                        val prayers = PrayerTimesEngine.obligatoryPrayersForDay(y, m1, d, city.lat, city.lng)

                        for ((pName, pMillis) in prayers) {
                            if (adhanOn && pMillis > now + 1500L) {
                                combined.add(
                                    ScheduledAlertItem(
                                        id = "nat_adhan_${y}_${m1}_${d}_$pName",
                                        atMillis = pMillis,
                                        title = "حان الآن موعد أذان $pName (${city.name})",
                                        kind = "adhan",
                                        mode = "sound",
                                        repeatMs = 0L
                                    )
                                )
                            }
                            if (prePrayerOn) {
                                val preAt = pMillis - 15 * 60_000L
                                if (preAt > now + 1500L) {
                                    combined.add(
                                        ScheduledAlertItem(
                                            id = "nat_pre_${y}_${m1}_${d}_$pName",
                                            atMillis = preAt,
                                            title = "اقتربت صلاة $pName (بعد 15 دقيقة)",
                                            kind = "prePrayer",
                                            mode = "notify",
                                            repeatMs = 0L
                                        )
                                    )
                                }
                            }
                        }

                        if (salawatOn) {
                            val intervalMs = (3_600_000L / salawatRate).coerceAtLeast(30_000L)
                            val dhuhrMillis = prayers.firstOrNull { it.first == "الظهر" }?.second ?: 0L
                            val ishaMillis = prayers.firstOrNull { it.first == "العشاء" }?.second ?: 0L

                            val winStart: Long
                            val winEnd: Long
                            if (salawatPeriod == "dhuhrIsha" && dhuhrMillis > 0L && ishaMillis > dhuhrMillis) {
                                winStart = dhuhrMillis
                                winEnd = ishaMillis
                            } else {
                                val startDay = (dayCal.clone() as Calendar).apply {
                                    set(Calendar.HOUR_OF_DAY, 0)
                                    set(Calendar.MINUTE, 0)
                                    set(Calendar.SECOND, 0)
                                    set(Calendar.MILLISECOND, 0)
                                }.timeInMillis
                                winStart = startDay
                                winEnd = startDay + 86_400_000L
                            }

                            var tick = winStart
                            var idx = 0
                            while (tick <= winEnd && idx < 40) {
                                if (tick > now + 1500L) {
                                    combined.add(
                                        ScheduledAlertItem(
                                            id = "nat_salawat_${y}_${m1}_${d}_$idx",
                                            atMillis = tick,
                                            title = "صلّ على النبي محمد ﷺ",
                                            kind = "salawat",
                                            mode = "sound",
                                            repeatMs = 0L
                                        )
                                    )
                                    idx++
                                }
                                tick += intervalMs
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        // Normalize recurring items to their next future occurrence
        val normalized = mutableListOf<ScheduledAlertItem>()
        for (item in combined) {
            val triggerAt = if (item.atMillis <= now + 500L && item.repeatMs > 0L) {
                val steps = ((now + 1500L - item.atMillis) / item.repeatMs) + 1L
                item.atMillis + steps * item.repeatMs
            } else {
                item.atMillis
            }
            if (triggerAt > now + 500L) {
                normalized.add(item.copy(atMillis = triggerAt))
            }
        }

        // Prevent schedule collision / overlap within a 20-second window (priority: adhan > shift > break > salawat > prePrayer)
        fun priorityOf(kind: String): Int = when (kind) {
            "adhan" -> 5
            "shift" -> 4
            "break" -> 3
            "salawat" -> 2
            else -> 1
        }

        val sortedByTime = normalized.sortedBy { it.atMillis }
        val conflictFree = mutableListOf<ScheduledAlertItem>()
        for (candidate in sortedByTime) {
            val clashIdx = conflictFree.indexOfFirst { kotlin.math.abs(it.atMillis - candidate.atMillis) < 20_000L }
            if (clashIdx < 0) {
                conflictFree.add(candidate)
            } else {
                val existing = conflictFree[clashIdx]
                if (priorityOf(candidate.kind) > priorityOf(existing.kind)) {
                    conflictFree[clashIdx] = candidate
                }
            }
        }

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        conflictFree
            .sortedBy { it.atMillis }
            .take(90)
            .forEach { scheduleExact(context, am, it) }
    }

    private fun scheduleExact(context: Context, am: AlarmManager, item: ScheduledAlertItem) {
        val reqCode = item.id.hashCode()
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = "com.wardiyati.pro.ACTION_TRIGGER_ALERT"
            putExtra("alert_id", item.id)
            putExtra("alert_title", item.title)
            putExtra("alert_kind", item.kind)
            putExtra("alert_mode", item.mode)
            putExtra("alert_repeat_ms", item.repeatMs)
            putExtra("alert_at", item.atMillis)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.atMillis, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.atMillis, pi)
                }
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.atMillis, pi)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.atMillis, pi)
        }
    }

    fun statusJson(context: Context): String {
        val notifEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exactAllowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else {
            true
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryExempt = pm.isIgnoringBatteryOptimizations(context.packageName)
        val hasEvents = !(prefs(context).getString(KEY_EVENTS_JSON, "").isNullOrBlank()) ||
            !(prefs(context).getString(KEY_NATIVE_CFG, "").isNullOrBlank())

        return JSONObject().apply {
            put("notifications", notifEnabled)
            put("exactAlarms", exactAllowed)
            put("batteryExempt", batteryExempt)
            put("scheduleReady", hasEvents)
        }.toString()
    }

    fun isBatteryOptimized(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return !pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun canScheduleExact(context: Context): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.canScheduleExactAlarms() else true
    }

    fun exactAlarmSettingsIntent(context: Context): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
        } else {
            null
        }
    }
}
