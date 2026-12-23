package com.example.helloTridentity.repository

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.helloTridentity.R
import com.google.gson.Gson
import com.wibmo.tridentity.sdk.TridentitySDK
import com.wibmo.tridentity.sdk.theme.LogoConfig
import com.wibmo.tridentity_headless.HeadlessTridentitySDK
import com.wibmo.tridentity_headless.di.ConfigStatusCallback
import com.wibmo.tridentity_headless.di.FCMRegistrationCallback
import com.wibmo.tridentity_headless.di.OfflineTransactionCallback
import com.wibmo.tridentity_headless.di.RegistrationStatusCallBack
import com.wibmo.tridentity_headless.di.SimSelectorCallBack
import com.wibmo.tridentity_headless.di.TransactionHistoryCallback
import org.json.JSONObject

/** Form field values entered on the demo screen, needed to build SDK requests. */
data class DemoFormInputs(
    val clientId: String,
    val env: String,
    val clientIdentification: String,
    val sessionTimeoutSdk: String,
    val mobile: String,
    val cif: String,
    val logoutTimeout: String
)

/** Previously persisted form values, used to pre-populate the demo screen. */
data class SavedDemoPreferences(
    val clientId: String?,
    val env: String?,
    val sessionTimeout: Long,
    val logoutTimeout: Long
)

/**
 * Wraps SharedPreferences persistence and all Tridentity SDK / HeadlessTridentitySDK calls
 * used by the demo screen, so the ViewModel only deals with UI state.
 */
class TridentityRepository(context: Context) {

    private val appContext = context.applicationContext
    private val sdk get() = TridentitySDK.getInstance()

    // region SharedPreferences

    private fun prefs(): SharedPreferences =
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun saveClientId(clientId: String) {
        prefs().edit().putString(KEY_CLIENT_ID, clientId).apply()
    }

    fun getClientId(): String? = prefs().getString(KEY_CLIENT_ID, null)

    fun saveEnv(env: String) {
        prefs().edit().putString(KEY_ENV, env).apply()
    }

    fun getEnv(): String? = prefs().getString(KEY_ENV, null)

    fun saveSessionTimeout(timeout: Long) {
        prefs().edit().putLong(KEY_SESSION_TIMEOUT, timeout).apply()
    }

    fun getSessionTimeout(): Long = prefs().getLong(KEY_SESSION_TIMEOUT, 0L)

    fun saveLogoutTimeout(timeout: Long) {
        prefs().edit().putLong(KEY_LOGOUT_TIMEOUT, timeout).apply()
    }

    fun getLogoutTimeout(): Long = prefs().getLong(KEY_LOGOUT_TIMEOUT, 0L)

    fun clearAllPreferences() {
        prefs().edit().clear().apply()
    }

    fun migratePreferencesIfNeeded() {
        val savedVersion = prefs().getInt(KEY_PREF_VERSION, 0)
        if (savedVersion < CURRENT_PREF_VERSION) {
            clearAllPreferences()
            prefs().edit().putInt(KEY_PREF_VERSION, CURRENT_PREF_VERSION).apply()
        }
    }

    fun loadSavedPreferences(): SavedDemoPreferences = SavedDemoPreferences(
        clientId = getClientId(),
        env = getEnv(),
        sessionTimeout = getSessionTimeout(),
        logoutTimeout = getLogoutTimeout()
    )

    companion object {
        private const val PREF_NAME = "TridentityDemoPrefs"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_ENV = "env"
        private const val KEY_SESSION_TIMEOUT = "c"
        private const val KEY_LOGOUT_TIMEOUT = "logout_timeout"
        private const val KEY_PREF_VERSION = "pref_version"
        private const val CURRENT_PREF_VERSION = 2
    }
}
