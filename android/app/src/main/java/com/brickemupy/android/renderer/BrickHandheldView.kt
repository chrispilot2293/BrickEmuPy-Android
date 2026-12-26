package com.brickemupy.android.renderer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.brickemupy.android.model.GlobalControlSettings
import com.brickemupy.android.model.LcdStyleConfig
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-performance hardware-accelerated View that renders the BrickEmuPy SVG faceplate,
 * 60 FPS animated LCD segments with selectable pixel/backlight/shadow colors,
 * multi-touch direct faceplate buttons, and two-finger pinch-to-zoom/pan.
 */
class BrickHandheldView(context: Context) : View(context) {

    var scene: BrickSvgScene? = null
        set(value) {
            if (field !== value) {
                field = value
                svgOutputVisibility.clear()
                activePointers.clear()
                pressedButtons.clear()
                resetViewport()
                invalidate()
            }
        }

    var lcdStyle: LcdStyleConfig = LcdStyleConfig()
        set(value) {
            field = value
            invalidate()
        }

    var resolvedDynamicPixelColor: Int? = null
    var resolvedDynamicReflectorColor: Int? = null

    var controlSettings: GlobalControlSettings = GlobalControlSettings()
        set(value) {
            field = value
            invalidate()
        }

    var fullScreenLcdMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                resetViewport()
                invalidate()
            }
        }

    /**
     * Enables ultra-fast Wear OS rendering: skips redundant drop-shadow double-pass, caps bitmap
     * size to the watch screen width, and uses crisp low-blur segment transitions.
     */
    var lowPowerWatchMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /**
     * When true (with fullScreenLcdMode on round Wear OS displays), curves top & bottom virtual-pet
     * status icons around the circular display bezel so icons are never clipped while maximizing the
     * central dot-matrix screen.
     */
    var circularArcIconsMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isTouchScreenMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (!value && activeLcdTouchPointers.isNotEmpty()) {
                    activeLcdTouchPointers.clear()
                    lastEmittedTouchMask = 0
                    onTouchMaskChanged?.invoke(0)
                }
            }
        }

    var onButtonPressed: ((String) -> Unit)? = null
    var onButtonReleased: ((String) -> Unit)? = null
    var onTouchMaskChanged: ((Int) -> Unit)? = null
    /** Paradise SVG zoom dial swipe callback: +1 = swipe up (Zoom In), -1 = swipe down (Zoom Out). */
    var onDialSwipe: ((Int) -> Unit)? = null

    // Multi-touch pointer -> buttonId mapping
    private val activePointers = mutableMapOf<Int, String>()
    private val pressedButtons = mutableSetOf<String>()
    private val svgOutputVisibility = mutableMapOf<String, Boolean>()

    // Tamagotchi Smart 4-corner capacitive LCD touch tracking (pointerId -> pad bitmask)
    private val activeLcdTouchPointers = mutableMapOf<Int, Int>()
    private var lastEmittedTouchMask: Int = 0

    // Tamagotchi Paradise SVG zoomDial swipe/tap gesture tracking
    private var dialPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var dialLastTriggerY: Float = 0f
    private var dialDidSwipe: Boolean = false
    private var dialActive: Boolean = false

    // Viewport zoom & pan state (normalized around fit-center)
    private var userScale = 1f
    private var userPanX = 0f
    private var userPanY = 0f
    private var isPanning = false
    private var lastPanFocusX = 0f
    private var lastPanFocusY = 0f

    // Reusable drawing objects (zero allocation in onDraw)
    private val sceneMatrix = Matrix()
    private val inverseMatrix = Matrix()
    private val dstRect = RectF()
    private val lcdBgRect = RectF()
    private val tempPoint = FloatArray(2)
    private val expandedHitRect = RectF()

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val colorPixelPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
    }
    private val colorBitmapLock = Any()
    private var colorFrameBitmap: android.graphics.Bitmap? = null
    private val lcdBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val lcdBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val segFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val segStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val hitboxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val hitboxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val nextScale = (userScale * detector.scaleFactor).coerceIn(0.85f, 4.5f)
                val factor = nextScale / userScale
                userScale = nextScale
                val cx = width * 0.5f
                val cy = height * 0.5f
                userPanX = (userPanX - (detector.focusX - cx)) * factor + (detector.focusX - cx)
                userPanY = (userPanY - (detector.focusY - cy)) * factor + (detector.focusY - cy)
                clampPan()
                invalidate()
                return true
            }
        }
    )

    fun resetViewport() {
        userScale = 1f
        userPanX = 0f
        userPanY = 0f
        invalidate()
    }

    fun updateVram(vram: ByteArray, instant: Boolean = false) {
        val currentScene = scene ?: return
        val blur = when {
            instant || lowPowerWatchMode -> 0f
            else -> lcdStyle.motionBlur
        }
        val changed = currentScene.updateVramOpacities(vram, blur)
        if (changed || instant) {
            postInvalidateOnAnimation()
        }
    }

    fun updateColorFrame(pixelsArgb: IntArray, frameWidth: Int, frameHeight: Int) {
        if (frameWidth <= 0 || frameHeight <= 0 || pixelsArgb.size < frameWidth * frameHeight) return
        synchronized(colorBitmapLock) {
            var bmp = colorFrameBitmap
            if (bmp == null || bmp.isRecycled || bmp.width != frameWidth || bmp.height != frameHeight) {
                bmp?.recycle()
                bmp = android.graphics.Bitmap.createBitmap(frameWidth, frameHeight, android.graphics.Bitmap.Config.ARGB_8888)
                colorFrameBitmap = bmp
            }
            bmp.setPixels(pixelsArgb, 0, frameWidth, 0, 0, frameWidth, frameHeight)
        }
        postInvalidateOnAnimation()
    }

    fun clearColorFrame() {
        synchronized(colorBitmapLock) {
            colorFrameBitmap?.recycle()
            colorFrameBitmap = null
        }
        postInvalidateOnAnimation()
    }

    fun updateSvgOutput(elementId: String, visible: Boolean) {
        svgOutputVisibility[elementId] = visible
        postInvalidateOnAnimation()
    }

    fun setExternalButtonHighlight(buttonId: String, pressed: Boolean) {
        val changed = if (pressed) pressedButtons.add(buttonId) else pressedButtons.remove(buttonId)
        if (changed) postInvalidateOnAnimation()
    }

    private fun clampPan() {
        val maxPanX = width * (userScale - 0.5f).coerceAtLeast(0.4f)
        val maxPanY = height * (userScale - 0.5f).coerceAtLeast(0.4f)
        userPanX = userPanX.coerceIn(-maxPanX, maxPanX)
        userPanY = userPanY.coerceIn(-maxPanY, maxPanY)
    }

    private fun computeSceneMatrix(s: BrickSvgScene) {
        val vw = width.toFloat().coerceAtLeast(1f)
        val vh = height.toFloat().coerceAtLeast(1f)

        sceneMatrix.reset()
        if (fullScreenLcdMode) {
            val lcd = s.lcdDisplayBounds
            val srcW = lcd.width().coerceAtLeast(1f)
            val srcH = lcd.height().coerceAtLeast(1f)
            val padX = vw * 0.015f
            val padY = vh * 0.015f
            val availW = (vw - padX * 2f).coerceAtLeast(1f)
            val availH = (vh - padY * 2f).coerceAtLeast(1f)

            // Expand LCD display to fill the full screen width (bounded safely by height)
            val fitScale = min(availW / srcW, availH / srcH)
            val totalScale = fitScale * userScale
            val drawW = srcW * totalScale
            val drawH = srcH * totalScale

            val left = (vw - drawW) * 0.5f + userPanX
            val top = (vh - drawH) * 0.5f + userPanY

            lcdBgRect.set(left, top, left + drawW, top + drawH)
            sceneMatrix.postTranslate(-lcd.left, -lcd.top)
            sceneMatrix.postScale(totalScale, totalScale)
            sceneMatrix.postTranslate(left, top)
        } else {
            val pad = min(vw, vh) * 0.025f
            val availW = (vw - pad * 2f).coerceAtLeast(1f)
            val availH = (vh - pad * 2f).coerceAtLeast(1f)

            val fitScale = min(availW / s.viewBoxWidth, availH / s.viewBoxHeight)
            val totalScale = fitScale * userScale
            val drawW = s.viewBoxWidth * totalScale
            val drawH = s.viewBoxHeight * totalScale

            val left = (vw - drawW) * 0.5f + userPanX
            val top = (vh - drawH) * 0.5f + userPanY

            sceneMatrix.postScale(totalScale, totalScale)
            sceneMatrix.postTranslate(left, top)
        }
        sceneMatrix.invert(inverseMatrix)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = scene ?: return
        if (width <= 0 || height <= 0) return

        // Round Wear OS Full-Screen Circular Arc Icon mode (true-edge icons + corner-to-edge LCD!)
        if (fullScreenLcdMode && circularArcIconsMode && s.circularLayout != null) {
            dstRect.set(0f, 0f, width.toFloat(), height.toFloat())
            s.drawWatchFaceScene(
                canvas = canvas,
                drawBounds = dstRect,
                vram = null,
                style = lcdStyle,
                fullScreenLcd = true,
                isAmbient = false,
                ambientPixelColor = Color.WHITE,
                wrapIconsInArc = true,
                fillCircularBackground = true,
                topInsetFrac = 0f,
                bottomInsetFrac = 0f,
                useSegmentOpacities = true
            )
            return
        }

        computeSceneMatrix(s)

        val style = lcdStyle
        val activeColor = if (style.useDynamicMaterialColor && resolvedDynamicPixelColor != null) {
            resolvedDynamicPixelColor!!
        } else {
            style.activePixelColor.toInt()
        }
        val reflectorColor = if (style.useDynamicMaterialColor && resolvedDynamicReflectorColor != null) {
            resolvedDynamicReflectorColor!!
        } else if (style.useCustomReflector) {
            style.reflectorColor.toInt()
        } else {
            s.authenticReflectorColor
        }
        val ghostColor = if (style.useCustomGhostColor) style.ghostPixelColor.toInt() else activeColor
        val shadowColor = style.shadowColor.toInt()

        // High-res target width for cached body/overlay/ghost bitmaps (compact on Wear OS)
        val bmpTargetWidth = if (lowPowerWatchMode) {
            width.coerceIn(280, 560)
        } else {
            (width * 1.4f).roundToInt().coerceIn(720, 1400)
        }

        if (fullScreenLcdMode) {
            // Draw crisp edge-to-edge LCD reflector panel filling screen width
            val corner = min(lcdBgRect.width(), lcdBgRect.height()) * 0.04f
            lcdBgPaint.color = reflectorColor
            canvas.drawRoundRect(lcdBgRect, corner, corner, lcdBgPaint)
            lcdBorderPaint.color = Color.argb(60, 0, 0, 0)
            canvas.drawRoundRect(lcdBgRect, corner, corner, lcdBorderPaint)
        }

        canvas.save()
        if (fullScreenLcdMode) {
            canvas.clipRect(lcdBgRect)
        }
        canvas.concat(sceneMatrix)

        dstRect.set(0f, 0f, s.viewBoxWidth, s.viewBoxHeight)

        // 1. Handheld Body & Reflector layer (only in full handheld shell mode)
        if (!fullScreenLcdMode) {
            val bodyBmp = s.getBodyBitmap(bmpTargetWidth, style.useCustomReflector, reflectorColor)
            if (bodyBmp != null && !bodyBmp.isRecycled) {
                canvas.drawBitmap(bodyBmp, null, dstRect, bitmapPaint)
            }
        }

        // 1b. Native 128x128 RGB Color Tamagotchi framebuffer (S1C33 tamaemu)
        val drawnColorFrame = synchronized(colorBitmapLock) {
            val cbmp = colorFrameBitmap
            if (cbmp != null && !cbmp.isRecycled) {
                canvas.drawBitmap(cbmp, null, s.lcdDisplayBounds, colorPixelPaint)
                true
            } else {
                false
            }
        }

        if (!drawnColorFrame) {
            // 2. Cached static Ghost Segments layer cropped to lcdDisplayBounds (crisp on both Phone & Wear OS!)
            val ghostAlpha = (style.ghostOpacity * 255f).roundToInt().coerceIn(0, 120)
            if (ghostAlpha > 0) {
                val ghostTargetW = if (fullScreenLcdMode) {
                    width.coerceIn(360, 1024)
                } else {
                    bmpTargetWidth.coerceIn(360, 1024)
                }
                val ghostBmp = s.getGhostBitmap(ghostTargetW, ghostColor, ghostAlpha)
                if (ghostBmp != null && !ghostBmp.isRecycled) {
                    canvas.drawBitmap(ghostBmp, null, s.lcdDisplayBounds, bitmapPaint)
                }
            }

            // 3. LCD Drop Shadow pass (behind active segments; skipped in low-power watch mode for max FPS)
            val shadowOffset = if (!lowPowerWatchMode && style.shadowEnabled) style.shadowOffset else 0f
            if (shadowOffset > 0.05f && style.shadowOpacity > 0.005f) {
                canvas.save()
                canvas.translate(shadowOffset, shadowOffset)
                for (seg in s.segments) {
                    val o = seg.currentOpacity
                    if (o <= 0.01f) continue
                    val smooth = o * o * (3f - 2f * o)
                    val alpha = (smooth * style.shadowOpacity * 255f).roundToInt().coerceIn(0, 255)
                    if (alpha <= 0) continue
                    drawSegmentPrimitives(canvas, seg, shadowColor, alpha)
                }
                canvas.restore()
            }

            // 4. Active LCD Segments only (skipping all inactive segments!)
            val contrast = style.pixelContrast.coerceIn(0.4f, 1.0f)
            for (seg in s.segments) {
                val o = seg.currentOpacity
                if (o <= 0.004f) continue
                val smooth = o * o * (3f - 2f * o)
                if (smooth > 0.004f) {
                    val aAlpha = (smooth * contrast * 255f).roundToInt().coerceIn(0, 255)
                    if (aAlpha > 0) {
                        drawSegmentPrimitives(canvas, seg, activeColor, aAlpha)
                    }
                }
            }
        }

        // 4. Optional peripheral svg_output elements (LEDs / indicators)
        for ((elId, visible) in svgOutputVisibility) {
            if (!visible) continue
            val outBmp = s.getOutputBitmap(elId, bmpTargetWidth)
            if (outBmp != null && !outBmp.isRecycled) {
                canvas.drawBitmap(outBmp, null, dstRect, bitmapPaint)
            }
        }

        // 5. Optional glossy glass overlay on top of LCD (handheld shell mode)
        if (!fullScreenLcdMode) {
            val overlayBmp = s.getOverlayBitmap(bmpTargetWidth)
            if (overlayBmp != null && !overlayBmp.isRecycled) {
                canvas.drawBitmap(overlayBmp, null, dstRect, bitmapPaint)
            }
        }

        // 6. Optional Faceplate Hitbox outlines + live press ripple (handheld shell mode)
        val showHitboxes = !fullScreenLcdMode && controlSettings.showFaceplateHitboxes
        if (!fullScreenLcdMode && (showHitboxes || pressedButtons.isNotEmpty())) {
            val padFrac = controlSettings.faceplateHitboxPadding
            for (btn in s.buttonBounds) {
                val isPressed = btn.buttonId in pressedButtons
                if (!showHitboxes && !isPressed) continue

                val padX = btn.bounds.width() * padFrac
                val padY = btn.bounds.height() * padFrac
                expandedHitRect.set(
                    btn.bounds.left - padX,
                    btn.bounds.top - padY,
                    btn.bounds.right + padX,
                    btn.bounds.bottom + padY
                )
                val corner = min(expandedHitRect.width(), expandedHitRect.height()) * 0.35f
                if (isPressed) {
                    hitboxFillPaint.color = Color.argb(72, 255, 255, 255)
                    canvas.drawRoundRect(expandedHitRect, corner, corner, hitboxFillPaint)
                }
                if (showHitboxes) {
                    hitboxStrokePaint.color = if (isPressed) {
                        Color.argb(220, 124, 255, 178)
                    } else {
                        Color.argb(145, 255, 255, 255)
                    }
                    canvas.drawRoundRect(expandedHitRect, corner, corner, hitboxStrokePaint)
                }
            }
            // Draw subtle highlight around Paradise SVG zoomDial when active or hitboxes visible
            val dialRect = s.zoomDialBounds
            if (dialRect != null && !dialRect.isEmpty && (showHitboxes || dialActive)) {
                val padX = dialRect.width() * 0.12f
                val padY = dialRect.height() * 0.12f
                expandedHitRect.set(
                    dialRect.left - padX,
                    dialRect.top - padY,
                    dialRect.right + padX,
                    dialRect.bottom + padY
                )
                val corner = min(expandedHitRect.width(), expandedHitRect.height()) * 0.48f
                if (dialActive) {
                    hitboxFillPaint.color = Color.argb(80, 124, 255, 178)
                    canvas.drawRoundRect(expandedHitRect, corner, corner, hitboxFillPaint)
                }
                if (showHitboxes || dialActive) {
                    hitboxStrokePaint.color = if (dialActive) {
                        Color.argb(230, 124, 255, 178)
                    } else {
                        Color.argb(150, 255, 255, 255)
                    }
                    canvas.drawRoundRect(expandedHitRect, corner, corner, hitboxStrokePaint)
                }
            }
        }

        canvas.restore()
    }

    private fun drawSegmentPrimitives(canvas: Canvas, seg: LcdSegment, rgbColor: Int, alpha: Int) {
        val colorWithAlpha = (rgbColor and 0x00FFFFFF) or (alpha shl 24)
        if (seg.isFilledRectOnly) {
            segFillPaint.color = colorWithAlpha
            canvas.drawRect(seg.bounds, segFillPaint)
            return
        }
        for (prim in seg.primitives) {
            if (prim.hasFill) {
                segFillPaint.color = colorWithAlpha
                canvas.drawPath(prim.path, segFillPaint)
            }
            if (prim.hasStroke) {
                segStrokePaint.color = colorWithAlpha
                segStrokePaint.strokeWidth = prim.strokeWidth
                segStrokePaint.strokeCap = prim.strokeCap
                segStrokePaint.strokeJoin = prim.strokeJoin
                canvas.drawPath(prim.path, segStrokePaint)
            }
        }
    }

    private fun hitTestFaceplateButton(viewX: Float, viewY: Float): String? {
        val s = scene ?: return null
        if (fullScreenLcdMode || !controlSettings.directFaceplateTouch) return null

        tempPoint[0] = viewX
        tempPoint[1] = viewY
        inverseMatrix.mapPoints(tempPoint)
        val sx = tempPoint[0]
        val sy = tempPoint[1]

        val padFrac = controlSettings.faceplateHitboxPadding
        var bestId: String? = null
        var bestDistSq = Float.MAX_VALUE

        for (btn in s.buttonBounds) {
            val padX = btn.bounds.width() * padFrac
            val padY = btn.bounds.height() * padFrac
            if (sx >= btn.bounds.left - padX &&
                sx <= btn.bounds.right + padX &&
                sy >= btn.bounds.top - padY &&
                sy <= btn.bounds.bottom + padY
            ) {
                val dx = sx - btn.bounds.centerX()
                val dy = sy - btn.bounds.centerY()
                val distSq = dx * dx + dy * dy
                if (distSq < bestDistSq) {
                    bestDistSq = distSq
                    bestId = btn.buttonId
                }
            }
        }
        return bestId
    }

    private fun hitTestZoomDial(viewX: Float, viewY: Float): Boolean {
        val s = scene ?: return false
        if (fullScreenLcdMode || onDialSwipe == null) return false
        val dial = s.zoomDialBounds ?: return false
        if (dial.isEmpty) return false
        tempPoint[0] = viewX
        tempPoint[1] = viewY
        inverseMatrix.mapPoints(tempPoint)
        val sx = tempPoint[0]
        val sy = tempPoint[1]
        val padX = dial.width() * 0.25f
        val padY = dial.height() * 0.25f
        return sx >= dial.left - padX &&
            sx <= dial.right + padX &&
            sy >= dial.top - padY &&
            sy <= dial.bottom + padY
    }

    /**
     * Maps a touch coordinate onto the Tamagotchi Smart 4-quadrant capacitive LCD:
     * bit0 = UL, bit1 = UR, bit2 = LL, bit3 = LR, or 0 if outside LCD.
     */
    private fun hitTestSmartLcdQuadrant(viewX: Float, viewY: Float): Int {
        val s = scene ?: return 0
        if (!isTouchScreenMode) return 0
        val lcd = s.lcdDisplayBounds
        if (lcd.isEmpty) return 0
        tempPoint[0] = viewX
        tempPoint[1] = viewY
        inverseMatrix.mapPoints(tempPoint)
        val sx = tempPoint[0]
        val sy = tempPoint[1]
        val padX = lcd.width() * 0.04f
        val padY = lcd.height() * 0.04f
        if (sx < lcd.left - padX || sx > lcd.right + padX || sy < lcd.top - padY || sy > lcd.bottom + padY) {
            return 0
        }
        val right = sx >= lcd.centerX()
        val bottom = sy >= lcd.centerY()
        return when {
            !bottom && !right -> 1 // UL
            !bottom && right -> 2  // UR
            bottom && !right -> 4  // LL
            else -> 8              // LR
        }
    }

    private fun dispatchSmartTouchMask() {
        var mask = 0
        for (bit in activeLcdTouchPointers.values) {
            mask = mask or bit
        }
        if (mask != lastEmittedTouchMask) {
            lastEmittedTouchMask = mask
            onTouchMaskChanged?.invoke(mask)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val s = scene ?: return false
        computeSceneMatrix(s)

        val dialStepPx = (34f * resources.displayMetrics.density).coerceAtLeast(36f)

        // Two-finger pinch zoom & pan (only when 2+ pointers are down without hitting faceplate buttons or Smart touch)
        if (event.pointerCount >= 2 && activeLcdTouchPointers.isEmpty() && dialPointerId == MotionEvent.INVALID_POINTER_ID) {
            scaleDetector.onTouchEvent(event)
            val fx = (0 until event.pointerCount).map { event.getX(it) }.average().toFloat()
            val fy = (0 until event.pointerCount).map { event.getY(it) }.average().toFloat()
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (activePointers.isEmpty()) {
                        isPanning = true
                        lastPanFocusX = fx
                        lastPanFocusY = fy
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isPanning && !scaleDetector.isInProgress) {
                        val dx = fx - lastPanFocusX
                        val dy = fy - lastPanFocusY
                        if (abs(dx) < 200f && abs(dy) < 200f) {
                            userPanX += dx
                            userPanY += dy
                            clampPan()
                            invalidate()
                        }
                        lastPanFocusX = fx
                        lastPanFocusY = fy
                    }
                }
            }
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val px = event.getX(idx)
                val py = event.getY(idx)

                // 1. Tamagotchi Smart direct capacitive touchscreen on LCD
                val smartQuad = hitTestSmartLcdQuadrant(px, py)
                if (smartQuad != 0) {
                    isPanning = false
                    activeLcdTouchPointers[pid] = smartQuad
                    dispatchSmartTouchMask()
                    return true
                }

                // 2. Tamagotchi Paradise SVG zoomDial swipe up (zoom in) / swipe down (zoom out) / tap (press)
                if (dialPointerId == MotionEvent.INVALID_POINTER_ID && hitTestZoomDial(px, py)) {
                    isPanning = false
                    dialPointerId = pid
                    dialLastTriggerY = py
                    dialDidSwipe = false
                    dialActive = true
                    invalidate()
                    return true
                }

                // 3. Direct faceplate SVG buttons
                val hit = hitTestFaceplateButton(px, py)
                if (hit != null) {
                    isPanning = false
                    activePointers[pid] = hit
                    if (pressedButtons.add(hit)) {
                        onButtonPressed?.invoke(hit)
                        invalidate()
                    }
                } else if (event.pointerCount == 1 && userScale > 1.03f) {
                    isPanning = true
                    lastPanFocusX = px
                    lastPanFocusY = py
                }
            }

            MotionEvent.ACTION_MOVE -> {
                // Update Tamagotchi Smart swipe/drag across LCD quadrants
                if (activeLcdTouchPointers.isNotEmpty()) {
                    for (i in 0 until event.pointerCount) {
                        val pid = event.getPointerId(i)
                        if (pid in activeLcdTouchPointers) {
                            val quad = hitTestSmartLcdQuadrant(event.getX(i), event.getY(i))
                            if (quad != 0) {
                                activeLcdTouchPointers[pid] = quad
                            } else {
                                activeLcdTouchPointers.remove(pid)
                            }
                        }
                    }
                    dispatchSmartTouchMask()
                }

                // Update Paradise SVG zoomDial swipe up (Zoom In) / swipe down (Zoom Out)
                if (dialPointerId != MotionEvent.INVALID_POINTER_ID) {
                    val dialIdx = event.findPointerIndex(dialPointerId)
                    if (dialIdx >= 0) {
                        val curY = event.getY(dialIdx)
                        val dy = curY - dialLastTriggerY
                        if (dy <= -dialStepPx) {
                            // Swipe UP -> Zoom In (+1 -> 5 rapid zoom-in dial steps)
                            dialDidSwipe = true
                            dialLastTriggerY = curY
                            onDialSwipe?.invoke(+1)
                        } else if (dy >= dialStepPx) {
                            // Swipe DOWN -> Zoom Out (-1 -> 5 rapid zoom-out dial steps)
                            dialDidSwipe = true
                            dialLastTriggerY = curY
                            onDialSwipe?.invoke(-1)
                        }
                    }
                }

                if (isPanning && event.pointerCount == 1 && activePointers.isEmpty() &&
                    activeLcdTouchPointers.isEmpty() && dialPointerId == MotionEvent.INVALID_POINTER_ID
                ) {
                    val x = event.getX(0)
                    val y = event.getY(0)
                    userPanX += (x - lastPanFocusX)
                    userPanY += (y - lastPanFocusY)
                    lastPanFocusX = x
                    lastPanFocusY = y
                    clampPan()
                    invalidate()
                } else if (controlSettings.slideAcrossButtons && activePointers.isNotEmpty()) {
                    for (i in 0 until event.pointerCount) {
                        val pid = event.getPointerId(i)
                        val oldBtn = activePointers[pid] ?: continue
                        val newBtn = hitTestFaceplateButton(event.getX(i), event.getY(i))
                        if (newBtn != oldBtn) {
                            if (newBtn != null) {
                                activePointers[pid] = newBtn
                                releaseIfUnused(oldBtn)
                                if (pressedButtons.add(newBtn)) {
                                    onButtonPressed?.invoke(newBtn)
                                }
                            } else {
                                activePointers.remove(pid)
                                releaseIfUnused(oldBtn)
                            }
                            invalidate()
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)

                if (activeLcdTouchPointers.remove(pid) != null) {
                    dispatchSmartTouchMask()
                }

                if (pid == dialPointerId) {
                    val wasSwipe = dialDidSwipe
                    dialPointerId = MotionEvent.INVALID_POINTER_ID
                    dialDidSwipe = false
                    dialActive = false
                    invalidate()
                    if (!wasSwipe) {
                        // Tap on zoom dial -> brief dial button click
                        onButtonPressed?.invoke("btnDialPress")
                        postDelayed({ onButtonReleased?.invoke("btnDialPress") }, 90L)
                    }
                }

                val oldBtn = activePointers.remove(pid)
                if (oldBtn != null) {
                    releaseIfUnused(oldBtn)
                    invalidate()
                }
                if (event.pointerCount <= 1) {
                    isPanning = false
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                val toRelease = pressedButtons.toList()
                activePointers.clear()
                pressedButtons.clear()
                if (activeLcdTouchPointers.isNotEmpty()) {
                    activeLcdTouchPointers.clear()
                    dispatchSmartTouchMask()
                }
                dialPointerId = MotionEvent.INVALID_POINTER_ID
                dialDidSwipe = false
                dialActive = false
                isPanning = false
                for (btn in toRelease) {
                    onButtonReleased?.invoke(btn)
                }
                invalidate()
            }
        }
        return true
    }

    private fun releaseIfUnused(buttonId: String) {
        if (buttonId !in activePointers.values) {
            if (pressedButtons.remove(buttonId)) {
                onButtonReleased?.invoke(buttonId)
            }
        }
    }
}
