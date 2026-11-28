package com.flight80.monitor.ui.camera

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.flight80.monitor.rtsp.CameraStream
import com.flight80.monitor.rtsp.RtspConfig
import com.flight80.monitor.ui.theme.Flight80Colors

@Composable
fun ConnectCameraRoute(
    viewModel: ConnectCameraViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val player by viewModel.player.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onStart()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        val isRotating = context.findActivity()?.isChangingConfigurations == true
        viewModel.onStop(isChangingConfigurations = isRotating)
    }

    ConnectCameraScreen(
        uiState = uiState,
        player = player,
        onIpAddressChange = viewModel::onIpAddressChange,
        onPortChange = viewModel::onPortChange,
        onUsernameChange = viewModel::onUsernameChange,
        onPasswordChange = viewModel::onPasswordChange,
        onStreamSelected = viewModel::onStreamSelected,
        onConnectClick = viewModel::connect,
        onDisconnectClick = viewModel::disconnect,
        onDismissError = viewModel::dismissError,
    )
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectCameraScreen(
    uiState: CameraUiState,
    player: ExoPlayer?,
    onIpAddressChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onStreamSelected: (CameraStream) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onDismissError: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var passwordVisible by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        containerColor = Flight80Colors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Flight80Colors.Background,
                    titleContentColor = Flight80Colors.TextPrimary,
                ),
                title = {
                    Column {
                        Text(
                            text = "Flight-80 Monitor",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            text = "Connect Camera • Local Wi-Fi RTSP",
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                },
                actions = {
                    ConnectionStatusBadge(
                        status = uiState.status,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            LiveVideoPreviewCard(
                uiState = uiState,
                player = player,
            )

            AnimatedVisibility(visible = uiState.errorMessage != null) {
                uiState.errorMessage?.let { message ->
                    ErrorMessageCard(
                        message = message,
                        onDismiss = onDismissError,
                    )
                }
            }

            CameraConnectionFormCard(
                uiState = uiState,
                passwordVisible = passwordVisible,
                onTogglePasswordVisibility = { passwordVisible = !passwordVisible },
                onIpAddressChange = onIpAddressChange,
                onPortChange = onPortChange,
                onUsernameChange = onUsernameChange,
                onPasswordChange = onPasswordChange,
                onStreamSelected = onStreamSelected,
                onConnectAction = {
                    focusManager.clearFocus()
                    onConnectClick()
                },
            )

            ConnectionControlsRow(
                isConnectEnabled = !uiState.isConnectingOrConnected && uiState.ipAddress.isNotBlank(),
                isDisconnectEnabled = uiState.isConnectingOrConnected,
                isConnecting = uiState.status == ConnectionStatus.CONNECTING,
                onConnectClick = {
                    focusManager.clearFocus()
                    onConnectClick()
                },
                onDisconnectClick = {
                    focusManager.clearFocus()
                    onDisconnectClick()
                },
            )

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ConnectionStatusBadge(
    status: ConnectionStatus,
    modifier: Modifier = Modifier,
) {
    val dotColor = when (status) {
        ConnectionStatus.CONNECTED -> Flight80Colors.Connected
        ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> Flight80Colors.Connecting
        ConnectionStatus.ERROR -> Flight80Colors.Error
        ConnectionStatus.DISCONNECTED -> Flight80Colors.TextMuted
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = Flight80Colors.SurfaceElevated,
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = status.label,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = Flight80Colors.TextPrimary,
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun LiveVideoPreviewCard(
    uiState: CameraUiState,
    player: ExoPlayer?,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Flight80Colors.VideoSurface),
                contentAlignment = Alignment.Center,
            ) {
                if (player != null) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                setShutterBackgroundColor(AndroidColor.BLACK)
                                keepScreenOn = true
                            }
                        },
                        update = { playerView ->
                            if (playerView.player !== player) {
                                playerView.player = player
                            }
                            playerView.keepScreenOn = uiState.isConnectingOrConnected
                        },
                        onRelease = { playerView ->
                            playerView.keepScreenOn = false
                            playerView.player = null
                        },
                    )
                }

                when (uiState.status) {
                    ConnectionStatus.DISCONNECTED -> {
                        PreviewOverlayMessage(
                            icon = {
                                Icon(
                                    imageVector = Icons.Outlined.VideocamOff,
                                    contentDescription = null,
                                    tint = Flight80Colors.TextMuted,
                                    modifier = Modifier.size(34.dp),
                                )
                            },
                            title = "No active camera stream",
                            subtitle = "Enter your Imou camera IP and credentials below, then tap Connect.",
                        )
                    }

                    ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(horizontal = 24.dp),
                            ) {
                                CircularProgressIndicator(
                                    color = Flight80Colors.Primary,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(34.dp),
                                )
                                Text(
                                    text = if (uiState.status == ConnectionStatus.CONNECTING) {
                                        "Connecting to ${uiState.selectedStream.label}…"
                                    } else {
                                        "Buffering ${uiState.selectedStream.label}…"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Flight80Colors.TextPrimary,
                                )
                            }
                        }
                    }

                    ConnectionStatus.ERROR -> {
                        PreviewOverlayMessage(
                            icon = {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = Flight80Colors.Error,
                                    modifier = Modifier.size(34.dp),
                                )
                            },
                            title = "Stream unavailable",
                            subtitle = "Check the error message below and tap Connect to retry.",
                        )
                    }

                    ConnectionStatus.CONNECTED -> {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.68f))
                                .border(1.dp, Flight80Colors.Border, RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Flight80Colors.Connected),
                            )
                            Text(
                                text = if (uiState.hasVideoDimensions) {
                                    "LIVE • ${uiState.selectedStream.label} • ${uiState.videoWidth}×${uiState.videoHeight}"
                                } else {
                                    "LIVE • ${uiState.selectedStream.label}"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = Flight80Colors.TextPrimary,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Flight80Colors.Surface)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Videocam,
                    contentDescription = null,
                    tint = if (uiState.status == ConnectionStatus.CONNECTED) {
                        Flight80Colors.Primary
                    } else {
                        Flight80Colors.TextMuted
                    },
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = uiState.previewTargetUrl,
                    style = MaterialTheme.typography.labelMedium,
                    color = Flight80Colors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PreviewOverlayMessage(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        icon()
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = Flight80Colors.TextPrimary,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = Flight80Colors.TextMuted,
        )
    }
}

