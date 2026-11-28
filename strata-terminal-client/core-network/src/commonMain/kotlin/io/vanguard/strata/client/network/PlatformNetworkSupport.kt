package io.vanguard.strata.client.network

import io.ktor.client.engine.HttpClientEngine
import io.ktor.utils.io.core.Input

expect fun createPlatformHttpEngine(): HttpClientEngine

/**
 * Multiplatform file-stream abstraction avoiding full in-memory ByteArray allocations during media uploads.
 */
interface LocalFileStreamer {
    fun openInput(path: String): Input
    fun fileSize(path: String): Long
}

expect fun createPlatformFileStreamer(): LocalFileStreamer
