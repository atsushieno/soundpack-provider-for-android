package org.androidaudioplugin.soundpack.sample.nativeclient

import android.app.Activity
import android.os.*
import android.widget.*
import kotlin.concurrent.thread
import org.androidaudioplugin.soundpack.client.*

/** Plain Android views only. The chosen provider owns the entire management form. */
class PanelActivity : Activity() {
    private var selectedAuthority: String? = null

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selectedAuthority", selectedAuthority)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedAuthority = savedInstanceState?.getString("selectedAuthority")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                insets
            }
        }
        setContentView(root)
        val choices = LinearLayout(this)
        root.addView(HorizontalScrollView(this).apply { addView(choices) })
        val box = FrameLayout(this)
        root.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        fun message(text: String) {
            box.removeAllViews()
            box.addView(TextView(this).apply { setText(text); setPadding(32, 32, 32, 32) })
        }
        message("Choose a soundpack provider. Install a hub with management support if none appear.")
        thread {
            val browser = SoundpackBrowser(this)
            for (source in browser.sources()) {
                val target = runCatching { ManagementTarget.resolve(this, source) }.getOrNull() ?: continue
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val label = packageManager.getApplicationLabel(packageManager.getApplicationInfo(source.endpoint.packageName, 0))
                    if (Build.VERSION.SDK_INT >= 30 && target.service != null)
                        choices.addView(Button(this).apply {
                            text = label
                            setOnClickListener {
                                selectedAuthority = source.authority
                                box.removeAllViews()
                                box.addView(ManagementPanel(this@PanelActivity, target) {
                                    box.post { message("Panel unavailable. Try again or open the provider.") }
                                })
                            }
                            if (selectedAuthority == source.authority) performClick()
                        })
                    if (target.activity != null) choices.addView(Button(this).apply {
                        text = "Open $label"
                        setOnClickListener { runCatching { target.launch(this@PanelActivity) }.onFailure { message("Provider unavailable") } }
                    })
                }
            }
        }
    }
}
