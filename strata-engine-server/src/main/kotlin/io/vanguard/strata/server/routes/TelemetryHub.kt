package io.vanguard.strata.server.routes

import io.vanguard.strata.contracts.TelemetryEnvelope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class RoutedTelemetryEvent(
    val structureId: String?,
    val region: String?,
    val envelope: TelemetryEnvelope
)

/**
 * In-memory coroutine broadcast hub feeding live WebSocket command center connections.
 */
class TelemetryHub {
    private val _events = MutableSharedFlow<RoutedTelemetryEvent>(
        extraBufferCapacity = BUFFER_CAPACITY
    )
    val events: SharedFlow<RoutedTelemetryEvent> = _events.asSharedFlow()

    suspend fun publish(
        structureId: String?,
        region: String?,
        envelope: TelemetryEnvelope
    ) {
        _events.emit(
            RoutedTelemetryEvent(
                structureId = structureId,
                region = region,
                envelope = envelope
            )
        )
    }

    companion object {
        private const val BUFFER_CAPACITY = 128
    }
}
