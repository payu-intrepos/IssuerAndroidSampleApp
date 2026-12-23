package com.example.helloTridentity.viewmodel

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.example.helloTridentity.DemoFirebaseMessagingService
import com.example.helloTridentity.R
import com.example.helloTridentity.data.SIMCardApp
import com.example.helloTridentity.repository.DemoFormInputs
import com.example.helloTridentity.repository.SavedDemoPreferences
import com.example.helloTridentity.repository.TridentityRepository
import com.google.gson.Gson
import com.wibmo.tridentity.sdk.TridentitySDK
import com.wibmo.tridentity.sdk.theme.LogoConfig
import com.wibmo.tridentity_headless.HeadlessTridentitySDK
import com.wibmo.tridentity_headless.di.ConfigStatusCallback
import com.wibmo.tridentity_headless.di.DeregisterCallBack
import com.wibmo.tridentity_headless.di.OfflineTransactionCallback
import com.wibmo.tridentity_headless.di.RegistrationStatusCallBack
import com.wibmo.tridentity_headless.di.SDKLogoutCallBack
import com.wibmo.tridentity_headless.di.SimSelectorCallBack
import com.wibmo.tridentity_headless.di.TransactionHistoryCallback
import com.wibmo.tridentity_headless.di.UpdateTransactionCallback
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** One-shot wrapper so a toast/dialog event is not re-delivered on configuration change. */
class Event<out T>(private val content: T) {
    private var handled = false

    fun getContentIfNotHandled(): T? {
        if (handled) return null
        handled = true
        return content
    }
}

/** A toast to show; either a plain string or a string resource with format args. */
sealed class ToastMessage {
    data class Plain(val text: String) : ToastMessage()
    data class Resource(val resId: Int, val args: List<Any> = emptyList()) : ToastMessage()
}

/** Result-log line plus an optional toast to show for a biometric outcome. */
data class BiometricErrorInfo(val resultText: String, val toastText: String?)

class DemoViewModel(private val application: Application) : AndroidViewModel(application) {

    private val sdk= TridentitySDK.getInstance()

    private val repository = TridentityRepository(application)

    private val _resultText = MutableLiveData<String>()
    val resultText: LiveData<String> = _resultText

    private val _toastEvent = MutableLiveData<Event<ToastMessage>>()
    val toastEvent: LiveData<Event<ToastMessage>> = _toastEvent

    private val _savedPreferences = MutableLiveData<SavedDemoPreferences>()
    val savedPreferences: LiveData<SavedDemoPreferences> = _savedPreferences

    private val _simSelectionEvent = MutableLiveData<Event<List<SIMCardApp>>>()
    val simSelectionEvent: LiveData<Event<List<SIMCardApp>>> = _simSelectionEvent

    private val _autoLogoutEvent = MutableLiveData<Event<Unit>>()
    val autoLogoutEvent: LiveData<Event<Unit>> = _autoLogoutEvent

    private var selectedSimIndex = -1
    private var selectedSubscriptionId = -1
    private var simCardsList: List<SIMCardApp> = emptyList()
    private var logoutTimerJob: Job? = null

    private fun post(text: String) {
        _resultText.postValue(text)
    }

    private fun toast(message: String) {
        _toastEvent.postValue(Event(ToastMessage.Plain(message)))
    }

    private fun toast(resId: Int, vararg args: Any) {
        _toastEvent.postValue(Event(ToastMessage.Resource(resId, args.toList())))
    }

    fun loadSavedPreferences() {
        repository.migratePreferencesIfNeeded()
        _savedPreferences.value = repository.loadSavedPreferences()
    }

    fun savePreferences(inputs: DemoFormInputs) {
        inputs.clientId.takeIf { it.isNotBlank() }?.let { repository.saveClientId(it) }
        inputs.env.takeIf { it.isNotBlank() }?.let { repository.saveEnv(it) }
        inputs.sessionTimeoutSdk.takeIf { it.isNotBlank() }?.let {
            repository.saveSessionTimeout(it.toLongOrNull() ?: 0L)
        }
        inputs.logoutTimeout.takeIf { it.isNotBlank() }?.let {
            repository.saveLogoutTimeout(it.toLongOrNull() ?: 0L)
        }
    }

