package inc.`fun`.joyride

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import inc.`fun`.joyride.provider.AuthMode
import inc.`fun`.joyride.provider.OpenAiCompatibleProvider
import inc.`fun`.joyride.provider.ProviderCapabilities
import inc.`fun`.joyride.provider.ProviderConfig
import inc.`fun`.joyride.provider.ProviderStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

class ProviderSettingsActivity : Activity() {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var store: ProviderStore

    private lateinit var providerSpinner: Spinner
    private lateinit var nameInput: EditText
    private lateinit var baseUrlInput: EditText
    private lateinit var apiKeyInput: EditText
    private lateinit var modelSpinner: Spinner
    private lateinit var modelIdInput: EditText
    private lateinit var enabledCheck: CheckBox
    private lateinit var visionCheck: CheckBox
    private lateinit var toolsCheck: CheckBox
    private lateinit var streamingCheck: CheckBox
    private lateinit var statusText: TextView

    private var providers: List<ProviderConfig> = emptyList()
    private var currentProvider: ProviderConfig? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ProviderStore(applicationContext)

        val root = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        root.addView(container)

        container.addView(TextView(this).apply {
            text = "AI Provider Settings"
            textSize = 22f
        })

        // Authentication Mode
        container.addView(label("Authentication Mode"))
        val authGroup = RadioGroup(this)
        val radioOauth = RadioButton(this).apply { text = "ChatGPT Account (OAuth)"; id = View.generateViewId() }
        val radioApiKey = RadioButton(this).apply { text = "API Key Provider (OpenAI-Compatible)"; id = View.generateViewId() }
        authGroup.addView(radioOauth)
        authGroup.addView(radioApiKey)
        if (store.authMode == AuthMode.API_KEY) radioApiKey.isChecked = true else radioOauth.isChecked = true
        authGroup.setOnCheckedChangeListener { _, checkedId ->
            store.setAuthMode(if (checkedId == radioApiKey.id) AuthMode.API_KEY else AuthMode.CHATGPT_OAUTH)
        }
        container.addView(authGroup)

        // Provider Selector
        container.addView(label("Provider"))
        providerSpinner = Spinner(this)
        container.addView(providerSpinner)

        // Fields
        container.addView(label("Provider Name"))
        nameInput = EditText(this).apply { hint = "e.g. NVIDIA NIM / Build" }
        container.addView(nameInput)

