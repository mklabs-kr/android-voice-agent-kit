package woorung.call
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice as TtsVoice
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone's own voices, for the page's speechSynthesis. The page sends one sentence at a time and waits for its end.
 * Events: {ch:'tts', id, ev:'start'|'end'|'error'}; {ch:'tts', ev:'voices', list, engines, engine, defEngine}.
 *
 * The list offered to the page holds the engine's installed voices; one that needs the network is marked "net" (the
 * phone settings' good voices were the internet versions of the same voices, hidden until then), so the user sees it before
 * picking it. The engine can be chosen (Samsung TTS, Google … as installed; "" is the phone's default
 * engine, kept in this app's own preferences), and a sentence with no voice named reads with that engine's own voice for
 * the language, the one picked in the phone's settings (setLanguage, no voice set): the user's own phone setting.
 */
class Voice(private val ctx: Context, private val emit: (JSONObject) -> Unit) {
    private val prefs = ctx.applicationContext.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private var engine = prefs.getString("engine", "") ?: ""
    private var state = 0 // 0 starting, 1 ready, -1 failed
    private val later = ArrayList<JSONObject>()
    private var wantVoices = false
    /** During a voice call the reading is played as voice communication (the echo canceller's reference) */
    private var commOn = false
    private var gen = 0
    /* The engine's connection can be gone while the app stays open (the phone updated or stopped the engine's app):
       every sentence then failed at once and a whole call went by with nothing read. A sentence that fails makes the
       engine again once (TtsHeal). */
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** when a failed sentence last made the engine again (elapsedRealtime; below 0: never) */
    private var remadeAt = -1L
    /** the sentences the engine took and has not ended, in their order: read again when the engine has to be made again */
    private val taken = LinkedHashMap<String, JSONObject>()
    private var failN = 0
    private var lastWhy = 0
    private var remadeN = 0
    private var otherN = 0
    /* How the phone's own voice reads, in the same numbers as the voices made on the phone, so the two can be compared
       (steps 0 and threads 0 mark the phone's voice; peak is the phone's own speed setting). Numbers only. */
    private class Read(val chars: Int, val asked: Long) { var started = 0L }
    private val reads = HashMap<String, Read>() // by utterance id; guarded by itself
    private var readN = 0; private var readChars = 0; private var readMs = 0L; private var readFirst = -1L
    private var tts: TextToSpeech = make()
    /** The on-device voice (Supertonic 3 F2) made on the phone; the page picks it by the name Supertonic.NAME */
    val woorung = Supertonic(ctx, emit)
    /** The last reading used the on-device voice (kept across starts): a call that begins then reads its model ahead */
    @Volatile private var woorungLast = try { ctx.getSharedPreferences("voice", android.content.Context.MODE_PRIVATE).getBoolean("woorungLast", false) } catch (_: Exception) { false }
    /** The phone's voice that read last comes from the internet (the engine fetches the sound) */
    @Volatile private var netLast = false


    /** The engine set in the phone's own TTS settings: read from Android's setting, not from what the app can see. */
    private fun phoneDefault(): String = try { android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.TTS_DEFAULT_SYNTH) ?: "" } catch (_: Exception) { "" }

    /** The phone's TTS speed or pitch as a factor (Android keeps them as whole numbers, 100 = normal). */
    private fun phoneScale(key: String): Float = try { android.provider.Settings.Secure.getInt(ctx.contentResolver, key, 100).coerceIn(10, 600) / 100f } catch (_: Exception) { 1f }

    private fun make(): TextToSpeech {
        val g = ++gen
        state = 0
        val listener = TextToSpeech.OnInitListener { status -> if (g == gen) ready(status) } // an engine replaced since: ignored
        val app = ctx.applicationContext
        // "" = the phone's own engine, asked for by name (Android falls back to another engine by itself if it cannot start it)
        val want = engine.ifEmpty { phoneDefault() }
        return if (want.isEmpty()) TextToSpeech(app, listener) else TextToSpeech(app, listener, want)
    }

    private fun ready(status: Int) {
        state = if (status == TextToSpeech.SUCCESS) 1 else -1
        if (state == 1) applyAttributes()
        if (state == 1) {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) { KeepAlive.touch(); began(utteranceId); send(utteranceId, "start") }
                override fun onDone(utteranceId: String) { KeepAlive.touch(); synchronized(taken) { taken.remove(utteranceId) }; done(utteranceId); send(utteranceId, "end") }
                @Deprecated("old engines")
                override fun onError(utteranceId: String) { erred(utteranceId, 0) }
                override fun onError(utteranceId: String, errorCode: Int) { erred(utteranceId, errorCode) }
                override fun onStop(utteranceId: String, interrupted: Boolean) { synchronized(taken) { taken.remove(utteranceId) }; synchronized(reads) { reads.remove(utteranceId) } /* cancelled by the page: nothing fired */ }
            })
        }
        if (wantVoices) announce()
        val q = ArrayList(later); later.clear(); q.forEach { speak(it) }
    }

    private fun installed(): List<TtsVoice> =
        (try { tts.voices } catch (_: Exception) { null }).orEmpty()
            .filter { !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
    private fun locals(): List<TtsVoice> = installed().filter { !it.isNetworkConnectionRequired }

    private fun engines(): List<TextToSpeech.EngineInfo> = (try { tts.engines } catch (_: Exception) { null }).orEmpty()

    fun announce() {
        if (state == 0) { wantVoices = true; return }
        wantVoices = false
        val def = try { tts.defaultVoice?.name } catch (_: Exception) { null }
        val list = JSONArray()
        list.put(JSONObject().put("name", Supertonic.NAME).put("lang", "ko-KR").put("def", false).put("net", false).put("woorung", true).put("ready", woorung.ready()).put("busy", woorung.busy()).put("mb", Supertonic.TOTAL / 1_000_000))
        if (state == 1) for (v in installed()) list.put(JSONObject().put("name", v.name).put("lang", v.locale.toLanguageTag()).put("def", v.name == def).put("net", v.isNetworkConnectionRequired))
        // last, so it is picked only when the user picks it
        // which voice "휴대폰 설정 따르기" really reads with, per language, so the page can show it
        val follow = JSONObject()
        if (state == 1) for (lg in listOf("ko-KR", "en-US")) { if (followPhone(lg)) follow.put(lg, try { tts.voice?.name ?: "" } catch (_: Exception) { "" }) }
        val eng = JSONArray()
        for (e in engines()) eng.put(JSONObject().put("name", e.name).put("label", e.label ?: e.name))
        val defEngine = phoneDefault().ifEmpty { try { tts.defaultEngine } catch (_: Exception) { null } ?: "" }
        emit(JSONObject().put("ch", "tts").put("ev", "voices").put("list", list).put("engines", eng).put("engine", engine).put("defEngine", defEngine).put("follow", follow).put("current", try { tts.defaultEngine.let { d -> if (engine.isEmpty()) d else engine } } catch (_: Exception) { engine }))
    }

    /** The engine to read with: one of the phone's installed engines, or "" for the phone's default. Kept for the next start. */
    fun setEngine(name: String) {
        if (name.isNotEmpty() && engines().none { it.name == name }) return
        if (name == engine && state != -1) { announce(); return }
        engine = name
        prefs.edit().putString("engine", name).apply()
        later.clear()
        synchronized(taken) { taken.clear() }
        try { tts.stop(); tts.shutdown() } catch (_: Exception) {}
        wantVoices = true
        tts = make()
    }

    fun speak(o: JSONObject) {
        val byWoorung = o.optString("voice") == Supertonic.NAME && woorung.ready()
        if (byWoorung != woorungLast) { woorungLast = byWoorung; try { ctx.getSharedPreferences("voice", android.content.Context.MODE_PRIVATE).edit().putBoolean("woorungLast", byWoorung).apply() } catch (_: Exception) {} }
        if (o.optString("voice") == Supertonic.NAME) { if (woorung.ready()) return woorung.speak(o); o.put("voice", "") } // not downloaded yet: the phone's own voice reads
        if (state == 0) { later.add(o); return }
        val id = o.optString("id")
        if (state < 0) return failed(o, TtsHeal.WHY_START)
        val all = installed() // a voice named by the page: picked by the user in the list, where an internet one is marked
        val name = o.optString("voice")
        val lang = o.optString("lang").ifEmpty { "ko-KR" }
        val picked = if (name.isNotEmpty()) all.firstOrNull { it.name == name } else null
        var chosen: android.speech.tts.Voice? = picked
        if (picked != null) tts.voice = picked
        else if (!followPhone(lang)) { // no voice named (or one this engine does not have): the engine's own voice for the language
            val off = locals()
            val v = off.firstOrNull { it.locale.toLanguageTag().equals(lang, ignoreCase = true) }
                ?: off.firstOrNull { it.locale.language.equals(lang.substringBefore('-'), ignoreCase = true) }
                ?: return failed(o, TtsHeal.WHY_VOICE) // no voice on the phone itself: nothing is sent anywhere else (an engine whose connection is gone offers none either)
            tts.voice = v; chosen = v
        }
        // which kind of voice reads this, for the call's numbers: one the engine fetches from the internet starts later.
        // The engine is asked only when it reads with its own choice (the voice the phone is set to).
        netLast = try { (chosen ?: tts.voice)?.isNetworkConnectionRequired == true } catch (_: Exception) { false }
        // the speed and pitch the user set in the phone's TTS screen are the base (an app that sets its own replaces
        // them, and 1.0 read faster and higher than the user's "느리게/낮음": the same Google voice sounded like another one)
        tts.setSpeechRate((phoneScale(android.provider.Settings.Secure.TTS_DEFAULT_RATE) * o.optDouble("rate", 1.0).toFloat()).coerceIn(0.1f, 4f))
        tts.setPitch((phoneScale(android.provider.Settings.Secure.TTS_DEFAULT_PITCH) * o.optDouble("pitch", 1.0).toFloat()).coerceIn(0.1f, 4f))
        val p = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, o.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f)) }
        synchronized(reads) { reads[id] = Read(o.optString("text").length, android.os.SystemClock.elapsedRealtime()) } // before speak, so its start is never missed
        if (tts.speak(o.optString("text"), TextToSpeech.QUEUE_ADD, p, id) != TextToSpeech.SUCCESS) failed(o, TtsHeal.WHY_SPEAK)
        else synchronized(taken) { taken[id] = o }
    }

    private fun began(id: String) = synchronized(reads) {
        val r = reads[id] ?: return@synchronized
        r.started = android.os.SystemClock.elapsedRealtime()
        if (readFirst < 0L) readFirst = r.started - r.asked
    }

    private fun done(id: String) = synchronized(reads) {
        val r = reads.remove(id) ?: return@synchronized
        if (r.started > 0L) { readN++; readChars += r.chars; readMs += android.os.SystemClock.elapsedRealtime() - r.started }
        if (reads.isEmpty()) tellReads()
    }

    /** What the phone's voice has read since the last time, as one set of numbers (under [reads]). */
    private fun tellReads() {
        if (readN == 0) return
        emit(JSONObject().put("ch", "tts").put("ev", "stat").put("n", readN).put("chars", readChars).put("makeMs", 0).put("audioMs", readMs)
            .put("firstMs", maxOf(0L, readFirst)).put("dry", 0).put("under", 0).put("peak", Math.round(phoneScale(android.provider.Settings.Secure.TTS_DEFAULT_RATE) * 100) / 100.0)
            .put("loadMs", 0).put("threads", 0).put("steps", 0).put("comm", if (commOn) 1 else 0))
        readN = 0; readChars = 0; readMs = 0L; readFirst = -1L
    }

    /**
     * A sentence the engine did not take (TtsHeal). The engine is made again once and the sentence waits in line for
     * it, behind any the old engine had taken and never ended; one that fails again is read by the on-device voice when it is on
     * the phone; only then is the page told. An engine that does not answer in START_WAIT_MS counts as not started, so the
     * sentences in line are not left waiting. Main thread.
     */
    private fun failed(o: JSONObject, why: Int) {
        synchronized(reads) { reads.remove(o.optString("id")) } // read again (it is put back) or told as failed
        val now = android.os.SystemClock.elapsedRealtime()
        when (TtsHeal.next(o.optBoolean("_tried"), state == 0, if (remadeAt < 0L) -1L else now - remadeAt, woorung.ready())) {
            TtsHeal.REMAKE -> {
                remadeAt = now; remadeN++
                val held = synchronized(taken) { val l = ArrayList(taken.values); taken.clear(); l }
                held.forEach { it.put("_tried", true) }
                o.put("_tried", true)
                later.addAll(0, held); later.add(o)
                try { tts.stop(); tts.shutdown() } catch (_: Exception) {}
                tts = make()
                val g = gen
                main.postDelayed({ if (g == gen && state == 0) ready(TextToSpeech.ERROR) }, START_WAIT_MS)
            }
            TtsHeal.WAIT -> later.add(o)
            TtsHeal.OTHER -> { otherN++; woorung.speak(o) }
            else -> { failN++; lastWhy = why; send(o.optString("id"), "error") }
        }
    }

    /**
     * The engine told an error for a sentence it had taken (on its own thread). A failed service makes the engine
     * again; any other error is told to the page as before (the engine goes on with the next sentence by itself).
     */
    private fun erred(id: String, code: Int) {
        main.post {
            synchronized(reads) { reads.remove(id); if (reads.isEmpty()) tellReads() }
            val o = synchronized(taken) { taken.remove(id) }
            if (o != null && code == TextToSpeech.ERROR_SERVICE) failed(o, TtsHeal.WHY_ENGINE)
            else { failN++; lastWhy = TtsHeal.WHY_ENGINE; send(id, "error") }
        }
    }

    /** Since they were last asked for: sentences told as failed, the last reason, engines made again, sentences the on-device voice read instead. Numbers only. */
    fun healStat(): IntArray { val a = intArrayOf(failN, lastWhy, remadeN, otherN); failN = 0; lastWhy = 0; remadeN = 0; otherN = 0; return a }

    /** The voice the chosen engine itself uses for this language (the one picked in the phone's TTS settings). */
    private fun followPhone(lang: String): Boolean = try {
        val want = java.util.Locale.forLanguageTag(lang)
        val d = try { tts.defaultVoice } catch (_: Exception) { null }
        if (d != null && d.locale.language == want.language && !d.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) { tts.voice = d; true }
        else { val r = tts.setLanguage(want); r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED }
    } catch (_: Exception) { false }

    /**
     * During a voice call the reading plays as voice communication (so the echo canceller removes it
     * from the microphone) and its volume follows the call volume; otherwise as before (assistant). Both voices.
     */
    fun setCommunication(on: Boolean) {
        commOn = on
        applyAttributes()
        woorung.setCommunication(on)
        if (on && woorungLast) woorung.warm() // the first answer of the call does not wait for the model to be read
    }

    private fun applyAttributes() {
        if (state != 1) return // applied again when the engine is ready
        val usage = if (commOn) android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION else android.media.AudioAttributes.USAGE_ASSISTANT
        try {
            tts.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(usage).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
        } catch (_: Exception) { /* the engine keeps its own */ }
    }

    /** The last reading was the on-device voice's (for the numbers). */
    val byWoorungLast: Boolean get() = woorungLast

    /** The kind of voice that read last: 0 the phone's own, 1 the phone's from the internet, 2 the on-device voice. */
    val kindLast: Int get() = if (woorungLast) 2 else if (netLast) 1 else 0

    fun stop() { later.clear(); synchronized(taken) { taken.clear() }; woorung.stop(); if (state == 1) tts.stop(); synchronized(reads) { reads.clear(); tellReads(); readFirst = -1L } }

    fun close() { woorung.close(); try { tts.shutdown() } catch (_: Exception) {} }

    private fun send(id: String, ev: String) = emit(JSONObject().put("ch", "tts").put("id", id).put("ev", ev))

    private companion object {
        /** how long an engine made again may take to answer before the sentences waiting for it go on without it */
        const val START_WAIT_MS = 5000L
    }
}
