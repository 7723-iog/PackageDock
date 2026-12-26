package com.yunx.app.data.repository

/**
 * Minimal PackageDock compatibility account lookup for adapted ILanzou resolver.
 * It intentionally has no storage or login UI; guest parsing is fully functional.
 */
data class ILanzouAccountEntity(
    val userId: String = "",
    val uuid: String = "",
    val appToken: String = "",
)

class ILanzouAccountRepository {
    suspend fun getAccount(): ILanzouAccountEntity? = null
}
