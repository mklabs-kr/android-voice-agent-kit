# How a turn flows

One turn of a call, from the user's voice to the app's voice, and which class does each step.

```
the user speaks
  │
  ▼
1 microphone ─ one AudioRecord for the whole call, opened as VOICE_COMMUNICATION            Vad
  │
  ├─▶ 2 voice detection ─ Silero VAD scores every 32 ms frame                                Vad, BargeGate
  │        ├─ while the app is reading: a cut-in → stop the reading, recognize from
  │        │  just before the voice began                                                    PreRoll, ListenPre
  │        └─ when the voice stops for 0.2 s: ask the turn model                             TurnPause, TurnModel
  │
  ▼
3 words ─ the phone's recognizer, fed from the same microphone through a pipe               Speech
  │
  ▼
4 end of turn ─ the last word (Korean) and the model's answer decide how long to wait       TurnEnd, Speech
  │
  ▼
5 your code ─ send the words to your LLM, get sentences back
  │
  ▼
6 reading ─ each sentence is read as it arrives; then back to 1                             Voice, Supertonic, CallAudio
```

## 1. One microphone

`Vad` owns the microphone for the whole call. The phone's recognizer does not open its own: on Android 13 and later it is handed a pipe (`RecognizerIntent.EXTRA_AUDIO_SOURCE`) and reads the app's frames from it.

Before this, the recognizer opened the microphone anew at every turn. While it was opening nobody was listening, so the first word was cut, and the phone played its "listening" chime each time.

The microphone is opened with the echo canceller on, and the reading is played as voice communication, so that the canceller has the app's own voice as its reference.

## 2. Voice detection and cutting in

Silero VAD gives each 32 ms frame a probability of speech. `BargeGate` decides whether a run of speech during a reading is the user or the app's own echo: it takes the echo's level from the reading's first 0.6 s, and a frame counts only when the model's probability is at least 0.7 and its level is at least 1.3 times that echo. Ten such frames in a row (0.32 s) are a cut-in.

On a cut-in, `Vad` calls `onBarge(pre)` with the sound it kept from just before the voice began (`PreRoll`: 620 ms for a ten-frame run). Your code stops the reading and starts the recognizer with that sound first, then the live frames.

Between turns the detector can go on listening (`start(listenMode = true)`), so that a turn the user begins a moment before the recognizer starts still has its first word (`ListenPre`).

## 3. Words

`Speech` wraps `android.speech.SpeechRecognizer`. It emits events as JSON on the channel `sr`:

| Event | Meaning |
|---|---|
| `start` | the recognizer is ready |
| `speech` | the user began to speak |
| `result` (`text`, `final`) | words so far, or the final words |
| `soft` (`text`) | a pause inside the turn: the words so far, for code that wants to start early |
| `pause` (`sil`) | the turn was ended at a pause: how long the user had been quiet |
| `model` (`n`, `max`, `gap`) | how the turn model was asked in this turn |
| `shape` (`ri`, `hi`, `sl`, `vo`, `bh`, `eh`, `gq`) | how the pitch of the last words moved |
| `armed` (`ms`) | the app goes on listening for the user after this turn's end |
| `end` (`quiet`, `wait`, `p`, `mt`) | the turn is over, with its numbers |
| `error` | the recognizer's error |

Names the user is likely to say can be passed as hints (`Hints`, Android 13 and later). Whether the recognizer follows them is up to the recognizer.

## 4. The end of a turn

Two things are read together.

**The words.** `TurnEnd.kind` looks at the last word of what has been recognized.

| Ending | Wait |
|---|---|
| Like a sentence ("~요", "~다", "~까") | 0.7 s |
| Neither | 1.3 s |
| Leading on ("~는데", "~고", a particle, a filler) | 2.6 s |

**The sound.** When the voice stops for 192 ms (`TurnPause`), `TurnModel` runs Smart Turn v3.2 on the last 8 s of the turn and gives the probability that the turn is complete. If it says complete, the wait is shortened. It is never lengthened.

**Counting from the quiet.** The phone's recognizer delivers the last word of a sentence 1.3 to 1.6 s after the user stops. Waiting for those words costs that much. So the app hears the quiet itself and asks the recognizer to finish (`TurnEnd.peek`): at once when the model is sure and words have come, after 0.55 s otherwise. The words then arrive within about 0.2 s.

**After the end.** For 2.5 s the detector still listens for the user going on (`armWait`). Your code can then join the new words to the turn it just sent, instead of answering half a sentence.

**Holding words that lead on.** A turn ended at the pause ends early so that the real last word can be read. That word says how long a quiet the turn needs, and `TurnHold` gives what is left of it: a turn that ends "~는데" 0.55 s into the quiet is held about two more seconds while the detector listens on, and a finished sentence the model was sure of is not held at all.

The wiring in the app, shortened:

```kotlin
val pipe = ParcelFileDescriptor.createPipe()
vad.feed(pipe[1], pre)                                   // the kept sound first, then the live frames
speech.start(id, "ko-KR", interim = true, talk = true, source = pipe[0])
speech.onDone = { stopVad() }
vad.onTurnPause = { heard ->                             // the voice stopped for 192 ms
    turnModel.ask(heard) { p, ms -> speech.pauseVerdict(p, ms) }
}
vad.onTurnSpeech = { turnModel.cancel(); speech.pauseVoid() }   // the user spoke again: the answer is void
vad.watchTurn(pre)
```

## 5. Your code

The smallest version is the demo (`demo/src/main/kotlin/woorung/call/demo/DemoActivity.kt`): it holds and joins words, asks for an answer and reads it sentence by sentence. The app's own loop is not in this repository. In the app a WebView page receives the events above, sends the words to a server that keeps one LLM session open for the whole call, and receives the answer sentence by sentence. Three things that page does are worth copying:

- It sends the words the moment the turn ends and shows them on the screen before the answer comes.
- When the user goes on after a turn's end, it joins the words and drops the answer that was being written.
- It tells the LLM how far the reading got when the user cut in, so the LLM knows what was actually heard.

## 6. Reading

`Voice` reads with the phone's own TTS engine, or hands the sentence to `Supertonic`, which makes the sound on the phone. Both emit on the channel `tts`: `start`, `end`, `error` for each sentence id.

Sentences are queued one after another so there is no gap between them. `Supertonic` makes the next sentence while the one before is playing.

During a call the phone is in communication mode. `CallAudio` picks the output before every reading (`CallOut`: a headset the user wears first, then the loudspeaker, never the earpiece by accident) and does not change any volume.

If the phone's TTS engine stops taking sentences, `Voice` makes the engine again once and lets the sentence wait for it (`TtsHeal`).

## When other sound happens

- A real phone call rings or is answered: the call rests, and the app gives back its audio mode and output choice until the phone call is over (`PhoneCall`, `CallAudio.yieldToPhone`).
- Another app starts playing (a video, music): the detector would hear it as speech and open turns that give no words. The call rests while that sound plays (`OtherSound`).