    /** Maps a BiometricPrompt error code to the result-log line and optional toast text to show. */
    fun classifyBiometricError(errorCode: Int, errString: CharSequence): BiometricErrorInfo {
        return when (errorCode) {
            androidx.biometric.BiometricPrompt.ERROR_CANCELED ->
                BiometricErrorInfo("Biometric: Authentication canceled by user", null)
            androidx.biometric.BiometricPrompt.ERROR_USER_CANCELED ->
                BiometricErrorInfo("Biometric: User canceled authentication", null)
            androidx.biometric.BiometricPrompt.ERROR_NO_BIOMETRICS ->
                BiometricErrorInfo("Biometric: No biometrics enrolled", "Please enroll biometrics in device settings")
            androidx.biometric.BiometricPrompt.ERROR_HW_NOT_PRESENT ->
                BiometricErrorInfo("Biometric: Hardware not available", "Biometric hardware not available")
            androidx.biometric.BiometricPrompt.ERROR_HW_UNAVAILABLE ->
                BiometricErrorInfo("Biometric: Hardware unavailable", "Biometric hardware currently unavailable")
            else ->
                BiometricErrorInfo("Biometric Error: $errString (Code: $errorCode)", "Authentication error: $errString")
        }
    }

    /** Maps a BiometricManager.canAuthenticate() result to the result-log line and toast text to show. */
    fun classifyBiometricAvailability(canAuthenticateResult: Int): BiometricErrorInfo? {
        return when (canAuthenticateResult) {
            androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS -> null
            androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
                BiometricErrorInfo("Biometric: No biometric features available", "No biometric features available on this device")
            androidx.biometric.BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
                BiometricErrorInfo("Biometric: Hardware unavailable", "Biometric features are currently unavailable")
            androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                BiometricErrorInfo("Biometric: No biometrics enrolled", "Please enroll at least one biometric in device settings")
            androidx.biometric.BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED ->
                BiometricErrorInfo("Biometric: Security update required", "Security update required for biometric authentication")
            androidx.biometric.BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED ->
                BiometricErrorInfo("Biometric: Unsupported", "Biometric authentication is not supported")
            else ->
                BiometricErrorInfo("Biometric: Status unknown", "Biometric status unknown")
        }
    }

    fun configSdkOnly(activity: AppCompatActivity, inputs: DemoFormInputs) {
        sdk.configSdk(activity, buildConfigJson(inputs), object : ConfigStatusCallback {
            override fun onSuccess(event: JSONObject) {
                savePreferences(inputs)
                post("Config: ${event.optString("message", "OK")}")
                toast(R.string.msg_config_success)
            }
            override fun onError(code: Int, error: String) {
                post("Config error [$code]: $error")
                toast(R.string.msg_config_error, error)
            }
        })
    }

    fun register(activity: AppCompatActivity, inputs: DemoFormInputs) {
        sdk.configSdk(activity, buildConfigJson(inputs), object : ConfigStatusCallback {
            override fun onSuccess(event: JSONObject) {
                post("Config success -> calling initiateRegistration")
                doInitiateRegistration(activity, inputs)
            }
            override fun onError(code: Int, error: String) {
                post("Config error [$code]: $error")
                toast(R.string.msg_config_error, error)
            }
        })
    }

    private fun doInitiateRegistration(activity: AppCompatActivity, inputs: DemoFormInputs) {
        val json = JSONObject()
        json.put("fcmToken", "")
        json.put("mobileNumber", inputs.mobile)
        inputs.cif.takeIf { it.isNotBlank() }?.let { json.put("cif", it) }
        sdk.initiateRegistration(activity, json, object : RegistrationStatusCallBack {
            override fun onSuccess(event: JSONObject) {
                post("Register onSuccess: $event")
                repository.saveEnv(inputs.clientId)
                repository.saveClientId(inputs.clientId)
                toast(R.string.msg_register_success)
            }
            override fun onSuccess(event: String) {
                post("Register onSuccess: $event")
            }
            override fun onError(code: Int, error: String) {
                post("Register onError [$code]: $error")
                toast(R.string.msg_register_error, error)
            }
            override fun onTxnUpdated(event: JSONObject) {
                post("onTxnUpdate onSuccess: $event")
                toast(R.string.msg_register_success)
            }
        })
    }

