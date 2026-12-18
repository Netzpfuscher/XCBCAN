package org.netzpfuscher.xcb_can.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.netzpfuscher.xcb_can.core.TraceFormat
import org.netzpfuscher.xcb_can.ui.components.StatusPill
import org.netzpfuscher.xcb_can.ui.components.XcbSegmentedOptions
import org.netzpfuscher.xcb_can.ui.screens.AdapterScreen
import org.netzpfuscher.xcb_can.ui.screens.BatteryScreen
import org.netzpfuscher.xcb_can.ui.screens.Ddt4allScreen
import org.netzpfuscher.xcb_can.ui.screens.FilesScreen
import org.netzpfuscher.xcb_can.ui.screens.LiveScreen
import org.netzpfuscher.xcb_can.ui.screens.MarkerPresetsScreen
import org.netzpfuscher.xcb_can.ui.screens.SignalsScreen
import org.netzpfuscher.xcb_can.ui.theme.XcbColors
import org.netzpfuscher.xcb_can.ui.theme.XcbTheme

@Composable
fun XcbApp(viewModel: AppViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showRecordDialog by rememberSaveable { mutableStateOf(false) }

    XcbTheme {
        BackHandler(enabled = state.destination != Destination.LIVE) {
            viewModel.setDestination(Destination.LIVE)
        }

        val activity = context.findActivity()
        DisposableEffect(state.adapter.streaming) {
            val window = activity?.window
            if (state.adapter.streaming) {
                window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            onDispose {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        LaunchedEffect(state.toast?.id) {
            val toast = state.toast ?: return@LaunchedEffect
            snackbarHostState.showSnackbar(toast.message)
            viewModel.clearToast()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(XcbColors.Background)
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 900.dp
                val compactTopBar = maxWidth < 600.dp
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        XcbNavRail(
                            destination = state.destination,
                            onSelect = { viewModel.setDestination(it) },
                        )
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            XcbTopBar(
                                state = state,
                                compact = compactTopBar,
                                onRecord = {
                                    if (state.recording.active) {
                                        viewModel.stopRecording()
                                    } else {
                                        showRecordDialog = true
                                    }
                                },
                            )
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                DestinationContent(state, viewModel)
                            }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        XcbTopBar(
                            state = state,
                            compact = compactTopBar,
                            onRecord = {
                                if (state.recording.active) {
                                    viewModel.stopRecording()
                                } else {
                                    showRecordDialog = true
                                }
                            },
                        )
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            DestinationContent(state, viewModel)
                        }
                        XcbBottomBar(
                            destination = state.destination,
                            onSelect = { viewModel.setDestination(it) },
                        )
                    }
                }

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                        .padding(bottom = if (wide) 0.dp else 72.dp),
                )
            }
        }

        if (showRecordDialog) {
            RecordDialog(
                state = state,
                onDismiss = { showRecordDialog = false },
                onStart = { format, name ->
                    viewModel.startRecording(format, name)
                    showRecordDialog = false
                },
            )
        }
    }
}

@Composable
private fun DestinationContent(state: AppUiState, viewModel: AppViewModel) {
    when (state.destination) {
        Destination.LIVE -> LiveScreen(state, viewModel)
        Destination.SIGNALS -> SignalsScreen(state, viewModel)
        Destination.FILES -> FilesScreen(state, viewModel)
        Destination.ADAPTER -> AdapterScreen(state, viewModel)
        Destination.BATTERY -> BatteryScreen(state, viewModel)
        Destination.MARKERS -> MarkerPresetsScreen(state, viewModel)
        Destination.DDT4ALL -> Ddt4allScreen(viewModel)
    }
}

