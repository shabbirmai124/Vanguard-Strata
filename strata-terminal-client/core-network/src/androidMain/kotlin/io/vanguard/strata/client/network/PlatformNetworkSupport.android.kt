package io.vanguard.strata.client.network

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.utils.io.core.Input
import io.ktor.utils.io.streams.asInput
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.buffer

actual fun createPlatformHttpEngine(): HttpClientEngine = OkHttp.create()

actual fun createPlatformFileStreamer(): LocalFileStreamer = object : LocalFileStreamer {
    override fun openInput(path: String): Input =
        FileSystem.SYSTEM.source(path.toPath()).buffer().inputStream().asInput()

    override fun fileSize(path: String): Long =
        FileSystem.SYSTEM.metadataOrNull(path.toPath())?.size ?: 0L
}
