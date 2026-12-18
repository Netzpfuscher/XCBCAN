package org.netzpfuscher.xcb_can.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.netzpfuscher.xcb_can.transport.AdapterKind
import org.netzpfuscher.xcb_can.transport.BusMode
import org.netzpfuscher.xcb_can.transport.CanConfig
import org.netzpfuscher.xcb_can.ui.AppUiState
import org.netzpfuscher.xcb_can.ui.AppViewModel
import org.netzpfuscher.xcb_can.ui.components.InlineNotice
import org.netzpfuscher.xcb_can.ui.components.KeyValueRow
import org.netzpfuscher.xcb_can.ui.components.MetricBlock
import org.netzpfuscher.xcb_can.ui.components.SectionCard
import org.netzpfuscher.xcb_can.ui.components.StatusPill
import org.netzpfuscher.xcb_can.ui.components.ThinProgressBar
import org.netzpfuscher.xcb_can.ui.components.XcbActionButton
import org.netzpfuscher.xcb_can.ui.components.XcbCheckRow
import org.netzpfuscher.xcb_can.ui.components.XcbDropdown
import org.netzpfuscher.xcb_can.ui.components.XcbScreenColumn
import org.netzpfuscher.xcb_can.ui.components.XcbSegmentedOptions
import org.netzpfuscher.xcb_can.ui.components.XcbSwitchRow
import org.netzpfuscher.xcb_can.ui.formatBytes
import org.netzpfuscher.xcb_can.ui.formatPercent
import org.netzpfuscher.xcb_can.ui.formatRate
import org.netzpfuscher.xcb_can.ui.theme.MonoStyle
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