@Composable
private fun XcbTopBar(
    state: AppUiState,
    compact: Boolean,
    onRecord: () -> Unit,
) {
    Surface(
        color = XcbColors.BackgroundElevated,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.destination.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = XcbColors.Text,
                    maxLines = 1,
                )
                if (!compact) {
                    val dbcName = state.activeDbcPath?.substringAfterLast('/') ?: "no DBC"
                    val sourceName = when {
                        state.source == DataSource.TRACE -> state.trace?.name ?: "no trace"
                        state.trace != null -> "live stream (trace loaded)"
                        else -> "live stream"
                    }
                    Text(
                        text = "XCB CAN Studio · $dbcName · $sourceName",
                        style = MaterialTheme.typography.labelSmall,
                        color = XcbColors.TextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.recording.active) {
                if (!compact) {
                    StatusPill(
                        text = if (state.recording.paused) "REC PAUSED" else "REC",
                        color = XcbColors.Danger,
                    )
                }
            }
            Button(
                onClick = onRecord,
                enabled = state.adapter.streaming || state.recording.active,
                shape = RoundedCornerShape(11.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 46.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.recording.active) XcbColors.Danger else XcbColors.Primary,
                    contentColor = if (state.recording.active) XcbColors.OnPrimary else XcbColors.OnPrimary,
                    disabledContainerColor = XcbColors.Border,
                    disabledContentColor = XcbColors.TextMuted,
                ),
            ) {
                Text(
                    text = if (state.recording.active) {
                        if (compact) "Stop" else "Stop REC"
                    } else {
                        if (compact) "Rec" else "Record"
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun XcbNavRail(destination: Destination, onSelect: (Destination) -> Unit) {
    NavigationRail(
        modifier = Modifier.fillMaxHeight().width(96.dp),
        containerColor = XcbColors.BackgroundElevated,
        windowInsets = WindowInsets(0, 0, 0, 0),
    ) {
        Spacer(Modifier.height(12.dp))
        Destination.entries.forEach { item ->
            NavigationRailItem(
                selected = destination == item,
                onClick = { onSelect(item) },
                icon = { Icon(iconFor(item), contentDescription = item.label) },
                label = {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                },
                alwaysShowLabel = true,
                colors = androidx.compose.material3.NavigationRailItemDefaults.colors(
                    selectedIconColor = XcbColors.Primary,
                    selectedTextColor = XcbColors.Primary,
                    indicatorColor = XcbColors.Primary.copy(alpha = 0.16f),
                    unselectedIconColor = XcbColors.TextDim,
                    unselectedTextColor = XcbColors.TextDim,
                ),
            )
        }
    }
}

@Composable
private fun XcbBottomBar(destination: Destination, onSelect: (Destination) -> Unit) {
    NavigationBar(containerColor = XcbColors.BackgroundElevated) {
        Destination.entries.forEach { item ->
            NavigationBarItem(
                selected = destination == item,
                onClick = { onSelect(item) },
                icon = { Icon(iconFor(item), contentDescription = item.label) },
                label = {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                },
                colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                    selectedIconColor = XcbColors.Primary,
                    selectedTextColor = XcbColors.Primary,
                    indicatorColor = XcbColors.Primary.copy(alpha = 0.16f),
                    unselectedIconColor = XcbColors.TextDim,
                    unselectedTextColor = XcbColors.TextDim,
                ),
            )
        }
    }
}

private fun iconFor(destination: Destination): ImageVector = when (destination) {
    Destination.LIVE -> Icons.Filled.PlayArrow
    Destination.SIGNALS -> Icons.AutoMirrored.Filled.List
    Destination.FILES -> Icons.Filled.Info
    Destination.ADAPTER -> Icons.Filled.Settings
    Destination.BATTERY -> BatteryFullIcon
    Destination.MARKERS -> Icons.Filled.Star
    Destination.DDT4ALL -> Icons.Filled.Build
}

private val BatteryFullIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "BatteryFull",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(15.67f, 4f)
            horizontalLineTo(14f)
            verticalLineTo(2f)
            horizontalLineTo(10f)
            verticalLineTo(4f)
            horizontalLineTo(8.33f)
            curveTo(7.6f, 4f, 7f, 4.6f, 7f, 5.33f)
            verticalLineTo(20.66f)
            curveTo(7f, 21.4f, 7.6f, 22f, 8.33f, 22f)
            horizontalLineTo(15.67f)
            curveTo(16.4f, 22f, 17f, 21.4f, 17f, 20.67f)
            verticalLineTo(5.33f)
            curveTo(17f, 4.6f, 16.4f, 4f, 15.67f, 4f)
            close()
        }
    }.build()
}

@Composable
private fun RecordDialog(
    state: AppUiState,
    onDismiss: () -> Unit,
    onStart: (TraceFormat, String) -> Unit,
) {
    var format by rememberSaveable { mutableStateOf(TraceFormat.BLF) }
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start live recording") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!state.adapter.streaming) {
                    Text(
                        text = "The bus must be streaming before recording can start.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = XcbColors.Warn,
                    )
                }
                Text(
                    text = "Choose a format. A blank name creates a timestamped file in the workspace.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                )
                XcbSegmentedOptions(
                    options = listOf(
                        TraceFormat.BLF to "BLF",
                        TraceFormat.CANDUMP to "candump",
                        TraceFormat.ASC to "ASC",
                    ),
                    selected = format,
                    onSelect = { format = it },
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("File name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "BLF is binary and keeps markers; candump and ASC are text formats. The recording is written to " +
                        state.paths.workspace.substringAfterLast('/') + "/.",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextMuted,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onStart(format, name) },
                enabled = state.adapter.streaming,
            ) { Text("Start recording") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
