package com.scr01.utilities.net

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Single shared OkHttpClient pool across DoH Forwarder and Telegram Bot.
 * Reuses HTTP/2 connections & thread pool to minimize RAM, CPU, and TLS handshakes.
 */
object SharedHttpClients {
    private val dohConnectionPool = ConnectionPool(4, 90, TimeUnit.SECONDS)

    private val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(6, 3, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val dohClient: OkHttpClient by lazy {
        sharedClient.newBuilder()
            .connectionPool(dohConnectionPool)
            .pingInterval(30, TimeUnit.SECONDS)
            .connectTimeout(2_500, TimeUnit.MILLISECONDS)
            .readTimeout(3_000, TimeUnit.MILLISECONDS)
            .writeTimeout(3_000, TimeUnit.MILLISECONDS)
            .callTimeout(3_500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun evictDohConnections() {
        runCatching { dohConnectionPool.evictAll() }
    }

    val telegramApiClient: OkHttpClient by lazy {
        sharedClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    val telegramPollClient: OkHttpClient by lazy {
        sharedClient.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .build()
    }
}
