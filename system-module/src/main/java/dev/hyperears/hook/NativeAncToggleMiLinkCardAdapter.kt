package dev.hyperears.hook

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.isVisible
import dev.hyperears.integration.EarbudState
import dev.hyperears.integration.ControlRequest
import dev.hyperears.integration.MiLinkCardPresentationId
import dev.hyperears.integration.NoiseMode
import java.lang.ref.WeakReference

internal data class MiLinkToggleState(
    val checked: Boolean,
    val enabled: Boolean,
    val available: Boolean = true,
)

/** Model policy supplies state and requests; the shared host owns views and their lifecycle. */
internal interface MiLinkToggleSpec {
    val label: String
    fun render(state: EarbudState): MiLinkToggleState
    fun request(state: EarbudState, checked: Boolean): ControlRequest?
}

internal interface MiLinkToggleDetailsSpec : MiLinkToggleSpec {
    fun openDetails(
        anchor: View,
        card: View,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkToggleDetails
}

internal interface MiLinkToggleDetails {
    fun render(state: EarbudState)
    fun dismiss()
}

/** Native ANC layout and restoration shared by model-owned, protocol-confirmed toggle options. */
internal open class NativeAncToggleMiLinkCardAdapter(
    final override val presentationId: MiLinkCardPresentationId,
    private val modelLabel: String,
    private val toggles: List<MiLinkToggleSpec>,
    private val allowSeparateRowFallback: Boolean = false,
) : MiLinkCardAdapter {

    override fun bind(
        root: View,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        resolveTitleAncCard(root)?.let { host ->
            return bindTitleAccessory(root, host, address, environment)
        }
        if (allowSeparateRowFallback) {
            bindSeparateAccessory(root, address, environment)?.let { return it }
        }
        resolveEmbeddedAncCard(root)?.let { host ->
            return bindEmbeddedAccessory(root, host, address, environment)
        }
        return null
    }

    private fun bindSeparateAccessory(
        root: View,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        val row = NativeAncModeRow.resolve(root) ?: return null
        val parent = row.container.parent as? LinearLayout ?: return null
        val parentHeight = parent.layoutParams?.height ?: return null
        if (!canHostSeparateAncRow(parent.orientation, parentHeight)) return null
        val index = parent.indexOfChild(row.container).takeIf { it >= 0 } ?: return null
        val style = root.findMiLinkView(row.layout.titleId) as? TextView
            ?: row.item(NoiseMode.ANC).findMiLinkView(row.layout.itemTextId) as? TextView
            ?: return null

        val accessory = LinearLayout(root.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            val horizontalPadding = context.dp(EMBEDDED_HEADER_HORIZONTAL_PADDING_DP)
            setPaddingRelative(horizontalPadding, 0, horizontalPadding, 0)
            background = GradientDrawable().apply {
                setColor((style.currentTextColor and 0x00FFFFFF) or 0x14000000)
                cornerRadius = context.dp(SEPARATE_ROW_CORNER_DP).toFloat()
            }
            visibility = View.GONE
        }
        val controller = createControls(root, accessory, style, address, environment, fillWidth = true)
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            root.context.dp(EMBEDDED_HEADER_HEIGHT_DP),
        ).apply {
            topMargin = root.context.dp(SEPARATE_ROW_GAP_DP)
        }
        // Keep the native caption, row, IDs, and layout parameters exactly where they are.
        parent.addView(accessory, index + 1, params)
        return SeparateBinding(parent, row.container, accessory, controller).also {
            controller.bind()
            ModuleLog.debug("MiLinkUi", "bound $modelLabel separate row layout=${row.layout.logName}")
        }
    }