    fun selectSim(activity: AppCompatActivity, inputs: DemoFormInputs) {
        sdk.configSdk(activity, buildConfigJson(inputs), object : ConfigStatusCallback {
            override fun onSuccess(event: JSONObject) {
                post("Config success -> calling setUpSimSelector")
                doSetUpSimSelector(activity)
            }
            override fun onError(code: Int, error: String) {
                post("Config error [$code]: $error")
                toast(R.string.msg_config_error, error)
            }
        })
    }

    private fun doSetUpSimSelector(activity: AppCompatActivity) {
        HeadlessTridentitySDK.getInstance().setUpSimSelector(activity, object : SimSelectorCallBack {
            override fun fetchAvailableSims(event: String) {
                try {
                    val simObj = JSONObject(event)
                    if (simObj.getString("code") == "200") {
                        val simData = JSONObject(simObj.getString("data"))
                        onSimsFetched(activity, simData)
                    } else {
                        post("SIM selector error: ${simObj.optString("message", event)}")
                        toast("Failed to fetch SIMs")
                    }
                } catch (e: Exception) {
                    post("SIM error: $e")
                }
            }
        })
    }

    private fun onSimsFetched(activity: AppCompatActivity, data: JSONObject) {
        if (!data.has("simCard")) {
            post("No SIM cards in response")
            return
        }
        val simArray = JSONArray(data.getString("simCard"))
        if (simArray.length() == 0) {
            post("No SIM cards available")
            return
        }
        val sims = (0 until simArray.length()).map { i ->
            val sim = simArray.getJSONObject(i)
            SIMCardApp(
                id = sim.getInt("id"),
                subscriptionId = sim.getInt("subscriptionId"),
                label = sim.optString("label", "SIM ${i + 1}"),
                number = sim.optString("number", "")
            )
        }
        simCardsList = sims
        if (sims.size == 1) {
            saveSimIndex(activity, 0, sims[0].subscriptionId)
        } else {
            selectedSimIndex = -1
            selectedSubscriptionId = -1
            _simSelectionEvent.postValue(Event(sims))
        }
    }

    fun onSimItemSelected(position: Int, subscriptionId: Int) {
        selectedSimIndex = position
        selectedSubscriptionId = subscriptionId
    }

    /** Returns false (nothing selected) if the caller should keep the selection dialog open. */
    fun onSimSelectionConfirmed(activity: AppCompatActivity): Boolean {
        if (selectedSimIndex < 0 || selectedSubscriptionId < 0) return false
        saveSimIndex(activity, selectedSimIndex, selectedSubscriptionId)
        return true
    }

    private fun saveSimIndex(activity: AppCompatActivity, simIndex: Int, subscriptionId: Int) {
        val json = JSONObject()
        json.put("subscriptionId", subscriptionId)
        json.put("simIndex", simIndex)
        sdk.setSimInfo(activity, json)
    }

    fun checkStatus(activity: AppCompatActivity, inputs: DemoFormInputs) {
        sdk.configSdk(activity, buildConfigJson(inputs), object : ConfigStatusCallback {
            override fun onSuccess(event: JSONObject) {
                post("Config success -> calling checkRegistrationStatus")
                doCheckRegistrationStatus(activity, inputs)
            }
            override fun onError(code: Int, error: String) {
                post("Config error [$code]: $error")
                toast(R.string.msg_config_error, error)
            }
        })
    }