@Composable
private fun ErrorMessageCard(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Flight80Colors.ErrorContainer,
        border = BorderStroke(1.dp, Flight80Colors.ErrorBorder),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = "Connection error",
                tint = Flight80Colors.Error,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(20.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFECACA),
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Dismiss error",
                    tint = Color(0xFFFCA5A5),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun CameraConnectionFormCard(
    uiState: CameraUiState,
    passwordVisible: Boolean,
    onTogglePasswordVisibility: () -> Unit,
    onIpAddressChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onStreamSelected: (CameraStream) -> Unit,
    onConnectAction: () -> Unit,
) {
    val fieldsEnabled = !uiState.isConnectingOrConnected
    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Flight80Colors.Primary,
        unfocusedBorderColor = Flight80Colors.Border,
        disabledBorderColor = Flight80Colors.Border.copy(alpha = 0.5f),
        focusedLabelColor = Flight80Colors.Primary,
        unfocusedLabelColor = Flight80Colors.TextMuted,
        focusedTextColor = Flight80Colors.TextPrimary,
        unfocusedTextColor = Flight80Colors.TextPrimary,
        disabledTextColor = Flight80Colors.TextMuted,
        cursorColor = Flight80Colors.Primary,
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Wifi,
                    contentDescription = null,
                    tint = Flight80Colors.Primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Imou Camera Connection",
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = uiState.ipAddress,
                    onValueChange = onIpAddressChange,
                    enabled = fieldsEnabled,
                    singleLine = true,
                    label = { Text("Camera IP Address") },
                    placeholder = { Text("192.168.1.100") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    colors = textFieldColors,
                    modifier = Modifier.weight(2.2f),
                )

                OutlinedTextField(
                    value = uiState.port,
                    onValueChange = onPortChange,
                    enabled = fieldsEnabled,
                    singleLine = true,
                    label = { Text("RTSP Port") },
                    placeholder = { Text(RtspConfig.DEFAULT_RTSP_PORT.toString()) },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
                    colors = textFieldColors,
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = uiState.username,
                onValueChange = onUsernameChange,
                enabled = fieldsEnabled,
                singleLine = true,
                label = { Text("Username") },
                placeholder = { Text("admin") },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                ),
                colors = textFieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = uiState.password,
                onValueChange = onPasswordChange,
                enabled = fieldsEnabled,
                singleLine = true,
                label = { Text("Password / Safety Code") },
                visualTransformation = if (passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = onTogglePasswordVisibility) {
                        Icon(
                            imageVector = if (passwordVisible) {
                                Icons.Outlined.VisibilityOff
                            } else {
                                Icons.Outlined.Visibility
                            },
                            contentDescription = if (passwordVisible) {
                                "Hide password"
                            } else {
                                "Show password"
                            },
                            tint = Flight80Colors.TextMuted,
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (fieldsEnabled) {
                            onConnectAction()
                        }
                    },
                ),
                colors = textFieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            StreamSelectorSection(
                selectedStream = uiState.selectedStream,
                isActiveSession = uiState.isConnectingOrConnected,
                onStreamSelected = onStreamSelected,
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = Flight80Colors.SurfaceElevated,
                border = BorderStroke(1.dp, Flight80Colors.Border),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Stream path: ${uiState.selectedStream.path}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = Flight80Colors.TextPrimary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = Flight80Colors.TextMuted,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Credentials remain in memory for this session only and are never logged or uploaded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamSelectorSection(
    selectedStream: CameraStream,
    isActiveSession: Boolean,
    onStreamSelected: (CameraStream) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Camera Stream",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = Flight80Colors.TextMuted,
            )
            if (isActiveSession) {
                Text(
                    text = "Tap to switch & reconnect",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.Primary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf(CameraStream.SUBSTREAM, CameraStream.MAIN_STREAM).forEach { stream ->
                val isSelected = selectedStream == stream
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics {
                            role = Role.RadioButton
                            selected = isSelected
                        }
                        .clickable { onStreamSelected(stream) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) {
                        Flight80Colors.Primary.copy(alpha = 0.14f)
                    } else {
                        Flight80Colors.SurfaceElevated
                    },
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) Flight80Colors.Primary else Flight80Colors.Border,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stream.label,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isSelected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                        )
                        Text(
                            text = "subtype=${stream.subtype}" + if (stream == CameraStream.SUBSTREAM) " (Default)" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionControlsRow(
    isConnectEnabled: Boolean,
    isDisconnectEnabled: Boolean,
    isConnecting: Boolean,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = onConnectClick,
            enabled = isConnectEnabled,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Flight80Colors.Primary,
                contentColor = Flight80Colors.OnPrimary,
                disabledContainerColor = Flight80Colors.SurfaceElevated,
                disabledContentColor = Flight80Colors.TextMuted,
            ),
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
        ) {
            if (isConnecting) {
                CircularProgressIndicator(
                    color = Flight80Colors.TextPrimary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Connecting…")
            } else {
                Text(
                    text = "Connect",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        OutlinedButton(
            onClick = onDisconnectClick,
            enabled = isDisconnectEnabled,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                width = 1.dp,
                color = if (isDisconnectEnabled) Flight80Colors.Error else Flight80Colors.Border,
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = Flight80Colors.Error,
                disabledContentColor = Flight80Colors.TextMuted,
            ),
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
        ) {
            Text(
                text = "Disconnect",
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
