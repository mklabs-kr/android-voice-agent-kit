# Changelog

## Unreleased

- NOTICE corrected: `TurnMel.kt` follows Pipecat's feature code (BSD-2-Clause, with portions from Hugging Face Transformers under Apache-2.0) and `Supertonic.kt` follows Supertone's sample code (MIT). Both licence texts are in `licenses/`.
- Comments say what the code does and why, without the app's version numbers and dates. No code changed.

## 0.1.0 (2026-12-15)

The first public copy, made from the Woorung Android app's source as of app 0.1.55. The repository is named `android-voice-agent-kit`; the code's package is `woorung.call`.

- `core`: the rules of a turn in plain Kotlin with their tests (cut-in gate, kept sound, pauses, the Korean end-of-sentence rule, Smart Turn's input features, the pitch of the last words, the TTS reconnect rule, call output choice, a real phone call, another app's sound).
- `android`: the microphone loop with Silero VAD, the Smart Turn runner, the recognizer wrapper, the phone voice with its reconnect, the call's audio routing, and Supertonic 3 in Kotlin. They compile as a library.
- `js`: the pitch steps in JavaScript and the tool that measures them on recordings.
- `demo`: one screen that wires the parts into a call. It says back what you said, or talks with the OpenAI-compatible server you point it at. Run on one phone (Android 16) with the echo: turns ended at the pause, a held turn was joined to what came next, and a reading was cut into.

What differs from the app:

- The package is `woorung.call`.
- `KeepAlive` stands in for the app's conversation service.
- `TurnHold` is new here: when to hand an ended turn's words on and when to hold them. In the app that rule is JavaScript in the page; this is the same rule and numbers in Kotlin.
- `Supertonic.kt` and `Voice.kt` are without a second on-device voice that the app is still trying out.
- The shared end-of-turn test cases have nineteen lines reworded.
- Comments no longer quote the app's first user.

Not included: the app's page-side call loop (the demo has a small Kotlin one), the server, the connection between them, live interpreting, and the rest of the app.
