package app.orbit

import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Miles in the US, UK, Liberia and Myanmar; kilometres elsewhere. */
object Units {
    private val imperial get() = Locale.getDefault().country.uppercase() in setOf("US", "GB", "LR", "MM")

    fun distance(m: Double): String =
        if (imperial) String.format(Locale.getDefault(), "%.1f mi", m / 1609.344)
        else if (m < 1000) "${m.toInt()} m" else String.format(Locale.getDefault(), "%.1f km", m / 1000)

    fun speed(mps: Float): String =
        if (imperial) "${(mps * 2.23694f).toInt()} mph" else "${(mps * 3.6f).toInt()} km/h"

    fun duration(ms: Long): String {
        val min = (ms / 60_000).coerceAtLeast(1)
        return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
    }

    /** "Today 8:02 – 8:29 AM", "Tue 5:10 – 5:41 PM", "Today 3:05 PM – now". */
    fun when_(start: Long, end: Long, ongoing: Boolean): String {
        val time = DateFormat.getTimeInstance(DateFormat.SHORT)
        val day = Calendar.getInstance().apply { timeInMillis = start }
        val today = Calendar.getInstance()
        val label = when {
            day.get(Calendar.YEAR) == today.get(Calendar.YEAR) && day.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) -> "Today"
            day.get(Calendar.YEAR) == today.get(Calendar.YEAR) && day.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) - 1 -> "Yesterday"
            else -> java.text.SimpleDateFormat("EEE", Locale.getDefault()).format(Date(start))
        }
        return "$label ${time.format(Date(start))} – ${if (ongoing) "now" else time.format(Date(end))}"
    }
}
