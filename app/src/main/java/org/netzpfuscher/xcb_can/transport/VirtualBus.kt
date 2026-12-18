package org.netzpfuscher.xcb_can.transport

import java.util.concurrent.CopyOnWriteArrayList
import org.netzpfuscher.xcb_can.core.CanFrame

/**
 * In-process CAN bus shared by the Virtual adapter and optional emulated
 * nodes. Future diagnostics ports (for example DDT4all virtual ECUs) can
 * attach here without touching the transport loop.
 */
interface VirtualCanNode {
    fun receive(frame: CanFrame)
}

class VirtualBus(private val onNodeFrame: (CanFrame) -> Unit) {
    private val nodes = CopyOnWriteArrayList<VirtualCanNode>()

    fun addNode(node: VirtualCanNode) {
        nodes.addIfAbsent(node)
    }

    fun removeNode(node: VirtualCanNode) {
        nodes.remove(node)
    }

    fun publishFromHost(frame: CanFrame) {
        for (node in nodes) {
            runCatching { node.receive(frame) }
        }
    }

    fun publishFromNode(frame: CanFrame) {
        runCatching { onNodeFrame(frame) }
    }
}