    private fun doCheckRegistrationStatus(activity: AppCompatActivity, inputs: DemoFormInputs) {
        val json = JSONObject()
        json.put("env", "UAT")
        json.put("askPushPermissionFromSDK", shouldAskPushPermissionFromSdk())
        inputs.clientId.takeIf { it.isNotBlank() }?.let { json.put("clientId", it) }
        inputs.mobile.takeIf { it.isNotBlank() }?.let { json.put("mobileNumber", it) }
        inputs.cif.takeIf { it.isNotBlank() }?.let { json.put("cif", it) }
        sdk.checkRegistrationStatus(activity, json, object : RegistrationStatusCallBack {
            override fun onSuccess(event: JSONObject) {
                post("CheckStatus onSuccess: $event")
                toast(R.string.msg_status_success, event.toString())
            }
            override fun onSuccess(event: String) {
                post("CheckStatus onSuccess: $event")
            }
            override fun onError(code: Int, error: String) {
                post("CheckStatus onError [$code]: $error")
                toast(R.string.msg_status_error, error)
            }
        })
    }

    fun transactionHistory(activity: AppCompatActivity, inputs: DemoFormInputs) {
        sdk.configSdk(activity, buildConfigJson(inputs), object : ConfigStatusCallback {
            override fun onSuccess(event: JSONObject) {
                post("Config success -> calling getTransactionHistory")
                doTransactionHistory(activity, inputs)
            }
            override fun onError(code: Int, error: String) {
                post("Config error [$code]: $error")
                toast(R.string.msg_config_error, error)
            }
        })
    }

    private fun doTransactionHistory(activity: AppCompatActivity, inputs: DemoFormInputs) {
        val json = JSONObject()
        inputs.cif.takeIf { it.isNotBlank() }?.let { json.put("customerId", it) }
        sdk.getTransactionHistory(activity, json, object : TransactionHistoryCallback {
            override fun onTxnUpdated(event: JSONObject) {
                post("onTxnUpdate onSuccess: $event")
                toast(R.string.msg_txn_success)
            }
            override fun onError(code: Int, error: String) {
                post("Config error [$code]: $error")
                toast(R.string.msg_config_error, error)
            }
        })
    }

    fun deregister(activity: AppCompatActivity, inputs: DemoFormInputs) {
        sdk.configSdk(activity, buildConfigJson(inputs), object : ConfigStatusCallback {
            override fun onSuccess(event: JSONObject) {
                post("Config success -> calling deRegistration")
                sdk.deRegistration(activity, object : DeregisterCallBack {
                    override fun onSuccess(event: JSONObject) {
                        post("Deregister onSuccess: ${event.optString("message", event.toString())}")
                        toast(R.string.msg_deregister_success)
                    }
                    override fun onSuccess(event: String) {
                        post("Deregister onSuccess: $event")
                        toast(R.string.msg_deregister_success)
                    }
                    override fun onError(error: String) {
                        post("Deregister onError: $error")
                        toast(R.string.msg_deregister_error, error)
                    }
                    override fun onError(code: Int, error: String) {
                        post("Deregister onError [$code]: $error")
                        toast(R.string.msg_deregister_error, error)
                    }
                })
            }
            override fun onError(code: Int, error: String) {
                post("Config error [$code]: $error")
                toast(R.string.msg_config_error, error)
            }
        })
    }

    fun sdkLogOut(activity: AppCompatActivity) {
        sdk.logoutSDK(activity, object : SDKLogoutCallBack {
            override fun onSuccess(event: JSONObject) {
                post("LogOut onSuccess: $event")
                toast(R.string.msg_sdk_sign_out)
            }
            override fun onError(code: Int, error: String) {
                post("Config error [$code]: $error")
            }
        })
    }

    fun startLogoutTimer(timeoutMillis: Long) {
        cancelLogoutTimer()
        if (timeoutMillis <= 0L) return
        logoutTimerJob = viewModelScope.launch {
            delay(timeoutMillis)
            post("Logout timer expired - logging out...")
            _autoLogoutEvent.postValue(Event(Unit))
        }
    }

    fun cancelLogoutTimer() {
        logoutTimerJob?.cancel()
        logoutTimerJob = null
    }

