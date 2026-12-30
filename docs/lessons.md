# What we learned the hard way

Each of these cost at least a day. They are in the order we met them.

## Listening

**1. Do not let the recognizer open the microphone.** Android's recognizer opens the microphone anew for every turn. While it opens, nobody is listening, so the first word of the turn is lost, and the phone plays its chime every time. Keep one microphone for the whole call and feed the recognizer from it through a pipe (Android 13 and later).

**2. Keep the sound from before the voice began.** A detector needs about 0.3 s of speech before it is sure. If the recognizer starts at that moment, the first syllable is gone. Keep a few seconds of sound and hand over the part from just before the run began.

**3. The app hears itself.** With the loudspeaker on, a voice detector takes the app's own reading for the user and the reading cuts itself off. Opening the microphone as voice communication and playing the reading as voice communication gives the echo canceller its reference. That was not enough on our phone, so a frame also has to be clearly louder than the echo the reading makes at the microphone.

**4. Another app's sound is not the user.** A video playing in the background opened ten turns in three minutes, none of which gave any words. While another app plays, the call rests.

**5. A real phone call wins.** When the phone rings during a call with the assistant, give back the audio mode and the output choice and stop reading and listening until it is over. Otherwise both calls come out loud at once.

## Knowing the turn is over

**6. The recognizer is late with the last word.** On our phone the last word of a sentence arrives 1.3 to 1.6 s after the user stops, and everything arrives within about 0.2 s once the recognizer is asked to finish. So the end of a turn has to be decided from the sound, and the recognizer told to finish.

**7. Words alone wait too long.** A Korean sentence that ends in "~는데" usually goes on, so the word rule waits 2.6 s. Often the user had finished. A small model that listens to the pause shortens the wait when it is sure. We let it shorten and never lengthen, so a wrong answer from the model costs nothing over the word rule.

**8. A turn that ended too early can be mended.** For 2.5 s after a turn's end the detector keeps listening. If the user goes on, the new words are joined to the ones already sent and the answer in progress is dropped.

**9. Asking the recognizer for punctuation does not give you question marks.** Asked for punctuation, the phone's recognizer wrote marks inside a sentence and never at its end, because it writes the end mark only when it ends the turn by itself, and we end it at the pause. Whether "비가 와요" was a question cannot be read from the words. Only the sound can tell.

## Pitch

**10. Thresholds from a synthetic voice do not carry over to a person.** We set the first "this was a question" thresholds on a thousand recordings of a made voice. A real speaker's question rose by a whole octave, far above them, and the same speaker's plain statements ended 4 to 5 semitones up, which those thresholds would have marked as questions. Get the speaker's own sentences, said both ways, before setting anything.

**11. A call microphone cuts the low end, and a pitch tracker then reads an octave too high.** With the lowest tone of a low voice gone, the autocorrelation peak at half the period comes within 85% of the true one. Taking "the first peak above 85% of the top" read the falling end of a statement as a jump up of twelve semitones: exactly what a question looks like. Raising that to 95% removed it without adding errors the other way.

## Speaking

**12. The phone's TTS engine is another app, and it can go away.** When the phone updates or stops it while your app stays open, the engine offers no voices and takes no sentence. Every sentence fails at once, without a sound, and nothing on the screen says so. A whole call went by like that. Make the engine again when a sentence fails, once, and say so on the screen if that does not help.

**13. A Bluetooth device that only plays music is not a headset.** Counting it as one kept the loudspeaker off, and since a call's sound does not go to such a device, the reading came out of the earpiece, very quiet. Choose among the outputs the phone offers for a call.

**14. Going off the screen shakes the audio settings.** After the app had been behind another one, the output had gone back to the earpiece. Check the output before every reading.

**15. Do not change the user's volume.** A quiet reading had a cause each time (the wrong output, the wrong stream). Raising the volume would have hidden it.

## Working method

**16. Keep the rules out of Android.** The gate, the pauses, the word rule, the pitch steps and the reconnect rule are plain Kotlin with no Android import, so they run in a unit test on any computer. The Android classes only carry sound and events to and from them.

**17. Send numbers home, never sound.** Every turn leaves a row of numbers: how long the quiet was, what the model said, where the reading went, how loud it was. Almost every fault above was found by reading those rows, and none needed the sound to leave the phone.

**18. Do not fill a gap with a filler.** A "one moment" sound or a made-up progress bar hides a fault and makes the next one harder to find. Measure where the time goes and fix that.

**19. "The reading ended" can arrive before "the user cut in".** When the app stops the voice itself, the two events race. Code that leans on their order will be wrong once in a while. Order them by time.
