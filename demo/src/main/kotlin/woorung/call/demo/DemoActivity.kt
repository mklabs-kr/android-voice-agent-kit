package woorung.call.demo

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import woorung.call.CallAudio
import woorung.call.Pitch
import woorung.call.Speech
import woorung.call.TurnEnd
import woorung.call.TurnHold
import woorung.call.TurnModel
import woorung.call.Vad
import woorung.call.Voice
import java.util.Locale
import java.util.concurrent.Executors

/**
 * One screen that wires the kit into a call. You speak, the turn ends at your pause, the answer is read aloud, and you
 * can cut in while it is being read. By default the answer is an echo of what you said; give it the address of an
 * OpenAI-compatible server (a local Ollama, for one) and it talks with that model instead.
 *
 * The wiring follows the app the kit comes from, cut down to what a call needs:
 *  - one microphone for the whole call ([Vad]); the phone's recognizer is fed from it through a pipe (Android 13 and later)
 *  - at each pause the turn model is asked and its answer handed to [Speech], which decides when the turn is over
 *  - words that may go on are held for the rest of the quiet their last word needs ([TurnHold]); if the user goes on,
 *    the new words are joined to them
 *  - each sentence of the answer is read by [Voice]; while it is read the detector listens for the user cutting in
 *  - a cut-in stops the reading and starts the next turn with the sound from just before the voice began
 *
 * The lower half of the screen shows the numbers each turn leaves, with the seconds since the call began. On Android 12
 * and earlier the recognizer opens its own microphone, so cutting in does not carry the first words over.
 */
class DemoActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var speech: Speech
    private lateinit var voice: Voice
    private lateinit var vad: Vad
    private lateinit var turnModel: TurnModel
    private val callAudio by lazy { CallAudio(this) }
    private val pitchWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "demo-pitch").apply { isDaemon = true } }
    private val prefs by lazy { getSharedPreferences("demo", Context.MODE_PRIVATE) }

    private var callOn = false
    private var lang = "ko-KR"
    private var turn = 0
    private var readN = 0
    private var curId = ""
    /** the words of the turn now being heard */
    private var heard = ""
    /** the words of a turn the user went on from: they lead the next turn's words */
    private var carry = ""
    /** the words of an ended turn that may go on: held for the rest of the quiet their last word needs */
    private var held = ""
    private var holds = 0
    private var holdTimer: Runnable? = null
    /** the words sent for an answer that has not begun to sound yet */
    private var pending = ""
    private var answering: Brain.Job? = null
    private var answerDone = true
    private var answerText = StringBuilder()
    private val reading = HashSet<String>()
    private var feedActive = false
    private var pitchGen = 0
    private val history = ArrayList<Pair<String, String>>()

    /** the turn being heard: how long the user had been quiet when its words came (-1: it did not end at a pause), and how long the app listens on after it */
    private var endSil = -1L
    private var endArmed = 0L
    /** recognizer errors in a row */
    private var fails = 0
    // times, for the numbers on the screen
    private var callAt = 0L
    private var heardAt = 0L
    private var quietAt = 0L
    private var endAt = 0L
    private var askedAt = 0L

    private lateinit var statusView: TextView
    private lateinit var talkView: TextView
    private lateinit var logView: TextView
    private lateinit var talkScroll: ScrollView
    private lateinit var logScroll: ScrollView
    private lateinit var callButton: Button
    private lateinit var langButton: Button
    private lateinit var brainButton: Button
    private val log = StringBuilder()
    private val talk = StringBuilder()
    /** where the last "you" line starts on the screen */
    private var youAt = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lang = prefs.getString("lang", "ko-KR") ?: "ko-KR"
        buildScreen()
        speech = Speech(this) { o -> main.post { onEvent(o) } }
        voice = Voice(this) { o -> main.post { onEvent(o) } }
        vad = Vad(this) { pre -> onBarge(pre) }
        turnModel = TurnModel(this)
        // a Korean turn ends at the pause: the app hears the quiet and asks the recognizer to finish, instead of waiting for
        // the recognizer to hand over the last word by itself (1.3 to 1.6 s later on the phone this was measured on)
        speech.peekOn = true
        // a turn that ended on its own: the microphone is kept, and for a moment the user going on is listened for
        speech.onTurnEnd = { if (keepsMic() && reading.isEmpty()) { vad.start(listenMode = true); vad.armWait() } }
        speech.heardOn = { vad.waitArmed }
        // the user went on right after a turn's end, before any reading: the words already heard lead the next turn
        vad.onWaitBarge = { pre -> if (callOn && Build.VERSION.SDK_INT >= 33) wentOn(pre) else stopVad() }
        show()
    }

    // ---- the call ----

    private fun startCall() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return }
        callOn = true; carry = ""; held = ""; holds = 0; pending = ""; fails = 0; history.clear()
        callAt = SystemClock.uptimeMillis(); heardAt = callAt; endAt = 0L
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        voice.setCommunication(callAudio.enter()) // the call's audio: communication mode, a headset or the loudspeaker
        turnModel.warm()
        note("call started · demo build " + BUILD + " · Android " + Build.VERSION.SDK_INT + (if (Build.VERSION.SDK_INT >= 33) " · one microphone" else " · the recognizer's own microphone"))
        listen(null)
    }

    private fun endCall(why: String) {
        if (!callOn) return
        callOn = false
        holdTimer?.let { main.removeCallbacks(it) }; holdTimer = null; held = ""
        answering?.cancel(); answering = null; answerDone = true
        reading.clear(); voice.stop(); speech.abort(null); stopVad()
        callAudio.leave(); voice.setCommunication(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        note("call ended: $why")
        show()
    }

    /** Starts hearing a turn. [pre]: the sound kept from before the user's voice began; null: a turn that starts by itself. */
    private fun listen(pre: ShortArray?) {
        if (!callOn || speech.busy) return
        val id = "t" + (++turn)
        curId = id; heard = ""; endSil = -1L; endArmed = 0L
        if (Build.VERSION.SDK_INT >= 33) {
            val first = pre ?: run {
                if (!vad.active) vad.start(listenMode = true)
                val recent = vad.listening && vad.ownerRecently() // the user began a moment before the recognizer: those words go first
                val kept = vad.handOff()
                if (recent) kept else ShortArray(0)
            }
            startFed(id, first)
        } else {
            if (vad.active) stopVad()
            speech.start(id, lang, true, talk = true)
        }
        show()
    }

    /** The recognizer reads the app's own microphone through a pipe: the kept sound first, then the live frames. */
    private fun startFed(id: String, pre: ShortArray) {
        val pipe = try { ParcelFileDescriptor.createPipe() } catch (_: Exception) { null }
        if (pipe == null || !vad.active) {
            try { pipe?.forEach { it.close() } } catch (_: Exception) {}
            stopVad()
            speech.start(id, lang, true, talk = true); return
        }
        feedActive = true
        vad.feed(pipe[1], pre)
        speech.start(id, lang, true, talk = true, source = pipe[0])
        // the hooks after the start: a start may end an older turn, which must not end this one
        speech.onDone = { stopVad() }
        speech.onFedFail = { note("the recognizer refused the pipe"); stopVad() }
        if (speech.busy) {
            // this turn's pauses: the turn model listens, and the pitch of the last words is measured
            vad.onTurnPause = { sound ->
                val g = ++pitchGen
                pitchWorker.execute { val s = try { Pitch.endShape(sound) } catch (_: Throwable) { null }; main.post { if (g == pitchGen) speech.pauseShape(s) } }
                turnModel.ask(sound) { p, ms -> speech.pauseVerdict(p, ms) }
            }
            vad.onTurnSpeech = { pitchGen++; speech.pauseShape(null); turnModel.cancel(); speech.pauseVoid() }
            vad.watchTurn(pre)
        } else stopVad()
    }

    private fun stopVad() {
        if (feedActive) { feedActive = false; speech.onDone = null; speech.onFedFail = null }
        turnModel.cancel()
        vad.stop()
        val s = vad.take()
        if (s.barges + s.blocked > 0) note("cut-in gate: taken " + s.barges + ", refused " + s.blocked + ", level " + String.format(Locale.US, "%.1f", s.peakDb) + " dB over an echo of " + String.format(Locale.US, "%.1f", s.baseDb) + " dB")
    }

    private fun keepsMic(): Boolean = Build.VERSION.SDK_INT >= 33 && callOn && !speech.busy && !feedActive

    /** The user spoke over the reading: it stops at once, and the next turn starts with the sound from before the voice. */
    private fun onBarge(pre: ShortArray) {
        if (!callOn) return
        note("cut in · " + (pre.size * 1000 / 16000) + " ms of sound kept")
        reading.clear(); voice.stop()
        answering?.cancel(); answering = null; answerDone = true
        if (answerText.isNotEmpty()) { history.add("assistant" to answerText.toString()); answerText = StringBuilder() }
        if (Build.VERSION.SDK_INT >= 33) listen(pre) else { stopVad(); listen(null) }
    }

    /** The user went on after a turn's end: the held words, or the ones an answer was being made for, lead the next turn. */
    private fun wentOn(pre: ShortArray) {
        val timer = holdTimer
        if (timer != null) {
            main.removeCallbacks(timer); holdTimer = null
            carry = held; held = ""
            note("went on during the hold: the words are joined")
        } else if (pending.isNotEmpty()) {
            answering?.cancel(); answering = null; answerDone = true
            carry = pending; pending = ""
            if (history.isNotEmpty() && history.last().first == "user") history.removeAt(history.size - 1)
            talk.setLength(youAt); talkView.text = talk // the line on the screen comes back whole
            note("went on before the answer began: the words are joined")
        }
        listen(pre)
    }

    private fun turnEnded(o: JSONObject) {
        if (!callOn) return
        val now = SystemClock.uptimeMillis()
        val words = heard.trim()
        if (words.isEmpty() && carry.isEmpty()) {
            note("nothing heard")
            if (now - heardAt > IDLE_MS) { endCall("nothing was said for a minute"); return }
            main.postDelayed({ listen(null) }, 250L); return
        }
        heardAt = now; fails = 0
        val text = (carry + " " + words).trim(); carry = ""
        val p = o.optInt("p", -1)
        endAt = now
        quietAt = now - (if (endSil >= 0L) endSil else o.optLong("quiet"))
        // words that may go on are held for the rest of the quiet their last word needs, while the app listens on
        val hold = when {
            words.isEmpty() -> 0L
            endSil >= 0L -> TurnHold.afterPeek(text, p, endSil, endArmed, holds)
            else -> TurnHold.afterEnd(text, p, if (o.optLong("stop") > 0L) o.optLong("wait") else o.optLong("quiet"), endArmed, holds)
        }
        if (hold > 0L) {
            holds++; held = text
            note("held " + hold + " ms · the last word reads \"" + TurnEnd.kind(text) + "\"")
            val r = Runnable { holdTimer = null; val t = held; held = ""; if (callOn && t.isNotEmpty()) answer(t) }
            holdTimer = r; main.postDelayed(r, hold)
            show(); return
        }
        answer(text)
    }

    /** The turn's words go to whatever answers. */
    private fun answer(text: String) {
        holds = 0
        youAt = talk.length; say("you", text)
        pending = text; answerDone = false; answerText = StringBuilder()
        askedAt = SystemClock.uptimeMillis()
        show()
        answering = brain().ask(history.toList(), text, lang, { s -> read(s) }, { err ->
            answerDone = true; answering = null
            if (err != null) { note("the answer failed: $err"); if (answerText.isEmpty()) read(if (lang.startsWith("ko")) "답을 받지 못했어요." else "I could not get an answer.") }
            if (reading.isEmpty()) afterReading()
        })
        history.add("user" to text)
        while (history.size > 12) history.removeAt(0)
    }

    /** One sentence of the answer is read. While it is read the detector listens for the user cutting in. */
    private fun read(sentence: String) {
        if (!callOn) return
        if (answerText.isEmpty()) { note("first sentence of the answer · " + (SystemClock.uptimeMillis() - askedAt) + " ms after it was asked for"); say("kit", sentence) } else say("", sentence)
        answerText.append(if (answerText.isEmpty()) "" else " ").append(sentence)
        pending = ""
        val id = "r" + (++readN)
        callAudio.hold()      // the call's mode and output are made sure of before each reading
        vad.disarmWait()      // the reading's own sound is never taken for the user going on
        reading.add(id)
        if (!speech.busy) vad.start()
        voice.speak(JSONObject().put("id", id).put("text", sentence).put("lang", lang).put("rate", 1.0).put("pitch", 1.0).put("volume", 1.0).put("voice", ""))
        show()
    }

    private fun afterReading() {
        if (!callOn || !answerDone || reading.isNotEmpty() || feedActive) return
        if (answerText.isNotEmpty()) { history.add("assistant" to answerText.toString()); answerText = StringBuilder() }
        if (keepsMic()) vad.start(listenMode = true) else stopVad()
        main.post { listen(null) }
    }

    // ---- what the kit tells ----

    private fun onEvent(o: JSONObject) {
        val ev = o.optString("ev")
        when (o.optString("ch")) {
            "sr" -> {
                val mine = o.optString("id") == curId
                when (ev) {
                    "result" -> if (mine) { heard = o.optString("text"); show() }
                    "model" -> note("turn model · asked " + o.optInt("n") + ", highest " + o.optInt("max") + "%")
                    "pause" -> { if (mine) endSil = o.optLong("sil", -1L); note("ended at the pause · quiet for " + o.optLong("sil") + " ms") }
                    "shape" -> note("pitch of the end · " + numbers(o, "hi", "ri", "sl", "vo", "bh", "eh", "gq"))
                    "armed" -> { if (mine) endArmed = o.optLong("ms"); note("listening on for " + o.optLong("ms") + " ms") }
                    "end" -> if (mine) { if (o.has("quiet")) note("turn end · " + numbers(o, "quiet", "wait", "p", "mt")); turnEnded(o) }
                    "error" -> {
                        // "no-speech" is also what the recognizer says after it was asked to finish at a pause: the words so far are
                        // the turn's words, so it is told only when the turn has none (turnEnded)
                        val e = o.optString("error")
                        if (e == "not-allowed" || e == "service-not-allowed" || e == "audio-capture" || e == "language-not-supported") { note("recognizer: $e"); endCall(e) }
                        else if (e != "no-speech") { note("recognizer: $e"); if (++fails > 3) endCall("the recognizer keeps failing") }
                    }
                }
            }
            "tts" -> when (ev) {
                "start" -> {
                    vad.arm() // the reading's first sound: the echo is measured, then the user's voice counts
                    if (endAt > 0L) { val now = SystemClock.uptimeMillis(); note("first sound · " + (now - endAt) + " ms after the turn's end, " + (now - quietAt) + " ms after you went quiet"); endAt = 0L }
                    show()
                }
                "end", "error" -> {
                    if (ev == "error") note("the voice could not read a sentence")
                    if (reading.remove(o.optString("id")) && reading.isEmpty()) afterReading()
                }
            }
        }
    }

    private fun numbers(o: JSONObject, vararg keys: String): String = keys.filter { o.has(it) }.joinToString(" ") { it + "=" + o.opt(it) }

    private fun brain(): Brain {
        val url = prefs.getString("url", "") ?: ""
        return if (url.startsWith("http")) HttpBrain(url, prefs.getString("model", "") ?: "", prefs.getString("key", "") ?: "") else EchoBrain()
    }

    // ---- the screen ----

    private fun buildScreen() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, pad) }
        statusView = TextView(this).apply { textSize = 22f; setPadding(0, pad, 0, pad) }
        root.addView(statusView)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        callButton = Button(this).apply { setOnClickListener { if (callOn) endCall("stopped") else startCall() } }
        langButton = Button(this).apply { setOnClickListener { if (!callOn) { lang = if (lang == "ko-KR") "en-US" else "ko-KR"; prefs.edit().putString("lang", lang).apply(); show() } } }
        brainButton = Button(this).apply { setOnClickListener { if (!callOn) askBrain() } }
        row.addView(callButton); row.addView(langButton); row.addView(brainButton)
        root.addView(row)
        talkView = TextView(this).apply { textSize = 16f; setTextIsSelectable(true) }
        talkScroll = ScrollView(this).apply { addView(talkView) }
        root.addView(talkScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val logRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        logRow.addView(TextView(this).apply { text = "numbers"; setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        logRow.addView(Button(this).apply { text = "Copy"; setOnClickListener { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("numbers", log.toString())) } })
        root.addView(logRow)
        logView = TextView(this).apply { textSize = 12f; typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
        logScroll = ScrollView(this).apply { addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // the outer frame keeps clear of the system bars; the inner layout keeps its own padding
        setContentView(FrameLayout(this).apply { fitsSystemWindows = true; addView(root) })
    }

    private fun show() {
        statusView.text = when {
            !callOn -> "Not in a call"
            reading.isNotEmpty() -> "Speaking  (cut in any time)"
            held.isNotEmpty() -> "Listening:  $held …"
            !answerDone -> "Thinking"
            heard.isNotEmpty() -> "Listening:  $heard"
            else -> "Listening"
        }
        callButton.text = if (callOn) "End call" else "Start call"
        langButton.text = if (lang == "ko-KR") "한국어" else "English"
        langButton.isEnabled = !callOn
        val url = prefs.getString("url", "") ?: ""
        brainButton.text = if (url.startsWith("http")) "LLM: " + (try { java.net.URL(url).host } catch (_: Exception) { "set" }) else "LLM: echo"
        brainButton.isEnabled = !callOn
    }

    private fun say(who: String, text: String) {
        if (who.isEmpty()) talk.append(' ').append(text) else { if (talk.isNotEmpty()) talk.append("\n\n"); talk.append(who).append(":  ").append(text) }
        talkView.text = talk
        talkScroll.post { talkScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    /** One line of the numbers, with the seconds since the call began. */
    private fun note(line: String) {
        if (callAt > 0L) log.append(String.format(Locale.US, "%6.1f  ", (SystemClock.uptimeMillis() - callAt) / 1000.0))
        log.append(line).append('\n')
        if (log.length > 20000) log.delete(0, log.length - 16000)
        logView.text = log
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    /** The address of an OpenAI-compatible server, its model and, if it wants one, a key. Empty address: the echo. */
    private fun askBrain() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val url = EditText(this).apply { hint = "http://192.168.0.10:11434/v1/chat/completions"; setText(prefs.getString("url", "")); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        val model = EditText(this).apply { hint = "model name"; setText(prefs.getString("model", "")); inputType = InputType.TYPE_CLASS_TEXT }
        val key = EditText(this).apply { hint = "key (leave empty for a local server)"; setText(prefs.getString("key", "")); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        box.addView(TextView(this).apply { text = "What you say is sent to this address and nowhere else. Leave the address empty for the echo." })
        box.addView(url); box.addView(model); box.addView(key)
        AlertDialog.Builder(this).setTitle("Your LLM").setView(box)
            .setPositiveButton("Save") { _, _ -> prefs.edit().putString("url", url.text.toString().trim()).putString("model", model.text.toString().trim()).putString("key", key.text.toString().trim()).apply(); show() }
            .setNegativeButton("Cancel", null).show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCall() else note("the microphone was not allowed")
    }

    override fun onPause() { super.onPause(); endCall("the app left the screen") }

    override fun onDestroy() {
        super.onDestroy()
        try { speech.abort(null); vad.close(); turnModel.close(); voice.close(); pitchWorker.shutdownNow() } catch (_: Exception) {}
    }

    private companion object {
        /** shown in the first line of the numbers, to tell one build's log from another's */
        const val BUILD = 3
        /** the call ends by itself when nothing has been heard for this long */
        const val IDLE_MS = 60_000L
    }
}
