package com.example.helloTridentity

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.helloTridentity.adapter.SimAdapter
import com.example.helloTridentity.data.SIMCardApp
import com.example.helloTridentity.databinding.ActivityDemoBinding
import com.example.helloTridentity.repository.DemoFormInputs
import com.example.helloTridentity.viewmodel.DemoViewModel
import com.example.helloTridentity.viewmodel.ToastMessage
import com.wibmo.tridentity_headless.di.OfflineTransactionCallback
import java.util.concurrent.Executor

/**
 * Demo activity for Tridentity SDK integration. Pure UI layer: reads/writes views,
 * forwards user actions to [DemoViewModel] and renders the state/events it publishes.
 * All SDK calls, persistence and request building live in the ViewModel/Repository.
 */
class DemoActivity : AppCompatActivity(), SimAdapter.ClickListener {

    private lateinit var binding: ActivityDemoBinding
    private val viewModel: DemoViewModel by viewModels()
    private val TAG = "TridentityDemo"

    private lateinit var executor: Executor
    private lateinit var biometricPrompt: BiometricPrompt
    private lateinit var promptInfo: BiometricPrompt.PromptInfo

    private var simSelectionDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDemoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.title = getString(R.string.app_name)

        observeViewModel()
        viewModel.loadSavedPreferences()

        setupBiometricAuthentication()
        binding.btnBiometricLogin.setOnClickListener { checkBiometricAvailability() }

        handleNotificationIntent(intent)
        handleDeepLinkIntent(intent)

        binding.btnConfig.setOnClickListener { viewModel.configSdkOnly(this, currentInputs()) }
        binding.btnRegister.setOnClickListener { viewModel.register(this, currentInputs()) }
        binding.btnSelectSim.setOnClickListener { viewModel.selectSim(this, currentInputs()) }
        binding.btnCheckStatus.setOnClickListener { viewModel.checkStatus(this, currentInputs()) }
        binding.btnTxnHistory.setOnClickListener { viewModel.transactionHistory(this, currentInputs()) }
        binding.btnShowOfflineOTP.setOnClickListener { showOfflineOTP() }
        binding.btnDeregister.setOnClickListener { viewModel.deregister(this, currentInputs()) }
        binding.btnLogout.setOnClickListener { viewModel.sdkLogOut(this) }

