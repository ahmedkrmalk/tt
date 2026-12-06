package com.wardiyati.pro

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

data class CityCoord(val name: String, val lat: Double, val lng: Double)

object PrayerTimesEngine {
    val cities = listOf(
        CityCoord("القاهرة", 30.0444, 31.2357),
        CityCoord("الجيزة", 30.0131, 31.2089),
        CityCoord("الإسكندرية", 31.2001, 29.9187),
        CityCoord("بورسعيد", 31.2653, 32.3019),
        CityCoord("السويس", 29.9668, 32.5498),
        CityCoord("الإسماعيلية", 30.5965, 32.2715),
        CityCoord("دمياط", 31.4165, 31.8133),
        CityCoord("المنصورة", 31.0409, 31.3785),
        CityCoord("طنطا", 30.7865, 31.0004),
        CityCoord("الزقازيق", 30.5877, 31.5020),
        CityCoord("بنها", 30.4660, 31.1848),
        CityCoord("الفيوم", 29.3084, 30.8428),
        CityCoord("بني سويف", 29.0661, 31.0994),
        CityCoord("المنيا", 28.1099, 30.7503),
        CityCoord("أسيوط", 27.1783, 31.1859),
        CityCoord("سوهاج", 26.5591, 31.6948),
        CityCoord("قنا", 26.1551, 32.7160),
        CityCoord("الأقصر", 25.6872, 32.6396),
        CityCoord("أسوان", 24.0889, 32.8998),
        CityCoord("الغردقة", 27.2579, 33.8116),
        CityCoord("شرم الشيخ", 27.9158, 34.3300),
        CityCoord("مرسى مطروح", 31.3543, 27.2373)
    )

    private const val D2R = PI / 180.0
    private const val R2D = 180.0 / PI

    private fun sDeg(a: Double) = sin(a * D2R)
    private fun cDeg(a: Double) = cos(a * D2R)
    private fun tDeg(a: Double) = tan(a * D2R)
    private fun fa(a: Double) = a - 360.0 * floor(a / 360.0)
    private fun fh(h: Double) = h - 24.0 * floor(h / 24.0)

    private fun julian(y: Int, m: Int, d: Int): Double {
        var yy = y
        var mm = m
        if (mm <= 2) {
            yy -= 1
            mm += 12
        }
        val a = floor(yy / 100.0)
        val b = 2.0 - a + floor(a / 4.0)
        return floor(365.25 * (yy + 4716)) + floor(30.6001 * (mm + 1)) + d + b - 1524.5
    }

    private fun sunPos(jd: Double): Pair<Double, Double> {
        val d0 = jd - 2451545.0
        val g = fa(357.529 + 0.98560028 * d0)
        val q = fa(280.459 + 0.98564736 * d0)
        val l = fa(q + 1.915 * sDeg(g) + 0.020 * sDeg(2 * g))
        val e = 23.439 - 0.00000036 * d0
        val ra = atan2(cDeg(e) * sDeg(l), cDeg(l)) * R2D / 15.0
        val decl = asin(sDeg(e) * sDeg(l)) * R2D
        val eqt = q / 15.0 - fh(ra)
        return Pair(decl, eqt)
    }

    fun obligatoryPrayersForDay(year: Int, month1Based: Int, day: Int, lat: Double, lng: Double): List<Pair<String, Long>> {
        val tz = TimeZone.getTimeZone("Africa/Cairo")
        val calMid = Calendar.getInstance(tz).apply {
            set(year, month1Based - 1, day, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val offsetHours = tz.getOffset(calMid.timeInMillis) / 3_600_000.0
        val jd = julian(year, month1Based, day) - lng / 360.0

        fun mid(t: Double): Double = fh(12.0 - sunPos(jd + t / 24.0).second)
        fun ang(angleDeg: Double, t: Double, ccw: Boolean): Double {
            val dec = sunPos(jd + t / 24.0).first
            val v = (-sDeg(angleDeg) - sDeg(dec) * sDeg(lat)) / (cDeg(dec) * cDeg(lat))
            val clamped = v.coerceIn(-1.0, 1.0)
            val halfSpan = acos(clamped) * R2D / 15.0
            return mid(t) + if (ccw) -halfSpan else halfSpan
        }
        fun asr(t: Double): Double {
            val dec = sunPos(jd + t / 24.0).first
            val acot = atan(1.0 / (1.0 + tDeg(abs(lat - dec)))) * R2D
            return ang(-acot, t, false)
        }
        fun toMillis(hoursLocal: Double): Long {
            val mins = Math.round((hoursLocal + offsetHours - lng / 15.0) * 60.0).toInt()
            val c = Calendar.getInstance(tz).apply {
                set(year, month1Based - 1, day, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.MINUTE, mins)
            }
            return c.timeInMillis
        }

        // Five obligatory prayers only; sunrise is intentionally excluded
        return listOf(
            "الفجر" to toMillis(ang(19.5, 5.0, true)),
            "الظهر" to toMillis(mid(12.0)),
            "العصر" to toMillis(asr(13.0)),
            "المغرب" to toMillis(ang(0.833, 18.0, false)),
            "العشاء" to toMillis(ang(17.5, 18.0, false))
        )
    }
}
