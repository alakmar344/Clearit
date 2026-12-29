package com.clearit

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.clearit.engine.Adjustment
import com.clearit.engine.AdjustmentGroup
import com.clearit.engine.Adjustments
import com.clearit.engine.AutoOptions
import com.clearit.engine.AutoProfile
import com.clearit.engine.DocQuad
import com.clearit.engine.ImageAnalysis
import com.clearit.engine.Preset
import com.clearit.engine.QualityMetrics
import com.clearit.engine.SceneProfile
import com.clearit.io.ExportFormat
import com.clearit.ui.CanvasTool
import com.clearit.ui.CompareImageView
import com.clearit.ui.HistogramView
import com.clearit.ui.OverlayMode
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private enum class Tab(@StringRes val title: Int) {
        AUTO(R.string.tab_auto),
        PRESETS(R.string.tab_presets),
        LIGHT(R.string.tab_light),
        COLOR(R.string.tab_color),
        DETAIL(R.string.tab_detail),
        RETOUCH(R.string.tab_retouch),
        EFFECTS(R.string.tab_effects),
        TRANSFORM(R.string.tab_transform),
    }

    private class SliderRow(val root: View, val value: TextView, val slider: Slider)

    private val viewModel: EditorViewModel by viewModels()

    private lateinit var toolbar: MaterialToolbar
    private lateinit var compareView: CompareImageView
    private lateinit var histogramView: HistogramView
    private lateinit var emptyState: View
    private lateinit var progress: LinearProgressIndicator
    private lateinit var infoLabel: TextView
    private lateinit var tabs: TabLayout
    private lateinit var panelContainer: LinearLayout

    private val panels = LinkedHashMap<Tab, View>()
    private val sliderRows = LinkedHashMap<Adjustment, SliderRow>()
    private val presetChips = LinkedHashMap<Preset, Chip>()
    private val profileChips = LinkedHashMap<AutoProfile, Chip>()
    private val controls = ArrayList<View>()
    private var trackingSlider: Slider? = null
    private var peeking = false

    private lateinit var analysisText: TextView
    private lateinit var autoStrength: Slider
    private lateinit var autoLight: Chip
    private lateinit var autoColor: Chip
    private lateinit var autoDetail: Chip
    private lateinit var userRecipeGroup: ChipGroup
    private lateinit var upscaleGroup: MaterialButtonToggleGroup
    private lateinit var outputSizeText: TextView
    private lateinit var straightenSlider: Slider
    private lateinit var straightenValue: TextView

    // Retouch panel widgets
    private lateinit var toolToggleGroup: MaterialButtonToggleGroup
    private lateinit var brushRow: View
    private lateinit var healActionsRow: View
    private lateinit var spotsCountText: TextView
    private lateinit var perspectiveRow: View
    private lateinit var clearWarpButton: MaterialButton
    private lateinit var retouchHint: TextView

    private var pendingExport: (() -> Unit)? = null

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) openImage(uri)
    }

    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingExport
        pendingExport = null
        if (granted) action?.invoke() else snack(getString(R.string.storage_permission_required))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        toolbar = findViewById(R.id.toolbar)
        compareView = findViewById(R.id.compareView)
        histogramView = findViewById(R.id.histogramView)
        emptyState = findViewById(R.id.emptyState)
        progress = findViewById(R.id.progress)
        infoLabel = findViewById(R.id.infoLabel)
        tabs = findViewById(R.id.tabs)
        panelContainer = findViewById(R.id.panelContainer)

        toolbar.inflateMenu(R.menu.main_menu)
        toolbar.setOnMenuItemClickListener { onMenuItem(it.itemId, it.isChecked) }
        findViewById<View>(R.id.openButton).setOnClickListener { launchPicker() }
        compareView.onPeekChanged = { peeking = it; renderInfo() }
        compareView.onHealStroke = { mode, radius, pts -> viewModel.addHealStroke(mode, radius, pts) }
        compareView.onPickWhiteBalance = { pt -> viewModel.pickWhiteBalance(pt) }

        buildPanels()
        val savedTab = savedInstanceState?.getInt(STATE_TAB) ?: 0
        tabs.getTabAt(savedTab.coerceIn(0, Tab.entries.lastIndex))?.select()
        showPanel(Tab.entries[tabs.selectedTabPosition.coerceAtLeast(0)])
        val prefs = getPreferences(MODE_PRIVATE)
        histogramView.visibility = if (prefs.getBoolean(PREF_HISTOGRAM, false)) View.VISIBLE else View.GONE
        toolbar.menu.findItem(R.id.action_histogram).isChecked = histogramView.visibility == View.VISIBLE

        observe()
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tabs.selectedTabPosition)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    // ------------------------------------------------------------------ intents & opening

    private fun handleIntent(intent: Intent?) {
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
            else -> null
        }
        if (uri != null) viewModel.open(uri)
    }

    private fun launchPicker() {
        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    private fun openImage(uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        compareView.resetZoom()
        setCanvasTool(CanvasTool.VIEW)
        viewModel.open(uri)
    }

    // ------------------------------------------------------------------ panels

    private fun buildPanels() {
        for (tab in Tab.entries) {
            tabs.addTab(tabs.newTab().setText(tab.title))
            val panel = when (tab) {
                Tab.AUTO -> buildAutoPanel()
                Tab.PRESETS -> buildPresetPanel()
                Tab.LIGHT -> buildSliderPanel(AdjustmentGroup.LIGHT)
                Tab.COLOR -> buildSliderPanel(AdjustmentGroup.COLOR)
                Tab.DETAIL -> buildSliderPanel(AdjustmentGroup.DETAIL)
                Tab.RETOUCH -> buildRetouchPanel()
                Tab.EFFECTS -> buildSliderPanel(AdjustmentGroup.EFFECTS)
                Tab.TRANSFORM -> buildTransformPanel()
            }
            panel.visibility = View.GONE
            panelContainer.addView(panel)
            panels[tab] = panel
        }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = showPanel(Tab.entries[tab.position])
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    private fun showPanel(tab: Tab) {
        panels.forEach { (t, v) -> v.visibility = if (t == tab) View.VISIBLE else View.GONE }
        // Leave Retouch canvas tools cleanly when switching back to editing/viewing tabs.
        if (tab != Tab.RETOUCH && compareView.activeTool != CanvasTool.VIEW) {
            setCanvasTool(CanvasTool.VIEW)
        }
        findViewById<View>(R.id.panelScroll).scrollTo(0, 0)
    }

    private fun verticalPanel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun hintText(@StringRes text: Int, topMargin: Int = 8): TextView = TextView(this).apply {
        setText(text)
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { this.topMargin = dp(topMargin) }
    }

    private fun titleText(@StringRes text: Int): TextView = TextView(this).apply {
        setText(text)
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(12) }
    }

    private fun currentAutoOptions(profile: AutoProfile = viewModel.state.value.selectedAutoProfile) = AutoOptions(
        light = autoLight.isChecked,
        color = autoColor.isChecked,
        detail = autoDetail.isChecked,
        strength = autoStrength.value / 100f,
        profile = profile,
    )

    private fun buildAutoPanel(): View = verticalPanel().apply {
        val button = MaterialButton(context).apply {
            setText(R.string.auto_enhance)
            setIconResource(R.drawable.ic_auto)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { viewModel.autoEnhance(currentAutoOptions()) }
        }
        controls += button
        addView(button)

        addView(titleText(R.string.auto_profile_title))
        val profileGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        for (profile in AutoProfile.entries) {
            val chip = Chip(context).apply {
                id = View.generateViewId()
                setText(profileName(profile))
                isCheckable = true
                isChecked = profile == AutoProfile.SMART_AUTO
                setOnClickListener {
                    viewModel.selectAutoProfile(profile)
                    if (viewModel.state.value.hasImage) {
                        viewModel.autoEnhance(currentAutoOptions(profile))
                    }
                }
            }
            profileChips[profile] = chip
            controls += chip
            profileGroup.addView(chip)
        }
        addView(profileGroup)

        val strengthRow = layoutInflater.inflate(R.layout.item_adjustment, this, false)
        strengthRow.findViewById<TextView>(R.id.label).setText(R.string.auto_strength)
        val strengthValue = strengthRow.findViewById<TextView>(R.id.value)
        autoStrength = strengthRow.findViewById<Slider>(R.id.slider).apply {
            valueFrom = 0f
            valueTo = 150f
            stepSize = 5f
            value = 100f
            setLabelFormatter { getString(R.string.percent, it.roundToInt()) }
            addOnChangeListener { _, v, _ -> strengthValue.text = getString(R.string.percent, v.roundToInt()) }
        }
        strengthValue.text = getString(R.string.percent, 100)
        controls += autoStrength
        addView(strengthRow)

        addView(titleText(R.string.auto_scope))
        val chips = ChipGroup(context)
        fun chip(@StringRes text: Int) = Chip(context).apply {
            setText(text)
            isCheckable = true
            isChecked = true
            chips.addView(this)
        }
        autoLight = chip(R.string.auto_scope_light)
        autoColor = chip(R.string.auto_scope_color)
        autoDetail = chip(R.string.auto_scope_detail)
        addView(chips)

        addView(titleText(R.string.analysis_title))
        analysisText = hintText(R.string.auto_hint, 4)
        addView(analysisText)
    }

    private fun buildPresetPanel(): View = verticalPanel().apply {
        addView(hintText(R.string.presets_hint, 4))
        val group = ChipGroup(context).apply { isSingleSelection = true }
        for (preset in Preset.entries) {
            val chip = Chip(context).apply {
                setText(presetName(preset))
                isCheckable = true
                setOnClickListener { viewModel.applyPreset(preset) }
            }
            presetChips[preset] = chip
            controls += chip
            group.addView(chip)
        }
        addView(group)

        addView(titleText(R.string.user_recipes_title))
        val saveBtn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.save_recipe_button)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(4) }
            setOnClickListener { promptSaveRecipe() }
        }
        controls += saveBtn
        addView(saveBtn)
        userRecipeGroup = ChipGroup(context)
        addView(userRecipeGroup)
        addView(hintText(R.string.user_recipes_hint, 4))
        rebuildUserRecipeChips()
    }

    private fun buildSliderPanel(group: AdjustmentGroup): View = verticalPanel().apply {
        for (field in Adjustment.inGroup(group)) {
            val row = LayoutInflater.from(context).inflate(R.layout.item_adjustment, this, false)
            row.findViewById<TextView>(R.id.label).setText(adjustmentName(field))
            val valueView = row.findViewById<TextView>(R.id.value)
            val slider = row.findViewById<Slider>(R.id.slider).apply {
                valueFrom = field.min
                valueTo = field.max
                stepSize = field.step
                value = 0f
                contentDescription = getString(adjustmentName(field))
                setLabelFormatter { formatValue(field, it) }
                addOnChangeListener { s, v, fromUser ->
                    valueView.text = formatValue(field, v)
                    if (!fromUser) return@addOnChangeListener
                    viewModel.previewAdjustments(viewModel.state.value.adjustments.with(field, v))
                    if (trackingSlider !== s) viewModel.commit()
                }
                addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: Slider) { trackingSlider = slider }
                    override fun onStopTrackingTouch(slider: Slider) {
                        trackingSlider = null
                        viewModel.commit()
                    }
                })
            }
            valueView.text = formatValue(field, 0f)
            row.findViewById<View>(R.id.labelRow).setOnLongClickListener {
                viewModel.setAdjustments(viewModel.state.value.adjustments.with(field, 0f))
                true
            }
            sliderRows[field] = SliderRow(row, valueView, slider)
            controls += slider
            addView(row)
        }
        addView(hintText(R.string.slider_hint, 8))
    }

    private fun buildRetouchPanel(): View = verticalPanel().apply {
        addView(titleText(R.string.retouch_tool_title))
        toolToggleGroup = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        fun toolBtn(@StringRes label: Int, tool: CanvasTool): MaterialButton =
            MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                tag = tool
                setText(label)
                isSingleLine = true
                textSize = 12f
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(12), 0, dp(12), 0)
            }.also {
                controls += it
                toolToggleGroup.addView(it)
            }
        val viewBtn = toolBtn(R.string.tool_view, CanvasTool.VIEW)
        toolBtn(R.string.tool_heal, CanvasTool.HEAL_REMOVE)
        toolBtn(R.string.tool_red_eye, CanvasTool.HEAL_RED_EYE)
        toolBtn(R.string.tool_wb_pick, CanvasTool.WB_PICK)
        toolBtn(R.string.tool_perspective, CanvasTool.PERSPECTIVE)
        toolToggleGroup.check(viewBtn.id)
        toolToggleGroup.addOnButtonCheckedListener { group, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val tool = group.findViewById<View>(checkedId).tag as CanvasTool
            applyCanvasTool(tool)
        }
        val toolScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(toolToggleGroup, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        addView(toolScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Brush size slider (shown for Heal / Red-eye).
        val bRow = layoutInflater.inflate(R.layout.item_adjustment, this, false)
        bRow.findViewById<TextView>(R.id.label).setText(R.string.brush_size)
        val bVal = bRow.findViewById<TextView>(R.id.value)
        val bSlider = bRow.findViewById<Slider>(R.id.slider).apply {
            valueFrom = 1f
            valueTo = 10f
            stepSize = 0.5f
            value = 3f
            setLabelFormatter { String.format(java.util.Locale.US, "%.1f%%", it) }
            addOnChangeListener { _, v, _ ->
                compareView.brushRadiusFraction = v / 100f
                bVal.text = String.format(java.util.Locale.US, "%.1f%%", v)
            }
        }
        bVal.text = "3.0%"
        compareView.brushRadiusFraction = 0.03f
        controls += bSlider
        brushRow = bRow
        addView(brushRow)

        // Spot counter + Undo/Clear row.
        healActionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(4) }
            spotsCountText = TextView(context).apply {
                text = getString(R.string.heal_spots_count, 0)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            addView(spotsCountText)
            val undoSpot = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(R.string.heal_undo_last)
                setOnClickListener { viewModel.undoLastHealStroke() }
            }
            val clearSpot = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(R.string.heal_clear_all)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginStart = dp(8) }
                setOnClickListener { viewModel.clearHealStrokes() }
            }
            controls += undoSpot
            controls += clearSpot
            addView(undoSpot)
            addView(clearSpot)
        }
        addView(healActionsRow)

        // Perspective quad buttons.
        perspectiveRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
            val autoBtn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(R.string.perspective_auto)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { compareView.draftQuad = viewModel.detectDocumentQuad() }
            }
            val applyBtn = MaterialButton(context).apply {
                setText(R.string.perspective_apply)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(8) }
                setOnClickListener {
                    val q = compareView.draftQuad ?: DocQuad.DEFAULT_INSET
                    viewModel.applyPerspectiveQuad(q)
                    setCanvasTool(CanvasTool.VIEW)
                }
            }
            clearWarpButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(R.string.perspective_clear)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(8) }
                setOnClickListener {
                    viewModel.clearPerspectiveQuad()
                    compareView.draftQuad = DocQuad.DEFAULT_INSET
                }
            }
            controls += autoBtn
            controls += applyBtn
            controls += clearWarpButton
            addView(autoBtn)
            addView(applyBtn)
            addView(clearWarpButton)
        }
        addView(perspectiveRow)

        retouchHint = hintText(R.string.retouch_hint_view, 8)
        addView(retouchHint)
        syncRetouchControls(CanvasTool.VIEW)
    }

    private fun setCanvasTool(tool: CanvasTool) {
        if (::toolToggleGroup.isInitialized) {
            for (i in 0 until toolToggleGroup.childCount) {
                val child = toolToggleGroup.getChildAt(i)
                if (child.tag == tool && toolToggleGroup.checkedButtonId != child.id) {
                    toolToggleGroup.check(child.id)
                }
            }
        }
        applyCanvasTool(tool)
    }

    private fun applyCanvasTool(tool: CanvasTool) {
        if (tool == CanvasTool.PERSPECTIVE) {
            compareView.draftQuad = viewModel.state.value.adjustments.quad ?: viewModel.detectDocumentQuad()
        }
        compareView.activeTool = tool
        syncRetouchControls(tool)
        renderInfo()
    }

    private fun syncRetouchControls(tool: CanvasTool) {
        if (!::brushRow.isInitialized) return
        val isBrush = tool == CanvasTool.HEAL_REMOVE || tool == CanvasTool.HEAL_RED_EYE
        brushRow.visibility = if (isBrush) View.VISIBLE else View.GONE
        healActionsRow.visibility = if (isBrush || viewModel.state.value.adjustments.healStrokes.isNotEmpty()) View.VISIBLE else View.GONE
        perspectiveRow.visibility = if (tool == CanvasTool.PERSPECTIVE) View.VISIBLE else View.GONE
        retouchHint.setText(
            when (tool) {
                CanvasTool.VIEW -> R.string.retouch_hint_view
                CanvasTool.HEAL_REMOVE -> R.string.retouch_hint_heal
                CanvasTool.HEAL_RED_EYE -> R.string.retouch_hint_red_eye
                CanvasTool.WB_PICK -> R.string.retouch_hint_wb
                CanvasTool.PERSPECTIVE -> R.string.retouch_hint_perspective
            }
        )
    }

    private fun buildTransformPanel(): View = verticalPanel().apply {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun iconButton(icon: Int, @StringRes description: Int, action: () -> Unit) {
            val b = MaterialButton(context, null, com.google.android.material.R.attr.materialIconButtonOutlinedStyle).apply {
                setIconResource(icon)
                contentDescription = getString(description)
                setOnClickListener { action() }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(8) }
            }
            controls += b
            row.addView(b)
        }
        iconButton(R.drawable.ic_rotate_left, R.string.rotate_left) { viewModel.rotateCounterClockwise() }
        iconButton(R.drawable.ic_rotate_right, R.string.rotate_right) { viewModel.rotateClockwise() }
        iconButton(R.drawable.ic_flip_horizontal, R.string.flip_horizontal) { viewModel.flipHorizontal() }
        iconButton(R.drawable.ic_flip_vertical, R.string.flip_vertical) { viewModel.flipVertical() }
        addView(row)

        // Straighten & Horizon Auto-Level
        val stRow = layoutInflater.inflate(R.layout.item_adjustment, this, false)
        stRow.findViewById<TextView>(R.id.label).setText(R.string.straighten_label)
        straightenValue = stRow.findViewById(R.id.value)
        straightenSlider = stRow.findViewById<Slider>(R.id.slider).apply {
            valueFrom = Adjustments.MIN_STRAIGHTEN
            valueTo = Adjustments.MAX_STRAIGHTEN
            stepSize = 0.5f
            value = 0f
            setLabelFormatter { getString(R.string.value_tilt, it) }
            addOnChangeListener { s, v, fromUser ->
                straightenValue.text = getString(R.string.value_tilt, v)
                if (!fromUser) return@addOnChangeListener
                viewModel.setStraighten(v, commitChange = trackingSlider !== s)
            }
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) { trackingSlider = slider }
                override fun onStopTrackingTouch(slider: Slider) {
                    trackingSlider = null
                    viewModel.commit()
                }
            })
        }
        stRow.findViewById<View>(R.id.labelRow).setOnLongClickListener {
            viewModel.setStraighten(0f, commitChange = true)
            true
        }
        straightenValue.text = getString(R.string.value_tilt, 0f)
        controls += straightenSlider
        addView(stRow)

        val autoLevelBtn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.auto_level_horizon)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { viewModel.autoLevelHorizon() }
        }
        controls += autoLevelBtn
        addView(autoLevelBtn)

        addView(titleText(R.string.upscale_title))
        upscaleGroup = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        for (factor in Adjustments.UPSCALE_FACTORS) {
            val b = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                tag = factor
                text = getString(R.string.upscale_factor, factor)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            controls += b
            upscaleGroup.addView(b)
        }
        upscaleGroup.addOnButtonCheckedListener { group, checkedId, isChecked ->
            if (isChecked) viewModel.setUpscale(group.findViewById<View>(checkedId).tag as Int)
        }
        addView(upscaleGroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        outputSizeText = hintText(R.string.upscale_factor, 8).apply {
            text = ""
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        }
        addView(outputSizeText)
        addView(hintText(R.string.upscale_hint, 4))
    }

    // ------------------------------------------------------------------ state → UI

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
                launch { viewModel.after.collect { compareView.after = it } }
                launch { viewModel.before.collect { compareView.before = it } }
                launch { viewModel.oriented.collect { compareView.orientedSource = it } }
                launch { viewModel.histogram.collect { histogramView.histogram = it } }
                launch { viewModel.events.collect(::onEvent) }
            }
        }
    }

    private fun render(state: EditorState) {
        val hasImage = state.hasImage
        emptyState.visibility = if (state.sourceUri == null) View.VISIBLE else View.GONE
        controls.forEach { it.isEnabled = hasImage && state.exportProgress == null }

        val adj = state.adjustments
        for ((field, row) in sliderRows) {
            if (row.slider === trackingSlider) continue
            val v = field.clamp(adj[field])
            if (abs(row.slider.value - v) > 1e-4f) row.slider.value = v
            row.value.text = formatValue(field, v)
        }
        if (straightenSlider !== trackingSlider) {
            val sv = (adj.straighten * 2f).roundToInt() / 2f
            if (abs(straightenSlider.value - sv) > 1e-3f) straightenSlider.value = sv
            straightenValue.text = getString(R.string.value_tilt, sv)
        }
        spotsCountText.text = getString(R.string.heal_spots_count, adj.healStrokes.size)
        clearWarpButton.isEnabled = hasImage && adj.quad != null && state.exportProgress == null
        syncRetouchControls(compareView.activeTool)

        presetChips.forEach { (preset, chip) -> chip.isChecked = preset == state.activePreset }
        profileChips.forEach { (profile, chip) -> chip.isChecked = profile == state.selectedAutoProfile }

        val checkedFactor = upscaleGroup.checkedButtonId.takeIf { it != View.NO_ID }
            ?.let { upscaleGroup.findViewById<View>(it).tag as Int }
        if (checkedFactor != adj.upscale) {
            for (i in 0 until upscaleGroup.childCount) {
                val child = upscaleGroup.getChildAt(i)
                if (child.tag == adj.upscale) upscaleGroup.check(child.id)
            }
        }
        val output = state.outputSize(viewModel.maxProcessingPixels)
        outputSizeText.text = if (output == null) "" else {
            val unlimited = state.sourceSize?.let {
                val (w, h) = com.clearit.engine.ImageProcessor.outputSize(it.width, it.height, adj)
                w.toLong() * h
            } ?: 0L
            getString(if (output.pixels < unlimited) R.string.output_size_limited else R.string.output_size, output.toString())
        }

        state.analysis?.let { analysisText.text = describe(it, state.afterMetrics, !adj.isToneNeutral) }

        val menu = toolbar.menu
        menu.findItem(R.id.action_undo).isEnabled = state.canUndo
        menu.findItem(R.id.action_redo).isEnabled = state.canRedo
        listOf(
            R.id.action_save,
            R.id.action_share,
            R.id.action_reset,
            R.id.action_compare,
            R.id.action_zebras,
            R.id.action_focus_peaking,
            R.id.action_copy_recipe,
            R.id.action_paste_recipe,
        ).forEach { menu.findItem(it).isEnabled = hasImage && state.exportProgress == null }

        val export = state.exportProgress
        when {
            export != null -> {
                if (progress.isIndeterminate) {
                    progress.visibility = View.INVISIBLE
                    progress.isIndeterminate = false
                }
                progress.visibility = View.VISIBLE
                progress.setProgressCompat((export * 100).roundToInt(), true)
            }
            state.loading || state.rendering -> {
                if (!progress.isIndeterminate) {
                    progress.visibility = View.INVISIBLE
                    progress.isIndeterminate = true
                }
                progress.visibility = View.VISIBLE
            }
            else -> progress.visibility = View.INVISIBLE
        }
        renderInfo()
    }

    private fun renderInfo() {
        val state = viewModel.state.value
        val export = state.exportProgress
        val text = when {
            export != null -> getString(R.string.exporting, (export * 100).roundToInt())
            compareView.activeTool == CanvasTool.HEAL_REMOVE -> getString(R.string.info_tool_heal)
            compareView.activeTool == CanvasTool.HEAL_RED_EYE -> getString(R.string.info_tool_red_eye)
            compareView.activeTool == CanvasTool.WB_PICK -> getString(R.string.info_tool_wb)
            compareView.activeTool == CanvasTool.PERSPECTIVE -> getString(R.string.info_tool_perspective)
            peeking -> getString(R.string.info_original)
            compareView.overlayMode == OverlayMode.CLIPPING_ZEBRAS -> getString(R.string.info_zebras)
            compareView.overlayMode == OverlayMode.FOCUS_PEAKING -> getString(R.string.info_peaking)
            else -> null
        }
        infoLabel.text = text
        infoLabel.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun describe(a: ImageAnalysis, after: QualityMetrics?, edited: Boolean): String {
        val scene = getString(sceneName(a.sceneProfile))
        val exposure = getString(
            when {
                a.median < 0.25f -> R.string.analysis_exposure_dark
                a.median > 0.72f -> R.string.analysis_exposure_bright
                else -> R.string.analysis_exposure_ok
            }
        )
        val color = getString(
            when {
                a.warmCast > 0.1f -> R.string.analysis_color_warm
                a.warmCast < -0.1f -> R.string.analysis_color_cool
                a.magentaCast < -0.07f -> R.string.analysis_color_green
                a.magentaCast > 0.07f -> R.string.analysis_color_magenta
                else -> R.string.analysis_color_neutral
            }
        )
        val noise = getString(
            when {
                a.noiseSigma < 1.5f -> R.string.analysis_level_low
                a.noiseSigma < 4f -> R.string.analysis_level_medium
                else -> R.string.analysis_level_high
            }
        )
        val detail = getString(
            when {
                a.sharpness < 4f -> R.string.analysis_level_low
                a.sharpness < 12f -> R.string.analysis_level_medium
                else -> R.string.analysis_level_high
            }
        )
        val lines = ArrayList<String>(12)
        lines += getString(R.string.analysis_scene, scene, a.blurSigma)
        lines += getString(R.string.analysis_exposure, exposure, (a.median * 100).roundToInt(), a.dynamicRangeStops)
        lines += getString(R.string.analysis_color, color)
        lines += getString(R.string.analysis_noise, noise, a.noiseSigma, a.shadowNoiseSigma)
        lines += getString(R.string.analysis_detail, detail, (a.hazeScore * 100).roundToInt())
        lines += getString(
            R.string.analysis_artifacts,
            (a.jpegBlockiness * 100).roundToInt(),
            (a.fringeScore * 100).roundToInt(),
            a.horizonAngleDeg,
        )
        lines += getString(R.string.analysis_motion, (a.motionAnisotropy * 100).roundToInt(), a.motionAngleDeg.roundToInt())
        lines += getString(R.string.analysis_clipping, a.clippedShadows * 100, a.clippedHighlights * 100)
        if (edited && after != null) {
            val before = a.toMetrics()
            val detailPct = if (before.sharpness > 0.1f) {
                (((after.sharpness - before.sharpness) / before.sharpness) * 100f).roundToInt()
            } else 0
            lines += ""
            lines += getString(R.string.proof_delta_header)
            lines += getString(
                R.string.proof_delta_line,
                before.dynamicRangeStops,
                after.dynamicRangeStops,
                before.totalClippedPercent,
                after.totalClippedPercent,
                before.noiseSigma,
                after.noiseSigma,
                detailPct,
                (before.jpegBlockiness * 100).roundToInt(),
                (after.jpegBlockiness * 100).roundToInt(),
            )
        }
        lines += ""
        lines += getString(R.string.auto_hint)
        return lines.joinToString("\n")
    }

    // ------------------------------------------------------------------ custom local recipes

    private fun loadUserRecipes(): LinkedHashMap<String, String> {
        val raw = getPreferences(MODE_PRIVATE).getString(PREF_RECIPES, null) ?: return LinkedHashMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.getString(k)
            }
            map
        }.getOrDefault(LinkedHashMap())
    }

    private fun saveUserRecipes(map: LinkedHashMap<String, String>) {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        getPreferences(MODE_PRIVATE).edit().putString(PREF_RECIPES, obj.toString()).apply()
    }

    private fun rebuildUserRecipeChips() {
        if (!::userRecipeGroup.isInitialized) return
        userRecipeGroup.removeAllViews()
        val recipes = loadUserRecipes()
        for ((name, encoded) in recipes) {
            val chip = Chip(this).apply {
                text = name
                isCheckable = false
                setOnClickListener {
                    if (viewModel.state.value.hasImage) viewModel.applyRecipe(encoded)
                }
                setOnLongClickListener {
                    val next = loadUserRecipes().apply { remove(name) }
                    saveUserRecipes(next)
                    rebuildUserRecipeChips()
                    snack(getString(R.string.recipe_deleted, name))
                    true
                }
            }
            userRecipeGroup.addView(chip)
        }
    }

    private fun promptSaveRecipe() {
        val input = EditText(this).apply {
            hint = getString(R.string.save_recipe_hint)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.save_recipe_title)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.export_save) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val map = loadUserRecipes()
                map[name] = viewModel.state.value.adjustments.encodeSliders()
                saveUserRecipes(map)
                rebuildUserRecipeChips()
                snack(getString(R.string.recipe_saved, name))
            }
            .show()
    }

    private fun copyRecipeToClipboard() {
        val encoded = RECIPE_PREFIX + viewModel.state.value.adjustments.encodeSliders()
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Clearit Recipe", encoded))
        snack(getString(R.string.recipe_copied))
    }

    private fun pasteRecipeFromClipboard() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (!text.startsWith(RECIPE_PREFIX)) {
            snack(getString(R.string.recipe_clipboard_empty))
            return
        }
        viewModel.applyRecipe(text.removePrefix(RECIPE_PREFIX))
        snack(getString(R.string.recipe_pasted))
    }

    // ------------------------------------------------------------------ events

    private fun onEvent(event: EditorEvent) {
        when (event) {
            is EditorEvent.Saved -> {
                if (event.share) {
                    share(event.uri)
                } else {
                    val msg = getString(if (event.limitedByMemory) R.string.saved_limited else R.string.saved, event.size.toString())
                    Snackbar.make(findViewById(R.id.root), msg, Snackbar.LENGTH_LONG)
                        .setAction(R.string.action_share) { share(event.uri) }
                        .show()
                }
            }
            is EditorEvent.Failed -> snack(getString(event.messageRes, event.detail ?: getString(R.string.error_unknown)))
            is EditorEvent.Info -> snack(getString(event.messageRes))
            is EditorEvent.Message -> snack(event.text)
            is EditorEvent.AutoApplied -> snack(getString(R.string.auto_applied, getString(profileName(event.profile))))
        }
    }

    private fun share(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = contentResolver.getType(uri) ?: "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, getString(R.string.share_chooser)))
    }

    private fun snack(message: String) = Snackbar.make(findViewById(R.id.root), message, Snackbar.LENGTH_LONG).show()

    // ------------------------------------------------------------------ menu

    private fun onMenuItem(id: Int, wasChecked: Boolean): Boolean {
        when (id) {
            R.id.action_open -> launchPicker()
            R.id.action_undo -> viewModel.undo()
            R.id.action_redo -> viewModel.redo()
            R.id.action_compare -> {
                val on = !wasChecked
                toolbar.menu.findItem(id).isChecked = on
                compareView.splitMode = on
            }
            R.id.action_save -> showExportDialog(share = false)
            R.id.action_share -> showExportDialog(share = true)
            R.id.action_histogram -> {
                val on = !wasChecked
                toolbar.menu.findItem(id).isChecked = on
                histogramView.visibility = if (on) View.VISIBLE else View.GONE
                getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_HISTOGRAM, on).apply()
            }
            R.id.action_zebras -> {
                val on = !wasChecked
                toolbar.menu.findItem(R.id.action_zebras).isChecked = on
                if (on) toolbar.menu.findItem(R.id.action_focus_peaking).isChecked = false
                compareView.overlayMode = if (on) OverlayMode.CLIPPING_ZEBRAS else OverlayMode.NONE
                renderInfo()
            }
            R.id.action_focus_peaking -> {
                val on = !wasChecked
                toolbar.menu.findItem(R.id.action_focus_peaking).isChecked = on
                if (on) toolbar.menu.findItem(R.id.action_zebras).isChecked = false
                compareView.overlayMode = if (on) OverlayMode.FOCUS_PEAKING else OverlayMode.NONE
                renderInfo()
            }
            R.id.action_copy_recipe -> copyRecipeToClipboard()
            R.id.action_paste_recipe -> pasteRecipeFromClipboard()
            R.id.action_reset -> viewModel.resetAll()
            R.id.action_help -> MaterialAlertDialogBuilder(this)
                .setTitle(R.string.help_title)
                .setMessage(R.string.help_body)
                .setPositiveButton(R.string.ok, null)
                .show()
            R.id.action_about -> MaterialAlertDialogBuilder(this)
                .setTitle(R.string.about_title)
                .setMessage(getString(R.string.about_body, BuildConfig.VERSION_NAME))
                .setPositiveButton(R.string.ok, null)
                .show()
            else -> return false
        }
        return true
    }

    private fun showExportDialog(share: Boolean) {
        val state = viewModel.state.value
        if (!state.hasImage) {
            snack(getString(R.string.no_image))
            return
        }
        val prefs = getPreferences(MODE_PRIVATE)
        val view = layoutInflater.inflate(R.layout.dialog_export, null)
        val formatGroup = view.findViewById<RadioGroup>(R.id.formatGroup)
        val qualityLabel = view.findViewById<TextView>(R.id.qualityLabel)
        val qualitySlider = view.findViewById<Slider>(R.id.qualitySlider)
        val proofCardCheckbox = view.findViewById<MaterialCheckBox>(R.id.proofCardCheckbox)
        val info = view.findViewById<TextView>(R.id.exportInfo)
        val formatIds = mapOf(
            ExportFormat.JPEG to R.id.formatJpeg,
            ExportFormat.PNG to R.id.formatPng,
            ExportFormat.WEBP to R.id.formatWebp,
        )
        val savedFormat = runCatching { ExportFormat.valueOf(prefs.getString(PREF_FORMAT, null) ?: "JPEG") }
            .getOrDefault(ExportFormat.JPEG)
        formatGroup.check(formatIds.getValue(savedFormat))
        qualitySlider.value = prefs.getInt(PREF_QUALITY, 95).coerceIn(50, 100).toFloat()
        fun selectedFormat() = formatIds.entries.first { it.value == formatGroup.checkedRadioButtonId }.key
        fun refresh() {
            val lossy = selectedFormat().lossy
            qualitySlider.visibility = if (lossy) View.VISIBLE else View.GONE
            qualityLabel.text = if (lossy) {
                getString(R.string.export_quality, qualitySlider.value.roundToInt())
            } else {
                getString(R.string.export_quality_lossless)
            }
            info.text = if (proofCardCheckbox.isChecked) {
                getString(R.string.export_info, "Before | After card")
            } else {
                getString(R.string.export_info, state.outputSize(viewModel.maxProcessingPixels)?.toString() ?: "")
            }
        }
        formatGroup.setOnCheckedChangeListener { _, _ -> refresh() }
        qualitySlider.addOnChangeListener { _, _, _ -> refresh() }
        proofCardCheckbox.setOnCheckedChangeListener { _, _ -> refresh() }
        refresh()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.export_title)
            .setView(view)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(if (share) R.string.export_share else R.string.export_save) { _, _ ->
                val format = selectedFormat()
                val quality = qualitySlider.value.roundToInt()
                val proof = proofCardCheckbox.isChecked
                prefs.edit().putString(PREF_FORMAT, format.name).putInt(PREF_QUALITY, quality).apply()
                runWithStoragePermission { viewModel.export(format, quality, share, proofCard = proof) }
            }
            .show()
    }

    private fun runWithStoragePermission(action: () -> Unit) {
        val needsPermission = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingExport = action
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            action()
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun formatValue(field: Adjustment, v: Float): String = when (field) {
        Adjustment.EXPOSURE -> getString(R.string.value_exposure, v)
        Adjustment.MOTION_ANGLE -> getString(R.string.value_degrees, v.roundToInt())
        else -> {
            val i = v.roundToInt()
            if (i > 0 && field.min < 0f) "+$i" else i.toString()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val STATE_TAB = "tab"
        private const val PREF_HISTOGRAM = "histogram"
        private const val PREF_FORMAT = "format"
        private const val PREF_QUALITY = "quality"
        private const val PREF_RECIPES = "user_recipes"
        private const val RECIPE_PREFIX = "clearit-recipe:"

        @StringRes
        fun adjustmentName(field: Adjustment): Int = when (field) {
            Adjustment.SMART_HDR -> R.string.adj_smart_hdr
            Adjustment.EXPOSURE -> R.string.adj_exposure
            Adjustment.CONTRAST -> R.string.adj_contrast
            Adjustment.HIGHLIGHTS -> R.string.adj_highlights
            Adjustment.SHADOWS -> R.string.adj_shadows
            Adjustment.WHITES -> R.string.adj_whites
            Adjustment.BLACKS -> R.string.adj_blacks
            Adjustment.TEMPERATURE -> R.string.adj_temperature
            Adjustment.TINT -> R.string.adj_tint
            Adjustment.VIBRANCE -> R.string.adj_vibrance
            Adjustment.SATURATION -> R.string.adj_saturation
            Adjustment.FOCUS_RESCUE -> R.string.adj_focus_rescue
            Adjustment.MOTION_DEBLUR -> R.string.adj_motion_deblur
            Adjustment.MOTION_ANGLE -> R.string.adj_motion_angle
            Adjustment.DOC_CLEAN -> R.string.adj_doc_clean
            Adjustment.DEBLOCK -> R.string.adj_deblock
            Adjustment.DEFRINGE -> R.string.adj_defringe
            Adjustment.SKIN_SMOOTH -> R.string.adj_skin_smooth
            Adjustment.CLARITY -> R.string.adj_clarity
            Adjustment.TEXTURE -> R.string.adj_texture
            Adjustment.DEHAZE -> R.string.adj_dehaze
            Adjustment.SHARPENING -> R.string.adj_sharpening
            Adjustment.NOISE_REDUCTION -> R.string.adj_noise_reduction
            Adjustment.COLOR_NOISE_REDUCTION -> R.string.adj_color_noise_reduction
            Adjustment.VIGNETTE -> R.string.adj_vignette
        }

        @StringRes
        fun presetName(preset: Preset): Int = when (preset) {
            Preset.ORIGINAL -> R.string.preset_original
            Preset.TRUE_HDR -> R.string.preset_true_hdr
            Preset.OPTICAL_RESCUE -> R.string.preset_optical_rescue
            Preset.DOCUMENT -> R.string.preset_document
            Preset.ARTIFACT_CLEAN -> R.string.preset_artifact_clean
            Preset.SMOOTH_PORTRAIT -> R.string.preset_smooth_portrait
            Preset.MOTION_RESCUE -> R.string.preset_motion_rescue
            Preset.CLEARIT -> R.string.preset_clearit
            Preset.VIVID -> R.string.preset_vivid
            Preset.PORTRAIT -> R.string.preset_portrait
            Preset.LANDSCAPE -> R.string.preset_landscape
            Preset.LOW_LIGHT -> R.string.preset_low_light
            Preset.CRISP -> R.string.preset_crisp
            Preset.SOFT_MATTE -> R.string.preset_soft_matte
            Preset.WARM -> R.string.preset_warm
            Preset.COOL -> R.string.preset_cool
            Preset.BLACK_AND_WHITE -> R.string.preset_bw
        }

        @StringRes
        fun profileName(profile: AutoProfile): Int = when (profile) {
            AutoProfile.SMART_AUTO -> R.string.profile_smart_auto
            AutoProfile.BACKLIT_HDR -> R.string.profile_backlit_hdr
            AutoProfile.NIGHT_CLEAN -> R.string.profile_night_clean
            AutoProfile.HAZE_CUT -> R.string.profile_haze_cut
            AutoProfile.FOCUS_RESCUE -> R.string.profile_focus_rescue
            AutoProfile.DOCUMENT -> R.string.profile_document
            AutoProfile.PORTRAIT -> R.string.profile_portrait
            AutoProfile.ARTIFACT_CLEAN -> R.string.profile_artifact_clean
        }

        @StringRes
        fun sceneName(scene: SceneProfile): Int = when (scene) {
            SceneProfile.BALANCED -> R.string.scene_balanced
            SceneProfile.BACKLIT_HDR -> R.string.scene_backlit
            SceneProfile.LOW_LIGHT_NIGHT -> R.string.scene_night
            SceneProfile.HAZY_FOG -> R.string.scene_haze
            SceneProfile.SOFT_FOCUS -> R.string.scene_soft
            SceneProfile.PORTRAIT -> R.string.scene_portrait
            SceneProfile.DOCUMENT_TEXT -> R.string.scene_document
            SceneProfile.COMPRESSED_JPEG -> R.string.scene_compressed_jpeg
        }
    }
}
