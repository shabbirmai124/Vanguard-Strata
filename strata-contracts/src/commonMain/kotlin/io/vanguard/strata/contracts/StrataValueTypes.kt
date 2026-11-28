package io.vanguard.strata.contracts

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

@Serializable
@JvmInline
value class StructureId(val value: String)

@Serializable
@JvmInline
value class RecordId(val value: String)

@Serializable
@JvmInline
value class InspectorId(val value: String)

@Serializable
@JvmInline
value class PinId(val value: String)

@Serializable
@JvmInline
value class Sha256Hex(val value: String) {
    val shortPrefix: String get() = value.take(SHORT_HEX_CHARS)

    companion object {
        private const val SHORT_HEX_CHARS = 12
    }
}

@Serializable
@JvmInline
value class Millimeters(val value: Double)

@Serializable
@JvmInline
value class Degrees(val value: Double)

@Serializable
@JvmInline
value class Hertz(val value: Double)
