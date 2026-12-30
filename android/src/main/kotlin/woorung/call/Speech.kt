package woorung.call
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONObject

/**
 * The phone's own speech recognizer, for the page's SpeechRecognition (WebView has none of its own).
 * One recognition at a time; a new start ends the one before. Events go to the page as {ch:'sr', id, ev, ...}.
 * Main thread only.
 *
 * A turn that follows a barge-in can be fed from the app's own microphone through a pipe
 * (RecognizerIntent.EXTRA_AUDIO_SOURCE, Android 13 and later), so the words from the start of the interruption are
 * there. If the recognizer refuses the pipe (an error before any words, within FED_TRY_MS), the turn goes on on the
 * recognizer's own microphone at once, and the page sees nothing of it ([onFedFail] counts it).
 */
class Speech(private val ctx: Context, private val emit: (JSONObject) -> Unit) {
    private var rec: SpeechRecognizer? = null
    private var id: String? = null
    /** The pipe the recognizer reads: kept here until the turn ends, then closed (the recognizer has its own copy). */
    private var heldSource: ParcelFileDescriptor? = null

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var endCheck: Runnable? = null
    /** The turn cap of a conversation turn (see [TURN_MAX_MS]); removed when the turn ends. */
    private var maxTurn: Runnable? = null
    /** Where a turn's end waited (numbers only, sent with the turn's "end"): when the words last changed, the
     *  wait that was applied after them, and when the app asked the recognizer to finish. 0 = not in this turn. */
    private var changedAt = 0L
    private var waitUsed = 0L
    private var stopAt = 0L

    /** Words came from the app's pipe in this turn (false when the pipe was not used or refused). */
    var fedAccepted = false; private set
    /** Called once when a turn ends (results, an error, or an abort). Main thread. */
    var onDone: (() -> Unit)? = null
    /** The pipe was refused quickly; the turn goes on on the recognizer's own microphone. Main thread. */
    var onFedFail: (() -> Unit)? = null
    /** A turn ended on its own (its result, an error or the recognizer's end; not an abort by a new start). Main thread. */
    var onTurnEnd: (() -> Unit)? = null
    /** Asked right after [onTurnEnd]: is the app listening on for the user (the going-on window is armed)? */
    var heardOn: (() -> Boolean)? = null

    /** The turn model's last word in this turn (numbers only, sent with the turn's "end"): its probability that
     *  the turn was complete (-1: never asked) and how long its run took. */
    private var modelP = -1f
    private var modelMs = 0L
    /** How the model was asked in this turn (numbers only): how many times, its highest word, when the last came. */
    private var modelN = 0
    private var modelMax = -1f
    private var modelAt = 0L
    /** The running turn's ways in for the turn model's word (set by begin, gone with the turn). */
    private var pauseHook: ((Float, Long) -> Unit)? = null
    private var voidHook: (() -> Unit)? = null
    /** The turn model heard a pause: p is its probability that the turn is complete, ms how long it took. Main thread. */
    fun pauseVerdict(p: Float, ms: Long) { pauseHook?.invoke(p, ms) }
    /** The user speaks again: that word no longer counts. Main thread. */
    fun pauseVoid() { voidHook?.invoke() }
    /** How the pitch of the words before this turn's last pause moved (Pitch.kt), sent with the turn's end as
     *  numbers only; null when the user spoke again or too little voiced sound was there. Main thread. */
    private var shape: Pitch.Shape? = null
    fun pauseShape(s: Pitch.Shape?) { if (rec != null) shape = s }

    /** The page's choice (off until it asks): at a pause the recognizer is asked for its words instead of
     *  waited for (TurnEnd.peek). Off: the waits by the last word. The page that asks knows how to read such an end (sil). */
    @Volatile var peekOn = false
    /** When the pause in force began (uptime; 0: none, or the user spoke again), and whether this turn was
     *  ended by a peek. Numbers only: with a peek the turn's end says how long the user had been quiet (sil). */
    private var pauseUp = 0L
    private var peekStop = false

    /** The words this turn's recognizer is asked to lean towards (Hints.clean; empty: none). Set before [start]. */
    var hints: List<String> = emptyList()
    /** "latency" or "quality" when the page asks for the marks nobody says (question mark, full stop, comma); "" otherwise. */
    var punct: String = ""

    /** A recognition is running (the voice detector does not open the microphone then). */
    val busy: Boolean get() = rec != null