    private fun bindTitleAccessory(
        root: View,
        host: TitleAncCard,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        val title = host.title
        val ancCard = host.container
        val parent = title.parent as? ViewGroup ?: return null
        val index = parent.indexOfChild(title).takeIf { it >= 0 } ?: return null
        val originalParams = title.layoutParams
        val originalWidth = originalParams.width
        val replacesTitle = toggles.size > 1

        parent.removeViewAt(index)
        val wrapper = FrameLayout(root.context).apply {
            layoutParams = originalParams.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
        title.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        val captionParent = if (replacesTitle) {
            // Keep the native title discoverable by resource ID. Host rebinds can make the
            // title visible again, so suppress its layer rather than mutating the title.
            FrameLayout(root.context).apply {
                visibility = View.INVISIBLE
                wrapper.addView(this, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ))
            }
        } else {
            wrapper
        }
        val detailsRow = if (toggles.singleOrNull() is MiLinkToggleDetailsSpec) {
            LinearLayout(root.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                wrapper.addView(this, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                ))
                addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        } else {
            captionParent.addView(title)
            null
        }

        val accessory = LinearLayout(root.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val controller = createControls(root, accessory, title, address, environment, fillWidth = replacesTitle)
        if (detailsRow != null) {
            detailsRow.addView(accessory, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ))
        } else wrapper.addView(
            accessory,
            FrameLayout.LayoutParams(
                if (replacesTitle) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL,
            ),
        )
        parent.addView(wrapper, index)

        return TitleBinding(
            parent = parent,
            originalIndex = index,
            originalLayoutParams = originalParams,
            originalWidth = originalWidth,
            replacesTitle = replacesTitle,
            wrapper = wrapper,
            title = title,
            ancCard = ancCard,
            accessory = accessory,
            controller = controller,
        ).also {
            controller.bind()
            ModuleLog.debug(
                "MiLinkUi",
                "bound $modelLabel options=${toggles.map { it.label }} layout=${host.generation.logName}",
            )
        }
    }

    private fun bindEmbeddedAccessory(
        root: View,
        host: EmbeddedAncCard,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        val parent = host.container.parent as? ViewGroup ?: return null
        val originalIndex = parent.indexOfChild(host.container).takeIf { it >= 0 } ?: return null
        val originalLayoutParams = host.container.layoutParams
        val originalBackground = host.container.background

        val accessory = LinearLayout(root.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setPadding(
                root.context.dp(EMBEDDED_HEADER_HORIZONTAL_PADDING_DP),
                0,
                root.context.dp(EMBEDDED_HEADER_HORIZONTAL_PADDING_DP),
                0,
            )
        }
        val controller = createControls(root, accessory, host.styleSource, address, environment, fillWidth = true)

        val wrapper = LinearLayout(root.context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = originalLayoutParams
            background = originalBackground
        }
        parent.removeViewAt(originalIndex)
        host.container.background = null
        host.container.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        wrapper.addView(
            accessory,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                root.context.dp(EMBEDDED_HEADER_HEIGHT_DP),
            ),
        )
        wrapper.addView(host.container)
        parent.addView(wrapper, originalIndex)

