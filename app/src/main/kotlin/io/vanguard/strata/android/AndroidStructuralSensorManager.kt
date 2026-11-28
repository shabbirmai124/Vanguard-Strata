package io.vanguard.strata.android

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import io.vanguard.strata.client.telemetry.RawAccelerationSample
import io.vanguard.strata.client.telemetry.StructuralTelemetrySource
import io.vanguard.strata.client.telemetry.SyntheticTelemetrySource
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

class AndroidStructuralSensorManager(
    context: Context,
    private val fallbackSource: StructuralTelemetrySource = SyntheticTelemetrySource()
) : StructuralTelemetrySource {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    override fun observeRawSamples(): Flow<RawAccelerationSample> {
        val manager = sensorManager
        val accelerometer = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (manager == null || accelerometer == null) {
            return fallbackSource.observeRawSamples()
        }
        return callbackFlow {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    trySend(
                        RawAccelerationSample(
                            x = event.values[0],
                            y = event.values[1],
                            z = event.values[2],
                            timestampNanos = event.timestamp
                        )
                    )
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }

            manager.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_GAME)
            awaitClose { manager.unregisterListener(listener) }
        }
    }
}
