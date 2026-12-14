# WAYNCYPHER v2.4 Pro (Full Offline AI Suite) – Android Studio Project

## v2.4 Pro Offline AI Suite
1. **4-Stem DJ & Practice Mixer (`AiStemEngine.kt` + `AiProSuite.kt`)**: Extracts synchronized **Vocals, Drums, Bass & Instruments** stems offline and opens a real-time 4-track DJ Mixer (`StemMixerDialog`) with independent **Mute**, **Solo**, **0–150% Volume sliders**, and custom **Remix `.m4a` Export**.
2. **Offline AI Lyrics & Video Subtitle Generator (`AiTranscriber` via Wav2Vec2 ONNX)**: Uses quantized `wav2vec2_asr.onnx` on-device (download once in-app or drop into `app/src/main/assets/models/wav2vec2_asr.onnx`) to transcribe songs into synced `.lrc` lyrics and auto-generate & attach `.srt` subtitles inside the Video Player.
3. **AI Mic Noise Cancellation (`MicEngine.kt`)**: Real-time adaptive noise-floor Wiener spectral suppressor + 85 Hz rumble filter + vocal presence clarifier right inside the Live Mic tab.
4. **AI Auto-DJ — BPM, Key & Mood Detection (`AiTrackAnalyzer`)**: Instant offline tempo detection, 12-bin Chroma + Camelot Wheel key detection (e.g. `124 BPM • Am (8A)`), Mood classification, and one-tap **Harmonic Auto-DJ Mix** queue ordering.
5. **Live AI Clarity Upscaler & HD Audio Restorer (`Dsp.kt` + `AiAudioRestorer`)**: Real-time harmonic high-frequency reconstruction knob (`0–100%`) plus one-tap offline file restoration removing hum/hiss and mastering dull recordings or MP3s to crisp `.m4a`.

## v2.3 Pro Offline AI Stem Separation
- **True Neural Vocal & Instrumental Separation Inside the APK (`AiStemEngine.kt`, ONNX Runtime Android 1.20.0)**: Full on-device MDX-Net inference (`n_fft=7680`, `hop=1024`, `dim_f=3072`, `dim_t=256`, exact mixed-radix FFT/iFFT + overlap-add reconstruction + MediaCodec M4A encode/decode).
- **Zero-Internet or One-Time Setup**:
  - **Bake right inside APK (100% offline immediately)**: Drop `Kim_Vocal_2.onnx` into `app/src/main/assets/models/Kim_Vocal_2.onnx` before building the APK in Android Studio.
  - **Or keep APK lightweight (~20 MB)**: Download `Kim_Vocal_2.onnx` once inside Sound Studio / Player → **AI Stems**, or import any local `.onnx` MDX-Net file offline from storage.

## v2.2 Pro Upgrades

## v2.2 Pro Upgrades
- **Offline Embedded Lyrics Scanner & LRCLIB Downloader (`Core.kt`, `Screens.kt`, `Music.kt`)**: Scans MP3 (ID3v2 `USLT` / `SYLT` synced / `TXXX`), M4A/MP4 (`©lyr`), FLAC, and OGG/Opus Vorbis comments completely offline and saves `.lrc` / `.txt` caches locally, plus optional on-demand or batch **LRCLIB** (`https://lrclib.net/api`) fetch & search.
- **Audio-Reactive Animated Playing Themes (`UiCommon.kt`, `Theme.kt`, `Music.kt`)**: 5 live visualizer backgrounds (**Cosmic Drift**, **Pulse Rings**, **Spectrum Wave**, **Vinyl Glow**, and **Calm Fade**) synced in real time to live 24-band DSP bass/mid levels and beat pulses.
- **Enhanced Video Player Popup & PiP (`VideoActivity.kt`, `wayn_player_view.xml`)**: Upgradeable Android system PiP with 4-action `RemoteAction` controls (-10s, Play/Pause, +10s, Next) and smooth `sourceRectHint` transitions, plus an **In-App Draggable & Resizable Mini-Popup Workspace** with live Up Next queue, Mirror Flip, Mute, A-B Loop, and Video Sleep Timer.

## v2.1 Pro Features (Included)

Open the `W/` folder in Android Studio (Koala+ / JDK 17). Configured with AGP 8.5.2, Kotlin 1.9.24, Gradle 8.7, Jetpack Compose (BOM 2024.06.00), Coil 2.6.0, Media3 1.3.1, and R8 release minification.

- **Gapless Playback & Equal-Power Song Crossfade (1–12s) + ReplayGain Leveling**: Smooth dual-player DJ fade between tracks in `PlaybackService`, plus ID3v2 `REPLAYGAIN_TRACK_GAIN` parsing and adaptive EBU loudness leveling in `Dsp.kt`.
- **Audio Trimmer & Ringtone Cutter (`Trimmer.kt`)**: Lossless M4A/AAC cut or MediaCodec decode-to-AAC export for MP3/WAV/FLAC/OGG, live segment preview, clip export, and one-tap Phone Ringtone / Notification assignment.
- **Car Mode & Bluetooth / Wired Auto-Play (`Screens.kt`, `PlaybackService.kt`)**: Oversized high-contrast driving UI (screen kept awake) plus automatic playback resume when Bluetooth or wired headphones connect.
- **Audio & Video Bookmarks + Continue Listening / Watching**: Drop timestamp bookmarks in Music and Video players and resume active songs and movies directly from the top of Home.
- **Full Backup & Restore (`BackupIo`)**: Export and restore playlists, favorites, bookmarks, custom EQ presets, device EQ profiles, theme, and playback settings via a single `.json` file.

## v2.0 Core Pro Upgrades
- Universal Mono / Stereo / 5.1 / 7.1 surround & Float PCM DSP + 24-band Goertzel spectrum analyzer, headphone crossfeed, night compressor, custom EQ presets, and Bluetooth/Wired/Speaker auto-EQ.
- Persistent playback queue & position restore, editable Up Next queue, M3U/M3U8 import & export, ID3 `USLT` lyrics extraction with `±0.5s` sync offset, home-screen mini-widget, hardware AAC mic recording with Pause/Resume/AEC/NS/dBFS meter, and Pro Video PiP + Touch Lock + Hold-for-2x + Frame Screenshot + Audio/Subtitle tracks.


## Build APK From Your Phone (GitHub Actions Cloud Build — No PC Needed)
Included at `.github/workflows/build-apk.yml`:
1. Create a new repository on GitHub (e.g., `wayncypher-android`) and upload all files **inside `W/`** (make sure `.github/workflows/build-apk.yml` is in the repo root).
2. GitHub automatically starts **Build WAYNCYPHER APK** in the **Actions** tab on every push.
3. Or open **Actions -> Build WAYNCYPHER APK -> Run workflow** from your phone browser:
   - Choose `both`, `release`, or `debug`.
   - Optionally toggle **Bundle offline AI ONNX models (~160 MB) inside APK** to bake both `Kim_Vocal_2.onnx` and `wav2vec2_asr.onnx` directly into the APK during the cloud build.
4. When the green checkmark finishes (~3–5 minutes), tap **Releases** in your repository to download `WAYNCYPHER-v2.4-release.apk` directly onto your phone and install it (or download from **Actions -> Artifacts**).
