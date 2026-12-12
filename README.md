# Advance Media Player (Android / Kotlin)

An accessible, TalkBack & Jieshuo-friendly Android Audio & Video Player built in Kotlin with:

- **Home Tab**: Quick grid (`Favorites`, `Playlists`, `Editor`, `AI`, `Online Stream`), `Pinned List`, `Recently Played`, `Home Mini Player`, and `Play Last Played Track`.
- **Audio & Video Folders**: Smart device media scanner, Search, Sort By (`Newest`, `Oldest`, `A-Z`, `Z-A`, `Largest`, `Smallest`), Multi-Select Selection Mode, Copy/Move/Rename/Details/Share/Open With, and 5-second Undo Delete banner.
- **Dedicated Player Screen**: Exact accessible layout (`Navigate up`, Song Title, `More Options`, `Speed/Pitch`, `Add/Remove Favorites`, `Equalizer`, `A-B Loop`, `Background Play`, `Ask AI`, `Voice Command`, `Change Orientation`, SeekBar, `Previous`, `Rewind`, `Play/Pause`, `Replay`, `Forward`, `Next`).
- **Equalizer & DSP Engine**: 21 Equalizer Presets, 21 Voice Changer Presets, 37 Audio Effects (with realtime PCM reverb/echo engine), 17 synthesized Background Effects, 14 Customize sliders + hardware EQ bands, `Auto Pan`, `Apply All`, and `Reset`.
- **Online Stream**: YouTube / TikTok / Cobalt / Direct URL resolver, Audio & Video streaming, Download Manager, Saved Links, and Online Settings.
- **AI Assistant, Live Mode & Voice Commands**: 5 AI Providers (`Google Gemini`, `Groq`, `OpenRouter`, `OpenAI`, `xAI Grok`) + `Auto` mode, Audio/Video attachments up to 1 GB, `Live Mode` with silent-mode-safe custom chimes and microphone-only hardware AEC barge-in, and offline/online Personal Assistant controls.

## Automatic APK Build

Every push to `main` automatically triggers **GitHub Actions** (`.github/workflows/build.yml`) to compile the Kotlin Android app and publish the downloadable `.apk` in the **Releases** and **Actions** tabs.
