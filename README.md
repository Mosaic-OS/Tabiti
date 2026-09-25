# Timty

An on-device AI assistant built into MosaicOS. It answers questions and carries out
actions on the phone, and it does all of it locally: the app holds no internet
permission, so nothing you type, say, or have on screen can leave the device.

**Status: alpha.** It works, and it is used daily on the primary test device, but not
every path has been exercised. Expect rough edges and report anything that misbehaves.
See [Alpha status](#alpha-status) below for the specifics.

## What it is

A small language model running entirely on the phone, wrapped in a UI and a fixed set of
tools that let it do real work rather than only talk.

| Piece | What is used |
|---|---|
| Language model | Qwen3.5 quantised to Q4_K_XL |
| Model size | 2B on most devices, 4B on devices with at least 12 GB RAM and a Tensor G3 or newer SoC |
| Inference | llama.cpp, CPU only |
| Speech to text | whisper.cpp with `base.en`, English only |



## What it can do

Ask it a question and it answers from the model. Ask it to do something and it uses one of
thirteen tools. The model chooses which tool to call and supplies the arguments, but it
never constructs an action itself: every tool validates its own input and builds the result
from a fixed table, so model output can never become an arbitrary command.

**Apps**
- Open any installed app by name
- Search installed apps by keyword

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

**Screen awareness (needs improvement)**
- When "Use screen and app data" is enabled for the default assistant, it can read the text
  on your current screen and answer questions about it, such as what an error message says

Screen text is never written to disk, never logged, and never stored in history. A brief
visual cue appears whenever the screen is read, so it is never silent. Text taken from the
screen can inform an answer but can never trigger an action.

**Calendar (untested, experimental)**
- Create an event, opening the calendar pre-filled for you to save
- Find upcoming events and open one to edit or delete it

It holds no calendar write permission. Events are created and changed in the calendar app,
so you must agree on the outcome, before anything changes.

## How to reach it

- **Home screen menu** — long-press an empty area and choose AI assistant
- **App search** — start typing in All Apps
- **Assist gesture** — swipe up from a bottom corner, which opens the text input
- **Power button** — long-press, which starts listening immediately, if enabled in Settings

Long-press the assistant icon above the input to see recent prompt history and answers.

## Requirements

Timty must be selected under **Settings > Apps > Default apps > Digital
assistant app**.
The Launcher's "Show AI assistant" switch controls only whether the entry appears in the
Home screen long-press menu, and it is greyed out while Timty is not the selected
assistant.

Any other assistant can be installed and used normally alongside it.

## Performance

Answers normally arrive within a few seconds. The first question after a reboot takes
longer, because the model has to be read from storage and the prompt prepared. The assistant
starts loading an installed, verified model when you open it, no model is read at boot.
Missing or rejected warm caches require a fresh system-prompt prefill.

The 2B model is small. It handles device commands and short factual questions well, and it
is less reliable on long reasoning or obscure knowledge. Answers drawn from the model rather
than from a tool are marked as possibly inaccurate.

Further performance improvements are planned.

## Privacy

- No network permission, nothing uploaded
- Voice is transcribed on the device, no speech recognition service is involved
- Screen text stays in memory for the request that used it
- Conversation history is stored in the app's own encrypted storage and can be cleared
  entirely, or one entry at a time
- The assistant cannot delete data, and every setting it changes
  is one you can change at any time

## Alpha status

This implementation itself is considere alpha. It is functional and can be used daily, but:

- Not every combination of device, language, and request has been tested.
- The 2B model occasionally picks the wrong tool, or answers a question it should have used
  a tool for. The 4B tier is noticeably better at this.
- Voice input is English only. Qwen3.5 supports 201 languages, so typed input *could be provided* in other languages. For the best results however, **English is recommended for typed input**.
- Screen awareness is new and depends on what each app exposes to the system. Some screens
  provide little or no readable text.
- Timings vary with device, thermal state and how much else is running.


Bugs are to be expected. If something behaves unexpectedly, please note what you asked, what happened, (attach logs if possible) and report the issue in this repository's [issue tracker](https://github.com/Mosaic-OS/MosaicAssistant/issues)

## Optional offline models

MosaicOS ships a catalog and no weights by default. Open **Manage offline models** in
Timty or MosaicStore and import the exact supported raw file through the
document picker. A copied file becomes eligible only after this import,
SHA-256 verification, fs-verity setup, and comparison with the catalog.