        container.addView(label("Base URL"))
        baseUrlInput = EditText(this).apply {
            hint = "https://integrate.api.nvidia.com/v1"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        container.addView(baseUrlInput)

        container.addView(label("API Key"))
        apiKeyInput = EditText(this).apply {
            hint = "sk-..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
        }
        container.addView(apiKeyInput)

        container.addView(label("Model ID"))
        val fetchModelsBtn = Button(this).apply { text = "Fetch Available Models" }
        modelSpinner = Spinner(this).apply { visibility = View.GONE }
        fetchModelsBtn.setOnClickListener { fetchModels() }
        container.addView(fetchModelsBtn)
        container.addView(modelSpinner)
        modelIdInput = EditText(this).apply { hint = "e.g. meta/llama-3.2-90b-vision-instruct" }
        container.addView(modelIdInput)

        enabledCheck = CheckBox(this).apply { text = "Enabled" }
        visionCheck = CheckBox(this).apply { text = "Supports Vision (Screen Input)" }
        toolsCheck = CheckBox(this).apply { text = "Supports Tool Calling" }
        streamingCheck = CheckBox(this).apply { text = "Supports Streaming (SSE)" }
        container.addView(enabledCheck)
        container.addView(visionCheck)
        container.addView(toolsCheck)
        container.addView(streamingCheck)

        statusText = TextView(this).apply { textSize = 14f }
        container.addView(statusText)

        // Actions
        val testBtn = Button(this).apply { text = "Test Connection" }
        val saveSelectBtn = Button(this).apply { text = "Save & Select Provider" }
        val addCustomBtn = Button(this).apply { text = "Add Custom Provider" }
        val removeBtn = Button(this).apply { text = "Remove Provider" }
        val doneBtn = Button(this).apply { text = "Done" }

        testBtn.setOnClickListener { testConnection() }
        saveSelectBtn.setOnClickListener { saveAndSelect() }
        addCustomBtn.setOnClickListener { addCustomProvider() }
        removeBtn.setOnClickListener { removeCurrentProvider() }
        doneBtn.setOnClickListener { finish() }

        container.addView(testBtn)
        container.addView(saveSelectBtn)
        container.addView(addCustomBtn)
        container.addView(removeBtn)
        container.addView(doneBtn)

        setContentView(root)
        reloadProviders(store.selectedProviderId)
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, 4)
    }

    private fun reloadProviders(selectId: String?) {
        providers = store.listProviders()
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, providers.map { it.name })
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        providerSpinner.adapter = adapter
        val idx = providers.indexOfFirst { it.id == selectId }.coerceAtLeast(0)
        providerSpinner.setSelection(idx)
        providerSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                bindProvider(providers[position])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        if (providers.isNotEmpty()) bindProvider(providers[idx])
    }

    private fun bindProvider(config: ProviderConfig) {
        currentProvider = config
        nameInput.setText(config.name)
        baseUrlInput.setText(config.baseUrl)
        modelIdInput.setText(config.modelId)
        apiKeyInput.setText(store.getApiKey(config.id).orEmpty())
        enabledCheck.isChecked = config.enabled
        visionCheck.isChecked = config.capabilities.supportsVision
        toolsCheck.isChecked = config.capabilities.supportsTools
        streamingCheck.isChecked = config.capabilities.supportsStreaming
        statusText.text = ""
    }

    private fun readFormConfig(): ProviderConfig {
        val base = currentProvider ?: ProviderConfig(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = "Custom",
            baseUrl = "",
            modelId = ""
        )
        return base.copy(
            name = nameInput.text.toString().trim().ifBlank { base.name },
            baseUrl = baseUrlInput.text.toString().trim(),
            modelId = modelIdInput.text.toString().trim(),
            enabled = enabledCheck.isChecked,
            capabilities = ProviderCapabilities(
                supportsVision = visionCheck.isChecked,
                supportsTools = toolsCheck.isChecked,
                supportsStreaming = streamingCheck.isChecked
            )
        )
    }

    private fun saveAndSelect() {
        val config = readFormConfig()
        val key = apiKeyInput.text.toString()
        store.saveProvider(config, key)
        store.selectProvider(config.id)
        store.setAuthMode(AuthMode.API_KEY)
        statusText.text = "Saved and selected ${config.name}"
        reloadProviders(config.id)
    }

    private fun fetchModels() {
        val config = readFormConfig()
        val key = apiKeyInput.text.toString().trim()
        statusText.text = "Fetching models..."
        scope.launch {
            val result = OpenAiCompatibleProvider(config, key).listModels()
            result.fold(
                onSuccess = { models ->
                    if (models.isEmpty()) {
                        statusText.text = "No models returned by provider."
                        modelSpinner.visibility = View.GONE
                    } else {
                        val adapter = ArrayAdapter(this@ProviderSettingsActivity, android.R.layout.simple_spinner_item, models)
                        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                        modelSpinner.adapter = adapter
                        modelSpinner.visibility = View.VISIBLE
                        val currentIdx = models.indexOf(modelIdInput.text.toString().trim()).coerceAtLeast(0)
                        modelSpinner.setSelection(currentIdx)
                        modelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                                modelIdInput.setText(models[position])
                            }
                            override fun onNothingSelected(parent: AdapterView<*>?) {}
                        }
                        statusText.text = "Loaded ${models.size} models."
                    }
                },
                onFailure = { statusText.text = "Failed to fetch models: ${it.message}" }
            )
        }
    }

    private fun testConnection() {
        val config = readFormConfig()
        val key = apiKeyInput.text.toString().trim()
        statusText.text = "Testing connection..."
        scope.launch {
            val result = OpenAiCompatibleProvider(config, key).testConnection()
            statusText.text = result.fold(
                onSuccess = { "Connected: $it" },
                onFailure = { "Failed: ${it.message}" }
            )
        }
    }

    private fun addCustomProvider() {
        val custom = ProviderConfig(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = "Custom Provider",
            baseUrl = "",
            modelId = ""
        )
        store.saveProvider(custom, null)
        reloadProviders(custom.id)
    }

    private fun removeCurrentProvider() {
        val current = currentProvider ?: return
        if (providers.size <= 1) {
            statusText.text = "At least one provider must remain."
            return
        }
        store.deleteProvider(current.id)
        reloadProviders(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}
