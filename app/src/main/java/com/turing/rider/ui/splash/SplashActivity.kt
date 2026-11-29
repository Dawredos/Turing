package com.turing.rider.ui.splash

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.animation.LinearInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.turing.rider.MainActivity
import com.turing.rider.R
import com.turing.rider.databinding.ActivitySplashBinding

/**
 * Layar pembuka MyTuring: logo + animasi motor melompat sinkron dengan angka 0%..100%.
 * Setelah 100% langsung membuka [MainActivity] dengan transisi memudar.
 */
class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding
    private var animator: ValueAnimator? = null
    private var launched = false
    private var lastHint = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        render(0f)
        startAnimation()
    }

    private fun startAnimation() {
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener { render(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!canceled) openMain()
                }
            })
            start()
        }
    }

    private fun render(p: Float) {
        val pct = (p * 100f).toInt().coerceIn(0, 100)
        binding.jumpView.progress = p
        binding.tvPercent.text = getString(R.string.splash_percent, pct)
        binding.progressBar.setProgressCompat(pct, false)

        val hint = when {
            pct < 30 -> 0
            pct < 60 -> 1
            pct < 90 -> 2
            else -> 3
        }
        if (hint != lastHint) {
            lastHint = hint
            binding.tvLoadingHint.setText(
                when (hint) {
                    0 -> R.string.splash_hint_1
                    1 -> R.string.splash_hint_2
                    2 -> R.string.splash_hint_3
                    else -> R.string.splash_hint_4
                }
            )
        }
    }

    private fun openMain() {
        if (launched) return
        launched = true
        startActivity(Intent(this, MainActivity::class.java))
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, android.R.anim.fade_in, android.R.anim.fade_out)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }
        finish()
    }

    // Jeda saat aplikasi ke latar belakang agar tidak membuka Activity dari latar belakang
    override fun onStop() {
        animator?.takeIf { it.isRunning }?.pause()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        animator?.takeIf { it.isPaused }?.resume()
    }

    override fun onDestroy() {
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        super.onDestroy()
    }

    private companion object {
        const val DURATION_MS = 3_800L
    }
}
