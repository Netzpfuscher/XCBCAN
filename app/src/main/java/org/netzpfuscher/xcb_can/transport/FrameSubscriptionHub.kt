package org.netzpfuscher.xcb_can.transport

import java.util.concurrent.CopyOnWriteArrayList
import org.netzpfuscher.xcb_can.core.CanFrame

/**
 * Direct, filtered frame subscribers used by protocol engines such as
 * ISO-TP. They bypass the high-rate live SharedFlow so a busy live view or a
 * background traffic generator cannot drop a diagnostic response.
 */
class FrameSubscriptionHub {
    private class Subscription(
        val filter: (CanFrame) -> Boolean,
        val onFrame: (CanFrame) -> Unit,
    ) : AutoCloseable {
        @Volatile
        private var active = true

        fun accept(frame: CanFrame) {
            if (!active) return
            if (!runCatching { filter(frame) }.getOrDefault(false)) return
            runCatching { onFrame(frame) }
        }

        override fun close() {
            active = false
        }
    }

    private val subscribers = CopyOnWriteArrayList<Subscription>()

    fun subscribe(filter: (CanFrame) -> Boolean, onFrame: (CanFrame) -> Unit): AutoCloseable {
        val subscription = Subscription(filter, onFrame)
        subscribers.add(subscription)
        return object : AutoCloseable {
            override fun close() {
                subscription.close()
                subscribers.remove(subscription)
            }
        }
    }

    fun dispatch(frame: CanFrame) {
        if (subscribers.isEmpty()) return
        for (subscription in subscribers) {
            subscription.accept(frame)
        }
    }
}
