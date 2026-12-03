package com.island.recorder.ui.activity

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.island.recorder.R
import com.island.recorder.domain.device.model.PermissionType
import com.island.recorder.domain.device.provider.PermissionChecker
import com.island.recorder.domain.recording.model.AudioSource
import com.island.recorder.domain.recording.model.RecordingSettings
import com.island.recorder.domain.recording.model.RecordingState
import com.island.recorder.domain.settings.model.AppPreferences
import com.island.recorder.domain.settings.repository.AppSettingsRepository
import com.island.recorder.domain.settings.repository.BooleanSetting
import com.island.recorder.domain.settings.repository.StringSetting
import com.island.recorder.framework.privileged.Authorizer
import com.island.recorder.framework.privileged.DeviceCapability
import com.island.recorder.framework.privileged.RootMode
import com.island.recorder.framework.privileged.ShizukuMode
import com.island.recorder.framework.privileged.provider.DeviceCapabilityProvider
import com.island.recorder.framework.privileged.core.infrastructure.lifecycle.RecordingRootProcessSession
import com.island.recorder.framework.privileged.provider.ScreenShareProtectionCoordinator
import com.island.recorder.framework.service.RecorderService
import com.island.recorder.ui.common.permission.PermissionRequester
import com.island.recorder.ui.theme.IslandRecorderTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject
import timber.log.Timber
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.layout.DialogDefaults
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowSpinnerPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

class RecordingShortcutActivity : ComponentActivity() {

    private val appSettingsRepo: AppSettingsRepository by inject()
    private val permissionChecker: PermissionChecker by inject()
    private val appScope: CoroutineScope by inject()
    private val rootProcessSession: RecordingRootProcessSession by inject()
    private val protectionCoordinator: ScreenShareProtectionCoordinator by inject()
    private var rootProcessSessionOwner = 0L
    private var projectionRequested = false
    private var projectionLaunchInProgress = false
    private var protectionToken: String? = null
    private var preparedSettings: RecordingSettings? = null
    private var startWithCountdown = false
    private lateinit var permissionRequester: PermissionRequester

