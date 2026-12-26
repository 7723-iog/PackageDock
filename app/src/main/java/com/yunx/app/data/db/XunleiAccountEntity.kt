package com.yunx.app.data.db

/** PackageDock guest-only compatibility model for the adapted Xunlei resolver. */
data class XunleiAccountEntity(
    val accessToken: String = "",
    val refreshToken: String = "",
    val deviceId: String = "",
    val captchaToken: String = "",
)
