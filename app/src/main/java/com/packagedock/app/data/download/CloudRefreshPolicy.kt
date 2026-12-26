package com.packagedock.app.data.download

/** Bounds reactive refreshes of an already-resolved signed download URL within one task run. */
class CloudRefreshPolicy(
    private val maxRefreshes: Int = 1,
) {
    private var used = 0

    init {
        require(maxRefreshes in 1..3) { "maxRefreshes must be between 1 and 3" }
    }

    fun shouldRefresh(errorCode: String): Boolean {
        if (errorCode !in EXPIRY_ERROR_CODES || used >= maxRefreshes) return false
        used++
        return true
    }

    companion object {
        val EXPIRY_ERROR_CODES = setOf("HTTP_401", "HTTP_403", "HTTP_404", "HTTP_410")
    }
}