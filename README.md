# Tabiti

An on-device AI assistant built into MosaicOS. It answers questions and carries out
actions on the phone. Its language model and speech recognition run locally, and the
app declares no INTERNET permission.

**Status: alpha.** It works, and it is used daily on the primary test device, but not
every path has been exercised. Expect rough edges and report anything that misbehaves.
See [Alpha status](#alpha-status) below for the specifics.

## What it is

A small language model running entirely on the phone, wrapped in a UI and a fixed set of
tools that let it do real work rather than only talk.

| Piece | What is used |
|---|---|
| Language model | Qwen3.5 quantised to Q4_K_XL |
| Recommended model size | 2B on most devices, 4B on the device tier with at least 12 GB RAM and a Tensor G3 or newer SoC |
| Inference | llama.cpp, CPU only |
| Speech to text | whisper.cpp with `base.en` or `small.en` (Q8_0), English only - selected in MosaicStore |
| Read-aloud | GrapheneOS Speech Services for English - Tabiti's own on-device Anna voice for Hungarian, when available |

The interface is available in English and Hungarian and follows the system language.

## What it can do

Ask it a question and it answers from the model. Ask it to do something and it uses one of
eighteen tools. The model chooses which tool to call and supplies the arguments, but it
never constructs an action itself: every tool validates its own input and builds the result
from a fixed table, so model output can never become an arbitrary command.

Common spoken or typed commands have a fast path that runs without language model
inference: calls, note capture, navigation, timers, alarms, toggles, media controls,
opening apps, local-time questions, simple arithmetic and unit conversions. Requests
outside the recognized patterns go through the model.

**Apps**

- Open any installed app by name
- Search installed apps by keyword

**Contacts and calls**

- Find local contacts by name, with contact access and consent
- Call a matching contact, with phone permission and consent, ambiguous matches are
  shown for you to choose
- Open an SMS or WhatsApp contact chat without sending a message, Viber and Messenger
  open the app only (untested)

**Time and reminders**

- Tell the time and date, including in other places (needs improvement)
- Set a timer, including relative ones such as "in twenty minutes"
- Set an alarm

**Device settings**

- Turn Wi-Fi, Bluetooth, NFC, airplane mode, location, the flashlight, auto-rotation and
  battery saver on or off, several at once, and in mixed directions in one request
- Open any of about thirty-five settings screens by keyword (needs improvement)

**Navigation**

- Start navigation to an address or place, using whichever maps app is installed

**Calculation**

- Arithmetic and common functions
- Unit conversions
- Can solve basic mathematics/physics problems, etc.

**Media** (untested)

- Pause, resume, skip or go back in current playback
- Control Spotify or YouTube Music, or hand a music or playlist search to the app - availability depends
  on the app and its active playback sessions

**Notes and history**

- Save the note body exactly as typed or transcribed, for example "Note: buy bread"
- Browse notes, keep pinned notes at the top, and copy, share or delete a note
- Swipe left to pin or unpin, or right to delete with a short undo window
- Switch between Notes and History to revisit saved notes or recent prompts and answers

**Screen awareness (needs improvement)**

- When "Use screen and app data" is enabled for the default assistant, it can read the text
  on your current screen and answer questions about it, such as what an error message says

Raw screen context is kept in memory and is not logged or saved to history. A brief
visual cue appears whenever the screen is read, so it is never silent. Text taken from the
screen can inform an answer but cannot automatically trigger an action.

**Calendar (untested, experimental)**

- Create an event, opening the calendar pre-filled for you to save
- Find upcoming events and open one to edit or delete it

It holds no calendar write permission. Events are created and changed in the calendar app,
so you review and save changes there.

**Read-aloud**

- Read an answer with the speaker button, and stop it with the same control
- Answers to spoken requests are read automatically when a suitable voice is available
- For typed requests, enable **Tabiti settings > Read answers aloud automatically**.
  This is off by default
- English prefers GrapheneOS Speech Services. Hungarian prefers Tabiti's own on-device
  Anna voice, downloaded separately in MosaicStore.

Tabiti settings shows the selected voice engine for each language. See [Privacy](#privacy)
for how other installed engines can be used.

## How to reach it

- **Home screen menu** - long-press an empty area and choose AI assistant
- **App search** - start typing in All Apps
- **Assist gesture** - swipe up from a bottom corner, which opens the text input
- **Power button** - long-press, which starts listening immediately, if enabled in Settings

Tap the assistant icon above the input to open Tabiti settings, long-press for prompt history and answers you can also access Notes from there. Notes can also return you to History.

Only one Tabiti surface controls the conversation, microphone and read-aloud at a time.
Opening another retires the previous surface's work - the system bubble is kept.

## Requirements

Tabiti must be selected under **Settings > Apps > Default apps > Digital
assistant app**.
The Launcher's "Show AI assistant" switch controls only whether the entry appears in the
Home screen long-press menu, and it is greyed out while Tabiti is not the selected
assistant.

Any other assistant can be installed and used normally alongside it.

## Performance

Response time depends on the request and device. Common commands use the fast path above,
model answers need more work. A cold start takes longer because the model has to be read
from storage and the prompt prepared. The assistant starts loading an installed, verified
model when you open it, no model is read at boot. Missing or rejected warm caches require
a fresh system-prompt prefill.

**Tabiti settings > Faster answers** prepares the model for the phone's processor at the
cost of more memory while Tabiti is active. It is off by default on 6 GB phones and on by
default on phones with 8 GB or more.

The 2B model is small. It handles device commands and short factual questions well, and it
is less reliable on long reasoning or obscure knowledge. Answers drawn from the model rather
than from a tool are marked as possibly inaccurate.

Further performance improvements are planned.

## Privacy

- Tabiti declares no INTERNET permission and does not upload assistant content itself.
  Apps opened for calls, chats, navigation or media handle their own actions and data.
- Voice is transcribed on the device, without an online speech recognition service.
- Read-aloud hands the answer text to the TTS engine that reads it. If a preferred voice
  is missing or unusable, Tabiti may automatically use another installed TTS engine for
  that language, but only one whose Network permission is off. It need not be the system
  default. This checks current permissions - it does not guarantee what that engine
  stores or forwards later.
- Raw screen context stays in memory. Requests that include it are excluded from saved
  history.
- Conversation history and notes are stored in the app's own storage, protected by the
  device's encryption. History can be cleared entirely or one entry at a time.
- Tools do not silently delete calendar events or contacts. Every device setting Tabiti
  changes is one you can change at any time.

## Alpha status

This implementation itself is considered alpha. It is functional and can be used daily, but:

- Not every combination of device, language, and request has been tested.
- The model can pick the wrong tool, or answer a question it should have used a tool for.
- Voice input is English only. Typed input can use other languages, but **only using English is
  recommended**.
- Screen awareness is new and depends on what each app exposes to the system. Some screens
  provide little or no readable text.
- Third-party TTS fallback still has rough edges: a slow or faulty engine can stall or
  crash Tabiti, or leave reading active until stopped. Failed reads are not automatically
  retried with another engine.
- A fallback can remain selected after a preferred voice becomes available. Read-aloud
  language detection is heuristic, fallback privacy is described above.
- Timings vary with device, thermal state and how much else is running.


Bugs are to be expected. If something behaves unexpectedly, please note what you asked, what happened, (attach logs if possible) and report the issue in this repository's [issue tracker](https://github.com/Mosaic-OS/MosaicAssistant/issues)

## Optional offline models

MosaicOS ships a catalog and no model weights by default. Open **MosaicStore > Offline
models**, or **Manage offline models** in Tabiti settings, to download the recommended
chat and English speech models after confirmation. You can also download models
individually and choose the current chat model and the English voice input model
(`base.en` or `small.en`). Hungarian Anna voice output is a separate download.

Importing an exact supported raw file through the document picker remains available.
An included model can also be imported on builds that bundle one. Downloaded or imported
files become usable only after SHA-256 verification, fs-verity setup and comparison
with the catalog. Opening Tabiti does not start a download, MosaicStore handles them.
