/*
 * Copyright (C) 2026 The MosaicOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package apps.mosaicos.timty.ui

import android.annotation.SuppressLint
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.LayoutTransition
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import apps.mosaicos.timty.R
import apps.mosaicos.timty.bubble.AssistantBubbleManager
import apps.mosaicos.timty.client.AssistantClient
import apps.mosaicos.timty.engine.AssistantRequestCodec
import apps.mosaicos.timty.voice.VoiceSession
import apps.mosaicos.timty.engine.ModelAccess
import apps.mosaicos.timty.voiceinteraction.AssistInvocationHandoff
import apps.mosaicos.timty.voiceinteraction.ScreenContextOutcome

private const val TAG = "AssistantActivity"

/**
 * The assistant surface: a bubble that settles mid-screen with the input bar under it.
 *
 * Reached three ways: the launcher bubble (which hands over its screen position so the
 * bubble appears to fly from where it was tapped), the system assist gesture, and the
 * system Bubbles shade, where this activity runs embedded in the floating bubble window.
 */
class AssistantActivity : Activity(), AssistantClient.Listener {

    private lateinit var client: AssistantClient
    private lateinit var input: EditText
    private lateinit var mic: ImageButton
    private lateinit var send: ImageButton
    private lateinit var progress: ProgressBar
    private lateinit var answerView: TextView
    private lateinit var answerScroll: BoundedScrollView
    private lateinit var disclaimer: TextView
    private lateinit var actionButton: Button
    private lateinit var bubble: View
    private lateinit var card: ViewGroup
    private lateinit var root: ViewGroup
    private lateinit var assistantColumn: ViewGroup
    private lateinit var mainSurface: ViewGroup
    private lateinit var screenContextCue: View

    private lateinit var inputRow: View
    private lateinit var modelAvailability: View
    private lateinit var voicePane: View
    private lateinit var voiceHalo: View
    private lateinit var voiceMic: View
    private lateinit var voiceSpinner: View
    private lateinit var voiceControls: ViewGroup
    private lateinit var voiceStatus: TextView
    private lateinit var voiceAnswerView: TextView
    private lateinit var voiceAnswerScroll: BoundedScrollView
    private lateinit var voiceDismiss: View

    private lateinit var historyStore: AssistantHistoryStore
    private lateinit var historySurface: ViewGroup
    private lateinit var historyHeader: View
    private lateinit var historyBack: ImageButton
    private lateinit var historyClear: Button
    private lateinit var historyLoading: View
    private lateinit var historyListScroll: BoundedScrollView
    private lateinit var historyList: LinearLayout
    private lateinit var historyDetailScroll: BoundedScrollView
    private lateinit var historyDetailPrompt: TextView
    private lateinit var historyDetailAnswer: TextView

    private var running = false
    private var closing = false
    private val streamed = StringBuilder()
    private var pulse: ObjectAnimator? = null
    private var busyNudge: ObjectAnimator? = null
    private var lastBusyNudgeAt = 0L

