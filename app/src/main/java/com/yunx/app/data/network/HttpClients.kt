package com.yunx.app.data.network

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** PackageDock compatibility client for adapted YunX netdisk parsers. */
object HttpClients {
    private val api: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val download: OkHttpClient = api.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    fun apiClient(): OkHttpClient = api
    fun downloadClient(): OkHttpClient = download
}
