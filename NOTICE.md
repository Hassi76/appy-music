# Notices

Appy Music is free software under the GNU General Public License v3.0. See [LICENSE](LICENSE).

**desktop/** is a modified version of [BitChord for PC](https://github.com/TeamBitChord/BitChord-PC) (commit 36bc8d4), (c) Kushagra Singh and contributors, GPL-3.0. What was changed is listed in `desktop/NOTICE.md`. Its Automix is based on AutoMix by David Finnegan (AGPL-3.0); see `desktop/app/src/playback/automix/NOTICE.md`.

**android/** is its own app and contains:

| Part | From | Licence |
|---|---|---|
| Automix engine and lyrics providers | [BitChord](https://github.com/TeamBitChord/BitChord), Kushagra Singh | GPL-3.0 |
| Parts of the Automix engine | Orchard, SFG545 | AGPL-3.0 |
| Liquid glass | [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass), Kyant, and am-glass, dmitthedazed | Apache-2.0 |
| Glass measurements | Dimitry Kozlov | MIT |
| Oil lens effect | after Travis Fischer | MIT |
| YouTube Music access | [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) | GPL-3.0 |
| Beat and vocal models | Beat This! and open-unmix | MIT |
| Typeface | Inter | OFL-1.1 |

**ios/** is its own app. Its Automix engine is compiled from the files in **android/**, under the same licences, and it adds:

| Part | From | Licence |
|---|---|---|
| YouTube Music sound | [YouTubeKit](https://github.com/alexeichhorn/YouTubeKit), Alexander Eichhorn | MIT |
| Running the beat and vocal models | [ONNX Runtime](https://github.com/microsoft/onnxruntime), Microsoft | MIT |

Parts under the AGPL-3.0 are combined with GPL-3.0 code as section 13 of both licences allows, and stay under the AGPL-3.0.
