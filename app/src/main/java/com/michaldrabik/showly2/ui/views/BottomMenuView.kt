package com.michaldrabik.showly2.ui.views

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.graphics.Outline
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_UP
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewPropertyAnimator
import android.widget.FrameLayout
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.forEach
import androidx.core.view.updateLayoutParams
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.bottomnavigation.BottomNavigationItemView
import com.michaldrabik.common.Mode
import com.michaldrabik.showly2.R
import com.michaldrabik.showly2.databinding.ViewBottomMenuBinding
import com.michaldrabik.ui_base.utilities.extensions.add
import com.michaldrabik.ui_base.utilities.extensions.colorFromAttr
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.fadeIn
import com.michaldrabik.ui_base.utilities.extensions.fadeOut
import com.michaldrabik.ui_base.utilities.extensions.screenWidth
import com.michaldrabik.ui_base.utilities.extensions.visible
import kotlin.math.abs
import kotlin.math.min

class BottomMenuView : FrameLayout {

  companion object {
    private const val SWIPE_MIN_THRESHOLD = 150F
    private const val FADE_DELAY = 150L
    private const val PRESS_SCALE = 0.975F
    private const val REST_SCALE = 1F
    private const val HIGHLIGHT_REST_INTENSITY = 0.48F
    private const val HIGHLIGHT_ACTIVE_INTENSITY = 0.92F
  }

  constructor(context: Context) : super(context)
  constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
  constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

  val binding = ViewBottomMenuBinding.inflate(LayoutInflater.from(context), this)

  var isModeMenuEnabled = true
  var onModeSelected: ((Mode) -> Unit)? = null

  private val screenWidth by lazy { screenWidth() }
  private val itemIdleColor by lazy { context.colorFromAttr(R.attr.colorBottomMenuItem) }
  private val itemSelectedColor by lazy { context.colorFromAttr(R.attr.colorBottomMenuItemChecked) }
  private val animations = mutableListOf<ViewPropertyAnimator?>()

  private val springX by lazy {
    SpringAnimation(this, DynamicAnimation.SCALE_X, REST_SCALE).apply {
      spring = SpringForce(REST_SCALE).apply {
        stiffness = SpringForce.STIFFNESS_MEDIUM
        dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
      }
    }
  }
  private val springY by lazy {
    SpringAnimation(this, DynamicAnimation.SCALE_Y, REST_SCALE).apply {
      spring = SpringForce(REST_SCALE).apply {
        stiffness = SpringForce.STIFFNESS_MEDIUM
        dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
      }
    }
  }

  private var touchX = 0F
  private var isModeMenu = false

  init {
    outlineProvider = object : ViewOutlineProvider() {
      override fun getOutline(
        view: View,
        outline: Outline,
      ) {
        val radius = min(view.width, view.height) / 2F
        outline.setRoundRect(0, 0, view.width, view.height, radius)
      }
    }
    clipToOutline = true

    rootView.doOnApplyWindowInsets { _, insets, _, _ ->
      val bottomInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
      binding.bottomNavigationView.updateLayoutParams<MarginLayoutParams> {
        height = context.dimenToPx(R.dimen.bottomNavigationHeight) + bottomInset
      }
    }
  }

  fun bindGlassBackdrop(target: View) {
    binding.bottomMenuGlassBackdrop.bindBackdrop(target)
  }

  fun focusTabHighlight(index: Int) {
    val count = binding.bottomNavigationView.menu
      .size()
      .coerceAtLeast(1)
    val fraction = ((index.coerceIn(0, count - 1) + 0.5F) / count.toFloat()).coerceIn(0F, 1F)
    binding.bottomMenuGlassBackdrop.setHighlight(fraction, HIGHLIGHT_REST_INTENSITY)
  }

  override fun setEnabled(enabled: Boolean) {
    super.setEnabled(enabled)
    binding.bottomNavigationView.menu.forEach { it.isEnabled = enabled }
  }

  override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean {
    if (!isEnabled) {
      return super.onInterceptTouchEvent(ev)
    }

    when (ev?.actionMasked) {
      ACTION_DOWN -> {
        touchX = ev.x
        isModeMenu = false
        disableTooltips()
        animateGlassPress(pressed = true)
        updateCaustic(ev.x, HIGHLIGHT_ACTIVE_INTENSITY)
      }
      ACTION_MOVE -> {
        updateCaustic(ev.x, HIGHLIGHT_ACTIVE_INTENSITY)
        if (isModeMenuEnabled) {
          val delta = ev.x - touchX
          if (!isModeMenu && abs(delta) > SWIPE_MIN_THRESHOLD) {
            isModeMenu = true
            showModeMenu()
          }
          with(binding) {
            if (isModeMenu) {
              if (ev.x > screenWidth / 2) {
                bottomMenuModeShows.setTextColor(itemIdleColor)
                bottomMenuModeMovies.setTextColor(itemSelectedColor)
              } else {
                bottomMenuModeShows.setTextColor(itemSelectedColor)
                bottomMenuModeMovies.setTextColor(itemIdleColor)
              }
            }
          }
        }
      }
      ACTION_UP, ACTION_CANCEL -> {
        animateGlassPress(pressed = false)
        updateCaustic(ev.x, HIGHLIGHT_REST_INTENSITY)
        if (isModeMenuEnabled && isModeMenu) {
          hideModeMenu()
          isModeMenu = false
          when {
            ev.x > screenWidth / 2 -> onModeSelected?.invoke(Mode.MOVIES)
            else -> onModeSelected?.invoke(Mode.SHOWS)
          }
        }
      }
    }

    return super.onInterceptTouchEvent(ev)
  }

  private fun animateGlassPress(pressed: Boolean) {
    val targetScale = if (pressed) PRESS_SCALE else REST_SCALE
    springX.animateToFinalPosition(targetScale)
    springY.animateToFinalPosition(targetScale)
  }

  private fun updateCaustic(
    x: Float,
    intensity: Float,
  ) {
    if (width <= 0) return
    val fraction = (x / width.toFloat()).coerceIn(0F, 1F)
    binding.bottomMenuGlassBackdrop.setHighlight(fraction, intensity)
  }

  private fun showModeMenu() {
    with(binding) {
      bottomMenuModeShows.setTextColor(itemIdleColor)
      bottomMenuModeMovies.setTextColor(itemIdleColor)
      bottomNavigationView.fadeOut(FADE_DELAY).add(animations)
      bottomMenuModeLayout.fadeIn(FADE_DELAY).add(animations)
    }
  }

  private fun hideModeMenu() {
    with(binding) {
      with(animations) {
        forEach {
          it?.setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
              bottomNavigationView.visible()
              bottomNavigationView.alpha = 1F
            }
          })
          it?.cancel()
        }
        clear()
      }
      bottomNavigationView.fadeIn(FADE_DELAY).add(animations)
      bottomMenuModeLayout.fadeOut(FADE_DELAY).add(animations)
    }
  }

  private fun disableTooltips() {
    val content = binding.bottomNavigationView.getChildAt(0)
    if (content is ViewGroup) {
      content.children.forEach {
        if (it is BottomNavigationItemView) {
          it.setOnLongClickListener(null)
        }
      }
    }
  }
}
