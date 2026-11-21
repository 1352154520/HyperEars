package dev.hyperears.hook

import android.content.Context
import android.graphics.Rect
import androidx.core.graphics.drawable.toDrawable
import android.view.ViewTreeObserver
import android.widget.PopupWindow
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.hyperears.integration.EarbudState
import dev.hyperears.integration.SamsungBudsSettingsFeatureState
import dev.hyperears.integration.SamsungControlRequest
import dev.hyperears.integration.SamsungTouchAction
import dev.hyperears.integration.SamsungTouchGesture
import dev.hyperears.integration.SamsungTouchSide
import dev.hyperears.integration.SamsungNoiseCycle
import java.lang.ref.WeakReference

/** Protocol-backed second-level touch-control panel for Galaxy Buds2 Pro. */
internal class SamsungTouchControlDetails private constructor(
    anchor: View,
    private val card: View,
    private val address: String,
    private val environment: MiLinkCardEnvironment,
) : MiLinkToggleDetails {
    private val context = anchor.context
    private var closed = false
    private val popup = PopupWindow(context)
    private val nativeAlpha = mutableMapOf<View, Float>()
    private val viewport = generateSequence(anchor.parent as? View) { it.parent as? View }
        .firstOrNull { it is ScrollView || it is androidx.core.widget.NestedScrollView } ?: card
    private val bounds = Rect()
    private val position = IntArray(2)
    private val lastBounds = Rect()
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (popup.isShowing && updateBounds()) {
            popup.update(bounds.left, bounds.top, bounds.width(), bounds.height())
        }
    }
    private val nativeLabelColor = (anchor as? TextView)?.currentTextColor ?: Color.WHITE
    private lateinit var pageTitle: TextView
    private lateinit var backButton: TextView
    private lateinit var pageScroll: ScrollView
    private lateinit var mainBody: LinearLayout
    private var page = 2
    private var cycleLeft = true
    private var controlsAvailable = false
    private val gestureRows = mutableListOf<GestureRow>()
    private lateinit var masterRow: ToggleRow
    private lateinit var leftActionRow: ActionRow
    private lateinit var rightActionRow: ActionRow
    private lateinit var volumeTouchRow: ToggleRow
    private lateinit var voiceDetectRow: ToggleRow
    private var rendering = false
    private var lastState: SamsungBudsSettingsFeatureState? = null
    private val gestureSections = mutableListOf<View>()
    private var volumeSection: View? = null
    private var unsubscribeState: (() -> Unit)? = null

    init {
        popup.apply {
            contentView = buildContent()
            isFocusable = true
            isOutsideTouchable = true
            setIsLaidOutInScreen(true)
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            elevation = 0f
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setOnDismissListener { releaseContent() }
        }
        unsubscribeState = environment.observeState(address) { state -> render(state) }
        anchor.post {
            if (closed) return@post
            runCatching {
                check(anchor.isAttachedToWindow && anchor.windowToken != null) {
                    "MiLink anchor has no window token"
                }
                check(updateBounds()) { "MiLink card has no visible bounds" }
                popup.width = bounds.width()
                popup.height = bounds.height()
                // getLocationOnScreen returns a physical left edge in both layout directions.
                @android.annotation.SuppressLint("RtlHardcoded")
                val screenOrigin = Gravity.TOP or Gravity.LEFT
                popup.showAtLocation(anchor, screenOrigin, bounds.left, bounds.top)
                // Keep single-child containers attached so their glass and rounded frame
                // continue to be rendered by MiLink. Only suppress the stock content.
                var content = card as ViewGroup
                while (content.childCount == 1) {
                    content = content.getChildAt(0) as? ViewGroup ?: break
                }
                for (index in 0 until content.childCount) {
                    val child = content.getChildAt(index)
                    nativeAlpha[child] = child.alpha
                    child.alpha = 0f
                }
                card.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
                popup.contentView.requestFocus()
            }.onFailure {
                dismiss()
                ModuleLog.warn("MiLinkUi", "unable to open Samsung touch controls", it)
            }
        }
    }

    override fun render(state: EarbudState) {
        if (closed) return
        val feature = state.features.get<SamsungBudsSettingsFeatureState>()
        if (feature == null || !state.sessionActive || !state.connected) {
            dismiss()
            return
        }
        val previousFeature = lastState
        val previouslyAvailable = controlsAvailable
        if (feature != previousFeature) {
            ModuleLog.debug("MiLinkUi", "Samsung details state rev=${state.revision} " +
                "actionsPending=${feature.touchHoldActionsPending} cyclesPending=${feature.touchHoldCyclesPending} " +
                "left=${feature.touchHoldLeftAction} right=${feature.touchHoldRightAction}")
        }
        lastState = feature
        controlsAvailable = state.sessionActive && state.connected &&
            !feature.touchpadLocked && feature.touchHoldEnabled
        rendering = true
        try {
            masterRow.render(!feature.touchpadLocked, state.sessionActive && state.connected)
            val touchEnabled = !feature.touchpadLocked
            gestureRows.forEach {
                it.toggle.container.get()?.visibility = if (feature.touchGesturesSupported) View.VISIBLE else View.GONE
                it.render(feature, feature.touchGesturesSupported && touchEnabled && state.sessionActive && state.connected)
            }
            gestureSections.forEach { it.visibility = if (feature.touchGesturesSupported) View.VISIBLE else View.GONE }
            renderHoldFeedback()
            volumeTouchRow.render(feature.outsideDoubleTapEnabled, touchEnabled && state.sessionActive && state.connected)
            volumeTouchRow.container.get()?.visibility = if (feature.outsideDoubleTapSupported) View.VISIBLE else View.GONE
            volumeSection?.visibility = if (feature.outsideDoubleTapSupported) View.VISIBLE else View.GONE
            val voiceDetect = SamsungVoiceDetectToggleSpec.render(state)
            voiceDetectRow.container.get()?.visibility = if (voiceDetect.available) View.VISIBLE else View.GONE
            voiceDetectRow.render(voiceDetect.checked, voiceDetect.enabled)
            if (feature != previousFeature || controlsAvailable != previouslyAvailable) {
                if (page == 3) showHoldPage()
                if (page == 4) showCyclePage()
            }
        } finally {
            rendering = false
        }
    }

    private fun updateBounds(): Boolean {
        if (!viewport.getLocalVisibleRect(bounds)) {
            dismiss()
            return false
        }
        viewport.getLocationOnScreen(position)
        bounds.offset(position[0], position[1])
        if (bounds == lastBounds) return false
        lastBounds.set(bounds)
        return true
    }

    private fun releaseContent() {
        if (closed) return
        closed = true
        if (card.viewTreeObserver.isAlive) card.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        nativeAlpha.forEach { (view, alpha) -> view.alpha = alpha }
        nativeAlpha.clear()
        unsubscribeState?.invoke()
        unsubscribeState = null
    }

    override fun dismiss() {
        releaseContent()
        if (popup.isShowing) popup.dismiss()
    }

    private fun nativeColor(alpha: Int): Int = (nativeLabelColor and 0x00FFFFFF) or (alpha shl 24)

    private fun buildContent(): View {
        val primary = nativeColor(255)
        val secondary = nativeColor(245)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(22), context.dp(14), context.dp(22), context.dp(24))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        backButton = text("‹", 30f, primary).apply {
            gravity = Gravity.CENTER
            contentDescription = "返回上一级"
            visibility = View.GONE
            setOnClickListener { navigateBack() }
        }
        header.addView(backButton, LinearLayout.LayoutParams(context.dp(40), context.dp(48)))
        pageTitle = text("触摸控制", 24f, primary)
        header.addView(pageTitle, LinearLayout.LayoutParams(0, context.dp(56), 1f))
        header.addView(text("×", 30f, primary).apply {
            gravity = Gravity.CENTER
            contentDescription = "关闭"
            setOnClickListener { dismiss() }
        }, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, context.dp(28).toFloat())
                }
            }
            clipToOutline = true
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && page > 2) {
                    if (event.action == KeyEvent.ACTION_UP) navigateBack()
                    true
                } else false
            }
        }
        header.setPadding(context.dp(22), context.dp(8), context.dp(16), context.dp(8))
        panel.addView(header)

        masterRow = addToggle(body, "触摸控制", "总开关") { enabled ->
            sendMaster(enabled)
        }

        gestureSections += addSection(body, "媒体控制", secondary)
        gestureRows += addGesture(body, "播放或暂停歌曲", "点击", SamsungTouchGesture.SINGLE_TAP) { singleTapEnabled }
        gestureRows += addGesture(body, "播放下一首歌曲", "双击", SamsungTouchGesture.DOUBLE_TAP) { doubleTapEnabled }
        gestureRows += addGesture(body, "播放上一首歌曲", "点击三次", SamsungTouchGesture.TRIPLE_TAP) { tripleTapEnabled }

        addSection(body, "长按", secondary)
        gestureRows += addGesture(body, "启用长按", "左右耳", SamsungTouchGesture.TOUCH_AND_HOLD) { touchHoldEnabled }
        leftActionRow = addAction(body, "左耳长按")
        rightActionRow = addAction(body, "右耳长按")

        volumeSection = addSection(body, "音量触摸控制", secondary)
        volumeTouchRow = addToggle(body, "双击耳机边缘调节音量", "左侧减小 · 右侧增大") { enabled ->
            if (!rendering) sendVolumeTouch(enabled)
        }

        gestureSections += addSection(body, "通话控制", secondary)
        gestureRows += addGesture(body, "接听来电或结束通话", "双击", SamsungTouchGesture.DOUBLE_TAP_CALL) {
            doubleTapCallEnabled
        }
        gestureRows += addGesture(body, "拒绝来电", "长按", SamsungTouchGesture.TOUCH_AND_HOLD_CALL) {
            touchHoldCallEnabled
        }
        voiceDetectRow = addToggle(body, SamsungVoiceDetectToggleSpec.label, null) { enabled ->
            val current = environment.stateProvider(address)
            render(current)
            SamsungVoiceDetectToggleSpec.request(current, enabled)?.let {
                environment.controlSender(address, it)
            }
        }

        mainBody = body
        pageScroll = ScrollView(context).apply {
            isFillViewport = true
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel.addView(pageScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return panel
    }

    private fun addSection(parent: LinearLayout, title: String, color: Int): View {
        val heading = text(title, 14f, color).apply {
            setPadding(context.dp(4), context.dp(18), 0, context.dp(8))
        }
        parent.addView(heading)
        return heading
    }

    private fun addGesture(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        gesture: SamsungTouchGesture,
        value: SamsungBudsSettingsFeatureState.() -> Boolean,
    ): GestureRow {
        val row = addToggle(parent, title, subtitle) { enabled ->
            if (!rendering) sendGesture(gesture, enabled)
        }
        return GestureRow(row, gesture, value)
    }

    private fun addToggle(
        parent: LinearLayout,
        title: String,
        subtitle: String?,
        onChange: (Boolean) -> Unit,
    ): ToggleRow {
        val container = cardRow()
        val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(text(title, 17f, nativeColor(255)))
        if (subtitle != null) {
            labels.addView(text(subtitle, 13f, nativeColor(245)))
        }
        val toggle = createToggle().apply {
            isSaveEnabled = false
            setOnCheckedChangeListener { _, checked -> if (!rendering) onChange(checked) }
        }
        container.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(toggle)
        parent.addView(container)
        return ToggleRow(WeakReference(container), WeakReference(toggle))
    }

    private fun addAction(
        parent: LinearLayout,
        title: String,
    ): ActionRow {
        val container = cardRow()
        val titleView = text(title, 16f, nativeColor(255))
        val valueView = text("切换噪声控制  ›", 14f, nativeColor(255)).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        container.addView(titleView, LinearLayout.LayoutParams(0, context.dp(48), 1f))
        container.addView(valueView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(48)))
        val row = ActionRow(WeakReference(container), WeakReference(valueView))
        container.setOnClickListener { if (container.isEnabled) showHoldPage() }
        parent.addView(container)
        return row
    }

    private fun pageBody() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(18), 0, context.dp(18), context.dp(20))
    }

    private fun displayPage(level: Int, title: String, body: View) {
        val scrollY = if (page == level) pageScroll.scrollY else 0
        page = level
        pageTitle.text = title
        backButton.visibility = if (level == 2) View.GONE else View.VISIBLE
        pageScroll.removeAllViews()
        pageScroll.addView(body)
        pageScroll.post { if (!closed && page == level) pageScroll.scrollTo(0, scrollY) }
    }

    private fun navigateBack() {
        when (page) {
            4 -> showHoldPage()
            3 -> {
                renderHoldFeedback()
                displayPage(2, "触摸控制", mainBody)
            }
            else -> dismiss()
        }
    }

    private fun showHoldPage() {
        val feature = lastState ?: return
        val body = pageBody()
        val secondary = nativeColor(245)
        listOf(true, false).forEach { left ->
            addSection(body, if (left) "左侧" else "右侧", secondary)
            val current = if (left) feature.displayedLeftAction else feature.displayedRightAction
            val cycle = if (left) feature.displayedLeftCycle else feature.displayedRightCycle
            // Keep the three official Buds2 Pro choices. Preserve Spotify readback
            // if it was configured elsewhere without advertising an unverified action.
            listOf(SamsungTouchAction.NOISE_CONTROL, SamsungTouchAction.VOICE_ASSISTANT,
                SamsungTouchAction.VOLUME).forEach { action ->
                val cyclesSupported = feature.touchHoldLeftCycle != null && feature.touchHoldRightCycle != null
                val subtitle = if (action == SamsungTouchAction.NOISE_CONTROL && cyclesSupported)
                    cycleLabel(cycle) + "  ›" else ""
                addChoice(body, if (action == SamsungTouchAction.VOLUME) {
                    if (left) "音量减小" else "音量增加"
                } else actionLabel(action), subtitle, current == action, controlsAvailable) {
                    if (!controlsAvailable) return@addChoice
                    sendAction(if (left) action else null, if (left) null else action)
                    if (action == SamsungTouchAction.NOISE_CONTROL && cyclesSupported) {
                        cycleLeft = left
                        showCyclePage()
                    }
                }
            }
            if (current == SamsungTouchAction.SPOTIFY) {
                addSection(body, "当前：Spotify（外部设置）", secondary)
            }
        }
        displayPage(3, "长按", body)
    }

    private fun showCyclePage() {
        val feature = lastState ?: return
        val body = pageBody()
        val selected = if (cycleLeft) feature.displayedLeftCycle else feature.displayedRightCycle
        addSection(body, if (cycleLeft) "左侧 · 切换噪声控制" else "右侧 · 切换噪声控制",
            nativeColor(245))
        SamsungNoiseCycle.entries.forEach { cycle ->
            addChoice(body, cycleLabel(cycle), "", selected == cycle, controlsAvailable) {
                if (controlsAvailable) sendCycle(cycle)
            }
        }
        displayPage(4, "噪声切换组合", body)
    }

    private fun sendCycle(selected: SamsungNoiseCycle) {
        val current = lastState ?: return
        val previous = if (cycleLeft) current.displayedLeftCycle else current.displayedRightCycle
        if (previous != selected) {
            environment.controlSender(address, SamsungControlRequest.SetTouchHoldNoiseCycle(
                if (cycleLeft) SamsungTouchSide.LEFT else SamsungTouchSide.RIGHT,
                selected,
            ))
        }
        showHoldPage()
    }

    private fun addChoice(
        parent: LinearLayout, title: String, subtitle: String,
        selected: Boolean, enabled: Boolean, onClick: () -> Unit,
    ) {
        val row = cardRow()
        val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(text(title, 18f, nativeColor(255)))
        if (subtitle.isNotEmpty()) labels.addView(text(subtitle, 13f,
            nativeColor(255)))
        row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text(if (selected) "✓" else "", 22f,
            nativeColor(255)),
            LinearLayout.LayoutParams(context.dp(32), context.dp(48)))
        row.isEnabled = enabled
        row.alpha = if (enabled) 1f else 0.45f
        row.contentDescription = title + if (selected) "，已选择" else ""
        row.setOnClickListener { if (row.isEnabled) onClick() }
        parent.addView(row)
    }

    private fun cycleLabel(cycle: SamsungNoiseCycle?): String = when (cycle) {
        SamsungNoiseCycle.ANC_AMBIENT -> "主动式降噪 ↔ 环境音"
        SamsungNoiseCycle.ANC_OFF -> "主动式降噪 ↔ 关闭"
        SamsungNoiseCycle.AMBIENT_OFF -> "环境音 ↔ 关闭"
        null -> "等待耳机上报"
    }

    private fun sendMaster(enabled: Boolean) {
        val feature = lastState ?: return
        if ((!feature.touchpadLocked) == enabled) return
        environment.controlSender(address, SamsungControlRequest.SetTouchpadLock(!enabled))
        render(environment.stateProvider(address))
    }

    private fun sendGesture(gesture: SamsungTouchGesture, enabled: Boolean) {
        val row = gestureRows.firstOrNull { it.gesture == gesture } ?: return
        val feature = lastState ?: return
        if (row.value(feature) == enabled) return
        environment.controlSender(address, SamsungControlRequest.SetTouchGesture(gesture, enabled))
        render(environment.stateProvider(address))
    }

    private fun sendAction(
        left: SamsungTouchAction? = null,
        right: SamsungTouchAction? = null,
    ) {
        val feature = lastState ?: return
        val side = if (left != null) SamsungTouchSide.LEFT else SamsungTouchSide.RIGHT
        val action = left ?: right ?: return
        val previous = if (side == SamsungTouchSide.LEFT) feature.displayedLeftAction else feature.displayedRightAction
        if (previous == action) return
        environment.controlSender(address, SamsungControlRequest.SetTouchHoldAction(side, action))
    }

    private fun sendVolumeTouch(enabled: Boolean) {
        val feature = lastState ?: return
        if (feature.outsideDoubleTapEnabled == enabled) return
        environment.controlSender(address, SamsungControlRequest.SetOutsideDoubleTap(enabled))
        render(environment.stateProvider(address))
    }

    private fun renderHoldFeedback() {
        val feature = lastState ?: return
        leftActionRow.render(feature.displayedLeftAction, controlsAvailable)
        rightActionRow.render(feature.displayedRightAction, controlsAvailable)
    }


    private fun cardRow() = LinearLayout(context).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(6)
        }
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(16), context.dp(9), context.dp(12), context.dp(9))
        background = GradientDrawable().apply {
            setColor(when {
                Color.luminance(nativeColor(255)) <= 0.5f -> 0x70FFFFFF
                else -> 0x33000000
            })
            cornerRadius = context.dp(18).toFloat()
        }
    }

    private fun createToggle(): CompoundButton = runCatching {
        Class.forName("miuix.slidingwidget.widget.SlidingButton", true, environment.hostClassLoader)
            .asSubclass(CompoundButton::class.java)
            .getConstructor(Context::class.java).newInstance(context)
    }.getOrElse {
        @Suppress("DEPRECATION")
        Switch(context)
    }

    private fun text(value: String, sizeSp: Float, color: Int) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun actionLabel(action: SamsungTouchAction): String = when (action) {
        SamsungTouchAction.VOICE_ASSISTANT -> "语音助手"
        SamsungTouchAction.NOISE_CONTROL -> "切换噪声控制"
        SamsungTouchAction.VOLUME -> "音量"
        SamsungTouchAction.SPOTIFY -> "Spotify"
    }

    private inner class ToggleRow(
        val container: WeakReference<View>,
        private val toggle: WeakReference<CompoundButton>,
    ) {
        fun render(value: Boolean, enabled: Boolean) {
            toggle.get()?.apply {
                isChecked = value
                isEnabled = enabled
            }
            container.get()?.alpha = if (enabled) 1f else 0.45f
        }
    }

    private inner class GestureRow(
        val toggle: ToggleRow,
        val gesture: SamsungTouchGesture,
        val value: SamsungBudsSettingsFeatureState.() -> Boolean,
    ) {
        fun render(feature: SamsungBudsSettingsFeatureState, enabled: Boolean) =
            toggle.render(value(feature), enabled)
    }

    private inner class ActionRow(
        private val container: WeakReference<View>,
        private val valueView: WeakReference<TextView>,
        var current: SamsungTouchAction = SamsungTouchAction.NOISE_CONTROL,
    ) {
        fun render(value: SamsungTouchAction, enabled: Boolean) {
            current = value
            // This view belongs to MiLink: module R IDs are not valid in its Resources.
            val caption = actionLabel(current) + "  ›"
            valueView.get()?.text = caption
            container.get()?.apply {
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.45f
            }
        }
    }

    companion object {
        fun open(
            anchor: View,
            card: View,
            address: String,
            environment: MiLinkCardEnvironment,
        ): MiLinkToggleDetails = SamsungTouchControlDetails(anchor, card, address, environment)
    }
}

private fun Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()
