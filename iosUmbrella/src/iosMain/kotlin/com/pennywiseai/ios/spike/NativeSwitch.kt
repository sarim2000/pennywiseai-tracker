// S1 spike code: the iOS side of PennyWiseSwitch (a UISwitch through UIKitView).
// The expect/actual PennyWiseSwitch lands in core/designsystem in M6.
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, ExperimentalComposeUiApi::class)

package com.pennywiseai.ios.spike

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIColor
import platform.UIKit.UIControlEventValueChanged
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIGestureRecognizerDelegateProtocol
import platform.UIKit.UIGestureRecognizerStatePossible
import platform.UIKit.UILongPressGestureRecognizer
import platform.UIKit.UIPanGestureRecognizer
import platform.UIKit.UISemanticContentAttributeForceLeftToRight
import platform.UIKit.UISemanticContentAttributeForceRightToLeft
import platform.UIKit.UISwitch
import platform.UIKit.UITouch
import platform.UIKit.UIView
import platform.UIKit.setAccessibilityLabel
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.objc.sel_registerName
import kotlin.math.abs

/**
 * A UISwitch that reports changes to whatever [onToggle] is bound to now. The
 * composable rebinds it on every update, so a view reused for another lazy row
 * never calls the previous row's callback.
 */
internal class SpikeUISwitch : UISwitch(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    var onToggle: ((Boolean) -> Unit)? = null

    init {
        addTarget(this, sel_registerName("valueChanged"), UIControlEventValueChanged)
    }

    @ObjCAction
    fun valueChanged() {
        onToggle?.invoke(isOn())
    }
}

/**
 * Keeps a vertical drag that starts on a switch for the list. The iOS 26
 * UISwitch claims touches almost at once (a 10 ms long press and a pan on its
 * visual element), and a child recognizer that begins makes Compose cancel its
 * scroll. The switch's recognizers wait for [recognizer] to fail. It begins,
 * alongside Compose, on a vertical drag; it fails on a horizontal drag, a lift,
 * or a 150 ms hold (Compose's cooperative delay), and the switch takes over.
 */
internal class VerticalDragGate : NSObject(), UIGestureRecognizerDelegateProtocol {
    val recognizer = UIPanGestureRecognizer()

    init {
        recognizer.delegate = this
        recognizer.cancelsTouchesInView = false
        recognizer.delaysTouchesBegan = false
        recognizer.delaysTouchesEnded = false
    }

    override fun gestureRecognizerShouldBegin(gestureRecognizer: UIGestureRecognizer): Boolean {
        val (vx, vy) = recognizer.velocityInView(recognizer.view).useContents { x to y }
        return abs(vy) > abs(vx)
    }

    override fun gestureRecognizer(gestureRecognizer: UIGestureRecognizer, shouldReceiveTouch: UITouch): Boolean {
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, HOLD_NANOS), dispatch_get_main_queue()) {
            if (recognizer.state == UIGestureRecognizerStatePossible) {
                // Disabling fails a recognizer that hasn't begun.
                recognizer.enabled = false
                recognizer.enabled = true
            }
        }
        return true
    }

    @ObjCSignatureOverride
    override fun gestureRecognizer(
        gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWithGestureRecognizer: UIGestureRecognizer,
    ): Boolean = true
}

private const val HOLD_NANOS = 150_000_000L

/**
 * The UIKitView's view: the switch centred with room around it. A UISwitch
 * draws past its bounds (the iOS 26 knob grows into a lens while dragged), and
 * Compose clips an interop view to its frame. The host is filled with the
 * row's colour, because Compose cuts a transparent hole for an interop view
 * placed under its canvas and the host's background is what shows through.
 */
internal class SwitchHost : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    val switch = SpikeUISwitch()
    private val gate = VerticalDragGate()
    private var gated = false

    init {
        addSubview(switch)
        addGestureRecognizer(gate.recognizer)
        switchHostsCreated++
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        val (width, height) = switch.intrinsicContentSize.useContents { width to height }
        val (x, y) = bounds.useContents { (size.width - width) / 2 to (size.height - height) / 2 }
        switch.setFrame(CGRectMake(x, y, width, height))
        // The switch builds its visual element lazily, so wire the gate on layout.
        if (!gated) gated = gateRecognizers(switch)
    }

    private fun gateRecognizers(view: UIView): Boolean {
        var found = false
        view.gestureRecognizers.orEmpty().forEach { recognizer ->
            if (recognizer is UIPanGestureRecognizer || recognizer is UILongPressGestureRecognizer) {
                recognizer.requireGestureRecognizerToFail(gate.recognizer)
                found = true
            }
        }
        view.subviews.forEach { if (gateRecognizers(it as UIView)) found = true }
        return found
    }
}

/** How many hosts the list has built; far fewer than its rows when lazy items reuse them. */
internal var switchHostsCreated = 0

// Cooperative: a touch that moves within 150 ms scrolls the list instead of
// reaching the switch. One instance, so UIKitView's key(properties) holds.
private val SwitchInteropProperties = UIKitInteropProperties(
    interactionMode = UIKitInteropInteractionMode.Cooperative(),
    isNativeAccessibilityEnabled = true,
)

private val SwitchOverflow = 8.dp

private val switchIntrinsicSize: DpSize by lazy {
    SpikeUISwitch().intrinsicContentSize.useContents { DpSize(width.dp, height.dp) }
}

internal fun Color.toUIColor(): UIColor =
    UIColor.colorWithRed(red.toDouble(), green.toDouble(), blue.toDouble(), alpha.toDouble())

/**
 * A native UISwitch at its intrinsic size inside a 48dp target. The switch
 * carries the row's accessibility: VoiceOver reads [accessibilityLabel], the
 * switch trait and its value, so the row adds no toggle semantics of its own.
 * [containerColor] is the colour of the row behind it.
 */
@Composable
internal fun NativeSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    accessibilityLabel: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
) {
    val tint = MaterialTheme.colorScheme.primary
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val size = remember { switchIntrinsicSize }
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
        UIKitView(
            factory = { SwitchHost() },
            modifier = Modifier.size(size.width + SwitchOverflow * 2, size.height + SwitchOverflow * 2),
            update = { host ->
                val view = host.switch
                host.backgroundColor = containerColor.toUIColor()
                view.onToggle = onCheckedChange
                if (view.isOn() != checked) view.setOn(checked, animated = false)
                view.onTintColor = tint.toUIColor()
                view.setAccessibilityLabel(accessibilityLabel)
                view.semanticContentAttribute =
                    if (rtl) UISemanticContentAttributeForceRightToLeft else UISemanticContentAttributeForceLeftToRight
            },
            onReset = { host -> host.switch.onToggle = null },
            properties = SwitchInteropProperties,
        )
    }
}
