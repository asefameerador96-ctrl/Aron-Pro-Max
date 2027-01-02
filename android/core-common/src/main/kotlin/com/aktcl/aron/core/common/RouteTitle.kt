package com.aktcl.aron.core.common

/**
 * How a route is named in a picker or a header: its name and its day label, "Tal Tola (Sun, Tue, Thu)" (D-ROUTE-LABEL-01). The route's `display_label`
 * holds the visit days ("Daily", "(Sat, Mon, Wed)") and then never stands alone; any other label is a name of its own and is used as it is.
 */
fun routeTitle(name: String, dayLabel: String?): String {
    val days = dayLabel?.trim().orEmpty()
    return when {
        days.isEmpty() -> name
        name.isNotBlank() && (days.startsWith("(") || days.equals("Daily", ignoreCase = true)) -> "${name.trim()} $days"
        else -> days
    }
}
