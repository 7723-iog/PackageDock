package com.yunx.app.util

/** PackageDock redacts remote URLs from any legacy diagnostic text. */
object LogRedactor {
    fun url(raw: String): String = "[redacted-url]"
}
