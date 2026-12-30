# The numbers a call leaves

Every turn leaves numbers, and only numbers: no words and no sound. They are how each fault in [lessons.md](lessons.md) was found. This page says what the classes report and how the figures in the README were counted.

## What the classes report

### With a turn's end (`Speech`, channel `sr`)

| Number | Meaning | How to read it |
|---|---|---|
| `end.quiet` | ms of quiet before the turn's end as the recognizer saw it | |
| `end.wait` | the wait that was applied (ms) | 300 to 2600, by the word rule and the model |
| `end.p` | the turn model's answer, 0 to 100 (−1: never asked) | 50 or more counts as "complete" |
| `end.mt` | how long the model ran (ms) | about 0.12 s on our phone |
| `model.n`, `max`, `gap` | times the model was asked in the turn, its highest answer, ms from its last answer to the end | a large gap means the last answer was about a pause in the middle |
| `pause.sil` | the turn was ended at a pause: ms the user had been quiet | the delay the end-of-turn decision adds |
| `armed.ms` | the app listens on for this long after the end | |

### The pitch of the last words (`Pitch`, sent as `shape`)

Tenths of a semitone, measured over the last 2.5 s at every pause of a turn.

| Number | Meaning |
|---|---|
| `hi` | the end against the sentence's own middle pitch |
| `ri` | the end against what came just before it |
| `sl` | the slope of the last 150 ms, per 100 ms |
| `vo` | ms of voiced sound that was read. Under 200, do not trust the rest |
| `bh`, `eh` | the sentence's middle pitch and its end's, in Hz |
| `gq` | ms of sound after the last window that was read. A pause's own quiet is about 200; much more means the end of the voice was not read |

One speaker's recording, five sentences said as statements and the same five as questions: statements gave `hi` −50 to 47 and `ri` −36 to 44; questions gave `hi` 100 to 131 and `ri` 132 to 153.

### Cutting in (`BargeGate.Stat`)

| Number | Meaning |
|---|---|
| `barges` | cut-ins taken |
| `blocked` | runs the model called speech that were not louder than the echo |
| `peakDb`, `baseDb` | the level of the last such run and the echo's level |
| `prob` | the model's probability at that moment |

A cut-in that is refused shows up as `blocked` going up. A reading that cuts itself off shows up as `barges` with nobody speaking.

### Reading (`Voice.healStat`, `Supertonic` `stat`)

| Number | Meaning |
|---|---|
| failed sentences | sentences the phone's voice could not read even after its engine was made again |
| why | 1 the engine did not start, 2 it offers no voice, 3 it did not take the sentence, 4 its service failed while reading |
| engines made again | how often a failed sentence made the engine again |
| read by the other voice | sentences Supertonic read in the phone voice's place |
| `n`, `chars`, `makeMs`, `audioMs` | Supertonic: sentences, letters, time to make them, length of the sound |
| `firstMs` | the longest wait for a sentence's first sound |
| `dry`, `under` | gaps between sentences, buffer underruns |

### The call's sound (`CallAudio.levels`)

The volume stream, the volume and its maximum, and the kind of output (2 loudspeaker, 7 Bluetooth call audio, 3 and 4 wired, 1 earpiece). An earpiece in a hands-free call is the fault of lesson 13.

## How the README's figures were counted

- **Calls:** one Android phone, 13 and 14 December 2026, 149 turn rows of which 137 had an answer.
- **Quiet to the turn's end:** `pause.sil` of the 129 turns that were ended at a pause. Median 641 ms, 90th percentile 710 ms. Split by `end.p`: 50 or more (81 turns) median 475 ms, under 50 (48 turns) median 695 ms.
- **Smart Turn's run time:** `end.mt` of 131 turns. Median 124 ms, 90th percentile 157 ms.
- **Quiet to first sound:** `pause.sil` plus the time from sending the words to the first sound. Median 3.27 s, 90th percentile 4.87 s. The LLM's first words took a median of 1.53 s of that.
- **Pitch against `librosa.pyin`:** one 31 s recording, 973 windows that pyin called voiced; 888 within 2 semitones, 6 an octave low, 0 an octave high, 6 otherwise off, 73 not read by our gates.
- **Octave errors with the low end cut:** the same recording through a 200 Hz high-pass and through a 300 to 3400 Hz band. Windows read an octave high: 63 and 99 before the fix, 6 and 21 after.
- **Questions on a synthetic voice:** `node js/pitch-eval.js <folder>` on recordings with known sentences, 300 of each kind.

The medians are of one phone and one user. Expect other phones to differ, above all in how late the recognizer is.
