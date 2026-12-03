package com.island.recorder

import android.app.Application
import android.widget.Toast
import com.island.recorder.di.coreModule
import com.island.recorder.di.settingsModule
import com.island.recorder.di.viewModelModule
import com.island.recorder.domain.settings.repository.AppSettingsRepository
import com.island.recorder.framework.privileged.provider.ScreenShareProtectionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.startKoin
import org.lsposed.hiddenapibypass.HiddenApiBypass
import timber.log.Timber

class App : Application() {
    override fun onCreate() {
        super.onCreate()

        HiddenApiBypass.addHiddenApiExemptions("")

        if (BuildConfig.DEBUG) Timber.plant(Timber.DebugTree())

        val koin = startKoin {
            // Koin Android Logger
            androidLogger()
            // Koin Android Context
            androidContext(this@App)
            // use modules
            modules(coreModule, settingsModule, viewModelModule)
        }
        koin.koin.get<CoroutineScope>().launch(Dispatchers.IO) {
            koin.koin.get<AppSettingsRepository>().preferencesFlow.first { it.isLoaded }
            if (!koin.koin.get<ScreenShareProtectionCoordinator>().recoverPending()) {
                Timber.e("Pending screen share protection could not be restored")
                val (android, colorOs) = koin.koin.get<ScreenShareProtectionCoordinator>()
                    .pendingPlatforms()
                withContext(Dispatchers.Main) {
                    if (android) Toast.makeText(this@App,
                        R.string.error_android_screen_share_protection_restore,
                        Toast.LENGTH_LONG).show()
                    if (colorOs) Toast.makeText(this@App,
                        R.string.error_coloros_screen_share_protection_restore,
                        Toast.LENGTH_LONG).show()
                    if (!android && !colorOs) Toast.makeText(this@App,
                        R.string.error_platform_protection_restore_pending,
                        Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
