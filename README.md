# Android Voice Agent Kit

From Woorung (우렁). The parts of an Android app that let you talk with an LLM the way you talk on the phone. You speak, it answers aloud, and you can cut in while it is still talking. Everything that listens and speaks runs on the phone. There is no speech server and no paid speech API.

This code comes out of [Woorung (우렁)](#where-this-comes-from), where it has been in daily use since December 2026. It is published as building blocks with their tests, and a one-screen demo that wires them into a call. It is not a framework.

한국어 설명은 [README.ko.md](README.ko.md)에 있습니다.

## What it does

| Job | How | Where it runs |
|---|---|---|
| Hearing the user | One microphone for the whole call, opened with echo cancelling | Phone |
| Voice detection and cutting in | Silero VAD every 32 ms, with a gate that tells the user's voice from the app's own echo | Phone |
| Words | The phone's own speech recognizer, fed from the app's microphone | Phone |
| Knowing the turn is over | The last word of the Korean sentence, plus the Smart Turn model at every pause | Phone |
| Speaking | The phone's own TTS, or Supertonic 3 run on the phone | Phone |
| The answer | Your LLM. Not part of this repository | Wherever you like |

The pieces, each of which can be used alone:

- **Cutting in without losing the first word.** The detector keeps the last four seconds of sound. When the user cuts in, the recognizer is given the sound from just before the voice began, so the first syllable is there (`Vad.kt`, `PreRoll.kt`, `ListenPre.kt`, `BargeGate.kt`).
- **Ending a turn at the pause.** Android's recognizer hands over the last word of a sentence 1.3 to 1.6 s after the user stops. The app hears the quiet itself, asks Smart Turn, and tells the recognizer to finish. The words then arrive in 0.13 to 0.22 s (`Speech.kt`, `TurnPause.kt`, `TurnModel.kt`, `TurnMel.kt`, `TurnEnd.kt`).
- **Not answering half a sentence.** A turn that ends on words that lead on is held for the rest of the quiet its last word needs, while the app keeps listening. If the user goes on, the new words are joined to it (`TurnHold.kt`, `ListenPre.kt`).
- **A Korean end-of-sentence rule** that tells "~요" (finished) from "~는데" (more is coming), with 79 shared test cases (`TurnEnd.kt`, `tests/turn-end-cases.txt`).
- **A phone voice that reconnects itself.** Android's TTS engine is another app. When the phone updates or stops it, every sentence fails without a sound. A failed sentence now makes the engine again and waits for it (`Voice.kt`, `TtsHeal.kt`).
- **Call audio that goes to the right place.** Which output a call's reading uses, why a media-only Bluetooth device must not count as a headset, and what to do when a real phone call comes in or another app starts playing (`CallAudio.kt`, `CallOut.kt`, `PhoneCall.kt`, `OtherSound.kt`).
- **Supertonic 3 in Kotlin.** Text to speech on the phone with ONNX Runtime, sentence by sentence so a long answer has no gap (`Supertonic.kt`). The model is downloaded by the user, not shipped here.
- **The pitch of the last words.** Whether a sentence ended going up or down, for telling "비가 와요?" from "비가 와요." when the words are the same. Measured, switched off in the app for now (`Pitch.kt`, `js/pitch-end.js`).

## Try the demo

`demo` is one screen that wires the parts into a call. By default it says back what you said. That needs no network and no key, so you hear the listening, the end of a turn and the cutting in by themselves. Give it the address of an OpenAI-compatible server (a local Ollama, for one) and it talks with that model instead. What you say then goes to that address and nowhere else.

```
./gradlew :demo:assembleDebug     # demo/build/outputs/apk/debug/demo-debug.apk, about 19 MB, arm64
```

The lower half of the screen shows the numbers each turn leaves: how long you had been quiet when the turn ended, what Smart Turn said, whether the words were held, and how long after the end the first sound came.

It has been run on one phone (Android 16) with the echo: turns ended at the pause, a turn that stopped on "~는데" was held and joined to what came next, and a reading was cut into. After the call's first reading (0.8 s), the echo's first sound came 0.16 to 0.25 s after the end of the turn, in four turns. That is how long the phone's own voice takes to start; an LLM's time comes on top of it. The LLM client is tested against a stand-in server on the build computer (`BrainTest`) and has not been run against a real model from a phone.

## What has been measured

All of it on one Android phone in real calls, 13 and 14 December 2026, 137 answered turns, using the phone's own recognizer and voice.

| What | Value |
|---|---|
| From the user going quiet to the turn being taken as ended | median 0.64 s, 90th percentile 0.71 s |
| The same, when Smart Turn was sure (81 turns) | median 0.48 s |
| The same, when it was not sure (48 turns) | median 0.70 s |
| One run of Smart Turn v3.2 on the phone | median 124 ms, 90th percentile 157 ms |
| Answers read aloud | 137 of 137 |

From the user going quiet to the first sound of the answer took a median of 3.3 s in those calls. About 1.5 s of that was the LLM writing its first words and the rest was the network and the reading starting. Those parts are outside this repository, and a faster model or a closer server moves that number more than anything here does.

On recordings:

- The pitch steps agree with `librosa.pyin` within 2 semitones on 888 of 973 voiced windows of one speaker's recording.
- Before a fix on 11 December, sound with its low end cut off (as a call microphone does) made 6 to 10 windows in 100 read an octave too high. After it, 0.6 to 2.2 in 100.
- On recordings of one synthetic Korean voice (300 sentences of each kind), "the end is higher than the sentence" caught about 3 in 10 questions said with a statement's words while marking 2% of statements wrongly. That is why the question mark is still off.

How these are counted, and the names of the numbers, are in [docs/numbers.md](docs/numbers.md).

## What is not here

- **The app's own call loop.** In the app a WebView page decides when to send the words, joins a turn the user went on with, queues the reading and tells the LLM how far a reading got when it was cut off. The demo does the first three in a small Kotlin loop (`DemoActivity.kt`); the page itself is not here. The events it exchanges with these classes are described in [docs/how-a-turn-flows.md](docs/how-a-turn-flows.md).
- **The LLM, the server and the connection** between phone and server.
- **Languages other than Korean** for the end-of-sentence rule. Smart Turn, the detector and the pitch steps do not depend on the language.
- **iOS.** Nothing here has been built or measured on iOS. The `core` module has no Android in it (only `PreRoll.kt` uses two Java classes), so it can be built for iOS with Kotlin Multiplatform or ported to Swift, and the two models are plain ONNX files. The `android` half (microphone, recognizer, voices, audio routing) needs an iOS counterpart. If you try it, a pull request or a note on how late the recognizer is with the last word would help.

## Build and test

```
./gradlew :core:test                      # plain Kotlin, no Android SDK needed
./gradlew :android:assembleDebug :android:testDebugUnitTest   # needs the Android SDK (compileSdk 36, minSdk 29)
./gradlew :demo:assembleDebug :demo:testDebugUnitTest         # the demo app and its tests
node js/test.js                           # the pitch steps in JavaScript
```

`core` is plain Kotlin with 72 tests. `android` holds the classes that touch the microphone, the recognizer, the voices and the audio routing, with 13 more tests. `demo` has 4 for its LLM client.

## What this is, and is not

This repository is the phone side of a voice call and nothing else: hearing, knowing the turn is over, speaking and being cut in on, all on the device. There is no speech server and no LLM in it; the answer comes from whatever model you connect.

## Where this comes from

Woorung (우렁) is an app by MKLABS in which AI staff do the work of someone running a small business. Its personal assistant can be talked to like a phone call, and these are that call's parts. The rest of Woorung is not open source.

More about Woorung, an AI team that grows as it works: https://woorung.mklabs.kr/en/

What was learned the hard way while building it is in [docs/lessons.md](docs/lessons.md). That file may be the most useful thing here.

## Licence

Apache-2.0. Third-party parts and their licences are listed in [NOTICE](NOTICE): Silero VAD (MIT), Smart Turn v3.2 (BSD-2-Clause), ONNX Runtime (MIT). `TurnMel.kt` follows Pipecat's feature code (BSD-2-Clause, with portions under Apache-2.0) and `Supertonic.kt` follows Supertone's sample code (MIT); their licence texts are in [licenses/](licenses/). The Supertonic 3 model has its own licence (OpenRAIL-M) and is not included.