        viewModel.startLogoutTimer(logoutTimeoutInput())
    }

    private fun observeViewModel() {
        viewModel.resultText.observe(this) { showResult(it) }

        viewModel.toastEvent.observe(this) { event ->
            event.getContentIfNotHandled()?.let { message ->
                val text = when (message) {
                    is ToastMessage.Plain -> message.text
                    is ToastMessage.Resource -> getString(message.resId, *message.args.toTypedArray())
                }
                Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
            }
        }

        viewModel.savedPreferences.observe(this) { saved ->
            saved.clientId?.takeIf { it.isNotBlank() }?.let { binding.etClientId.setText(it) }
            saved.env?.takeIf { it.isNotBlank() }?.let { binding.etEnvId.setText(it) }
            saved.sessionTimeout.takeIf { it > 0 }?.let { binding.etTimeoutSDK.setText(it.toString()) }
            saved.logoutTimeout.takeIf { it > 0 }?.let { binding.etTimeoutApp.setText(it.toString()) }
        }

        viewModel.simSelectionEvent.observe(this) { event ->
            event.getContentIfNotHandled()?.let { sims -> showSimSelectionDialog(sims) }
        }

        viewModel.autoLogoutEvent.observe(this) { event ->
            event.getContentIfNotHandled()?.let { viewModel.sdkLogOut(this) }
        }
    }

    private fun currentInputs(): DemoFormInputs = DemoFormInputs(
        clientId = binding.etClientId.text?.toString().orEmpty(),
        env = binding.etEnvId.text?.toString().orEmpty(),
        clientIdentification = binding.etClientIdentification.text?.toString().orEmpty(),
        sessionTimeoutSdk = binding.etTimeoutSDK.text?.toString().orEmpty(),
        mobile = binding.etMobile.text?.toString().orEmpty(),
        cif = binding.etCif.text?.toString().orEmpty(),
        logoutTimeout = binding.etTimeoutApp.text?.toString().orEmpty()
    )

    private fun logoutTimeoutInput(): Long =
        binding.etTimeoutApp.text?.toString()?.toLongOrNull() ?: 0L

    private fun setupBiometricAuthentication() {
        executor = ContextCompat.getMainExecutor(this)

        biometricPrompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                val info = viewModel.classifyBiometricError(errorCode, errString)
                showResult(info.resultText)
                info.toastText?.let { Toast.makeText(this@DemoActivity, it, Toast.LENGTH_SHORT).show() }
            }

            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                showResult("✅ Biometric Login Successful!")
                Toast.makeText(this@DemoActivity, "Biometric authentication successful", Toast.LENGTH_SHORT).show()
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                showResult("Biometric: Authentication failed - try again")
            }
        })

        promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Biometric Login")
            .setSubtitle("Use your fingerprint, face, or other biometric to login")
            .setDescription("Authenticate to access Tridentity Demo features")
            .setNegativeButtonText("Cancel")
            .setConfirmationRequired(false)
            .build()
    }

    override fun onResume() {
        super.onResume()
        binding.root.post { setupBiometricAuthentication() }
    }

    override fun onPause() {
        super.onPause()
        viewModel.savePreferences(currentInputs())
    }

    private fun checkBiometricAvailability() {
        val result = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        val info = viewModel.classifyBiometricAvailability(result)
        if (info == null) {
            biometricPrompt.authenticate(promptInfo)
            return
        }
        showResult(info.resultText)
        info.toastText?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
    }

    private fun showOfflineOTP() {
        viewModel.showOfflineOTP(this, currentInputs(), object : OfflineTransactionCallback {})
    }

    private fun showSimSelectionDialog(sims: List<SIMCardApp>) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_sim_select, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(true)
            .create()
        simSelectionDialog = dialog

        val simRecycler = dialogView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.simRecycler)
        simRecycler.layoutManager = LinearLayoutManager(this)
        simRecycler.adapter = SimAdapter(ArrayList(sims), this)

        dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnProceed).setOnClickListener {
            if (viewModel.onSimSelectionConfirmed(this)) {
                dialog.dismiss()
            } else {
                Toast.makeText(this, "Please select a SIM", Toast.LENGTH_SHORT).show()
            }
        }
        dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnCancel).setOnClickListener {
            dialog.dismiss()
        }
        dialog.show()
    }

    override fun mOnitemClickListener(position: Int, subsId: Int) {
        viewModel.onSimItemSelected(position, subsId)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLinkIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val dataMap = viewModel.extractNotificationPayload(intent) ?: return
        intent?.replaceExtras(Bundle())
        intent?.let { setIntent(it) }
        showResult("Push: ${dataMap["txnId"]} - ${dataMap["merchantName"]} ${dataMap["amount"]}")
        viewModel.processTransaction(this, currentInputs(), dataMap)
    }

    private fun handleDeepLinkIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.path != "/transactions/history") return
        val txnId = data.getQueryParameter("txnId")?.trim()
        if (txnId.isNullOrEmpty()) {
            viewModel.transactionHistory(this, currentInputs())
            return
        }
        viewModel.showDeepLinkResult(txnId)
        viewModel.processTransaction(this, currentInputs(), mapOf("txnId" to txnId))
    }

    private fun showResult(text: String) {
        binding.tvLog.visibility = android.view.View.VISIBLE
        binding.tvLog.text = text
        binding.root.post {
            binding.root.fullScroll(android.view.View.FOCUS_DOWN)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        viewModel.cancelLogoutTimer()
    }
}
