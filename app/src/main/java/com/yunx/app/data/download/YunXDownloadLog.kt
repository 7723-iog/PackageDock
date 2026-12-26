package com.yunx.app.data.download

/** PackageDock keeps the embedded YunX transport quiet; no URLs or task details are logged. */
object YunXDownloadLog {
    fun d(tag: String, message: String) = Unit
    fun w(tag: String, message: String) = Unit
}