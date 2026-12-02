package com.flight80.monitor.events

enum class MonitoringEventType(val title: String) {
    POSSIBLE_FLUID("Possible Visual Fluid Change"),
    TRACKING_WARNING("Tracking Recalibration Warning"),
    OCR_ALERT("Oximeter OCR Status"),
    CAMERA_STATUS("Camera Connection"),
}

data class MonitoringEvent(
    val id: Long,
    val type: MonitoringEventType,
    val message: String,
    val timestampEpochMs: Long,
    val occurrences: Int = 1,
    val acknowledged: Boolean = false,
)

/**
 * Maintains bounded, deduplicated event history so repeated detections of the same condition
 * within [dedupWindowMs] coalesce instead of flooding the dashboard log.
 */
class MonitoringEventLogger(
    private val dedupWindowMs: Long = DEFAULT_DEDUP_WINDOW_MS,
    private val maxHistorySize: Int = DEFAULT_MAX_HISTORY,
) {
    private var nextId = 1L
    private val events = mutableListOf<MonitoringEvent>()

    fun record(
        type: MonitoringEventType,
        message: String,
        timestampMs: Long,
    ): List<MonitoringEvent> {
        val existingIndex = events.indexOfFirst { event ->
            event.type == type &&
                event.message == message &&
                (timestampMs - event.timestampEpochMs) in 0L..dedupWindowMs
        }

        if (existingIndex >= 0) {
            val existing = events[existingIndex]
            events[existingIndex] = existing.copy(
                timestampEpochMs = timestampMs,
                occurrences = existing.occurrences + 1,
            )
            // Keep most recently updated event at top if it was already top or move to top
            if (existingIndex != 0) {
                val updated = events.removeAt(existingIndex)
                events.add(0, updated)
            }
        } else {
            events.add(
                0,
                MonitoringEvent(
                    id = nextId++,
                    type = type,
                    message = message,
                    timestampEpochMs = timestampMs,
                    occurrences = 1,
                    acknowledged = false,
                ),
            )
            while (events.size > maxHistorySize) {
                events.removeAt(events.lastIndex)
            }
        }

        return events.toList()
    }

    fun acknowledgeFluidAlerts(): List<MonitoringEvent> {
        for (i in events.indices) {
            if (events[i].type == MonitoringEventType.POSSIBLE_FLUID && !events[i].acknowledged) {
                events[i] = events[i].copy(acknowledged = true)
            }
        }
        return events.toList()
    }

    fun snapshot(): List<MonitoringEvent> = events.toList()

    fun clear() {
        events.clear()
    }

    companion object {
        const val DEFAULT_DEDUP_WINDOW_MS = 30_000L
        const val DEFAULT_MAX_HISTORY = 50
    }
}
