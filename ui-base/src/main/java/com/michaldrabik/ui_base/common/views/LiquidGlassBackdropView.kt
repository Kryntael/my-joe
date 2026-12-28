package com.michaldrabik.ui_base.common.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.michaldrabik.ui_base.R
import java.lang.ref.WeakReference
import kotlin.math.min

/**
 * Hardware-accelerated Liquid Glass backdrop view.
 *
 * On Android 12+ (API 31+), captures a sibling backdrop view into a [RenderNode],
 * applies real-time GPU blur + subtle color saturation boost and optical lens scaling,
 * and layers translucent smoked glass tint, inner gloss sheen, a dynamic caustic highlight,
 * and a diagonal specular rim stroke.
 *
 * On Android 7-11 (API 24-30), gracefully falls back to the layered frosted tint,
 * sheen, caustic highlight, and specular rim without dynamic backdrop blur.
 */
class LiquidGlassBackdropView
  @JvmOverloads
  constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
  ) : View(context, attrs, defStyleAttr) {

    companion object {
      private const val DEFAULT_BLUR_RADIUS_DP = 22F
      private const val DEFAULT_STROKE_WIDTH_DP = 1.25F
      private const val DEFAULT_INNER_STROKE_WIDTH_DP = 0.75F
      private const val LENS_SCALE_FACTOR = 1.045F
      private const val GLASS_SATURATION = 1.38F
      private const val GLASS_BRIGHTNESS_OFFSET = 8F
    }

    private var backdropRef: WeakReference<View>? = null
    private var cornerRadiusPx: Float = -1F
    private var blurRadiusPx: Float = DEFAULT_BLUR_RADIUS_DP * resources.displayMetrics.density
    private var strokeWidthPx: Float = DEFAULT_STROKE_WIDTH_DP * resources.displayMetrics.density
    private var innerStrokeWidthPx: Float = DEFAULT_INNER_STROKE_WIDTH_DP * resources.displayMetrics.density

    private var tintTopColor: Int = ContextCompat.getColor(context, R.color.liquidGlassFillTop)
    private var tintCenterColor: Int = ContextCompat.getColor(context, R.color.liquidGlassFillCenter)
    private var tintBottomColor: Int = ContextCompat.getColor(context, R.color.liquidGlassFillBottom)
    private var borderStartColor: Int = ContextCompat.getColor(context, R.color.liquidGlassBorderStart)
    private var borderMidColor: Int = ContextCompat.getColor(context, R.color.liquidGlassBorderMid)
    private var borderEndColor: Int = ContextCompat.getColor(context, R.color.liquidGlassBorderEnd)
    private var sheenTopColor: Int = ContextCompat.getColor(context, R.color.liquidGlassSheenTop)
    private var causticColor: Int = ContextCompat.getColor(context, R.color.liquidGlassCaustic)

    private var highlightFraction: Float = 0.25F
    private var highlightIntensity: Float = 0.45F
    private var isCapturing: Boolean = false
    private var hasPreDrawListener: Boolean = false

    private val boundsRect = RectF()
    private val strokeRect = RectF()
    private val innerStrokeRect = RectF()
    private val clipPath = Path()
    private val glassLocation = IntArray(2)
    private val targetLocation = IntArray(2)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val causticPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = strokeWidthPx
    }
    private val innerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = innerStrokeWidthPx
      color = 0x1AFFFFFF
    }

    private val backdropNode: RenderNode? =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        RenderNode("LiquidGlassBackdrop").apply {
          setClipToBounds(true)
        }
      } else {
        null
      }

    private val blurEffect: RenderEffect? =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        createLiquidGlassEffect(blurRadiusPx)
      } else {
        null
      }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
      if (isShown && width > 0 && height > 0 && backdropRef?.get() != null) {
        invalidate()
      }
      true
    }

    init {
      setWillNotDraw(false)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurEffect != null) {
        backdropNode?.setRenderEffect(blurEffect)
      }
    }

    /**
     * Binds a sibling view whose live rendered contents will be blurred and refracted
     * behind this glass capsule. Do NOT pass an ancestor view.
     */
    fun bindBackdrop(target: View) {
      if (target === this) return
      backdropRef = WeakReference(target)
      registerPreDrawListenerIfNeeded()
      invalidate()
    }

    /**
     * Moves the subtle caustic specular gleam horizontally across the capsule.
     *
     * @param fraction normalized horizontal position (0f..1f)
     * @param intensity sheen opacity multiplier (0f..1f)
     */
    fun setHighlight(
      fraction: Float,
      intensity: Float = 0.75F,
    ) {
      val clampedFraction = fraction.coerceIn(0F, 1F)
      val clampedIntensity = intensity.coerceIn(0F, 1F)
      if (clampedFraction != highlightFraction || clampedIntensity != highlightIntensity) {
        highlightFraction = clampedFraction
        highlightIntensity = clampedIntensity
        updateCausticShader(width.toFloat(), height.toFloat())
        invalidate()
      }
    }

    fun setCornerRadiusPx(radiusPx: Float) {
      cornerRadiusPx = radiusPx
      updateGeometry(width, height)
      invalidate()
    }

    override fun onAttachedToWindow() {
      super.onAttachedToWindow()
      registerPreDrawListenerIfNeeded()
    }

    override fun onDetachedFromWindow() {
      unregisterPreDrawListener()
      super.onDetachedFromWindow()
    }

    override fun onSizeChanged(
      w: Int,
      h: Int,
      oldw: Int,
      oldh: Int,
    ) {
      super.onSizeChanged(w, h, oldw, oldh)
      updateGeometry(w, h)
      updateShaders(w.toFloat(), h.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
      val w = width.toFloat()
      val h = height.toFloat()
      if (w <= 0F || h <= 0F) return

      val radius = resolvedCornerRadius(w, h)

      canvas.save()
      canvas.clipPath(clipPath)

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated) {
        drawBackdropBlur(canvas, w, h)
      }

      // Smoked translucent liquid glass body tint
      canvas.drawRoundRect(boundsRect, radius, radius, fillPaint)

      // Upper specular gloss sheen
      canvas.drawRoundRect(boundsRect, radius, radius, sheenPaint)

      // Dynamic caustic gleam responding to touch/selection
      if (highlightIntensity > 0.01F) {
        canvas.drawRoundRect(boundsRect, radius, radius, causticPaint)
      }

      canvas.restore()

      // Inner micro-rim highlight for glass depth
      val innerRadius = (radius - innerStrokeWidthPx * 1.5F).coerceAtLeast(0F)
      canvas.drawRoundRect(innerStrokeRect, innerRadius, innerRadius, innerBorderPaint)

      // Crisp diagonal specular outer rim stroke
      val outerRadius = (radius - strokeWidthPx * 0.5F).coerceAtLeast(0F)
      canvas.drawRoundRect(strokeRect, outerRadius, outerRadius, borderPaint)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun drawBackdropBlur(
      canvas: Canvas,
      w: Float,
      h: Float,
    ) {
      val target = backdropRef?.get() ?: return
      val node = backdropNode ?: return
      if (isCapturing || !target.isShown || target.width <= 0 || target.height <= 0) return

      // Guard against accidental ancestor binding
      var ancestor = parent
      while (ancestor != null) {
        if (ancestor === target) return
        ancestor = ancestor.parent
      }

      isCapturing = true
      try {
        getLocationInWindow(glassLocation)
        target.getLocationInWindow(targetLocation)

        val offsetX = (glassLocation[0] - targetLocation[0]).toFloat()
        val offsetY = (glassLocation[1] - targetLocation[1]).toFloat()
        val nodeW = w.toInt()
        val nodeH = h.toInt()

        node.setPosition(0, 0, nodeW, nodeH)
        val recordingCanvas = node.beginRecording(nodeW, nodeH)
        try {
          // Subtle optical lens magnification around the pill center
          recordingCanvas.scale(LENS_SCALE_FACTOR, LENS_SCALE_FACTOR, w / 2F, h / 2F)
          recordingCanvas.translate(-offsetX, -offsetY)
          target.draw(recordingCanvas)
        } finally {
          node.endRecording()
        }

        canvas.drawRenderNode(node)
      } catch (_: Throwable) {
        // Fallback silently to the frosted tint layers on devices that reject RenderNode capture
      } finally {
        isCapturing = false
      }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun createLiquidGlassEffect(radiusPx: Float): RenderEffect {
      val blur = RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
      val matrix = ColorMatrix().apply {
        setSaturation(GLASS_SATURATION)
        val lift = floatArrayOf(
          1F,
          0F,
          0F,
          0F,
          GLASS_BRIGHTNESS_OFFSET,
          0F,
          1F,
          0F,
          0F,
          GLASS_BRIGHTNESS_OFFSET,
          0F,
          0F,
          1F,
          0F,
          GLASS_BRIGHTNESS_OFFSET,
          0F,
          0F,
          0F,
          1F,
          0F,
        )
        postConcat(ColorMatrix(lift))
      }
      val vibrancy = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix))
      return RenderEffect.createChainEffect(vibrancy, blur)
    }

    private fun updateGeometry(
      w: Int,
      h: Int,
    ) {
      val wf = w.toFloat()
      val hf = h.toFloat()
      val radius = resolvedCornerRadius(wf, hf)

      boundsRect.set(0F, 0F, wf, hf)
      val halfStroke = strokeWidthPx / 2F
      strokeRect.set(halfStroke, halfStroke, wf - halfStroke, hf - halfStroke)

      val innerInset = strokeWidthPx + innerStrokeWidthPx * 0.5F
      innerStrokeRect.set(innerInset, innerInset, wf - innerInset, hf - innerInset)

      clipPath.reset()
      clipPath.addRoundRect(boundsRect, radius, radius, Path.Direction.CW)
    }

    private fun updateShaders(
      w: Float,
      h: Float,
    ) {
      if (w <= 0F || h <= 0F) return

      fillPaint.shader = LinearGradient(
        0F,
        0F,
        0F,
        h,
        intArrayOf(tintTopColor, tintCenterColor, tintBottomColor),
        floatArrayOf(0F, 0.48F, 1F),
        Shader.TileMode.CLAMP,
      )

      sheenPaint.shader = LinearGradient(
        0F,
        0F,
        0F,
        h * 0.52F,
        intArrayOf(sheenTopColor, Color.TRANSPARENT),
        floatArrayOf(0F, 1F),
        Shader.TileMode.CLAMP,
      )

      borderPaint.shader = LinearGradient(
        0F,
        0F,
        w,
        h,
        intArrayOf(borderStartColor, borderMidColor, borderEndColor),
        floatArrayOf(0F, 0.5F, 1F),
        Shader.TileMode.CLAMP,
      )

      updateCausticShader(w, h)
    }

    private fun updateCausticShader(
      w: Float,
      h: Float,
    ) {
      if (w <= 0F || h <= 0F) return
      val centerX = w * highlightFraction
      val bandWidth = w * 0.38F
      val alpha = ((Color.alpha(causticColor) * highlightIntensity).toInt()).coerceIn(0, 255)
      val centerColor = Color.argb(
        alpha,
        Color.red(causticColor),
        Color.green(causticColor),
        Color.blue(causticColor),
      )
      causticPaint.shader = LinearGradient(
        centerX - bandWidth,
        0F,
        centerX + bandWidth,
        h,
        intArrayOf(Color.TRANSPARENT, centerColor, Color.TRANSPARENT),
        floatArrayOf(0F, 0.5F, 1F),
        Shader.TileMode.CLAMP,
      )
    }

    private fun resolvedCornerRadius(
      w: Float,
      h: Float,
    ): Float = if (cornerRadiusPx >= 0F) cornerRadiusPx else min(w, h) / 2F

    private fun registerPreDrawListenerIfNeeded() {
      if (!hasPreDrawListener && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && backdropRef?.get() != null) {
        viewTreeObserver.addOnPreDrawListener(preDrawListener)
        hasPreDrawListener = true
      }
    }

    private fun unregisterPreDrawListener() {
      if (hasPreDrawListener) {
        viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(preDrawListener)
        hasPreDrawListener = false
      }
    }
  }