    /** talk: a turn of the conversation (not the wake word): a short pause inside a sentence does not end it. */
    fun start(newId: String, lang: String, interim: Boolean, talk: Boolean = false, source: ParcelFileDescriptor? = null) {
        abort(null, preempted = true)
        begin(newId, lang, interim, talk, source)
    }

    private fun begin(newId: String, lang: String, interim: Boolean, talk: Boolean, source: ParcelFileDescriptor?) {
        val r = create(ctx) ?: run { try { source?.close() } catch (_: Exception) {}; return refuse(newId, "service-not-allowed") }
        rec = r; id = newId
        heldSource = source
        changedAt = 0L; waitUsed = 0L; stopAt = 0L
        modelP = -1f; modelMs = 0L; modelN = 0; modelMax = -1f; modelAt = 0L; pauseHook = null; voidHook = null
        pauseUp = 0L; peekStop = false; shape = null
        // the cap on one turn of the conversation (60 s): it ends the turn as the recognizer's own end does
        if (talk && !SOFT_TURNS) { val m = Runnable { if (rec === r) rec?.stopListening() }; maxTurn = m; ui.postDelayed(m, TURN_MAX_MS) }
        val fed = source != null && Build.VERSION.SDK_INT >= 33
        val t0 = SystemClock.uptimeMillis()
        if (fed) fedAccepted = false
        val korean = lang.lowercase().startsWith("ko")
        val peeks = talk && korean && peekOn // this turn's way of ending is fixed at its start (Korean turns, where the last word is read)
        // In a turn of the conversation the app itself decides when the user has finished, from how the words so
        // far end (a Korean sentence ending: soon; a joining ending or a particle: wait longer), instead of the recognizer's
        // fixed quiet. The recognizer's own end still counts if it comes first.
        // The recognizer sends the same partial words again and again while the user is quiet, and each one restarted the
        // wait, so a turn ending on a joining word ("~면") never ended. Now only a real change in the words restarts the wait.
        // With soft turns (SOFT_TURNS) the wait does not end the turn; it sends a soft turn (see watch below).
        var lastWords = ""
        var lastRaw = ""
        var softed = ""
        // the turn model's word on the pause now.
        // When it says the turn is complete, the turn ends TurnEnd.early(...) after the pause began instead of after the
        // last-word wait; the words that arrive after the pause (the recognizer is a little behind the voice) do not
        // start the full wait again. The user speaking again makes the word void and the last-word wait counts again.
        var verdictP = -1f
        var pauseAt = 0L
        var earlyOn = false
        fun endTurn() {
            if (rec === r) {
                endCheck = null
                if (SOFT_TURNS) { if (SoftWords.fresh(lastRaw, softed)) { softed = lastRaw; send(newId, "soft", "text" to lastRaw) } }
                else { stopAt = SystemClock.uptimeMillis(); rec?.stopListening() }
            }
        }
        fun earlyArm() {
            if (!talk || verdictP < 0f || lastRaw.isBlank()) return
            val e = TurnEnd.early(TurnEnd.kind(lastRaw), verdictP)
            if (e < 0L) return
            val rule = minOf(turnWait(lastRaw), END_STUCK_MS)
            val left = maxOf(0L, e - (SystemClock.uptimeMillis() - pauseAt))
            val ruleLeft = if (changedAt > 0L && endCheck != null) maxOf(0L, rule - (SystemClock.uptimeMillis() - changedAt)) else rule
            if (left >= ruleLeft) return // the last-word wait ends it sooner anyway
            endCheck?.let { ui.removeCallbacks(it) }
            val c = Runnable { endTurn() }
            endCheck = c; earlyOn = true; waitUsed = e
            if (changedAt == 0L) changedAt = SystemClock.uptimeMillis()
            ui.postDelayed(c, left)
        }
        // the recognizer keeps a sentence's last words back for about 1.3 to 1.6 s of quiet, but gives them within
        // about 0.15 s once it is asked to finish. With the page's word (peekOn) a pause no longer waits for those
        // words: the recognizer is asked to finish TurnEnd.peek(...) after the pause began, whatever the words so far
        // look like, and the page decides from the real last word (it holds words that are not finished while the app
        // listens on). The user speaking again before that takes it back, as before. Without a word of the turn model
        // nothing changes.
        fun peekArm() {
            if (!peeks || verdictP < 0f || peekStop) return
            val at = TurnEnd.peek(verdictP, lastRaw.isNotBlank())
            if (at < 0L) return
            val since = SystemClock.uptimeMillis() - pauseAt
            endCheck?.let { ui.removeCallbacks(it) }
            val c = Runnable { if (rec === r && pauseUp > 0L) { peekStop = true; endTurn() } }
            endCheck = c; earlyOn = true; waitUsed = maxOf(at, since)
            if (changedAt == 0L) changedAt = SystemClock.uptimeMillis() // no words yet (a short answer): the end still carries its numbers
            ui.postDelayed(c, maxOf(0L, at - since))
        }
        if (talk) {
            pauseHook = { p, ms ->
                if (rec === r) {
                    verdictP = p; pauseAt = SystemClock.uptimeMillis() - ms - TurnPause.QUIET_MS
                    pauseUp = pauseAt
                    modelP = p; modelMs = ms
                    modelN++; if (p > modelMax) modelMax = p; modelAt = SystemClock.uptimeMillis()
                    if (peeks) peekArm() else earlyArm()
                }
            }
            voidHook = {
                if (rec === r) {
                    verdictP = -1f
                    pauseUp = 0L
                    if (earlyOn) { // the early end is taken back: the last-word wait counts from now
                        earlyOn = false
                        endCheck?.let { ui.removeCallbacks(it) }; endCheck = null
                        if (korean && lastRaw.isNotBlank()) {
                            val c = Runnable { endTurn() }
                            endCheck = c; waitUsed = minOf(turnWait(lastRaw), END_STUCK_MS)
                            changedAt = SystemClock.uptimeMillis()
                            ui.postDelayed(c, waitUsed)
                        }
                    }
                }
            }
        }
        fun watch(t: String) {
            if (!talk || !korean) return
            val same = sameWords(t) == lastWords
            lastRaw = t
            // the words the recognizer gives on being asked to finish start no wait and ask for no second end
            if (peekStop) { if (!same) { lastWords = sameWords(t); changedAt = SystemClock.uptimeMillis() }; return }
            if (same && endCheck != null) return
            endCheck?.let { ui.removeCallbacks(it) }
            lastWords = sameWords(t)
            changedAt = SystemClock.uptimeMillis(); waitUsed = minOf(turnWait(t), END_STUCK_MS) // the turn's end timing (numbers only)
            // With soft turns (SOFT_TURNS, off) a pause does not end the turn. The words
            // so far go out as a soft turn (the page answers while the user may still go on) and the recognizer keeps
            // listening; only the recognizer's own end closes it. The same words are not sent twice.
            val c = Runnable {
                if (rec === r) {
                    endCheck = null
                    if (SOFT_TURNS) { if (SoftWords.fresh(lastRaw, softed)) { softed = lastRaw; send(newId, "soft", "text" to lastRaw) } }
                    else { stopAt = SystemClock.uptimeMillis(); rec?.stopListening() } // without soft turns the pause ends the turn (the words so far are the turn's final result)
                }
            }
            endCheck = c
            ui.postDelayed(c, minOf(turnWait(t), END_STUCK_MS))
            earlyOn = false
            if (peeks) peekArm() // a pause is being counted: these late words do not put it off
            else earlyArm() // the turn model already said this pause ends the turn: these late words do not start the full wait again
        }
        r.setRecognitionListener(object : RecognitionListener {
            fun mine() = rec === r
            override fun onReadyForSpeech(params: Bundle?) { if (mine()) send(newId, "start") }
            override fun onBeginningOfSpeech() { if (mine()) send(newId, "speech") }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                if (!mine()) return
                // the recognizer refused the pipe (no words, an error, quickly): this turn goes on from its own microphone
                if (fed && !fedAccepted && error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    && SystemClock.uptimeMillis() - t0 < FED_TRY_MS) {
                    dropQuiet(r)
                    onFedFail?.invoke()
                    begin(newId, lang, interim, talk, null)
                    return
                }
                send(newId, "error", "error" to webError(error)); finish(r, newId)
            }
            override fun onResults(results: Bundle?) {
                if (!mine()) return
                val t = text(results)
                if (t.isNotEmpty()) { KeepAlive.touch(); if (fed) fedAccepted = true; send(newId, "result", "text" to t, "final" to true) }
                else send(newId, "error", "error" to "no-speech")
                finish(r, newId)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (!mine()) return
                val t = text(partialResults)
                if (t.isNotEmpty()) { KeepAlive.touch(); if (fed) fedAccepted = true; watch(t); if (interim) send(newId, "result", "text" to t, "final" to false) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, interim || (talk && korean)) /* the words so far tell when a turn has ended */
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
            // the names the user uses and the names just said in the talk, as a hint (Android 13 and later; a
            // recognizer may ignore it)
            if (Build.VERSION.SDK_INT >= 33 && hints.isNotEmpty()) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(hints))
            // the recognizer is asked to write the marks nobody says (question mark, full stop, comma), when the page
            // asks for it (Android 13 and later; a recognizer may ignore it). The words so far keep no mark at their
            // end, and the last word is read without marks (TurnEnd.kind, sameWords), so a turn ends as before.
            if (Build.VERSION.SDK_INT >= 33 && punct.isNotEmpty()) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, if (punct == "quality") RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY else RecognizerIntent.FORMATTING_OPTIMIZE_LATENCY)
                putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true)
            }
            // the phone's recognizer counts about one second of quiet as the end, which sent half a sentence after a short
            // pause; a turn of the conversation waits longer.
            // Recognizers may ignore these (Android's own note); then nothing changes.
            if (talk) {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, TALK_SILENCE_MS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, TALK_MAYBE_MS)
            }
            // the audio is the app's own pipe: 16 kHz mono PCM16, the same frames the voice detector hears
            if (fed && source != null) {
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, PreRoll.RATE)
            }
        }
        try { r.startListening(i) } catch (e: Exception) { send(newId, "error", "error" to "audio-capture"); finish(r, newId) }
    }

    fun stop(rid: String) {
        if (rid == id) rec?.stopListening() else send(rid, "end")
    }

    /** Ends the recognition now (rid null: whichever is running). */
    fun abort(rid: String?, preempted: Boolean = false) {
        val cur = id
        if (rid != null && rid != cur) { send(rid, "end"); return }
        val r = rec ?: return
        endCheck?.let { ui.removeCallbacks(it) }; endCheck = null; maxTurn?.let { ui.removeCallbacks(it) }; maxTurn = null
        rec = null; id = null
        pauseHook = null; voidHook = null
        try { r.cancel(); r.destroy() } catch (_: Exception) {}
        releaseSource()
        if (cur != null) send(cur, "end", "preempted" to preempted)
        onDone?.invoke()
    }

    fun refuse(rid: String, error: String) { send(rid, "error", "error" to error); send(rid, "end") }

    private fun finish(r: SpeechRecognizer, rid: String) {
        endCheck?.let { ui.removeCallbacks(it) }; endCheck = null; maxTurn?.let { ui.removeCallbacks(it) }; maxTurn = null
        val current = rec === r // a recognizer a newer start replaced does not end the turn that is starting
        if (current) { rec = null; id = null }
        if (current) { pauseHook = null; voidHook = null } // the turn model's word has nowhere to go once the turn is over
        try { r.destroy() } catch (_: Exception) {}
        releaseSource()
        // for the call's speed: how long the user had been quiet when this turn ended (quiet: since the
        // words last changed), the wait the app applied (wait), and how long the recognizer took to finish after the app
        // asked (stop; 0 when the recognizer ended by itself). Numbers only; the page sends them home with the timing.
        val now = SystemClock.uptimeMillis()
        // how the turn model was asked in this turn (numbers only): times, its highest word (0..100), ms since its last word
        if (current && modelN > 0) send(rid, "model", "n" to modelN, "max" to (modelMax * 100f).toInt(), "gap" to (now - modelAt))
        // a turn ended by a peek says how long the user had been quiet when its words came (the page holds
        // words that are not finished for the rest of their wait, counted from the quiet itself)
        if (current && changedAt > 0L && peekStop && pauseUp > 0L) send(rid, "pause", "sil" to (now - pauseUp))
        // the pitch of the turn's last words (tenths of a semitone: the end against what came just before, against
        // the sentence's own pitch, the last slope; and how many ms of voiced sound were read). Numbers only.
        // and the two pitches themselves (Hz: the sentence's own, its end's) with how much sound came after the last
        // window that was read (ms), to see on real calls whether the very end of the voice is read.
        if (current && changedAt > 0L) shape?.let { send(rid, "shape", "ri" to (it.rise * 10f).toInt(), "hi" to (it.high * 10f).toInt(), "sl" to (it.slope * 10f).toInt(), "vo" to it.voicedMs, "bh" to it.baseHz, "eh" to it.endHz, "gq" to it.quietMs) }
        if (current) shape = null
        // the hooks run first, so the end can say whether the app goes on hearing the user (heardOn: the
        // going-on window was armed just now). The page holds back a turn whose words were not finished only when told so.
        onDone?.invoke()
        if (current) onTurnEnd?.invoke()
        if (current && changedAt > 0L && heardOn?.invoke() == true) send(rid, "armed", "ms" to ListenPre.WAIT_ARM_MS)
        if (current && changedAt > 0L) send(rid, "end", "quiet" to (now - changedAt), "wait" to waitUsed, "stop" to (if (stopAt > 0L) now - stopAt else 0L), "p" to (if (modelP >= 0f) (modelP * 100f).toInt() else -1), "mt" to modelMs) // p, mt: the turn model's last word in this turn (0..100, -1 never asked) and its run time
        else send(rid, "end")
    }

    /** A refused pipe: the recognizer is dropped without any event (the turn goes on from its own microphone). */
    private fun dropQuiet(r: SpeechRecognizer) {
        endCheck?.let { ui.removeCallbacks(it) }; endCheck = null; maxTurn?.let { ui.removeCallbacks(it) }; maxTurn = null
        if (rec === r) { rec = null; pauseHook = null; voidHook = null }
        try { r.cancel(); r.destroy() } catch (_: Exception) {}
        releaseSource()
    }

    private fun releaseSource() {
        val s = heldSource ?: return
        heldSource = null
        try { s.close() } catch (_: Exception) {}
    }

    private fun send(rid: String, ev: String, vararg kv: Pair<String, Any>) {
        val o = JSONObject().put("ch", "sr").put("id", rid).put("ev", ev)
        for ((k, v) in kv) o.put(k, v)
        emit(o)
    }

    companion object {
        /** Quiet that ends a turn of the conversation, and quiet after which it may end (milliseconds). */
        const val TALK_SILENCE_MS = 3000L /* The recognizer's own end is only the outer limit; turnWait decides first */
        const val TALK_MAYBE_MS = 2500L
        /** A switch (off): a pause sends the words so far as a soft turn and the recognition goes on (an earlier
         *  design, rolled back after a test: the reading was cut, and recognition got worse). Off: a pause ends the turn. */
        const val SOFT_TURNS = false
        /** One turn of the conversation is capped at this long. */
        const val TURN_MAX_MS = 60000L

        /** After the last change in the words: how long a quiet ends the turn (Korean only). */
        const val END_SOON_MS = 700L   // ends like a sentence: "~요", "~다", "~까", "~죠" …
        const val END_WAIT_MS = 2600L  // ends joining on: "~고", "~는데", "~면", a particle, a filler sound
        const val END_ELSE_MS = 1300L  // anything else
        const val END_STUCK_MS = 3000L // words unchanged this long end the turn, whatever the last word
        /** How long a refused pipe may fail before the turn is treated as the recognizer's own. */
        const val FED_TRY_MS = 3000L
        /** The words without spaces and end marks, so a recognizer re-sending them with other spacing is the same words. */
        fun sameWords(s: String): String = s.replace(Regex("[\\s.,!?~…]+"), "")
        /* The last word is read in TurnEnd.kt (no Android
           in it, unit tests). Fewer words that only lead on ("받아쓰기나", "이게", "어떤", "내일까지") are taken for a
           sentence's end; the three waits are the same. */
        fun turnWait(said: String): Long = when (TurnEnd.kind(said)) {
            TurnEnd.SOON -> END_SOON_MS
            TurnEnd.WAIT -> END_WAIT_MS
            else -> END_ELSE_MS
        }

        private fun text(b: Bundle?): String =
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

        /** The words the web's SpeechRecognition uses for the same failures (m.js shows its own note for each). */
        fun webError(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no-speech"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "not-allowed"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER, 11 -> "network"
            SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "aborted"
            12, 13 -> "language-not-supported"
            else -> "audio-capture"
        }

        /**
         * Another app's recognizer, named outright. Never the phone's "default" one: once Woorung is the default
         * assistant, the default recognizer is Woorung's own, which hands over to this one (no loop).
         * Google's first if it is there, then any other; with none, the phone's on-device one (Android 12+).
         */
        fun other(ctx: Context): ComponentName? {
            val found = ctx.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .mapNotNull { it.serviceInfo }
                .filter { it.packageName != ctx.packageName && it.exported }
            val pick = found.firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" }
                ?: found.firstOrNull { it.packageName == "com.google.android.tts" }
                ?: found.firstOrNull()
            return pick?.let { ComponentName(it.packageName, it.name) }
        }

        fun create(ctx: Context): SpeechRecognizer? {
            other(ctx)?.let { return SpeechRecognizer.createSpeechRecognizer(ctx, it) }
            if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) {
                return SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
            }
            return null
        }
    }
}
