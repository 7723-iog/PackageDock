package com.packagedock.app.util

import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "未知"
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return if (value >= 100) String.format(Locale.US, "%.0f %s", value, units[index])
    else String.format(Locale.US, "%.1f %s", value, units[index])
}