    /** Voice mode keeps its own status and close controls instead of showing the input bar. */
    private var voiceMode = false
    private var voiceAnswerShown = false
    private var voiceFromGesture = false
    private var voiceSession: VoiceSession? = null
    private var modelStatus: OfflineModelStatus? = null
    private var chatModelReady: Boolean? = null
    private var speechModelReady = false
    private var pendingModelInvocation: (() -> Unit)? = null
    private var voiceSessionGeneration = 0L
    private var uiVisible = false
    private var activePrompt: String? = null
    private var activePromptUsesScreenContext = false
    private var pendingScreenContext: String? = null
    private var pendingScreenContextOutcome: ScreenContextOutcome? = null
    private var screenSensitiveSession = false
    private var historyEntries: List<HistoryEntry> = emptyList()
    private var historyLoaded = false
    private var historyOpen = false
    private var historyDetailShown = false
    private var historyDetailEntry: HistoryEntry? = null
    private var historyMutationPending = false
    private var systemBubbleWindow = false
    private var bubbleCollapsedForSpace = false
    private val finishScreenContextCue = Runnable {
        if (!::screenContextCue.isInitialized) return@Runnable
        screenContextCue.animate().cancel()
        screenContextCue.alpha = 0f
        screenContextCue.visibility = View.GONE
    }
    private val typedTail = TailState()
    private val voiceTail = TailState()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_assistant)

        input = findViewById(R.id.assistant_input)
        mic = findViewById(R.id.assistant_mic)
        send = findViewById(R.id.assistant_send)
        progress = findViewById(R.id.assistant_progress)
        answerView = findViewById(R.id.assistant_answer)
        answerScroll = findViewById(R.id.assistant_answer_scroll)
        disclaimer = findViewById(R.id.assistant_disclaimer)
        actionButton = findViewById(R.id.assistant_action)
        bubble = findViewById(R.id.assistant_bubble)
        card = findViewById(R.id.assistant_card)
        root = findViewById(R.id.assistant_root)
        assistantColumn = findViewById(R.id.assistant_column)
        mainSurface = findViewById(R.id.assistant_main_surface)
        screenContextCue = findViewById(R.id.assistant_screen_context_cue)
        inputRow = findViewById(R.id.assistant_input_row)
        modelAvailability = findViewById(R.id.assistant_model_availability)
        voicePane = findViewById(R.id.assistant_voice_pane)
        voiceHalo = findViewById(R.id.assistant_voice_halo)
        voiceMic = findViewById(R.id.assistant_voice_mic)
        voiceSpinner = findViewById(R.id.assistant_voice_spinner)
        voiceControls = findViewById(R.id.assistant_voice_controls)
        voiceStatus = findViewById(R.id.assistant_voice_status)
        voiceAnswerView = findViewById(R.id.assistant_voice_answer)
        voiceAnswerScroll = findViewById(R.id.assistant_voice_answer_scroll)
        voiceDismiss = findViewById(R.id.assistant_voice_dismiss)
        historySurface = findViewById(R.id.assistant_history_surface)
        historyHeader = findViewById(R.id.assistant_history_header)
        historyBack = findViewById(R.id.assistant_history_back)
        historyClear = findViewById(R.id.assistant_history_clear)
        historyLoading = findViewById(R.id.assistant_history_loading)
        historyListScroll = findViewById(R.id.assistant_history_list_scroll)
        historyList = findViewById(R.id.assistant_history_list)
        historyDetailScroll = findViewById(R.id.assistant_history_detail_scroll)
        historyDetailPrompt = findViewById(R.id.assistant_history_detail_prompt)
        historyDetailAnswer = findViewById(R.id.assistant_history_detail_answer)
        historyStore = AssistantHistoryStore(this)

        // Answers stream in token by token, so the card must grow smoothly, not in jumps.
        card.layoutTransition = answerLayoutTransition().apply {
            disableTransitionType(LayoutTransition.APPEARING)
            disableTransitionType(LayoutTransition.DISAPPEARING)
        }
        mainSurface.layoutTransition = answerLayoutTransition()
        // The close control tracks streamed line wrapping instead of jumping between centers.
        voiceControls.layoutTransition = LayoutTransition().apply {
            enableTransitionType(LayoutTransition.CHANGING)
            disableTransitionType(LayoutTransition.APPEARING)
            disableTransitionType(LayoutTransition.DISAPPEARING)
            setDuration(LayoutTransition.CHANGING, 180L)
            setDuration(LayoutTransition.CHANGE_APPEARING, 180L)
            setDuration(LayoutTransition.CHANGE_DISAPPEARING, 180L)
            setInterpolator(LayoutTransition.CHANGING, EMPHASIZED_DECELERATE)
            setInterpolator(LayoutTransition.CHANGE_APPEARING, EMPHASIZED_DECELERATE)
            setInterpolator(LayoutTransition.CHANGE_DISAPPEARING, EMPHASIZED_DECELERATE)
        }
        configureTailFollowing(answerScroll, typedTail)
        configureTailFollowing(voiceAnswerScroll, voiceTail)
        root.viewTreeObserver.addOnPreDrawListener {
            if (updateAvailableHeights()) {
                root.requestLayout()
                false
            } else {
                finishPendingPin(answerScroll, typedTail)
                finishPendingPin(voiceAnswerScroll, voiceTail)
                true
            }
        }

        // The column consumes its own touches; background taps dismiss only while idle.
        findViewById<View>(R.id.assistant_root).setOnClickListener {
            if (isBusy()) acknowledgeBusyOutsideTap() else dismiss()
        }
        findViewById<View>(R.id.assistant_column).setOnClickListener { }

        // While idle a tap folds the answer away and a long press clears the conversation.
        val dismissButton = findViewById<View>(R.id.assistant_dismiss)
        dismissButton.setOnClickListener {
            if (isBusy()) dismiss() else collapseOutput()
        }
        dismissButton.setOnLongClickListener {
            client.forget()
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            Toast.makeText(this, R.string.assistant_context_cleared, Toast.LENGTH_SHORT).show()
            dismiss()
            true
        }
        voiceDismiss.setOnClickListener { dismiss() }
        historyBack.setOnClickListener {
            if (historyDetailShown) showHistoryList() else closeHistory()
        }
        historyClear.setOnClickListener { clearHistory() }
        findViewById<View>(R.id.assistant_history_close).setOnClickListener { dismiss() }

        input.setOnEditorActionListener { _, actionId, event ->
            val sendIt = actionId == EditorInfo.IME_ACTION_SEND ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (sendIt) submit(input.text.toString())
            sendIt
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) = refreshTrailingButtons()
        })

        send.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            submit(input.text.toString())
        }
        mic.setOnClickListener { startVoiceInput(fromGesture = false) }
        // In voice mode the bubble doubles as the talk-again button.
        bubble.setOnClickListener {
            if (!historyOpen && voiceMode && !running && voiceSession == null) {
                collapseVoiceAnswer()
                startListening()
            }
        }
        bubble.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (isBusy()) acknowledgeBusyOutsideTap() else openHistory()
            true
        }

        findViewById<View>(R.id.assistant_manage_models).setOnClickListener {
            start(ModelAccess.manageIntent())
        }
        modelStatus = OfflineModelStatus(this, findViewById(R.id.assistant_model_status),
            ::updateModelAvailability)
        client = AssistantClient(this)
        // The model loads while the question is still being typed.
        client.prewarm()

        // Explicit use must not publish Timty's system bubble while another assistant is selected.
        AssistantBubbleManager.updateForSelection(this)
        historyStore.load { entries ->
            if (!isDestroyed) onHistoryLoaded(entries)
        }

        systemBubbleWindow = isInBubbleWindow()
        if (systemBubbleWindow) {
            // The system bubble window is the chrome; our own bubble and dim would double it.
            bubble.visibility = View.GONE
        } else if (savedInstanceState == null) {
            enterWithAnimation()
        }
        assistantColumn.layoutTransition = chromeLayoutTransition()

        refreshTrailingButtons()

        handleInvocation(intent, acceptLegacyCaller = true)
    }

    override fun onStart() {
        super.onStart()
        uiVisible = true
        modelStatus?.refreshNow()
        if (voiceMode && !voiceAnswerShown && voiceSession == null && !running) exitVoiceMode()
        refreshTrailingButtons()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleInvocation(intent, acceptLegacyCaller = false)
    }

    override fun onStop() {
        uiVisible = false
        clearPendingScreenContext("on_stop")
        pendingModelInvocation = null
        cancelVoiceSession()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (screenSensitiveSession) outState.clear()
    }

    private fun handleInvocation(intent: Intent, acceptLegacyCaller: Boolean) {
        val token = intent.getStringExtra(AssistInvocationHandoff.EXTRA_TOKEN)
        val tokenPresent = token != null
        val sessionInvocation = AssistInvocationHandoff.take(token)
        intent.removeExtra(AssistInvocationHandoff.EXTRA_TOKEN)
        val trustedCaller = sessionInvocation != null || isTrustedCaller()
        val missedHandoff = tokenPresent && sessionInvocation == null && trustedCaller
        if (!acceptLegacyCaller && sessionInvocation == null && !missedHandoff) {
            clearPendingScreenContext("new_intent_without_handoff")
            return
        }

        if (sessionInvocation != null || missedHandoff) {
            if (running) {
                client.cancel()
                running = false
                activePrompt = null
                activePromptUsesScreenContext = false
                stopPulse()
                refreshTrailingButtons()
            }
            if (historyOpen) closeHistory()
            clearPendingScreenContext("new_assist_invocation")
            pendingScreenContext = sessionInvocation?.screenText
            pendingScreenContextOutcome = sessionInvocation?.screenContextOutcome
                ?: ScreenContextOutcome.HANDOFF_MISSED
            Log.i(
                TAG,
                "Screen context received outcome=$pendingScreenContextOutcome " +
                    "contextPresent=${pendingScreenContext != null} " +
                    "contextChars=${pendingScreenContext?.length ?: 0}",
            )
            if (pendingScreenContext != null) {
                screenSensitiveSession = true
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                showScreenContextCue()
            }
        }

        val query = intent.getStringExtra(EXTRA_QUERY)?.trim().orEmpty()
        val mayAutoSubmitQuery = trustedCaller && intent.action == Intent.ACTION_ASSIST
        val fromBubble = intent.hasExtra(EXTRA_SOURCE_X)
        val invocationType = sessionInvocation?.invocationType
            ?: intent.getIntExtra(INVOCATION_TYPE_KEY, INVOCATION_TYPE_UNKNOWN)
        whenChatModelReady {
            if (query.isNotEmpty()) {
                input.setText(query)
                if (mayAutoSubmitQuery) submit(query)
                return@whenChatModelReady
            }
            if (!trustedCaller || intent.action != Intent.ACTION_ASSIST || fromBubble) {
                return@whenChatModelReady
            }
            if (invocationType == INVOCATION_TYPE_GESTURE) {
                if (voiceMode && !running) {
                    cancelVoiceSession()
                    exitVoiceMode()
                }
                input.requestFocus()
                input.post {
                    if (chatModelReady == true && uiVisible && !closing && input.isShown) {
                        getSystemService(InputMethodManager::class.java)
                            ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            } else if (!running) {
                startVoiceInput(fromGesture = true)
            }
        }
    }

    private fun clearPendingScreenContext(path: String) {
        if (pendingScreenContext != null || pendingScreenContextOutcome != null) {
            Log.i(
                TAG,
                "Screen context cleared path=$path outcome=$pendingScreenContextOutcome " +
                    "contextPresent=${pendingScreenContext != null} " +
                    "contextChars=${pendingScreenContext?.length ?: 0}",
            )
        }
        pendingScreenContext = null
        pendingScreenContextOutcome = null
    }

    private fun discardInvocationHandoff(intent: Intent, path: String) {
        val token = intent.getStringExtra(AssistInvocationHandoff.EXTRA_TOKEN) ?: return
        AssistInvocationHandoff.discard(token, path)
        intent.removeExtra(AssistInvocationHandoff.EXTRA_TOKEN)
    }

    private fun showScreenContextCue() {
        screenContextCue.post {
            if (closing || isFinishing || isDestroyed) return@post
            screenContextCue.removeCallbacks(finishScreenContextCue)
            screenContextCue.animate().cancel()
            screenContextCue.alpha = 0f
            screenContextCue.visibility = View.VISIBLE
            if (!ValueAnimator.areAnimatorsEnabled()) {
                screenContextCue.alpha = SCREEN_CONTEXT_CUE_ALPHA
                screenContextCue.postDelayed(
                    finishScreenContextCue,
                    SCREEN_CONTEXT_CUE_STATIC_MILLIS,
                )
                return@post
            }
            screenContextCue.animate()
                .alpha(SCREEN_CONTEXT_CUE_ALPHA)
                .setDuration(SCREEN_CONTEXT_CUE_IN_MILLIS)
                .setInterpolator(EMPHASIZED_DECELERATE)
                .withEndAction {
                    screenContextCue.animate()
                        .alpha(0f)
                        .setDuration(SCREEN_CONTEXT_CUE_OUT_MILLIS)
                        .setInterpolator(EMPHASIZED_ACCELERATE)
                        .withEndAction(finishScreenContextCue)
                        .start()
                }
                .start()
        }
    }

    private fun isTrustedCaller(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val uid = getLaunchedFromUid()
        if (uid == Process.INVALID_UID) return false
        return uid == Process.myUid() || uid == Process.SYSTEM_UID ||
            packageManager.checkSignatures(Process.myUid(), uid) ==
                PackageManager.SIGNATURE_MATCH ||
            checkPermission(BIND_ASSISTANT_PERMISSION, -1, uid) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun startVoiceInput(fromGesture: Boolean) {
        if (chatModelReady != true || isBusy() || closing || !uiVisible) return
        if (!speechModelReady) {
            showSpeechUnavailable()
            return
        }
        voiceFromGesture = fromGesture
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
            return
        }
        startListening()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        if (requestCode != MIC_REQUEST) return
        if (!uiVisible || closing || chatModelReady != true) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startVoiceInput(voiceFromGesture)
        } else if (voiceFromGesture) {
            dismiss()
        }
    }

    /** The bar folds away and the card becomes the listening surface. */
    private fun enterVoiceMode() {
        if (voiceMode) return
        voiceMode = true
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(input.windowToken, 0)
        inputRow.animate().alpha(0f).setDuration(140L)
            .setInterpolator(EMPHASIZED_ACCELERATE)
            .withEndAction {
                inputRow.visibility = View.GONE
                inputRow.alpha = 1f
            }
            .start()
        answerScroll.visibility = View.GONE
        disclaimer.visibility = View.GONE
        actionButton.visibility = View.GONE
    }

    private fun startListening() {
        if (chatModelReady != true || isBusy() || closing || !uiVisible) return
        if (!speechModelReady) {
            showSpeechUnavailable()
            return
        }
        val generation = ++voiceSessionGeneration
        val session = VoiceSession(
            context = this,
            onUnavailable = {
                runOnUiThread {
                    if (isCurrentVoiceSession(generation)) {
                        voiceSession = null
                        showSpeechUnavailable()
                    }
                }
            },
            onListening = {
                runOnUiThread {
                    if (isCurrentVoiceSession(generation)) showListening()
                }
            },
            onLevel = { rms ->
                val target = (1f + (rms * 9).toFloat()).coerceIn(1f, 2.2f)
                voiceHalo.post {
                    if (isCurrentVoiceSession(generation)) {
                        voiceHalo.animate().scaleX(target).scaleY(target)
                            .setDuration(90L).start()
                    }
                }
            },
            onProcessing = {
                runOnUiThread {
                    if (!isCurrentVoiceSession(generation)) return@runOnUiThread
                    // Listening and thinking must not look alike, or the pause reads as a hang.
                    voiceHalo.animate().alpha(0f).scaleX(1f).scaleY(1f).setDuration(150L).start()
                    voiceMic.animate().alpha(0f).setDuration(150L).start()
                    voiceSpinner.alpha = 0f
                    voiceSpinner.visibility = View.VISIBLE
                    voiceSpinner.animate().alpha(1f).setDuration(150L).start()
                    voiceStatus.setText(R.string.voice_working)
                }
            },
            onResult = { transcript ->
                runOnUiThread {
                    if (isCurrentVoiceSession(generation)) onVoiceResult(transcript)
                }
            },
        )
        voiceSession = session
        refreshTrailingButtons()
        session.start()
    }

    private fun showListening() {
        enterVoiceMode()
        voiceAnswerShown = false
        voiceAnswerScroll.animate().cancel()
        voiceAnswerScroll.alpha = 1f
        voiceAnswerScroll.visibility = View.GONE
        voiceStatus.setText(R.string.voice_listening)
        showFaded(voicePane)
        if (voiceControls.visibility == View.VISIBLE) {
            voiceControls.animate().cancel()
            voiceControls.alpha = 1f
            voiceControls.visibility = View.VISIBLE
            showFaded(voiceStatus)
        } else {
            voiceStatus.animate().cancel()
            voiceStatus.alpha = 1f
            voiceStatus.visibility = View.VISIBLE
            showFaded(voiceControls)
        }
        voiceSpinner.visibility = View.GONE
        voiceHalo.alpha = 0.22f
        voiceMic.alpha = 1f
    }

    private fun showSpeechUnavailable() {
        speechModelReady = false
        if (voiceMode) exitVoiceMode()
        refreshTrailingButtons()
        showAnswer(getString(R.string.assistant_speech_absent))
    }

    private fun isCurrentVoiceSession(generation: Long): Boolean =
        uiVisible && !closing && voiceSession != null &&
            generation == voiceSessionGeneration

    private fun cancelVoiceSession() {
        voiceSessionGeneration++
        voiceSession?.cancel()
        voiceSession = null
    }

    private fun onVoiceResult(transcript: String?) {
        voiceSession = null
        if (closing) return
        if (transcript == null) {
            // Nothing usable was heard: a gesture launch closes, a mic tap returns to the bar.
            if (voiceFromGesture) dismiss() else exitVoiceMode()
            return
        }
        voiceStatus.setText(R.string.voice_thinking)
        voiceSpinner.animate().cancel()
        voiceSpinner.alpha = 1f
        voiceSpinner.visibility = View.VISIBLE
        voiceHalo.alpha = 0f
        voiceMic.alpha = 0f
        submit(transcript)
    }

    private fun exitVoiceMode() {
        voiceMode = false
        voiceAnswerShown = false
        hideFaded(voicePane)
        hideFaded(voiceControls)
        inputRow.animate().cancel()
        inputRow.visibility = if (chatModelReady == true) View.VISIBLE else View.GONE
        if (chatModelReady == true) {
            inputRow.alpha = 0f
            inputRow.animate().alpha(1f).setDuration(180L)
                .setInterpolator(EMPHASIZED_DECELERATE)
                .start()
        }
        refreshTrailingButtons()
    }

    private fun collapseVoiceAnswer() {
        voiceAnswerScroll.visibility = View.GONE
        disclaimer.visibility = View.GONE
        actionButton.visibility = View.GONE
    }

    private fun showFaded(view: View) {
        view.animate().cancel()
        view.alpha = 0f
        view.visibility = View.VISIBLE
        view.animate().alpha(1f).setDuration(180L)
            .setInterpolator(EMPHASIZED_DECELERATE)
            .start()
    }

    private fun hideFaded(view: View) {
        if (view.visibility != View.VISIBLE) return
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(140L)
            .setInterpolator(EMPHASIZED_ACCELERATE)
            .withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
            }
            .start()
    }

    private fun answerLayoutTransition(): LayoutTransition = LayoutTransition().apply {
        enableTransitionType(LayoutTransition.CHANGING)
        disableTransitionType(LayoutTransition.DISAPPEARING)
        setDuration(LayoutTransition.CHANGING, 180L)
        setDuration(LayoutTransition.CHANGE_APPEARING, 180L)
        setDuration(LayoutTransition.CHANGE_DISAPPEARING, 180L)
        setInterpolator(LayoutTransition.CHANGING, EMPHASIZED_DECELERATE)
        setInterpolator(LayoutTransition.CHANGE_APPEARING, EMPHASIZED_DECELERATE)
        setInterpolator(LayoutTransition.CHANGE_DISAPPEARING, EMPHASIZED_DECELERATE)
    }

    private fun chromeLayoutTransition(): LayoutTransition = LayoutTransition().apply {
        setDuration(180L)
        setInterpolator(LayoutTransition.APPEARING, EMPHASIZED_DECELERATE)
        setInterpolator(LayoutTransition.DISAPPEARING, EMPHASIZED_ACCELERATE)
        setInterpolator(LayoutTransition.CHANGE_APPEARING, EMPHASIZED_DECELERATE)
        setInterpolator(LayoutTransition.CHANGE_DISAPPEARING, EMPHASIZED_DECELERATE)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun configureTailFollowing(scroll: BoundedScrollView, state: TailState) {
        scroll.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> state.touching = true
                MotionEvent.ACTION_MOVE -> if (!isAtBottom(scroll)) state.following = false
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    state.touching = false
                    state.following = isAtBottom(scroll)
                }
            }
            false
        }
        scroll.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            when {
                isAtBottom(scroll) -> state.following = true
                state.touching || scrollY < oldScrollY -> state.following = false
            }
        }
    }

    private fun resetTail(scroll: BoundedScrollView, state: TailState) {
        state.following = true
        state.touching = false
        state.pendingPin = false
        scroll.scrollTo(0, 0)
    }

    private fun pinToBottom(scroll: BoundedScrollView, state: TailState) {
        if (!state.following || state.touching) return
        scroll.post {
            scrollToBottomIfFollowing(scroll, state)
        }
    }

    private fun finishPendingPin(scroll: BoundedScrollView, state: TailState) {
        if (!state.pendingPin) return
        state.pendingPin = false
        scrollToBottomIfFollowing(scroll, state)
    }

    private fun scrollToBottomIfFollowing(scroll: BoundedScrollView, state: TailState) {
        if (!state.following || state.touching) return
        val childHeight = scroll.getChildAt(0)?.height ?: 0
        val viewport = scroll.height - scroll.paddingTop - scroll.paddingBottom
        scroll.scrollTo(0, (childHeight - viewport).coerceAtLeast(0))
    }

    private fun isAtBottom(scroll: BoundedScrollView): Boolean {
        val childHeight = scroll.getChildAt(0)?.height ?: 0
        val viewport = scroll.height - scroll.paddingTop - scroll.paddingBottom
        return scroll.scrollY >= (childHeight - viewport).coerceAtLeast(0) - 1
    }

    private fun updateAvailableHeights(): Boolean {
        if (root.height <= 0) return false
        if (updateBubbleForAvailableSpace()) return true
        val cardContentHeight = (
            root.height - outerHeight(bubble) - verticalMargins(card) -
                card.paddingTop - card.paddingBottom
            ).coerceAtLeast(0)
        return when {
            historyOpen -> {
                val maximum = (cardContentHeight - outerHeight(historyHeader)).coerceAtLeast(0)
                val listChanged = setMaximumHeight(historyListScroll, maximum)
                val detailChanged = setMaximumHeight(historyDetailScroll, maximum)
                listChanged || detailChanged
            }
            voiceMode -> setAnswerMaximumHeight(
                voiceAnswerScroll,
                voiceTail,
                availableMainSlotHeight(cardContentHeight, voiceControls),
            )
            else -> setAnswerMaximumHeight(
                answerScroll,
                typedTail,
                availableMainSlotHeight(cardContentHeight, answerScroll),
            )
        }
    }

    private fun updateBubbleForAvailableSpace(): Boolean {
        if (systemBubbleWindow) return false
        val layoutHeight = bubble.layoutParams.height.takeIf { it > 0 } ?: bubble.measuredHeight
        val bubbleHeight = layoutHeight + verticalMargins(bubble)
        val cardSpaceWithBubble = root.height - bubbleHeight - verticalMargins(card) -
            card.paddingTop - card.paddingBottom
        val fixedContentHeight = when {
            historyOpen -> outerHeight(historyHeader) +
                if (historyLoading.visibility == View.VISIBLE) outerHeight(historyLoading) else 0
            voiceMode -> fixedMainHeight(voiceControls) + maxOf(
                outerHeight(voiceDismiss),
                if (voiceStatus.visibility == View.VISIBLE) outerHeight(voiceStatus) else 0,
            )
            else -> fixedMainHeight(answerScroll)
        }
        val shouldCollapse = cardSpaceWithBubble < fixedContentHeight
        if (bubbleCollapsedForSpace == shouldCollapse) return false
        bubbleCollapsedForSpace = shouldCollapse
        bubble.visibility = if (shouldCollapse) View.GONE else View.VISIBLE
        return true
    }

    private fun fixedMainHeight(slot: View): Int {
        var height = verticalMargins(slot)
        for (index in 0 until mainSurface.childCount) {
            val child = mainSurface.getChildAt(index)
            if (child !== slot) height += outerHeight(child)
        }
        return height
    }

    private fun availableMainSlotHeight(contentHeight: Int, slot: View): Int {
        var remaining = contentHeight - verticalMargins(slot)
        for (index in 0 until mainSurface.childCount) {
            val child = mainSurface.getChildAt(index)
            if (child !== slot) remaining -= outerHeight(child)
        }
        return remaining.coerceAtLeast(0)
    }

    private fun outerHeight(view: View): Int {
        if (view.visibility == View.GONE) return 0
        return view.measuredHeight + verticalMargins(view)
    }

    private fun verticalMargins(view: View): Int {
        val margins = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return 0
        return margins.topMargin + margins.bottomMargin
    }

    private fun setMaximumHeight(scroll: BoundedScrollView, maximum: Int): Boolean {
        if (scroll.maximumHeight == maximum) return false
        scroll.maximumHeight = maximum
        return true
    }

    private fun setAnswerMaximumHeight(
        scroll: BoundedScrollView,
        state: TailState,
        maximum: Int,
    ): Boolean {
        val changed = setMaximumHeight(scroll, maximum)
        if (changed && state.following && !state.touching) state.pendingPin = true
        return changed
    }

    private fun openHistory() {
        if (historyOpen) return
        historyOpen = true
        historyDetailShown = false
        historyDetailEntry = null
        historyBack.contentDescription = getString(R.string.assistant_history_back)
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(input.windowToken, 0)
        if (historyLoaded) {
            historyLoading.visibility = View.GONE
            historyDetailScroll.visibility = View.GONE
            historyListScroll.visibility = View.VISIBLE
        }
        crossfade(mainSurface, historySurface)
    }

    private fun closeHistory() {
        if (!historyOpen) return
        historyOpen = false
        historyDetailShown = false
        historyDetailEntry = null
        crossfade(historySurface, mainSurface)
    }

    private fun showHistoryList() {
        if (!historyDetailShown) return
        historyDetailShown = false
        historyDetailEntry = null
        historyBack.contentDescription = getString(R.string.assistant_history_back)
        switchHistoryContent(historyDetailScroll, historyListScroll)
    }

    private fun showHistoryEntry(entry: HistoryEntry) {
        historyDetailShown = true
        historyDetailEntry = entry
        historyDetailPrompt.text = entry.prompt
        historyDetailAnswer.text = entry.answer
        historyDetailScroll.scrollTo(0, 0)
        historyBack.contentDescription = getString(R.string.assistant_history_back_to_list)
        switchHistoryContent(historyListScroll, historyDetailScroll)
    }

    private fun switchHistoryContent(outgoing: View, incoming: View) {
        outgoing.animate().cancel()
        incoming.animate().cancel()
        // Both scroll views must never contribute to the history body's wrap-content height together.
        outgoing.visibility = View.GONE
        outgoing.alpha = 1f
        incoming.alpha = 1f
        incoming.visibility = View.VISIBLE
    }

    private fun clearHistory() {
        if (!historyLoaded || historyEntries.isEmpty() || historyMutationPending) return
        updateHistoryMutationState(true)
        historyStore.clear { cleared, entries ->
            if (isDestroyed) return@clear
            updateHistoryMutationState(false)
            onHistoryLoaded(entries)
            if (cleared && historyDetailShown) showHistoryList()
            if (uiVisible && !cleared) {
                Toast.makeText(
                    this,
                    R.string.assistant_history_clear_failed,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun onHistoryLoaded(entries: List<HistoryEntry>) {
        historyEntries = entries
        historyLoaded = true
        historyClear.isEnabled = entries.isNotEmpty() && !historyMutationPending
        renderHistoryList()
        if (historyOpen && !historyDetailShown && historyLoading.visibility == View.VISIBLE) {
            crossfade(historyLoading, historyListScroll)
        } else if (!historyDetailShown) {
            historyLoading.visibility = View.GONE
            historyListScroll.visibility = View.VISIBLE
        }
    }

    private fun renderHistoryList() {
        historyList.removeAllViews()
        if (historyEntries.isEmpty()) {
            addHistoryEmptyState(animate = false)
        } else {
            historyEntries.forEachIndexed { index, entry ->
                val item = layoutInflater.inflate(
                    R.layout.item_assistant_history,
                    historyList,
                    false,
                ) as ViewGroup
                val label = item.findViewById<TextView>(R.id.assistant_history_entry)
                val delete = item.findViewById<ImageButton>(R.id.assistant_history_delete)
                label.text = entry.prompt
                label.isEnabled = !historyMutationPending
                label.setOnClickListener { showHistoryEntry(entry) }
                delete.contentDescription = getString(
                    R.string.assistant_history_delete_named,
                    entry.prompt,
                )
                delete.isEnabled = !historyMutationPending
                delete.setOnClickListener { deleteHistoryEntry(index, entry, item) }
                historyList.addView(item)
            }
        }
        historyListScroll.scrollTo(0, 0)
    }

    private fun addHistoryEmptyState(animate: Boolean) {
        val empty = layoutInflater.inflate(
            R.layout.item_assistant_history,
            historyList,
            false,
        ) as ViewGroup
        val label = empty.findViewById<TextView>(R.id.assistant_history_entry)
        label.setText(R.string.assistant_history_empty)
        label.gravity = Gravity.CENTER
        label.background = null
        label.setTextColor(disclaimer.currentTextColor)
        empty.findViewById<View>(R.id.assistant_history_delete).visibility = View.GONE
        historyList.addView(empty)
        if (animate) {
            empty.alpha = 0f
            empty.animate().alpha(1f).setDuration(180L)
                .setInterpolator(EMPHASIZED_DECELERATE)
                .start()
        }
    }

    private fun deleteHistoryEntry(index: Int, entry: HistoryEntry, item: View) {
        if (historyMutationPending) return
        updateHistoryMutationState(true)
        historyStore.delete(index, entry) { deleted, entries ->
            if (isDestroyed) return@delete
            if (!deleted) {
                updateHistoryMutationState(false)
                if (uiVisible) {
                    Toast.makeText(
                        this,
                        R.string.assistant_history_delete_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                return@delete
            }
            historyEntries = entries
            if (historyDetailShown && historyDetailEntry === entry) showHistoryList()
            if (item.parent === historyList) {
                animateHistoryRowRemoval(item)
            } else {
                updateHistoryMutationState(false)
                onHistoryLoaded(entries)
            }
        }
    }

    private fun animateHistoryRowRemoval(item: View) {
        val startHeight = item.height
        val distance = item.width * if (item.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            -0.08f
        } else {
            0.08f
        }
        val params = item.layoutParams
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = EMPHASIZED_ACCELERATE
            addUpdateListener { animation ->
                val progress = animation.animatedValue as Float
                item.alpha = 1f - progress
                item.translationX = distance * progress
                params.height = (startHeight * (1f - progress)).toInt()
                item.layoutParams = params
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    historyList.removeView(item)
                    if (historyEntries.isEmpty()) addHistoryEmptyState(animate = true)
                    updateHistoryMutationState(false)
                }
            })
            start()
        }
    }

    private fun setHistoryRowsEnabled(enabled: Boolean) {
        for (index in 0 until historyList.childCount) {
            val item = historyList.getChildAt(index)
            val delete = item.findViewById<View>(R.id.assistant_history_delete)
            if (delete.visibility == View.VISIBLE) {
                item.findViewById<View>(R.id.assistant_history_entry).isEnabled = enabled
                delete.isEnabled = enabled
            }
        }
    }

    private fun updateHistoryMutationState(pending: Boolean) {
        historyMutationPending = pending
        historyBack.isEnabled = !pending
        historyClear.isEnabled = historyLoaded && historyEntries.isNotEmpty() && !pending
        setHistoryRowsEnabled(!pending)
    }

    private fun recordHistory(prompt: String?, answer: String, sensitive: Boolean) {
        if (sensitive || prompt.isNullOrBlank() || answer.isBlank()) return
        updateHistoryMutationState(true)
        historyStore.add(HistoryEntry(prompt, answer)) { entries ->
            if (isDestroyed) return@add
            updateHistoryMutationState(false)
            onHistoryLoaded(entries)
        }
    }

    private fun crossfade(outgoing: View, incoming: View) {
        outgoing.animate().cancel()
        incoming.animate().cancel()
        incoming.alpha = 0f
        incoming.visibility = View.VISIBLE
        incoming.animate().alpha(1f).setDuration(180L)
            .setInterpolator(EMPHASIZED_DECELERATE)
            .start()
        if (outgoing.visibility != View.VISIBLE) return
        outgoing.animate().alpha(0f).setDuration(140L)
            .setInterpolator(EMPHASIZED_ACCELERATE)
            .withEndAction {
                outgoing.visibility = View.GONE
                outgoing.alpha = 1f
            }
            .start()
    }

    private fun isInBubbleWindow(): Boolean =
        runCatching { isLaunchedFromBubble }.getOrDefault(false)

    /** Flies the bubble in from where the launcher's copy sat, then raises the bar under it. */
    private fun enterWithAnimation() {
        val sourceX = intent.getIntExtra(EXTRA_SOURCE_X, -1)
        val sourceY = intent.getIntExtra(EXTRA_SOURCE_Y, -1)
        card.alpha = 0f
        bubble.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    bubble.viewTreeObserver.removeOnPreDrawListener(this)
                    if (sourceX >= 0 && sourceY >= 0) {
                        val at = IntArray(2)
                        bubble.getLocationOnScreen(at)
                        bubble.translationX = (sourceX - (at[0] + bubble.width / 2)).toFloat()
                        bubble.translationY = (sourceY - (at[1] + bubble.height / 2)).toFloat()
                        bubble.animate()
                            .translationX(0f).translationY(0f)
                            .setDuration(340L)
                            .setInterpolator(EMPHASIZED_DECELERATE)
                            .start()
                    }
                    val rise = 24f * resources.displayMetrics.density
                    card.translationY = rise
                    card.scaleX = 0.96f
                    card.scaleY = 0.96f
                    card.animate()
                        .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                        .setStartDelay(if (sourceX >= 0) 140L else 0L)
                        .setDuration(260L)
                        .setInterpolator(EMPHASIZED_DECELERATE)
                        .start()
                    return true
                }
            }
        )
    }

    /** Every close path leaves the way it came in, instead of blinking out of existence. */
    private fun dismiss() {
        if (closing) return
        closing = true
        clearPendingScreenContext("dismiss")
        cancelVoiceSession()
        stopPulse()
        stopBusyNudge()
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(input.windowToken, 0)
        if (isInBubbleWindow()) {
            finish()
            return
        }
        card.animate()
            .alpha(0f).translationY(12f * resources.displayMetrics.density)
            .scaleX(0.96f).scaleY(0.96f)
            .setDuration(160L)
            .setInterpolator(EMPHASIZED_ACCELERATE)
            .start()
        bubble.animate()
            .alpha(0f).scaleX(0.6f).scaleY(0.6f)
            .setStartDelay(40L)
            .setDuration(180L)
            .setInterpolator(EMPHASIZED_ACCELERATE)
            .withEndAction { finish() }
            .start()
    }

    override fun onBackPressed() {
        if (historyOpen && historyMutationPending) return
        when {
            historyDetailShown -> showHistoryList()
            historyOpen -> closeHistory()
            else -> dismiss()
        }
    }

    /**
     * Folds the answer section away bottom-up, rising toward the input, and leaves the
     * assistant open; with nothing showing, the X means the whole overlay instead.
     */
    private fun collapseOutput() {
        if (running) {
            client.cancel()
            running = false
            activePrompt = null
            activePromptUsesScreenContext = false
            stopPulse()
        }
        input.setText("")
        refreshTrailingButtons()
        val parts = listOf(actionButton, disclaimer, answerScroll)
            .filter { it.visibility == View.VISIBLE }
        if (parts.isEmpty()) {
            dismiss()
            return
        }
        val drop = 6f * resources.displayMetrics.density
        parts.forEachIndexed { index, part ->
            part.animate()
                .alpha(0f).translationY(drop)
                .setStartDelay(index * 50L)
                .setDuration(140L)
                .setInterpolator(EMPHASIZED_ACCELERATE)
                .withEndAction {
                    // The card's LayoutTransition animates the height shrink from here.
                    part.visibility = View.GONE
                    part.alpha = 1f
                    part.translationY = 0f
                }
                .start()
        }
    }

    override fun onDestroy() {
        uiVisible = false
        discardInvocationHandoff(intent, "on_destroy_unclaimed")
        if (::screenContextCue.isInitialized) {
            screenContextCue.removeCallbacks(finishScreenContextCue)
            finishScreenContextCue.run()
        }
        clearPendingScreenContext("on_destroy")
        cancelVoiceSession()
        if (::bubble.isInitialized) stopPulse()
        if (::card.isInitialized) stopBusyNudge()
        if (::client.isInitialized) client.release()
        modelStatus?.close()
        super.onDestroy()
    }

    private fun whenChatModelReady(action: () -> Unit) {
        when (chatModelReady) {
            true -> action()
            null -> pendingModelInvocation = action
            false -> Unit
        }
    }

    private fun updateModelAvailability(ready: Boolean, speechReady: Boolean) {
        if (closing || isDestroyed) return
        speechModelReady = speechReady
        if (ready && !speechReady && voiceSession != null) {
            cancelVoiceSession()
            showSpeechUnavailable()
        }
        val changed = chatModelReady != ready
        chatModelReady = ready
        modelAvailability.visibility = if (ready) View.GONE else View.VISIBLE
        if (changed) {
            if (!ready) {
                input.clearFocus()
                getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(input.windowToken, 0)
                cancelVoiceSession()
                if (voiceMode) exitVoiceMode()
                if (running) {
                    client.cancel()
                    running = false
                    activePrompt = null
                    activePromptUsesScreenContext = false
                    stopPulse()
                }
                listOf(voicePane, voiceControls, answerScroll, disclaimer, actionButton).forEach {
                    it.animate().cancel()
                    it.visibility = View.GONE
                }
            }
            inputRow.animate().cancel()
            inputRow.alpha = 1f
            inputRow.visibility = if (ready && !voiceMode) View.VISIBLE else View.GONE
            refreshTrailingButtons()
        }
        val invocation = pendingModelInvocation
        pendingModelInvocation = null
        if (ready && uiVisible) invocation?.invoke()
    }

    /** The trailing slot shows exactly one thing: spinner while busy, send when there is text, otherwise the mic. */
    private fun refreshTrailingButtons() {
        if (chatModelReady != true) {
            progress.visibility = View.GONE
            send.visibility = View.GONE
            mic.visibility = View.GONE
            return
        }
        if (isBusy()) {
            progress.visibility = View.VISIBLE
            send.visibility = View.GONE
            mic.visibility = View.GONE
            return
        }
        progress.visibility = View.GONE
        val hasText = input.text.isNotBlank()
        send.visibility = if (hasText) View.VISIBLE else View.GONE
        mic.visibility = if (!hasText) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    /** The bubble breathes while the model works, which reads as thinking without words. */
    private fun startPulse() {
        if (bubble.visibility != View.VISIBLE || pulse != null) return
        pulse = ObjectAnimator.ofPropertyValuesHolder(
            bubble,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.06f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.06f),
        ).apply {
            duration = 850L
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            start()
        }
    }

    private fun stopPulse() {
        pulse?.cancel()
        pulse = null
        bubble.scaleX = 1f
        bubble.scaleY = 1f
    }

    private fun isBusy(): Boolean = running || voiceSession != null

    private fun acknowledgeBusyOutsideTap() {
        val now = SystemClock.elapsedRealtime()
        if (busyNudge?.isRunning == true ||
            lastBusyNudgeAt != 0L && now - lastBusyNudgeAt < BUSY_NUDGE_INTERVAL_MS
        ) return
        lastBusyNudgeAt = now
        val distance = 3f * resources.displayMetrics.density
        busyNudge = ObjectAnimator.ofFloat(
            card,
            View.TRANSLATION_X,
            0f,
            distance,
            -distance * 0.4f,
            0f,
        ).apply {
            duration = 220L
            interpolator = EMPHASIZED_DECELERATE
            start()
        }
    }

    private fun stopBusyNudge() {
        busyNudge?.cancel()
        busyNudge = null
        card.translationX = 0f
    }

    private fun submit(query: String) {
        val trimmed = query.trim()
        if (chatModelReady != true || isBusy() || closing || trimmed.isEmpty()) return
        val screenContext = pendingScreenContext
        val screenContextOutcome = pendingScreenContextOutcome
        pendingScreenContext = null
        pendingScreenContextOutcome = null
        Log.i(
            TAG,
            "Screen context submitted outcome=${screenContextOutcome ?: "NOT_REQUESTED"} " +
                "contextPresent=${screenContext != null} " +
                "contextChars=${screenContext?.length ?: 0}",
        )
        running = true
        activePrompt = trimmed
        activePromptUsesScreenContext = screenContext != null
        if (screenContext != null) screenSensitiveSession = true
        streamed.setLength(0)
        resetTail(answerScroll, typedTail)
        resetTail(voiceAnswerScroll, voiceTail)
        answerScroll.visibility = View.GONE
        voiceAnswerScroll.visibility = View.GONE
        disclaimer.visibility = View.GONE
        actionButton.visibility = View.GONE
        refreshTrailingButtons()
        startPulse()
        val request = when {
            screenContext != null -> AssistantRequestCodec.encode(trimmed, screenContext)
            screenContextOutcome != null -> AssistantRequestCodec.encodeUnavailable(trimmed)
            else -> trimmed
        }
        client.ask(request, this)
    }

    override fun onToken(text: String) {
        if (closing || !running) return
        streamed.append(text)
        if (!voiceMode || streamed.isNotBlank()) showAnswer(streamed)
    }

    override fun onAnswer(
        text: String,
        grounded: Boolean,
        action: Intent?,
        actionLabel: String?,
        autoRun: Boolean,
        quiet: Boolean,
    ) {
        if (closing || !running) return
        running = false
        val completedPrompt = activePrompt
        val sensitive = activePromptUsesScreenContext
        activePrompt = null
        activePromptUsesScreenContext = false
        stopPulse()
        input.setText("")
        refreshTrailingButtons()

        // Spoken commands close the overlay after their visible effect starts.
        if (action != null && autoRun) {
            val started = start(action)
            if (started) {
                recordHistory(completedPrompt, getString(R.string.assistant_done), sensitive)
            }
            if (voiceMode) dismiss()
            return
        }
        if (quiet) {
            recordHistory(completedPrompt, getString(R.string.assistant_done), sensitive)
            if (voiceMode) dismiss()
            return
        }

        showAnswer(text)
        recordHistory(completedPrompt, text, sensitive)
        disclaimer.visibility = if (grounded) View.GONE else View.VISIBLE
        if (action != null) {
            actionButton.visibility = View.VISIBLE
            actionButton.text = actionLabel ?: getString(R.string.assistant_open)
            actionButton.setOnClickListener { start(action) }
        }
    }

    override fun onError(code: Int, message: String) {
        if (closing || !running) return
        running = false
        activePrompt = null
        activePromptUsesScreenContext = false
        stopPulse()
        refreshTrailingButtons()
        // Inline rather than a toast, so the failure lives where the answer would have.
        showAnswer(getString(R.string.assistant_unavailable))
        disclaimer.visibility = View.GONE
    }

    private fun showAnswer(text: CharSequence) {
        val target = if (voiceMode) voiceAnswerView else answerView
        val scroll = if (voiceMode) voiceAnswerScroll else answerScroll
        val tail = if (voiceMode) voiceTail else typedTail
        target.text = text
        if (voiceMode && !voiceAnswerShown) {
            voiceAnswerShown = true
            hideFaded(voicePane)
            hideFaded(voiceStatus)
            showFaded(voiceAnswerScroll)
        } else if (scroll.visibility != View.VISIBLE) {
            scroll.alpha = 1f
            scroll.visibility = View.VISIBLE
        }
        pinToBottom(scroll, tail)
    }

    private fun start(action: Intent): Boolean =
        runCatching { startActivity(action) }
            .onFailure { failure ->
                Log.w(TAG, "Could not start assistant action")
                val message = if (failure is SecurityException) {
                    R.string.assistant_action_denied
                } else {
                    R.string.assistant_action_failed
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
            .isSuccess

    private class TailState(
        var following: Boolean = true,
        var touching: Boolean = false,
        var pendingPin: Boolean = false,
    )

    companion object {
        const val EXTRA_QUERY = "apps.mosaicos.timty.extra.QUERY"
        const val EXTRA_SOURCE_X = "apps.mosaicos.timty.extra.SOURCE_X"
        const val EXTRA_SOURCE_Y = "apps.mosaicos.timty.extra.SOURCE_Y"

        private const val MIC_REQUEST = 7
        private const val SCREEN_CONTEXT_CUE_ALPHA = 0.13f
        private const val SCREEN_CONTEXT_CUE_IN_MILLIS = 120L
        private const val SCREEN_CONTEXT_CUE_OUT_MILLIS = 220L
        private const val SCREEN_CONTEXT_CUE_STATIC_MILLIS = 240L
        private const val BUSY_NUDGE_INTERVAL_MS = 650L
        private const val INVOCATION_TYPE_KEY = "invocation_type"
        private const val INVOCATION_TYPE_UNKNOWN = 0
        private const val INVOCATION_TYPE_GESTURE = 1
        private const val BIND_ASSISTANT_PERMISSION =
            "apps.mosaicos.timty.permission.BIND_ASSISTANT"

        /** Material 3's emphasized curves; the framework only ships the plain ones. */
        private val EMPHASIZED_DECELERATE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        private val EMPHASIZED_ACCELERATE = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    }
}