    private val countdownPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.isNotEmpty() && results.values.all { it }) {
            startRecording()
        } else {
            finish()
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (protectionToken == null) {
            if (result.resultCode == RESULT_OK && result.data != null) {
                lifecycleScope.launch {
                    val settings = appSettingsRepo.recordingSettingsFlow.first()
                    if (RecorderService.recordingState.value !is RecordingState.Idle) {
                        finish()
                        return@launch
                    }
                    val intent = Intent(this@RecordingShortcutActivity, RecorderService::class.java).apply {
                        action = RecorderService.ACTION_START_RECORDING
                        putExtra(RecorderService.EXTRA_RESULT_CODE, result.resultCode)
                        putExtra(RecorderService.EXTRA_RESULT_DATA, result.data)
                        putExtra(RecorderService.EXTRA_SETTINGS, settings)
                        putExtra(RecorderService.EXTRA_START_WITH_COUNTDOWN, startWithCountdown)
                    }
                    if (appSettingsRepo.currentPreferences.authorizer == Authorizer.Root) {
                        withContext(Dispatchers.IO) {
                            rootProcessSession.handOffToRecorderService(rootProcessSessionOwner)
                        }
                    }
                    try {
                        startService(intent)
                    } catch (e: Exception) {
                        withContext(Dispatchers.IO) {
                            rootProcessSession.releaseRecorderService()
                        }
                        throw e
                    }
                    finish()
                }
            } else {
                Timber.w("MediaProjection permission denied")
                finish()
            }
            return@registerForActivityResult
        }
        appScope.launch(Dispatchers.Main) {
            val token = protectionToken
            val settings = preparedSettings
            try {
                if (result.resultCode != RESULT_OK || result.data == null || settings == null ||
                    RecorderService.recordingState.value !is RecordingState.Idle
                ) {
                    if (result.resultCode != RESULT_OK) {
                        Timber.w("MediaProjection permission denied")
                    }
                    token?.let { restoreProtection(it) }
                    return@launch
                }
                val intent = Intent(this@RecordingShortcutActivity, RecorderService::class.java).apply {
                    action = RecorderService.ACTION_START_RECORDING
                    putExtra(RecorderService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(RecorderService.EXTRA_RESULT_DATA, result.data)
                    putExtra(RecorderService.EXTRA_SETTINGS, settings)
                    putExtra(RecorderService.EXTRA_START_WITH_COUNTDOWN, startWithCountdown)
                    token?.let { putExtra(RecorderService.EXTRA_PROTECTION_TOKEN, it) }
                }
                if (appSettingsRepo.currentPreferences.authorizer == Authorizer.Root) {
                    withContext(Dispatchers.IO) {
                        rootProcessSession.handOffToRecorderService(rootProcessSessionOwner)
                    }
                }
                if (token != null && !protectionCoordinator.handOff(token)) {
                    throw IllegalStateException("Failed to hand off screen share protection")
                }
                checkNotNull(startService(intent)) { "Recorder service did not start" }
            } catch (e: Exception) {
                Timber.e(e, "Failed to start recorder service")
                token?.let { restoreProtection(it) }
                withContext(Dispatchers.IO) { rootProcessSession.releaseRecorderService() }
                Toast.makeText(
                    this@RecordingShortcutActivity,
                    R.string.error_recording_failed,
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                finish()
            }
        }
    }

    private fun startRecording() {
        lifecycleScope.launch {
            val settings = appSettingsRepo.recordingSettingsFlow.first()
            if (!hasPostNotificationsPermission()) {
                Timber.w("Post notifications permission is required")
                if (startWithCountdown) finish()
                return@launch
            }
            if (settings.audioSource.usesMicrophone() && !hasRecordAudioPermission()) {
                Timber
                    .w("Record audio permission is required for ${settings.audioSource}")
                if (startWithCountdown) finish()
                return@launch
            }
            launchMediaProjection(settings)
        }
    }

    private fun launchMediaProjection(settings: RecordingSettings) {
        if (projectionRequested || projectionLaunchInProgress) return
        if (!settings.bypassAndroidScreenShareProtection &&
            !settings.bypassColorOsScreenShareProtection
        ) {
            projectionRequested = true
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
            return
        }
        projectionLaunchInProgress = true
        appScope.launch(Dispatchers.IO) {
            try {
                val preparation = protectionCoordinator.prepare(
                    settings.bypassAndroidScreenShareProtection,
                    settings.bypassColorOsScreenShareProtection
                )
                if (!preparation.success) {
                    withContext(Dispatchers.Main) {
                        showPreparationFailure(preparation)
                        finish()
                    }
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    protectionToken = preparation.token
                    if (isFinishing || isDestroyed) {
                        preparation.token?.let { protectionCoordinator.restore(it) }
                        return@withContext
                    }
                    preparedSettings = settings
                    val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val request = manager.createScreenCaptureIntent()
                    projectionRequested = true
                    mediaProjectionLauncher.launch(request)
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to request MediaProjection permission")
                protectionToken?.let { restoreProtection(it) }
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@RecordingShortcutActivity,
                        R.string.error_recording_failed,
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
                }
            } finally {
                withContext(Dispatchers.Main) { projectionLaunchInProgress = false }
            }
        }
    }

    private suspend fun restoreProtection(token: String) {
        if (!protectionCoordinator.restore(token)) {
            showRestoreFailure()
        }
    }

    private suspend fun showPreparationFailure(
        preparation: ScreenShareProtectionCoordinator.Preparation
    ) {
        if (preparation.inUse) {
            Toast.makeText(this, R.string.error_platform_protection_in_use,
                Toast.LENGTH_SHORT).show()
            return
        }
        if (preparation.failedAndroid) {
            Toast.makeText(this, R.string.error_android_screen_share_protection_bypass,
                Toast.LENGTH_LONG).show()
        }
        if (preparation.failedColorOs) {
            Toast.makeText(this, R.string.error_coloros_screen_share_protection_bypass,
                Toast.LENGTH_LONG).show()
        }
        if (!preparation.failedAndroid && !preparation.failedColorOs && preparation.restored) {
            Toast.makeText(this, R.string.error_platform_protection_prepare,
                Toast.LENGTH_LONG).show()
        }
        if (!preparation.restored) {
            showRestoreFailure()
        }
    }

    private suspend fun showRestoreFailure() {
        val (android, colorOs) = protectionCoordinator.pendingPlatforms()
        withContext(Dispatchers.Main) {
            if (android) Toast.makeText(this@RecordingShortcutActivity,
                R.string.error_android_screen_share_protection_restore, Toast.LENGTH_LONG).show()
            if (colorOs) Toast.makeText(this@RecordingShortcutActivity,
                R.string.error_coloros_screen_share_protection_restore, Toast.LENGTH_LONG).show()
            if (!android && !colorOs) Toast.makeText(this@RecordingShortcutActivity,
                R.string.error_platform_protection_restore_pending, Toast.LENGTH_LONG).show()
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        permissionChecker.hasPermission(PermissionType.RecordAudio)

    private fun hasPostNotificationsPermission(): Boolean =
        permissionChecker.hasPermission(PermissionType.PostNotifications)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rootProcessSessionOwner = savedInstanceState?.getLong(ROOT_SESSION_OWNER_KEY)
            ?.takeIf { it != 0L }
            ?: rootProcessSession.newShortcutOwner()
        permissionRequester = PermissionRequester(this, permissionChecker)
        projectionRequested = savedInstanceState?.getBoolean(PROJECTION_REQUESTED_KEY) == true
        val preparationInterrupted =
            savedInstanceState?.getBoolean(PREPARATION_IN_PROGRESS_KEY) == true
        protectionToken = savedInstanceState?.getString(PROTECTION_TOKEN_KEY)
        preparedSettings = savedInstanceState?.getParcelable(PREPARED_SETTINGS_KEY, RecordingSettings::class.java)
        startWithCountdown = savedInstanceState?.getBoolean(START_WITH_COUNTDOWN_KEY) == true

        if (RecorderService.recordingState.value !is RecordingState.Idle) {
            finish()
            return
        }

        // The previous Activity owns any unfinished preparation and restores it on destruction.
        if (preparationInterrupted && !projectionRequested) {
            finish()
            return
        }

        if (projectionRequested || startWithCountdown) return

        lifecycleScope.launch {
            val preferences = appSettingsRepo.preferencesFlow.first()
            if (preferences.authorizer == Authorizer.Root) {
                launch(Dispatchers.IO) {
                    rootProcessSession.warmUpForShortcut(rootProcessSessionOwner)
                }
            }
            val settings = preferences.recordingSettings
            if (settings.skipStartConfirmation) {
                startWithCountdown = true
                val missingPermissions = buildList {
                    if (!hasPostNotificationsPermission()) add(Manifest.permission.POST_NOTIFICATIONS)
                    if (settings.audioSource.usesMicrophone() && !hasRecordAudioPermission()) {
                        add(Manifest.permission.RECORD_AUDIO)
                    }
                }
                if (missingPermissions.isEmpty()) {
                    launchMediaProjection(settings)
                } else {
                    countdownPermissionsLauncher.launch(missingPermissions.toTypedArray())
                }
            } else {
                showRecordingDialog()
            }
        }
    }

    private fun showRecordingDialog() {
        var hasRecordAudioPermissionState by mutableStateOf(hasRecordAudioPermission())
        var hasPostNotificationsPermissionState by mutableStateOf(hasPostNotificationsPermission())
        if (!hasRecordAudioPermissionState || !hasPostNotificationsPermissionState) {
            permissionRequester.requestPermissions(
                setOf(PermissionType.RecordAudio, PermissionType.PostNotifications)
            ) { results ->
                hasRecordAudioPermissionState = results[PermissionType.RecordAudio] == true
                hasPostNotificationsPermissionState =
                    results[PermissionType.PostNotifications] == true
            }
        }

        setContent {
            IslandRecorderTheme {
                val appSettingsRepo = koinInject<AppSettingsRepository>()
                val capabilityProvider = koinInject<DeviceCapabilityProvider>()
                val scope = rememberCoroutineScope()
                LaunchedEffect(capabilityProvider) {
                    capabilityProvider.refreshPrivilegeStatus()
                }
                val preferences by appSettingsRepo.preferencesFlow.collectAsStateWithLifecycle(
                    AppPreferences()
                )
                val settings = preferences.recordingSettings
                val capability by capabilityProvider.capabilityFlow.collectAsStateWithLifecycle()
                val showTouchesEnabled = capability.isAuthorizerAvailable(preferences.authorizer)
                val audioSourceRequiresPermission = settings.audioSource.usesMicrophone()
                val permissionWarning = when {
                    !hasPostNotificationsPermissionState ->
                        R.string.permission_notifications_required

                    audioSourceRequiresPermission && !hasRecordAudioPermissionState ->
                        R.string.permission_audio_required

                    else -> null
                }
                val canStart = permissionWarning == null

                var showDialog by remember { mutableStateOf(true) }

                val windowInfo = LocalWindowInfo.current
                val density = LocalDensity.current
                val containerSize = windowInfo.containerSize

                val isLandscape = containerSize.width > containerSize.height
                val windowWidth = with(density) { containerSize.width.toDp() }

                val dialogMaxWidth = if (isLandscape) {
                    (windowWidth - 48.dp)
                        .coerceAtLeast(520.dp)
                        .coerceAtMost(640.dp)
                } else {
                    DialogDefaults.MaxWidth
                }

                WindowDialog(
                    show = showDialog,
                    onDismissRequest = {
                        showDialog = false
                        finish()
                    },
                    title = null,
                    insideMargin = DpSize.Zero,
                    modifier = Modifier.widthIn(max = dialogMaxWidth)
                ) {
                    if (isLandscape) {
                        // Landscape: full-width title/summary, then options | divider | buttons.
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = DialogContentVerticalPadding)
                        ) {
                            Text(
                                text = stringResource(R.string.dialog_record_title),
                                style = MiuixTheme.textStyles.title4,
                                color = MiuixTheme.colorScheme.onBackground,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = DialogContentHorizontalPadding)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.dialog_record_summary),
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.onSurfaceSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = DialogContentHorizontalPadding)
                            )
                            permissionWarning?.let {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = stringResource(it),
                                    style = MiuixTheme.textStyles.body1,
                                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = DialogContentHorizontalPadding)
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                            ) {
                                // Left: options
                                Column(
                                    modifier = Modifier.weight(1f),
                                ) {
                                    RecordingAudioSourceSpinner(
                                        settings = settings,
                                        enabled = hasRecordAudioPermissionState,
                                        onSelected = { source ->
                                            scope.launch {
                                                appSettingsRepo.putString(
                                                    StringSetting.AudioSource,
                                                    source.name
                                                )
                                            }
                                        }
                                    )
                                    ShowTouchesSwitch(
                                        settings = settings,
                                        enabled = showTouchesEnabled,
                                        onCheckedChange = {
                                            scope.launch {
                                                appSettingsRepo.putBoolean(
                                                    BooleanSetting.ShowTouches,
                                                    it
                                                )
                                            }
                                        }
                                    )
                                }

                                VerticalDivider(
                                    modifier = Modifier.fillMaxHeight()
                                )

                                // Right: buttons stacked vertically
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .padding(horizontal = DialogContentHorizontalPadding),
                                    verticalArrangement = Arrangement.spacedBy(
                                        8.dp,
                                        Alignment.CenterVertically
                                    )
                                ) {
                                    TextButton(
                                        text = stringResource(R.string.cancel),
                                        onClick = {
                                            showDialog = false
                                            finish()
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    TextButton(
                                        text = stringResource(R.string.dialog_record_start),
                                        onClick = {
                                            showDialog = false
                                            startRecording()
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = canStart,
                                        colors = ButtonDefaults.textButtonColorsPrimary()
                                    )
                                }
                            }
                        }
                    } else {
                        // Portrait: original layout
                        Column(
                            modifier = Modifier.padding(vertical = DialogContentVerticalPadding)
                        ) {
                            Text(
                                text = stringResource(R.string.dialog_record_title),
                                style = MiuixTheme.textStyles.title4,
                                color = MiuixTheme.colorScheme.onBackground,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = DialogContentHorizontalPadding)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.dialog_record_summary),
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.onSurfaceSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = DialogContentHorizontalPadding)
                            )
                            permissionWarning?.let {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = stringResource(it),
                                    style = MiuixTheme.textStyles.body1,
                                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = DialogContentHorizontalPadding)
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            RecordingAudioSourceSpinner(
                                settings = settings,
                                enabled = hasRecordAudioPermissionState,
                                onSelected = { source ->
                                    scope.launch {
                                        appSettingsRepo.putString(
                                            StringSetting.AudioSource,
                                            source.name
                                        )
                                    }
                                }
                            )
                            ShowTouchesSwitch(
                                settings = settings,
                                enabled = showTouchesEnabled,
                                onCheckedChange = {
                                    scope.launch {
                                        appSettingsRepo.putBoolean(BooleanSetting.ShowTouches, it)
                                    }
                                }
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = DialogContentHorizontalPadding)
                            ) {
                                TextButton(
                                    text = stringResource(R.string.cancel),
                                    onClick = {
                                        showDialog = false
                                        finish()
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                TextButton(
                                    text = stringResource(R.string.dialog_record_start),
                                    onClick = {
                                        showDialog = false
                                        startRecording()
                                    },
                                    modifier = Modifier.weight(1f),
                                    enabled = canStart,
                                    colors = ButtonDefaults.textButtonColorsPrimary()
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun AudioSource.usesMicrophone(): Boolean =
        this == AudioSource.MICROPHONE || this == AudioSource.BOTH

    override fun onDestroy() {
        if (!isChangingConfigurations) {
            val token = protectionToken
            appScope.launch(Dispatchers.IO) {
                token?.let {
                    if (!protectionCoordinator.restoreIfActivityOwned(it)) {
                        Timber.e("Pending screen share protection could not be restored")
                        showRestoreFailure()
                    }
                }
                rootProcessSession.releaseShortcut(rootProcessSessionOwner)
            }
        }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(ROOT_SESSION_OWNER_KEY, rootProcessSessionOwner)
        outState.putBoolean(PROJECTION_REQUESTED_KEY, projectionRequested)
        outState.putBoolean(PREPARATION_IN_PROGRESS_KEY, projectionLaunchInProgress)
        outState.putString(PROTECTION_TOKEN_KEY, protectionToken)
        outState.putParcelable(PREPARED_SETTINGS_KEY, preparedSettings)
        outState.putBoolean(START_WITH_COUNTDOWN_KEY, startWithCountdown)
        super.onSaveInstanceState(outState)
    }

    private companion object {
        private const val ROOT_SESSION_OWNER_KEY = "root_session_owner"
        private const val PROJECTION_REQUESTED_KEY = "projection_requested"
        private const val PREPARATION_IN_PROGRESS_KEY = "preparation_in_progress"
        private const val PROTECTION_TOKEN_KEY = "protection_token"
        private const val PREPARED_SETTINGS_KEY = "prepared_settings"
        private const val START_WITH_COUNTDOWN_KEY = "start_with_countdown"
        val DialogContentHorizontalPadding = 24.dp
        val DialogContentVerticalPadding = 24.dp
    }
}

private fun DeviceCapability.isAuthorizerAvailable(authorizer: Authorizer): Boolean =
    when (authorizer) {
        Authorizer.Shizuku -> shizukuMode == ShizukuMode.Authorized
        Authorizer.Root -> rootMode != RootMode.None
    }

@Composable
private fun ShowTouchesSwitch(
    settings: RecordingSettings,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    SwitchPreference(
        title = stringResource(R.string.show_touches),
        summary = if (!enabled) stringResource(R.string.permission_privilege) else null,
        checked = settings.showTouches,
        insideMargin = ShortcutPreferenceInsideMargin,
        enabled = enabled,
        onCheckedChange = onCheckedChange
    )
}

@Composable
private fun RecordingAudioSourceSpinner(
    settings: RecordingSettings,
    enabled: Boolean,
    onSelected: (AudioSource) -> Unit
) {
    WindowSpinnerPreference(
        title = stringResource(R.string.audio_source),
        summary = if (!enabled) stringResource(R.string.permission_audio_required) else null,
        items = AudioSource.entries.map {
            DropdownItem(text = stringResource(it.labelResId))
        },
        selectedIndex = AudioSource.entries.indexOf(settings.audioSource),
        insideMargin = ShortcutPreferenceInsideMargin,
        enabled = enabled,
        onSelectedIndexChange = { onSelected(AudioSource.entries[it]) }
    )
}

private val ShortcutPreferenceInsideMargin = PaddingValues(
    horizontal = 24.dp,
    vertical = 16.dp
)