        return EmbeddedBinding(
            parent = parent,
            originalIndex = originalIndex,
            originalLayoutParams = originalLayoutParams,
            originalBackground = originalBackground,
            wrapper = wrapper,
            ancCard = host.container,
            accessory = accessory,
            controller = controller,
        ).also {
            controller.bind()
            ModuleLog.debug(
                "MiLinkUi",
                "bound $modelLabel options=${toggles.map { it.label }} layout=embedded-original",
            )
        }
    }

    private class SeparateBinding(
        parent: LinearLayout,
        nativeRow: View,
        accessory: View,
        private val controller: ToggleController,
    ) : MiLinkCardBinding {
        private val parent = WeakReference(parent)
        private val nativeRow = WeakReference(nativeRow)
        private val accessory = WeakReference(accessory)

        override fun render(state: EarbudState) {
            val parent = parent.get() ?: return
            val nativeRow = nativeRow.get() ?: return
            val accessory = accessory.get() ?: return
            if (accessory.parent !== parent) return
            val available = controller.render(state)
            accessory.isVisible = nativeRow.parent === parent && nativeRow.isVisible && available
        }

        override fun unbind() {
            controller.unbind()
            val parent = parent.get() ?: return
            val accessory = accessory.get() ?: return
            if (accessory.parent === parent) parent.removeView(accessory)
        }
    }

    private class TitleBinding(
        parent: ViewGroup,
        private val originalIndex: Int,
        private val originalLayoutParams: ViewGroup.LayoutParams,
        private val originalWidth: Int,
        private val replacesTitle: Boolean,
        wrapper: View,
        title: View,
        ancCard: View,
        accessory: View,
        private val controller: ToggleController,
    ) : MiLinkCardBinding {
        private val parent = WeakReference(parent)
        private val wrapper = WeakReference(wrapper)
        private val title = WeakReference(title)
        private val ancCard = WeakReference(ancCard)
        private val accessory = WeakReference(accessory)

        override fun render(state: EarbudState) {
            val wrapper = wrapper.get() ?: return
            val title = title.get() ?: return
            val ancCard = ancCard.get() ?: return
            val accessory = accessory.get() ?: return

            wrapper.visibility = ancCard.visibility
            accessory.visibility =
                if (ancCard.isVisible && (replacesTitle || title.isVisible)) View.VISIBLE else View.GONE
            controller.render(state)
        }

        override fun unbind() {
            val parent = parent.get() ?: return
            val wrapper = wrapper.get() ?: return
            val title = title.get() ?: return
            controller.unbind()
            if (wrapper.parent !== parent) return

            (title.parent as? ViewGroup)?.removeView(title)
            parent.removeView(wrapper)
            originalLayoutParams.width = originalWidth
            title.layoutParams = originalLayoutParams
            parent.addView(title, originalIndex.coerceAtMost(parent.childCount))
        }
    }

    private class EmbeddedBinding(
        parent: ViewGroup,
        private val originalIndex: Int,
        private val originalLayoutParams: ViewGroup.LayoutParams,
        private val originalBackground: Drawable?,
        wrapper: ViewGroup,
        ancCard: LinearLayout,
        accessory: View,
        private val controller: ToggleController,
    ) : MiLinkCardBinding {
        private val parent = WeakReference(parent)
        private val wrapper = WeakReference(wrapper)
        private val ancCard = WeakReference(ancCard)
        private val accessory = WeakReference(accessory)

        override fun render(state: EarbudState) {
            val wrapper = wrapper.get() ?: return
            val ancCard = ancCard.get() ?: return
            val accessory = accessory.get() ?: return
            wrapper.visibility = ancCard.visibility
            accessory.visibility = if (ancCard.isVisible) View.VISIBLE else View.GONE
            controller.render(state)
        }

        override fun unbind() {
            controller.unbind()
            val parent = parent.get() ?: return
            val wrapper = wrapper.get() ?: return
            val ancCard = ancCard.get() ?: return
            if (wrapper.parent !== parent) return

            (ancCard.parent as? ViewGroup)?.removeView(ancCard)
            parent.removeView(wrapper)
            ancCard.background = originalBackground
            ancCard.layoutParams = originalLayoutParams
            parent.addView(ancCard, originalIndex.coerceAtMost(parent.childCount))
        }
    }

    private fun createControls(
        card: View,
        accessory: LinearLayout,
        style: TextView,
        address: String,
        environment: MiLinkCardEnvironment,
        fillWidth: Boolean,
    ): ToggleController {
        val entries = toggles.mapIndexed { index, spec ->
            val group = LinearLayout(accessory.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                if (index > 0) setPadding(context.dp(LABEL_END_PADDING_DP), 0, 0, 0)
            }
            val label = TextView(accessory.context).apply {
                text = if (spec is MiLinkToggleDetailsSpec) "${spec.label} ›" else spec.label
                setTextColor(style.textColors)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, style.textSize)
                typeface = style.typeface
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = if (spec is MiLinkToggleDetailsSpec) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_YES
                } else {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                setPadding(0, 0, context.dp(LABEL_END_PADDING_DP), 0)
            }
            group.addView(label, LinearLayout.LayoutParams(
                if (fillWidth) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (fillWidth) 1f else 0f,
            ))
            val toggle = if (spec is MiLinkToggleDetailsSpec) null else {
                createHostToggle(accessory.context, environment.hostClassLoader).apply {
                    contentDescription = spec.label
                    isSaveEnabled = false
                    group.addView(this)
                }
            }
            accessory.addView(group, LinearLayout.LayoutParams(
                if (fillWidth) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (fillWidth) 1f else 0f,
            ))
            ToggleEntry(spec, WeakReference(group), WeakReference(label), WeakReference(toggle))
        }
        return ToggleController(entries, WeakReference(card), address, environment)
    }

    private data class ToggleEntry(
        val spec: MiLinkToggleSpec,
        val group: WeakReference<View>,
        val label: WeakReference<View>,
        val toggle: WeakReference<CompoundButton>,
        var details: MiLinkToggleDetails? = null,
    )

    private class ToggleController(
        private val entries: List<ToggleEntry>,
        private val card: WeakReference<View>,
        private val address: String,
        private val environment: MiLinkCardEnvironment,
    ) {
        private var rendering = false

        fun bind() {
            entries.forEach { entry ->
                entry.toggle.get()?.setOnCheckedChangeListener { button, checked ->
                    onToggleChanged(entry.spec, button, checked)
                }
                (entry.spec as? MiLinkToggleDetailsSpec)?.let { detailsSpec ->
                    entry.label.get()?.setOnClickListener { anchor ->
                        val hostCard = card.get() ?: return@setOnClickListener
                        entry.details?.dismiss()
                        entry.details = detailsSpec.openDetails(anchor, hostCard, address, environment).also {
                            it.render(environment.stateProvider(address))
                        }
                    }
                }
            }
        }

        fun render(state: EarbudState): Boolean {
            var available = false
            rendering = true
            try {
                entries.forEach { entry ->
                    entry.details?.render(state)
                    val value = entry.spec.render(state)
                    available = available || value.available
                    entry.group.get()?.visibility = if (value.available) View.VISIBLE else View.GONE
                    entry.group.get()?.alpha = if (value.enabled) ENABLED_ALPHA else DISABLED_ALPHA
                    entry.toggle.get()?.apply {
                        isChecked = value.checked
                        isEnabled = value.available && value.enabled
                    }
                }
            } finally {
                rendering = false
            }
            return available
        }

        fun unbind() {
            entries.forEach { entry ->
                entry.toggle.get()?.setOnCheckedChangeListener(null)
                entry.label.get()?.setOnClickListener(null)
                entry.details?.dismiss()
                entry.details = null
            }
        }

        private fun onToggleChanged(spec: MiLinkToggleSpec, button: CompoundButton, checked: Boolean) {
            if (rendering) return
            val current = environment.stateProvider(address)
            val currentToggleState = spec.render(current)

            // A UI gesture is only a request. Restore the authoritative value until the device
            // reports the new mode through the normal protocol state pipeline.
            rendering = true
            try {
                button.isChecked = currentToggleState.checked
            } finally {
                rendering = false
            }

            if (!currentToggleState.available || !currentToggleState.enabled) return
            val request = spec.request(current, checked) ?: return
            environment.controlSender(
                address,
                request,
            )
        }
    }

    private fun createHostToggle(
        context: Context,
        hostClassLoader: ClassLoader,
    ): CompoundButton = runCatching {
        Class.forName(MIUIX_SLIDING_BUTTON, true, hostClassLoader)
            .asSubclass(CompoundButton::class.java)
            .getConstructor(Context::class.java)
            .newInstance(context)
    }.getOrElse {
        @Suppress("DEPRECATION")
        Switch(context)
    }

    private fun Context.dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun resolveTitleAncCard(root: View): TitleAncCard? =
        resolveSelectAncCard(root) ?: resolveOriginalTitleAncCard(root)

    private fun resolveOriginalTitleAncCard(root: View): TitleAncCard? {
        val originalTitle = root.findMiLinkView(ORIGINAL_ANC_CARD_TITLE_ID) as? TextView
        val originalCard = root.findMiLinkView(ORIGINAL_ANC_CARD_ID)
        if (originalTitle == null || originalCard == null) return null
        return TitleAncCard(
            generation = NativeAncCardGeneration.ORIGINAL,
            title = originalTitle,
            container = originalCard,
        )
    }

    private fun resolveSelectAncCard(root: View): TitleAncCard? {
        val row = NativeAncModeRow.resolve(root, NativeAncModeLayout.SELECT_CARD) ?: return null
        val selectTitle = root.findMiLinkView(row.layout.titleId) as? TextView ?: return null
        return TitleAncCard(
            generation = NativeAncCardGeneration.SELECT_CARD,
            title = selectTitle,
            container = row.container,
        )
    }

    private fun resolveEmbeddedAncCard(root: View): EmbeddedAncCard? {
        val card = root.findMiLinkView(ORIGINAL_ANC_CARD_ID) as? LinearLayout ?: return null
        val transparency = root.findMiLinkView(ORIGINAL_ANC_TRANSPARENCY_ID) ?: return null
        val noiseCancellation =
            root.findMiLinkView(ORIGINAL_ANC_NOISE_CANCELLATION_ID) ?: return null
        val off = root.findMiLinkView(ORIGINAL_ANC_OFF_ID) ?: return null
        val nativeItems = listOf(transparency, noiseCancellation, off)
        if (nativeItems.any { item ->
                item.parent !== card || item.javaClass.name != ORIGINAL_ANC_ITEM_CLASS
            }
        ) {
            return null
        }
        val styleSource = noiseCancellation.findMiLinkView(ORIGINAL_ANC_ITEM_TITLE_ID)
            as? TextView
            ?: return null
        return EmbeddedAncCard(
            container = card,
            styleSource = styleSource,
        )
    }

    private data class TitleAncCard(
        val generation: NativeAncCardGeneration,
        val title: TextView,
        val container: View,
    )

    private data class EmbeddedAncCard(
        val container: LinearLayout,
        val styleSource: TextView,
    )

    private enum class NativeAncCardGeneration(val logName: String) {
        ORIGINAL("original"),
        SELECT_CARD("select-card"),
    }

    private companion object {
        const val ORIGINAL_ANC_CARD_TITLE_ID = "anc_card_title"
        const val ORIGINAL_ANC_CARD_ID = "anc_card"
        const val ORIGINAL_ANC_TRANSPARENCY_ID = "anc_clear"
        const val ORIGINAL_ANC_NOISE_CANCELLATION_ID = "anc_noise_cancel"
        const val ORIGINAL_ANC_OFF_ID = "anc_off"
        const val ORIGINAL_ANC_ITEM_TITLE_ID = "anc_title"
        const val ORIGINAL_ANC_ITEM_CLASS =
            "com.miui.circulate.world.headset.ui.HeadsetControlAncItemView"
        const val MIUIX_SLIDING_BUTTON = "miuix.slidingwidget.widget.SlidingButton"
        const val LABEL_END_PADDING_DP = 8
        const val EMBEDDED_HEADER_HEIGHT_DP = 48
        const val EMBEDDED_HEADER_HORIZONTAL_PADDING_DP = 20
        const val SEPARATE_ROW_GAP_DP = 8
        const val SEPARATE_ROW_CORNER_DP = 16
        const val ENABLED_ALPHA = 1.0f
        const val DISABLED_ALPHA = 0.45f
    }
}

/** A fixed-height or horizontal host does not promise room for an additional sibling. */
internal fun canHostSeparateAncRow(orientation: Int, height: Int): Boolean =
    orientation == LinearLayout.VERTICAL && height == ViewGroup.LayoutParams.WRAP_CONTENT