    /** Extracts the push-notification transaction payload from an intent's extras, if present. */
    fun extractNotificationPayload(intent: Intent?): Map<String, String>? {
        val txnId = intent?.getStringExtra(DemoFirebaseMessagingService.EXTRA_TXN_ID)
        if (txnId.isNullOrBlank()) return null
        val dataMap = mutableMapOf<String, String>()
        dataMap["action"] = intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_ACTION) ?: ""
        dataMap["amount"] = intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_AMOUNT) ?: ""
        dataMap["detail"] = intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_DETAIL) ?: ""
        dataMap["txnTime"] = intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_TXN_TIME) ?: ""
        dataMap["expireTime"] = intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_EXPIRE_TIME) ?: ""
        dataMap["title"] = intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_TITLE) ?: ""
        dataMap["merchantName"] = intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_MERCHANT_NAME) ?: ""
        dataMap["authType"] = intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_AUTH_TYPE) ?: ""
        dataMap["txnId"] = txnId
        dataMap["lastFourDigits"] = intent.getStringExtra("lastFourDigits") ?: ""
        intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_OTP)?.let { dataMap["otp"] = it }
        intent.getStringExtra(DemoFirebaseMessagingService.EXTRA_OTP_EXPIRY)?.let { dataMap["otpExpiry"] = it }
        return dataMap
    }

    fun processTransaction(activity: AppCompatActivity, inputs: DemoFormInputs, dataMap: Map<String, String>) {
        sdk.configSdk(activity, buildConfigJson(inputs), object : ConfigStatusCallback {
            override fun onSuccess(event: JSONObject) {
                sdk.checkRegistrationStatus(
                    activity.applicationContext,
                    buildConfigJson(inputs),
                    object : RegistrationStatusCallBack {
                        override fun onSuccess(event: JSONObject) {
                            sdk.processTransaction(activity, dataMap, object : UpdateTransactionCallback {
                                override fun onNotificationClick(remoteMessage: Map<String, String>) = Unit
                                override fun onSuccess(event: JSONObject) {
                                    post("Transaction: ${event.optString("message", "OK")}")
                                    toast(R.string.msg_txn_success)
                                }
                                override fun onSuccess(event: String) {
                                    post("Transaction: $event")
                                }
                                override fun onError(error: String) {
                                    post("Transaction error 1: $error")
                                    toast(R.string.msg_txn_error, error)
                                }
                                override fun onError(code: Int, error: String) {
                                    post("Transaction error 0: $error")
                                    toast(R.string.msg_txn_error, error)
                                }
                            })
                        }
                        override fun onSuccess(event: String) {
                            post("CheckStatus: $event")
                        }
                        override fun onError(code: Int, error: String) {
                            post("CheckStatus error: $error")
                        }
                    }
                )
            }
            override fun onError(code: Int, error: String) {
                post("Config error: $error")
            }
        })
    }

    private fun buildConfigJson(inputs: DemoFormInputs): JSONObject {
        val json = JSONObject()
        json.put("env", inputs.env.takeIf { it.isNotBlank() } ?: "UAT")
        json.put("askPushPermissionFromSDK", shouldAskPushPermissionFromSdk())
        json.put("blockSSandSM", false)
        inputs.clientId.takeIf { it.isNotBlank() }?.let { json.put("clientId", it) }
        inputs.clientIdentification.takeIf { it.isNotBlank() }?.let { json.put("clientIdentification", it) }
        inputs.sessionTimeoutSdk.takeIf { it.isNotBlank() }?.let { json.put("sessionIdleTimeout", it) }
        inputs.mobile.takeIf { it.isNotBlank() }?.let { json.put("mobileNumber", it) }
        json.put("cif", "123456")
        json.put("logoConfig", Gson().toJson(buildLogoConfig()))
        return json
    }

    private fun buildLogoConfig(): LogoConfig = LogoConfig(
        defaultLogo = R.drawable.ic_android_logo,
        roundedLogo = R.drawable.ic_android_logo,
        gifLogo = R.drawable.loading_processor
    )

    fun shouldAskPushPermissionFromSdk(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return ContextCompat.checkSelfPermission(
            application,
            Manifest.permission.POST_NOTIFICATIONS
        ) != PackageManager.PERMISSION_GRANTED
    }

    fun showDeepLinkResult(txnId: String) {
        post("Deep link txnId: $txnId")
    }
}