@Composable
fun AdapterScreen(state: AppUiState, viewModel: AppViewModel) {
    val adapter = state.adapter
    val config = adapter.config
    val connected = adapter.connected
    val busy = adapter.connecting || adapter.starting

    XcbScreenColumn {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Virtual CANable, USB SLCAN (CDC-ACM) or USB Candlelight (gs_usb). Android owns the USB device; the protocol stays in the app.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            StatusPill(
                text = when {
                    adapter.streaming -> "STREAMING"
                    adapter.connected -> "CONNECTED"
                    adapter.connecting -> "CONNECTING"
                    else -> "DISCONNECTED"
                },
                color = when {
                    adapter.streaming || adapter.connected -> XcbColors.Good
                    adapter.connecting -> XcbColors.Secondary
                    else -> XcbColors.TextMuted
                },
            )
        }

        SectionCard(
            title = "Connection",
            subtitle = "Virtual CANable, USB SLCAN (CDC-ACM) or USB Candlelight (gs_usb).",
        ) {
            XcbSegmentedOptions(
                options = listOf(
                    AdapterKind.VIRTUAL to "Virtual CANable",
                    AdapterKind.USB_SLCAN to "USB SLCAN",
                    AdapterKind.USB_CANDLELIGHT to "USB Candlelight",
                ),
                selected = adapter.kind,
                onSelect = { viewModel.updateAdapterKind(it) },
                enabled = !connected && !adapter.connecting && !adapter.permissionPending,
            )
            Spacer(Modifier.height(12.dp))

            if (adapter.kind != AdapterKind.VIRTUAL) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (adapter.kind == AdapterKind.USB_CANDLELIGHT) {
                            "Candlelight (gs_usb) devices"
                        } else {
                            "CDC-ACM devices"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { viewModel.refreshUsbDevices(true) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Scan USB") }
                }
                if (adapter.devices.isEmpty()) {
                    InlineNotice(
                        text = if (adapter.kind == AdapterKind.USB_CANDLELIGHT) {
                            "No Candlelight devices found. Flash the CANable with ElmüSoft Candlelight 2.5 firmware and reconnect it."
                        } else {
                            "No USB serial devices found. Connect a CANable with SLCAN firmware and make sure the head unit exposes USB host."
                        },
                        color = XcbColors.TextDim,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        adapter.devices.forEach { device ->
                            val selected = device.id == adapter.selectedDeviceId
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !connected && !adapter.connecting && !adapter.permissionPending) {
                                        viewModel.selectUsbDevice(device.id)
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) XcbColors.Primary.copy(alpha = 0.08f) else XcbColors.BackgroundElevated,
                                border = BorderStroke(1.dp, if (selected) XcbColors.Primary.copy(alpha = 0.45f) else XcbColors.Border),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = { viewModel.selectUsbDevice(device.id) },
                                        enabled = !connected && !adapter.connecting && !adapter.permissionPending,
                                    )
                                    Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                                        Text(
                                            text = device.label,
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "%04X:%04X · %s".format(
                                                device.vendorId,
                                                device.productId,
                                                device.serialNumber?.ifBlank { "no serial" } ?: "no serial",
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = XcbColors.TextDim,
                                        )
                                    }
                                    StatusPill(
                                        text = if (device.hasPermission) "GRANTED" else "PERMISSION",
                                        color = if (device.hasPermission) XcbColors.Good else XcbColors.Warn,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                XcbActionButton(
                    text = when {
                        adapter.connecting -> "Connecting…"
                        connected -> "Connected"
                        adapter.kind == AdapterKind.USB_SLCAN ||
                            adapter.kind == AdapterKind.USB_CANDLELIGHT -> "Connect & request USB"
                        else -> "Connect & query firmware"
                    },
                    onClick = { viewModel.connectAdapter() },
                    enabled = !adapter.connecting && !connected,
                    modifier = Modifier.weight(1f),
                )
                XcbActionButton(
                    text = "Disconnect",
                    outlined = true,
                    enabled = connected || adapter.connecting,
                    onClick = { viewModel.disconnectAdapter() },
                )
            }
            if (adapter.connecting) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = "Opening ${adapter.kind.label} and querying the adapter…",
                        style = MaterialTheme.typography.bodySmall,
                        color = XcbColors.TextDim,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            if (adapter.permissionPending) {
                Spacer(Modifier.height(10.dp))
                InlineNotice("Waiting for Android's USB permission dialog…", XcbColors.Secondary)
            }
            if (adapter.connected && adapter.info != null) {
                Spacer(Modifier.height(14.dp))
                val info = adapter.info
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = XcbColors.BackgroundElevated,
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        KeyValueRow("Transport", info.transport)
                        KeyValueRow("Board", info.board)
                        KeyValueRow("MCU", info.mcu.ifBlank { "—" })
                        KeyValueRow("Firmware", info.firmwareVersion.ifBlank { "—" })
                        KeyValueRow(
                            if (adapter.kind == AdapterKind.USB_CANDLELIGHT) "Protocol" else "SLCAN version",
                            if (adapter.kind == AdapterKind.USB_CANDLELIGHT) "gs_usb / ElmüSoft" else info.slcanVersion.ifBlank { "—" },
                        )
                        KeyValueRow("Clock", "${info.clockMhz} MHz")
                        KeyValueRow("Channels", info.channels.toString())
                        KeyValueRow("Serial", info.serial.ifBlank { "—" })
                        KeyValueRow("CAN-FD", if (info.supportsFd) "supported" else "not supported")
                        if (info.details.isNotBlank() && (
                                info.transport.startsWith("Virtual") ||
                                    adapter.kind == AdapterKind.USB_CANDLELIGHT
                                )
                        ) {
                            KeyValueRow("Notes", info.details)
                        }
                    }
                }
            }
        }

        SectionCard(
            title = "Bus & stream",
            subtitle = "Bit timing is computed for the adapter clock and used for Virtual and USB adapters.",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                XcbDropdown(
                    label = "Nominal bitrate",
                    selected = config.nominalBitrate,
                    options = NOMINAL_BITRATES,
                    onSelect = { viewModel.updateConfig(config.copy(nominalBitrate = it)) },
                    enabled = !adapter.streaming && !adapter.starting,
                    modifier = Modifier.weight(1f),
                )
                XcbDropdown(
                    label = "Nominal sample point",
                    selected = config.nominalSamplePct,
                    options = NOMINAL_SAMPLES,
                    onSelect = { viewModel.updateConfig(config.copy(nominalSamplePct = it)) },
                    enabled = !adapter.streaming && !adapter.starting,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                XcbDropdown(
                    label = "Bus mode",
                    selected = config.mode,
                    options = BUS_MODES,
                    onSelect = { viewModel.updateConfig(config.copy(mode = it)) },
                    enabled = !adapter.streaming && !adapter.starting,
                    modifier = Modifier.weight(1f),
                )
                XcbSwitchRow(
                    label = "CAN-FD (64 B)",
                    detail = "Classic CAN when off",
                    checked = config.enableFd,
                    onChange = { viewModel.updateConfig(config.copy(enableFd = it)) },
                    enabled = !adapter.streaming && !adapter.starting,
                    modifier = Modifier.weight(1f).padding(top = 22.dp),
                )
            }
            if (config.enableFd) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    XcbDropdown(
                        label = "FD data bitrate",
                        selected = config.dataBitrate,
                        options = DATA_BITRATES,
                        onSelect = { viewModel.updateConfig(config.copy(dataBitrate = it)) },
                        enabled = !adapter.streaming && !adapter.starting,
                        modifier = Modifier.weight(1f),
                    )
                    XcbDropdown(
                        label = "FD sample point",
                        selected = config.dataSamplePct,
                        options = DATA_SAMPLES,
                        onSelect = { viewModel.updateConfig(config.copy(dataSamplePct = it)) },
                        enabled = !adapter.streaming && !adapter.starting,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                XcbCheckRow(
                    label = "Auto retransmit",
                    checked = config.autoRetransmit,
                    onChange = { viewModel.updateConfig(config.copy(autoRetransmit = it)) },
                    enabled = !adapter.streaming && !adapter.starting,
                    modifier = Modifier.weight(1f),
                )
                XcbCheckRow(
                    label = "Auto bus-off recovery",
                    checked = config.autoRecover,
                    onChange = { viewModel.updateConfig(config.copy(autoRecover = it)) },
                    enabled = !adapter.streaming && !adapter.starting,
                    modifier = Modifier.weight(1f),
                )
                XcbCheckRow(
                    label = "120 Ω termination",
                    checked = config.termination,
                    onChange = { viewModel.updateConfig(config.copy(termination = it)) },
                    enabled = !adapter.streaming && !adapter.starting,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                XcbActionButton(
                    text = "Start live stream",
                    onClick = { viewModel.startStream() },
                    enabled = connected && !adapter.streaming && !adapter.starting,
                    modifier = Modifier.weight(1f),
                )
                XcbActionButton(
                    text = "Stop bus",
                    outlined = true,
                    enabled = adapter.streaming,
                    onClick = { viewModel.stopStream() },
                )
                if (adapter.starting) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
            adapter.timing?.let { timing ->
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Nominal: ${timing.nominal?.let { "BRP ${it.brp}, Seg1 ${it.seg1}, Seg2 ${it.seg2}, SJW ${it.sjw}, ${it.actualBaud} bit/s, ${it.actualSamplePct}%" } ?: "—"}",
                    style = MonoStyle,
                    color = XcbColors.TextDim,
                )
                if (timing.data != null) {
                    Text(
                        text = "Data: BRP ${timing.data.brp}, Seg1 ${timing.data.seg1}, Seg2 ${timing.data.seg2}, SJW ${timing.data.sjw}, " +
                            "${timing.data.actualBaud} bit/s, ${timing.data.actualSamplePct}%",
                        style = MonoStyle,
                        color = XcbColors.TextDim,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            if (adapter.status.lastError != null) {
                Spacer(Modifier.height(10.dp))
                InlineNotice(adapter.status.lastError ?: "", XcbColors.Danger)
            }
        }

        SectionCard(
            title = "Bus health",
            subtitle = "Counters are reset by the adapter on connect or when the bus starts.",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MetricBlock("Bus state", adapter.status.busState, Modifier.weight(1f))
                MetricBlock("Bus load", formatPercent(adapter.status.busLoadPct.toDouble()), Modifier.weight(1f))
                MetricBlock("RX / TX errors", "${adapter.status.rxErrors} / ${adapter.status.txErrors}", Modifier.weight(1f))
                MetricBlock("Frames", "${state.liveFrameCount}", Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            ThinProgressBar(adapter.status.busLoadPct / 100f)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill("${state.liveFrameCount} frames", XcbColors.TextDim)
                StatusPill("${state.liveFdCount} FD", XcbColors.TextDim)
                StatusPill(formatRate(state.frameRate), XcbColors.TextDim)
            }
        }

        SectionCard(
            title = "Transmit a frame",
            subtitle = "Classic CAN or CAN-FD. Use only when you understand the effect on the vehicle.",
        ) {
            var canId by rememberSaveable { mutableStateOf("7E0") }
            var payload by rememberSaveable { mutableStateOf("02 10 01 00 00 00 00 00") }
            var extended by rememberSaveable { mutableStateOf(false) }
            var fd by rememberSaveable { mutableStateOf(false) }
            var brs by rememberSaveable { mutableStateOf(false) }
            var remote by rememberSaveable { mutableStateOf(false) }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = canId,
                    onValueChange = { canId = it },
                    label = { Text("CAN ID (hex)") },
                    singleLine = true,
                    textStyle = MonoStyle,
                    modifier = Modifier.weight(0.38f),
                )
                OutlinedTextField(
                    value = payload,
                    onValueChange = { payload = it },
                    label = { Text("Payload hex") },
                    singleLine = true,
                    textStyle = MonoStyle,
                    enabled = !remote,
                    modifier = Modifier.weight(0.62f),
                )
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                XcbCheckRow("29-bit", extended, { extended = it }, modifier = Modifier.weight(1f))
                XcbCheckRow("FD", fd, {
                    fd = it
                    if (!it) brs = false
                }, modifier = Modifier.weight(1f))
                XcbCheckRow("BRS", brs, { brs = it }, enabled = fd, modifier = Modifier.weight(1f))
                XcbCheckRow("RTR", remote, { remote = it }, modifier = Modifier.weight(1f))
            }
            XcbActionButton(
                text = "Send frame",
                onClick = { viewModel.sendFrame(canId, payload, extended, fd, brs, remote) },
                enabled = connected && adapter.streaming,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!adapter.streaming) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Transmit requires a started stream and a bus mode other than Silent.",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
            }
        }

        SectionCard(
            title = "Recording",
            subtitle = "Live frames are written to the workspace.",
        ) {
            val rec = state.recording
            if (!rec.active) {
                Text(
                    text = "Use the Rec button in the top bar to choose a format and start recording. " +
                        "The recorded file appears under Traces & recordings on the Files tab.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusPill(if (rec.paused) "PAUSED" else "RECORDING", if (rec.paused) XcbColors.Warn else XcbColors.Danger)
                    Text(
                        text = rec.format.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = XcbColors.TextDim,
                    )
                    Text(
                        text = "${rec.frameCount} frames",
                        style = MonoStyle,
                        color = XcbColors.TextDim,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(rec.filePath, style = MonoStyle, color = XcbColors.TextDim, maxLines = 2)
                Text(
                    text = "${formatBytes(rec.bytesWritten)} · ${rec.markerCount} markers" +
                        if (rec.droppedFrames > 0) " · ${rec.droppedFrames} dropped" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (rec.droppedFrames > 0) XcbColors.Warn else XcbColors.TextDim,
                    modifier = Modifier.padding(top = 3.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    XcbActionButton(
                        text = if (rec.paused) "Resume" else "Pause",
                        outlined = true,
                        onClick = { if (rec.paused) viewModel.resumeRecording() else viewModel.pauseRecording() },
                        modifier = Modifier.weight(1f),
                    )
                    XcbActionButton(
                        text = "Stop & save",
                        color = XcbColors.Danger,
                        contentColor = XcbColors.OnPrimary,
                        onClick = { viewModel.stopRecording() },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (rec.lastError != null) {
                Spacer(Modifier.height(8.dp))
                InlineNotice(rec.lastError ?: "", XcbColors.Danger)
            }
        }
    }
}

private val NOMINAL_BITRATES = listOf(
    125_000 to "125 kbit/s",
    250_000 to "250 kbit/s",
    500_000 to "500 kbit/s",
    800_000 to "800 kbit/s",
    1_000_000 to "1 Mbit/s",
)

private val NOMINAL_SAMPLES = listOf(
    75.0 to "75.0 %",
    80.0 to "80.0 %",
    87.5 to "87.5 %",
)

private val DATA_BITRATES = listOf(
    500_000 to "500 kbit/s",
    1_000_000 to "1 Mbit/s",
    2_000_000 to "2 Mbit/s",
    4_000_000 to "4 Mbit/s",
    5_000_000 to "5 Mbit/s",
    8_000_000 to "8 Mbit/s",
)

private val DATA_SAMPLES = listOf(
    60.0 to "60.0 %",
    75.0 to "75.0 %",
)

private val BUS_MODES = listOf(
    BusMode.NORMAL to "Normal",
    BusMode.SILENT to "Silent (listen only)",
    BusMode.INTERNAL_LOOPBACK to "Internal loopback",
    BusMode.EXTERNAL_LOOPBACK to "External loopback",
)
