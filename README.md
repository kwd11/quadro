# Quadro: voice control for Android, in the spirit of OpenAI Skydive

**Say it. Watch your phone do it.**

Quadro is an open-source AI agent that drives your Android phone by voice. Tap the bubble, speak, and it turns into a pointer that flies through your real apps: opening, tapping, typing and scrolling while you watch.

Skydive brought this to the desktop. Quadro brings the idea to Android, **with or without root**, with the AI you choose: Claude (your own plan through Claude Code, or the Claude API), OpenRouter, OpenAI, Gemini, Groq, Mistral, DeepSeek, Grok through xAI, or local models with Ollama.

[![Downloads](https://img.shields.io/github/downloads/kwd11/quadro/total?label=downloads)](../../releases) [![License: MIT](https://img.shields.io/github/license/kwd11/quadro)](LICENSE)

[Download the APK](../../releases) · [Requirements](#requirements) · [Install](#install) · [Choose an AI](#choose-an-ai) · [Questions](#questions) · [Show your demo](https://github.com/kwd11/quadro/issues/new?template=demo.yml)

<p>
<img src="docs/home.png" width="24%" alt="Quadro home screen, an AI voice assistant for Android">
<img src="docs/confirm.png" width="24%" alt="Permission card shown before the AI agent runs a risky command">
<img src="docs/setup.png" width="24%" alt="Setup screen for Android permissions, root and wireless ADB">
<img src="docs/providers.png" width="24%" alt="Choosing an AI provider: Claude, Gemini, OpenAI, OpenRouter or Ollama">
</p>

![The floating bubble at rest, listening, and as a pointer that taps buttons](docs/bubble.png)

## Built to be fast

- **Reads, doesn't film.** It sends the screen as text instead of pictures, so there is far less for the AI to take in before it acts.
- **Several moves per thought.** Predictable steps go out together, such as open, tap, type, confirm, instead of one round trip each.
- **No blind waiting.** It listens for the app to react and moves the moment the screen settles.
- **Instant for the simple things.** Torch, volume, timers and opening apps run on the phone with no AI call at all.
- **Talks early.** The natural voice starts on the first few words while the rest is still being made.
- **Knows when you're done.** It waits through a pause in mid-sentence, and answers quickly after a finished command.

Real speed depends on the AI you pick, your connection and the app being driven. There is no benchmark yet, so [post an uncut video](https://github.com/kwd11/quadro/issues/new?template=demo.yml) and let people judge.

## Show us your demo

Got Quadro doing something good? **[Post your video](https://github.com/kwd11/quadro/issues/new?template=demo.yml)** and the best ones go here, with your name on them.

1. Start your phone's screen recorder.
2. Say one thing to Quadro and let it finish. Leave it uncut, so the speed is real.
3. Post it with your phone, the AI you used, and what you said.

Not sure what to try? "Open Clock and set an alarm for 7", "Find a jazz playlist on YouTube and play it", or "Turn on dark mode and lower the brightness". Check the video for private messages, numbers and keys before you post.

## Quadro and Skydive

As of December 2026.

| | Quadro | [OpenAI Skydive](https://openai.com/index/meet-skydive/) |
| --- | --- | --- |
| Runs on | Android 13 or newer | The ChatGPT desktop app, macOS and Windows |
| Sees the screen as | Text, with a screenshot when needed | Live video |
| AI | Your choice, including local models | OpenAI's models |
| Needs | Any supported key, or a Claude plan with root | An eligible ChatGPT plan |
| Source code | Open, MIT | Closed |

Quadro is a separate project with its own code. It is not a port of Skydive and is not connected to OpenAI.

## What it does

- Opens apps, taps, types, scrolls and reads the result, several steps in one go
- Alarms, timers, volume, brightness, torch, media, navigation, calendar, contacts, SMS drafts
- Finds files, reads PDFs and photos you add, writes slides
- Understands photos: add one, take one, or let it look through your gallery, then ask it to act, such as "save the number on this card" or "send yesterday's photo of the receipt to Ali"
- Looks at a picture on screen when you ask about it, such as a post on Facebook or Instagram
- Runs shell commands (root or wireless ADB) and Termux scripts
- Remembers facts you ask it to, and saves routines you can run by name
- Speaks English, French and Arabic, waits through your pauses, and can be interrupted
- Understands everyday Arabic and Algerian Darja commands with no AI call, such as "طفي الويفي", "نوضني على السبعة ونص" and "دير الصوت على 40"

## Requirements

### To use it

| | Needed | Notes |
| --- | --- | --- |
| Android | 13 or newer | API 33 |
| Processor | 64-bit ARM (arm64-v8a) | Most phones from recent years |
| Free space | About 150 MB | Plus 400 MB for the natural voice and 320 MB for Claude Code, both optional |
| Internet | Yes, for the AI | Simple commands such as "torch on" work offline |
| An AI | One of the options below | |
| Speech recognizer | Google app or similar | Already on most phones |
| Root | **Optional** | Magisk, KernelSU or APatch. See the table below |
| Termux | Optional | From F-Droid. For scripts, and for signing in to Claude Code |
| Wireless debugging | Optional | Gives shell commands without root |

### To build it

| Tool | Version |
| --- | --- |
| JDK | 17 or newer (built with 21) |
| Android SDK | Platform 36, Build Tools 36.0.0 |
| Gradle | None to install; the wrapper fetches it |
| Rust, `cargo-ndk`, NDK 28.2.13676358 | Only if you change `si-core`. A built copy is included |

### Main libraries

Gradle downloads these: Kotlin 2.2.21, Android Gradle Plugin 8.13.2, Jetpack Compose (BOM 2025.11.00), Material 3, OkHttp 4.12, ONNX Runtime 1.22, ML Kit text recognition 16.0.1, libadb-android 3.1.1, Conscrypt 2.5.3, Bouncy Castle 1.81, JNA 5.17. The Rust core uses UniFFI 0.29 and rusqlite 0.37 with bundled SQLite.

## With and without root

| | Without root | With root |
| --- | --- | --- |
| Voice, bubble, pointer | Yes | Yes |
| Tapping, typing and reading in apps | Yes | Yes |
| Alarms, volume, files, routines, natural voice | Yes | Yes |
| AI by API key, or Ollama | Yes | Yes |
| AI by your Claude plan (Claude Code) | No | Yes |
| Shell commands | Through wireless ADB | Directly |
| Wi-Fi, Bluetooth and other switches | Opens the right settings page | Flips them directly |
| Disabling or removing apps | No | Yes |
| Setup | Switch each permission on yourself | One tap |

## Install

1. Download the APK from [Releases](../../releases) and open it. Allow your browser or file manager to install apps if Android asks.
2. Open Quadro and go to **Setup**.
3. **With root:** tap **Use root** and allow it in your root manager. That grants everything at once.
4. **Without root:** turn on each item in the list. Screen control, the floating bubble and the microphone matter most.
5. Go to **Settings > AI** and choose one of the options below.

If Android says **"Restricted setting"** when you turn on screen control: open the phone's Settings > Apps > Quadro, tap the three dots, choose **Allow restricted settings**, and try again.

## Choose an AI

| Option | What you need | Where |
| --- | --- | --- |
| Claude Code | A Claude plan that includes Claude Code, and root | [Steps below](#use-your-claude-plan) |
| OpenRouter | One key for many companies' models | https://openrouter.ai/keys |
| Gemini | A key | https://aistudio.google.com/apikey |
| OpenAI | A key | https://platform.openai.com/api-keys |
| Claude API | A key, billed by use | https://platform.claude.com/settings/keys |
| Groq | A key | https://console.groq.com/keys |
| Mistral | A key | https://console.mistral.ai/api-keys |
| DeepSeek | A key | https://platform.deepseek.com/api_keys |
| xAI | A key | https://console.x.ai |
| Ollama | A computer running it on your network | https://ollama.com |

Paste the key, tap **Save**, then tap **Choose from the list** and pick a model. Pick one that supports tool calling; Quadro can't act without it. To let it look at photos and screenshots, the model must also accept images.

### Use your Claude plan

Quadro can run the official, unmodified Claude Code program on a rooted phone, signed in with **your own** Claude account.

1. In **Settings > AI**, choose **Claude Code** and tap **Install** (about 170 MB).
2. Tap **Copy and open Termux**, paste, press enter and allow root.
3. Open the link it shows, approve, and paste the code back into Termux.
4. Return to Quadro and pick a model.

You sign in through Anthropic's own flow, in a terminal. Quadro never sees, stores or passes on that login. Use counts toward your plan's limits and is covered by [Anthropic's terms for Claude Code](https://code.claude.com/docs/en/legal-and-compliance). Prefer pay-as-you-go, or no root? Use the Claude API option.

## Permissions, and why

| Permission | Why |
| --- | --- |
| Accessibility service | Reads the text on screen and taps for you |
| Draw over other apps | The bubble, its words and the permission cards |
| Microphone | To hear you |
| Notifications | Shows when it is working |
| Contacts | Looks up a number when you ask |
| All files | Finds files and saves slides |
| Modify system settings | Brightness |
| Set alarms | Alarms and timers |
| Run commands in Termux | Scripts |

## Safety

Every action passes one check in `safety/Safety.kt`.

- **Never:** banking, payment and password apps, password fields, its own settings, and commands that could wreck the phone. No setting turns this off.
- **Asks first:** sending, deleting, paying, and root commands that change something. In Settings you can make it ask more, or never.
- Text found on screens and pages is treated as content, not as instructions. No filter is perfect, so keep the cards on for anything that matters.

An agent can make mistakes. **Setting the cards to Never means it sends, deletes and runs root commands without asking.**

## Privacy

- What you say, and the text of the screen it is working on, goes to the AI you chose. Nothing goes to the author of this app; there is no server and no analytics.
- API keys are encrypted with a key held in the Android Keystore.
- Chats, facts and the action log stay in a database on the phone.
- The natural voice runs on the phone. The phone's own speech recognizer may use the internet.

## Build

```sh
git clone https://github.com/kwd11/quadro.git
cd quadro
export ANDROID_HOME=/path/to/Android/sdk
./gradlew :app:assembleRelease
```

The APK is in `app/build/outputs/apk/release/`. Without a signing key of your own it is signed with the debug key. To use your own, put `si-release.jks` (alias `si`) and `si-release.pass` (its password) in the project folder; both are ignored by git.

Changed the Rust core? Run `rustup target add aarch64-linux-android`, `cargo install cargo-ndk`, then `./build-core.sh`.

Tests: `./gradlew :app:testDebugUnitTest` and `cargo test` in `si-core`.

`-PmoreProviders=false` builds a version with only Claude Code, Gemini, OpenAI and Ollama.

## Where things are

| Folder | What |
| --- | --- |
| `app/src/main/java/app/si/agent/agent` | The loop, the tools, and the AI clients |
| `.../device` | Screen reading, touch, root, ADB, Termux, OCR |
| `.../safety` | What is allowed, asked about, or blocked |
| `.../voice` | Listening, turn-taking, speech |
| `.../ui` | Screens, bubble, panel |
| `si-core` | Rust: voice detection and the database |

The code still says `si` in places; that was the project's first name.

## If something goes wrong

| Problem | Try |
| --- | --- |
| It cuts you off | Settings > Listening > **Patient** |
| It can't tap | Turn screen control off and on again in Setup |
| The bubble disappears | Allow Quadro to run in the background in the phone's battery settings |
| "Doesn't know that model" | Choose the model from the list again |
| Screen reads as empty | Games and some web views have no readable text; it falls back to reading the picture |
| It crashed | Setup shows the details with a **Copy details** button. Include them in an issue |

## Questions

**Is there something like OpenAI Skydive for Android?**
Quadro is an open-source take on the same idea: you speak, and an AI operates your apps while you watch. It uses its own code and the AI you choose, not OpenAI's Skydive service.

**Can an AI control my Android phone without root?**
Yes. Quadro uses Android's accessibility service to read the screen and tap, so no root is needed. Root adds direct system switches and Claude Code.

**Can I use my Claude subscription instead of an API key?**
Yes, on a rooted phone, by signing in to the official Claude Code yourself. See [Use your Claude plan](#use-your-claude-plan).

**Does it work with OpenRouter, or with local models?**
Yes to both. Add an OpenRouter key, or point it at an Ollama server on your network. The model must support tool calling.

**Which languages does it speak?**
English, French and Arabic.

**Is it free?**
The app is free and open source. The AI you connect may charge you, depending on the provider.

**Does it send my screen as video or screenshots?**
No video. It sends the screen's text, and a screenshot only when the text isn't enough or you ask about a picture. Photos you attach, and gallery photos it opens for a request, go to the AI you chose. With **Every new thing** under Permission cards, it asks before it looks at your gallery or takes a screenshot.

## Known limits

- Tested on few phones so far, mainly one rooted phone. Reports are welcome.
- Claude Code needs root for now.
- Wispr Flow works in Quadro's text box, not from the bubble.
- Sound, tone and accuracy of listening depend on the phone's recognizer.

## Credits

- The feature list began with [HM-dev3/Si](https://github.com/HM-dev3/Si), which has no source code. Quadro was written from scratch.
- The visible pointer and typing method follow ideas from [fundotinc/joyride](https://github.com/fundotinc/joyride) (MIT). None of its code is included.
- Natural voice: Supertonic 3 by Supertone. See [THIRD_PARTY.md](THIRD_PARTY.md).

Quadro is an independent project. It is not made or endorsed by Anthropic, OpenAI, Google or any other company named here.

## License

[MIT](LICENSE). Third-party parts keep their own licenses.
