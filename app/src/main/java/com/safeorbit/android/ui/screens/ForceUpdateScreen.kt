package com.safeorbit.android.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.SecurityUpdateGood
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.safeorbit.android.update.DownloadProgress
import com.safeorbit.android.update.GitHubAppUpdater
import com.safeorbit.android.update.ReleaseUpdateInfo
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
fun ForceUpdateScreen(updateInfo: ReleaseUpdateInfo) {
    BackHandler(enabled = true) { /* Forced update: non-dismissible */ }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var isDownloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(DownloadProgress()) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var hasInstallPerm by remember { mutableStateOf(GitHubAppUpdater.canInstallPackages(context)) }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasInstallPerm = GitHubAppUpdater.canInstallPackages(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val pulse = rememberInfiniteTransition(label = "orbit_pulse")
    val haloScale by pulse.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "halo_scale"
    )
    val animatedSweep by animateFloatAsState(
        targetValue = (progress.percent / 100f) * 360f,
        animationSpec = tween(250),
        label = "ring_sweep"
    )

    val bgBrush = Brush.verticalGradient(
        listOf(Color(0xFF050B16), Color(0xFF0B172B), Color(0xFF060E1D))
    )
    val cyan = Color(0xFF00E5FF)
    val electric = Color(0xFF3B82F6)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .padding(22.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(Modifier.height(18.dp))

            // Animated Orbital Ring + Live Progress
            Box(
                modifier = Modifier.size(188.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(164.dp)
                        .scale(if (isDownloading) haloScale else 1f)
                        .background(
                            Brush.radialGradient(
                                listOf(cyan.copy(alpha = 0.22f), Color.Transparent)
                            ),
                            shape = CircleShape
                        )
                )
                Canvas(modifier = Modifier.size(172.dp)) {
                    val stroke = 11.dp.toPx()
                    val inset = stroke / 2f + 4.dp.toPx()
                    val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                    drawArc(
                        color = Color(0xFF1D3358),
                        startAngle = -90f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                    drawArc(
                        brush = Brush.sweepGradient(listOf(electric, cyan, electric)),
                        startAngle = -90f,
                        sweepAngle = if (isDownloading || downloadedApk != null) animatedSweep else 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = if (downloadedApk != null) Icons.Rounded.SecurityUpdateGood else Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = cyan,
                        modifier = Modifier.size(38.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (isDownloading || downloadedApk != null) "${progress.percent}%" else "v${updateInfo.latestVersion}",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = cyan.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, cyan.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = "MANDATORY UPDATE • v${updateInfo.currentVersion} -> v${updateInfo.latestVersion}",
                        style = MaterialTheme.typography.labelMedium,
                        color = cyan,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = updateInfo.releaseTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "A new SafeOrbit release is required to keep background protection and real-time sync running smoothly.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF94A3B8),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF0F1F3A),
                    border = BorderStroke(1.dp, Color(0xFF1F3862))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "What's New",
                            style = MaterialTheme.typography.titleSmall,
                            color = cyan,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = updateInfo.releaseNotes,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFE2E8F0)
                        )
                    }
                }

                AnimatedVisibility(visible = isDownloading || downloadedApk != null, enter = fadeIn()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val dlMb = progress.bytesDownloaded / (1024.0 * 1024.0)
                        val totMb = progress.totalBytes / (1024.0 * 1024.0)
                        val speedStr = if (progress.speedBytesPerSec >= 1024 * 1024) {
                            String.format(Locale.US, "%.2f MB/s", progress.speedBytesPerSec / (1024.0 * 1024.0))
                        } else {
                            String.format(Locale.US, "%d KB/s", progress.speedBytesPerSec / 1024L)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = String.format(Locale.US, "%.1f MB / %.1f MB", dlMb, totMb),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFCBD5E1)
                            )
                            Text(
                                text = if (downloadedApk != null) "Ready to Install" else speedStr,
                                style = MaterialTheme.typography.bodySmall,
                                color = cyan,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                errorMessage?.let { err ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFF87171),
                        textAlign = TextAlign.Center
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!hasInstallPerm) {
                    OutlinedButton(
                        onClick = { GitHubAppUpdater.openInstallPermissionSettings(context) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Allow 'Install Unknown Apps' Permission", color = cyan)
                    }
                }

                Button(
                    onClick = {
                        val readyFile = downloadedApk
                        if (readyFile != null && readyFile.exists()) {
                            if (!GitHubAppUpdater.canInstallPackages(context)) {
                                GitHubAppUpdater.openInstallPermissionSettings(context)
                            } else {
                                GitHubAppUpdater.installApk(context, readyFile)
                            }
                        } else if (!isDownloading) {
                            errorMessage = null
                            isDownloading = true
                            scope.launch {
                                val res = GitHubAppUpdater.downloadApk(
                                    context = context,
                                    urlString = updateInfo.apkDownloadUrl,
                                    expectedSize = updateInfo.apkSizeBytes,
                                    onProgress = { progress = it }
                                )
                                isDownloading = false
                                res.onSuccess { file ->
                                    downloadedApk = file
                                    if (GitHubAppUpdater.canInstallPackages(context)) {
                                        GitHubAppUpdater.installApk(context, file)
                                    }
                                }.onFailure { ex ->
                                    errorMessage = ex.message ?: "Download failed. Please retry."
                                }
                            }
                        }
                    },
                    enabled = !isDownloading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = electric)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when {
                            isDownloading -> "Downloading Update (${progress.percent}%)..."
                            downloadedApk != null -> "Install SafeOrbit v${updateInfo.latestVersion}"
                            else -> "Update Now"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
