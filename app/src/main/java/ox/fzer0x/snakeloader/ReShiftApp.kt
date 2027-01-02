package ox.fzer0x.snakeloader

import android.app.Application
import android.util.Log
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import ox.fzer0x.snakeloader.di.appModule
import ox.fzer0x.snakeloader.security.SecurityStateManager
import ox.fzer0x.snakeloader.security.EncryptionManager
import ox.fzer0x.snakeloader.spoofer.SpooferNotificationHelper
import ox.fzer0x.snakeloader.xposed.XposedServiceManager

class ReShiftApp : Application() {
    companion object {
        private const val TAG = "ReShiftApp"
    }

    override fun onCreate() {
        super.onCreate()
        
        SecurityStateManager.initialize(this)
        EncryptionManager.initialize(this)
        XposedServiceManager.init()
        
        startKoin {
            androidContext(this@ReShiftApp)
            modules(appModule)
        }

        SpooferNotificationHelper.cancelAllNotifications(this)

        Log.i(TAG, "ReShift application initialized")
    }
}
