package com.brickemupy.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.brickemupy.android.R
import com.brickemupy.android.ui.EmulatorUiState
import com.brickemupy.android.ui.EmulatorViewModel
import com.brickemupy.android.util.BackgroundRestrictionHelper

/**
 * First-run Material 3 Expressive setup wizard for Emugotchi:
 *  - Step 0: App Icon SVG + Welcome message
 *  - Step 1: Background running, Notifications, Keep Awake Color Tama screens
 *  - Step 2: Download Tamagotchi ROM pack from Archive.org (auto-unzip & attach) OR provide own ROMs
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    uiState: EmulatorUiState,
    viewModel: EmulatorViewModel,
    onOpenFolderPicker: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var step by remember { mutableIntStateOf(0) }

    var isUnrestrictedBg by remember {
        mutableStateOf(BackgroundRestrictionHelper.isUnrestricted(context))
    }
    var hasNotifPerm by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isUnrestrictedBg = BackgroundRestrictionHelper.isUnrestricted(context)
                hasNotifPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        cs.surfaceContainerLowest,
                        cs.surfaceContainer,
                        cs.primaryContainer.copy(alpha = 0.28f)
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Step Indicator Dots
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                repeat(3) { idx ->
                    val active = idx == step
                    Box(
                        modifier = Modifier
                            .height(8.dp)
                            .width(if (active) 28.dp else 8.dp)
                            .clip(CircleShape)
                            .background(if (active) cs.primary else cs.outlineVariant)
                    )
                }
            }

            AnimatedContent(
                targetState = step,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                label = "onboardingStep"
            ) { currentStep ->
                when (currentStep) {
                    0 -> {
                        // STEP 1: Welcome + App Icon SVG
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Surface(
                                shape = RoundedCornerShape(36.dp),
                                tonalElevation = 6.dp,
                                shadowElevation = 10.dp,
                                modifier = Modifier.size(136.dp)
                            ) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_launcher_background),
                                        contentDescription = null,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_launcher_foreground),
                                        contentDescription = "Emugotchi App Icon",
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }

                            Spacer(Modifier.height(22.dp))

                            Text(
                                text = "Emugotchi",
                                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                                color = cs.primary,
                                textAlign = TextAlign.Center
                            )

                            Spacer(Modifier.height(14.dp))

                            Card(
                                shape = MaterialTheme.shapes.extraLarge,
                                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerHigh),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Welcome to Emugotchi, a Tamagotchi emulator for Android for all Tamagotchi generations, plus various digital pets and brick games and handheld devices from the 1980s and 1990s",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = cs.onSurface,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(20.dp)
                                )
                            }

                            Spacer(Modifier.height(16.dp))

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                listOf(
                                    "Vintage & Connection",
                                    "Color • M!x • ON • Pix • Smart • Paradise",
                                    "Wear OS Companion",
                                    "Home Widgets",
                                    "Dual Device Link"
                                ).forEach { badge ->
                                    AssistChip(
                                        onClick = {},
                                        label = { Text(badge, style = MaterialTheme.typography.labelMedium) }
                                    )
                                }
                            }
                        }
                    }

                    1 -> {
                        // STEP 2: Background Running, Notifications, Keep Awake Color Tama Screens
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Recommended Setup",
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Enable these options so your virtual pets stay alive, notify you when they call, and keep color screens visible while playing.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant
                            )

                            // 1. Background Running
                            Card(
                                shape = MaterialTheme.shapes.extraLarge,
                                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, tint = cs.primary)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Unrestricted Background Running", style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                text = if (isUnrestrictedBg) {
                                                    "Unrestricted battery permission is active"
                                                } else {
                                                    "Prevents Android from freezing widgets, Wear OS mirror, and active pets"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant
                                            )
                                        }
                                        if (isUnrestrictedBg) {
                                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = cs.primary)
                                        }
                                    }
                                    if (!isUnrestrictedBg) {
                                        FilledTonalButton(
                                            onClick = { BackgroundRestrictionHelper.requestUnrestrictedBackground(context) },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Allow Unrestricted Background Usage")
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "Keep emulator running with screen off",
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Switch(
                                            checked = uiState.prefs.keepRunningScreenOff,
                                            onCheckedChange = { viewModel.setKeepRunningScreenOff(it) }
                                        )
                                    }
                                }
                            }

                            // 2. Notifications
                            Card(
                                shape = MaterialTheme.shapes.extraLarge,
                                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = cs.secondary)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Attention Call Notifications", style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                text = "Get notified when your Tamagotchi calls for food, care, or attention",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = uiState.prefs.attentionCallNotifications,
                                            onCheckedChange = { enabled ->
                                                if (enabled) onRequestNotificationPermission()
                                                viewModel.setAttentionCallNotifications(enabled)
                                            }
                                        )
                                    }
                                    if (!hasNotifPerm) {
                                        OutlinedButton(
                                            onClick = {
                                                onRequestNotificationPermission()
                                                viewModel.setAttentionCallNotifications(true)
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Grant Notification Permission")
                                        }
                                    }
                                }
                            }

                            // 3. Keep Color Tama Screens Awake
                            Card(
                                shape = MaterialTheme.shapes.extraLarge,
                                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(Icons.Rounded.WbSunny, contentDescription = null, tint = cs.tertiary)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Keep Color Tama Screens Awake", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            text = "Prevents Plus Color, iD, P's, 4U, M!x, ON/Meets, Smart & Paradise LCDs from turning black after inactivity",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = uiState.prefs.keepColorDisplayAwake,
                                        onCheckedChange = { viewModel.setKeepColorDisplayAwake(it) }
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        // STEP 3: Final Screen — Archive.org ROM Pack Download or Own ROMs
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Add Tamagotchi ROMs",
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Choose whether to automatically download and attach the complete Tamagotchi ROM pack from Archive.org, or provide your own ROM dumps.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant
                            )

                            // Archive.org Auto-Download Card
                            Card(
                                shape = MaterialTheme.shapes.extraLarge,
                                colors = CardDefaults.cardColors(containerColor = cs.primaryContainer),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.CloudDownload,
                                            contentDescription = null,
                                            tint = cs.onPrimaryContainer,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Download from Archive.org",
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                                color = cs.onPrimaryContainer
                                            )
                                            Text(
                                                text = "tamaroms.zip (~85 MB) • Unzips and attaches all Tamagotchi ROMs automatically",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onPrimaryContainer.copy(alpha = 0.85f)
                                            )
                                        }
                                    }

                                    if (uiState.romPackDownloadInProgress) {
                                        LinearProgressIndicator(
                                            progress = { (uiState.romPackDownloadPercent / 100f).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Text(
                                            text = "${uiState.romPackDownloadPercent}% • ${uiState.romPackDownloadStatus}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = cs.onPrimaryContainer
                                        )
                                    } else {
                                        Button(
                                            onClick = { viewModel.downloadArchiveRomPack(completeOnboardingAfter = true) },
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = MaterialTheme.shapes.large
                                        ) {
                                            Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Download & Auto-Attach ROM Pack")
                                        }
                                    }
                                }
                            }

                            // Provide Own ROMs Card
                            Card(
                                shape = MaterialTheme.shapes.extraLarge,
                                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = cs.secondary)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Provide Your Own ROMs",
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Text(
                                                text = "Link a folder on your device containing .bin ROM dumps, or attach ROMs later in the Library tab.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                onOpenFolderPicker()
                                                viewModel.completeOnboarding()
                                            },
                                            enabled = !uiState.romPackDownloadInProgress,
                                            modifier = Modifier.weight(1f),
                                            shape = MaterialTheme.shapes.large
                                        ) {
                                            Text("Link Folder")
                                        }
                                        FilledTonalButton(
                                            onClick = { viewModel.completeOnboarding() },
                                            enabled = !uiState.romPackDownloadInProgress,
                                            modifier = Modifier.weight(1f),
                                            shape = MaterialTheme.shapes.large
                                        ) {
                                            Text("Start Emugotchi")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Footer Navigation Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (step > 0) {
                    TextButton(
                        onClick = { step-- },
                        enabled = !uiState.romPackDownloadInProgress
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Back")
                    }
                } else {
                    TextButton(onClick = { viewModel.completeOnboarding() }) {
                        Text("Skip")
                    }
                }

                if (step < 2) {
                    Button(
                        onClick = { step++ },
                        shape = MaterialTheme.shapes.large
                    ) {
                        Text(if (step == 0) "Get Started" else "Next")
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
            }
        }
    }
}
