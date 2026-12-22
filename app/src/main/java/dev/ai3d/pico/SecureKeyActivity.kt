package dev.ai3d.pico

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SecureKeyActivity : Activity(), CoroutineScope by MainScope() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val studio = (application as SpatialApplication).studio
        val surface = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(40), dp(32), dp(40), dp(32))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        fun label(value: String, size: Float): TextView = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(12))
        }
        fun button(value: String) = Button(this).apply {
            text = value
            minHeight = dp(56)
        }

        val title = label(getString(R.string.key_title), 30f)
        val help = label(getString(R.string.key_help), 18f)
        val input = EditText(this).apply {
            hint = getString(R.string.key_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isSaveEnabled = false
            setSingleLine(true)
            minHeight = dp(64)
            textSize = 20f
        }
        val remember = CheckBox(this).apply {
            text = getString(R.string.key_keep)
            textSize = 18f
            minHeight = dp(56)
            isChecked = false
        }
        val feedback = label("", 16f).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val connect = button(getString(R.string.key_connect))
        val cancel = button(getString(R.string.key_cancel))

        var committing = false
        fun cancelEntry() {
            if (committing) return
            this@SecureKeyActivity.cancel()
            finish()
        }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::cancelEntry,
        )
        val submit = {
            val value = input.text.toString().trim()
            if (value.isEmpty()) {
                input.error = getString(R.string.key_required)
            } else if (connect.isEnabled) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    input.isEnabled = false
                    remember.isEnabled = false
                    connect.isEnabled = false
                    feedback.text = getString(R.string.key_checking)
                    try {
                        studio.connect(value, remember.isChecked) {
                            committing = true
                            cancel.isEnabled = false
                        }
                        input.text.clear()
                        finish()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: CredentialError) {
                        feedback.text = e.message
                    } catch (_: Exception) {
                        feedback.text = getString(R.string.key_error)
                    } finally {
                        committing = false
                        cancel.isEnabled = true
                        input.isEnabled = true
                        remember.isEnabled = true
                        connect.isEnabled = true
                    }
                }
            }
        }
        connect.setOnClickListener { submit() }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else false
        }
        cancel.setOnClickListener { cancelEntry() }
        listOf(title, help, input, remember, connect, cancel, feedback).forEach(surface::addView)
        setContentView(ScrollView(this).apply { addView(surface) })
    }

    override fun onDestroy() {
        cancel()
        super.onDestroy()
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
}
