package com.yunx.app.util

/** No-op diagnostics: PackageDock intentionally does not persist upstream diagnostic logs. */
object DiagnosticLog {
    const val NETWORK = "network"
    fun event(module: String, event: String, summary: String? = null) = Unit
    fun warn(module: String, event: String, summary: String? = null) = Unit
    fun error(module: String, event: String, code: Any? = null, summary: String? = null) = Unit
}
