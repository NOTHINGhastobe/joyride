package inc.`fun`.joyride

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun roundedBg(fill: Int, radiusDp: Int, strokeColor: Int = Color.TRANSPARENT, strokeDp: Int = 0) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedBg(Color.parseColor("#141418"), 16, Color.parseColor("#26262E"), 1)
        setPadding(dp(16), dp(14), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 11f
        letterSpacing = 0.08f
        setTextColor(Color.parseColor("#8E8E9E"))
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, 0, 0, dp(10))
    }

    private fun fieldLabel(text: String, topDp: Int = 12) = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(Color.parseColor("#B8B8C7"))
        setPadding(dp(2), dp(topDp), 0, dp(6))
    }

    private fun styledInput(hintText: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText =
        EditText(this).apply {
            hint = hintText
            inputType = type
            isSingleLine = true
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E6E7D"))
            background = roundedBg(Color.parseColor("#1E1E26"), 10, Color.parseColor("#2E2E3A"), 1)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }

    private fun styledButton(label: String, primary: Boolean = false, danger: Boolean = false): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(
                when {
                    primary -> Color.BLACK
                    danger -> Color.parseColor("#FF7A7A")
                    else -> Color.WHITE
                }
            )
            background = roundedBg(
                when {
                    primary -> Color.WHITE
                    danger -> Color.parseColor("#2A181A")
                    else -> Color.parseColor("#23232C")
                },
                24,
                if (primary) Color.TRANSPARENT else Color.parseColor("#353542"),
                if (primary) 0 else 1
            )
            minimumHeight = dp(46)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            stateListAnimator = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ProviderStore(applicationContext)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            clipToPadding = false
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(28))
        }
        root.addView(container)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, 0, dp(16))
        }
        header.addView(TextView(this).apply {
            text = "AI Provider Settings"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        header.addView(styledButton("Done").apply {
            minimumHeight = dp(36)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            textSize = 13.5f
            setOnClickListener { finish() }
        })
        container.addView(header)

        // Authentication Mode Card
        val authCard = card()
        authCard.addView(sectionTitle("Authentication Mode"))
        val authGroup = RadioGroup(this)
        val radioOauth = RadioButton(this).apply {
            text = "ChatGPT Account (OAuth)"
            setTextColor(Color.WHITE)
            textSize = 14.5f
            setPadding(dp(6), dp(6), 0, dp(6))
            id = View.generateViewId()
        }
        val radioApiKey = RadioButton(this).apply {
            text = "API Key Provider (OpenAI-Compatible)"
            setTextColor(Color.WHITE)
            textSize = 14.5f
            setPadding(dp(6), dp(6), 0, dp(6))
            id = View.generateViewId()
        }
        authGroup.addView(radioOauth)
        authGroup.addView(radioApiKey)
        if (store.authMode == AuthMode.API_KEY) radioApiKey.isChecked = true else radioOauth.isChecked = true
        authGroup.setOnCheckedChangeListener { _, checkedId ->
            store.setAuthMode(if (checkedId == radioApiKey.id) AuthMode.API_KEY else AuthMode.CHATGPT_OAUTH)
        }
        authCard.addView(authGroup)
        container.addView(authCard)

        // Provider & Credentials Card
        val credsCard = card()
        credsCard.addView(sectionTitle("Provider & Credentials"))
        credsCard.addView(fieldLabel("Preset / Saved Provider", topDp = 0))
        providerSpinner = Spinner(this).apply {
            background = roundedBg(Color.parseColor("#1E1E26"), 10, Color.parseColor("#2E2E3A"), 1)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        credsCard.addView(providerSpinner, LinearLayout.LayoutParams(MATCH_PARENT, dp(46)))

        credsCard.addView(fieldLabel("Provider Name"))
        nameInput = styledInput("e.g. NVIDIA NIM / Build")
        credsCard.addView(nameInput)

        credsCard.addView(fieldLabel("Base URL"))
        baseUrlInput = styledInput("https://integrate.api.nvidia.com/v1", InputType.TYPE_TEXT_VARIATION_URI)
        credsCard.addView(baseUrlInput)

        credsCard.addView(fieldLabel("API Key"))
        apiKeyInput = styledInput("sk-...", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            transformationMethod = PasswordTransformationMethod.getInstance()
        }
        credsCard.addView(apiKeyInput)

        credsCard.addView(fieldLabel("Model ID"))
        val fetchModelsBtn = styledButton("Fetch Available Models").apply {
            minimumHeight = dp(42)
            textSize = 13.5f
            setOnClickListener { fetchModels() }
        }
        credsCard.addView(fetchModelsBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })
        modelSpinner = Spinner(this).apply {
            visibility = View.GONE
            background = roundedBg(Color.parseColor("#1E1E26"), 10, Color.parseColor("#2E2E3A"), 1)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        credsCard.addView(modelSpinner, LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply {
            bottomMargin = dp(8)
        })
        modelIdInput = styledInput("e.g. meta/llama-3.2-90b-vision-instruct")
        credsCard.addView(modelIdInput)
        container.addView(credsCard)

        // Capabilities Card
        val capsCard = card()
        capsCard.addView(sectionTitle("Capabilities"))
        fun styledCheck(label: String) = CheckBox(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(dp(4), dp(4), 0, dp(4))
        }
        enabledCheck = styledCheck("Enabled")
        visionCheck = styledCheck("Supports Vision (Screen Input)")
        toolsCheck = styledCheck("Supports Tool Calling")
        streamingCheck = styledCheck("Supports Streaming (SSE)")
        capsCard.addView(enabledCheck)
        capsCard.addView(visionCheck)
        capsCard.addView(toolsCheck)
        capsCard.addView(streamingCheck)
        container.addView(capsCard)

        // Status Banner
        statusText = TextView(this).apply {
            textSize = 13.5f
            setTextColor(Color.parseColor("#C8C8D6"))
            visibility = View.GONE
            background = roundedBg(Color.parseColor("#1A1A22"), 12, Color.parseColor("#2E2E3A"), 1)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }
        container.addView(statusText)

        // Primary & Secondary Actions
        val saveSelectBtn = styledButton("Save & Select Provider", primary = true).apply {
            setOnClickListener { saveAndSelect() }
        }
        container.addView(saveSelectBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        val testBtn = styledButton("Test Connection").apply {
            setOnClickListener { testConnection() }
        }
        container.addView(testBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        val manageRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val addCustomBtn = styledButton("Add Custom").apply {
            setOnClickListener { addCustomProvider() }
        }
        val removeBtn = styledButton("Remove", danger = true).apply {
            setOnClickListener { removeCurrentProvider() }
        }
        manageRow.addView(addCustomBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        manageRow.addView(removeBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dp(6)
        })
        container.addView(manageRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        setContentView(root)
        reloadProviders(store.selectedProviderId)
    }

    private fun setStatus(msg: String, isError: Boolean = false) {
        if (msg.isBlank()) {
            statusText.visibility = View.GONE
            statusText.text = ""
        } else {
            statusText.visibility = View.VISIBLE
            statusText.text = msg
            statusText.setTextColor(if (isError) Color.parseColor("#FF8A8A") else Color.parseColor("#C8F0D2"))
        }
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
        setStatus("")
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
        setStatus("Saved and selected ${config.name}")
        reloadProviders(config.id)
    }

    private fun fetchModels() {
        val config = readFormConfig()
        val key = apiKeyInput.text.toString().trim()
        setStatus("Fetching models…")
        scope.launch {
            val result = OpenAiCompatibleProvider(config, key).listModels()
            result.fold(
                onSuccess = { models ->
                    if (models.isEmpty()) {
                        setStatus("No models returned by provider.", isError = true)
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
                        setStatus("Loaded ${models.size} models.")
                    }
                },
                onFailure = { setStatus("Failed to fetch models: ${it.message}", isError = true) }
            )
        }
    }

    private fun testConnection() {
        val config = readFormConfig()
        val key = apiKeyInput.text.toString().trim()
        setStatus("Testing connection…")
        scope.launch {
            val result = OpenAiCompatibleProvider(config, key).testConnection()
            result.fold(
                onSuccess = { setStatus("Connected: $it") },
                onFailure = { setStatus("Failed: ${it.message}", isError = true) }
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
            setStatus("At least one provider must remain.", isError = true)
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
