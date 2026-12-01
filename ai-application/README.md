# SA-ZL AI Notes: AI lecture notes on smart glasses (CS 536 Bonus, Part B)

An INMO Air2 smart-glass app plus an Android phone app. The glasses show notes and status. The
phone does the typing, the networking and the calls to Claude.

**Status:** sessions take notes automatically. During a session the glasses snap a photo by
themselves when you look steadily at something new, and the phone reads the photo's text so
Claude is only asked for notes about **new material**: the same slide again, a slide you already
noted, or a view with no slide (a person, your desk) costs no Claude call and adds nothing to
the notes. Tapping the side of the glasses still snaps manually. Notes stream onto the glasses
(and the phone) within about 2 s, and everything is saved locally; sessions can be reopened and
continued. Not built yet: voice input and interruptions.

```
  INMO Air2 (Android 9)                 Android phone                          Anthropic
 ┌──────────────────────┐   Wi-Fi /    ┌──────────────────────────────┐ HTTPS ┌────────────┐
 │ SA-ZL AI Notes (glasses)   │  hotspot     │ SA-ZL AI Notes (phone)             │       │ Claude API │
 │  temple tap = Snap   ├─photo (JSON)─► GlassesServer                │       │ Opus 5.5   │
 │  SnapCamera + sound  │   TCP :8650  │ NoteTaker: queue, history,   ├───────►            │
 │  streaming notes     ◄─notes deltas─┤   streaming request          ◄───────┤ streaming  │
 │  PhoneLink           ◄─UDP beacon───┤ SessionStore (SQLite+photos) │       └────────────┘
 └──────────────────────┘     :8651    │ Home / Live / Sessions UI    │
                                       └──────────────────────────────┘
```

## Using it

1. Open SA-ZL AI Notes on both devices (see the launch flow below). The phone's menu shows **Start new
   session** and, under "Continue a session", one **Continue “<title>”** button per saved
   session (newest first, with its date, time and number of snaps).
2. **Start new session** asks for a title (pre-filled with "Lecture <date, time>"), then the
   glasses switch to session mode. The **top half of the display stays clear** (black is
   transparent on the lenses) so you can see the lecture. The **bottom half is a full-width white
   panel with black text**: the session title and a **Snap** button on top, the notes below, and a
   hint line. About 12 lines of notes fit at 11sp (`NOTES_TEXT_SP` in the glasses'
   `MainActivity`), and the prompt asks Claude to keep each slide's notes to about 10 lines, so a
   slide's notes are visible without scrolling. Claude writes the notes in **Markdown**, and both the
   glasses and the phone show it styled (see below).
   The camera stays on during a session so snaps are instant.
3. **Look at the slide.** With **Auto-snap** on (a switch on the phone's live screen, on by
   default), the glasses take a photo by themselves once the view has been steady for about
   0.6 s and looks different from the last photo (see [Auto-snap and the slide check](#auto-snap-and-the-slide-check)).
   Or **tap the side of the glasses** (either temple touchpad; it arrives as `KEYCODE_ENTER`) to
   snap manually: you hear the shutter, and a manual snap always gets notes. The photo (1440×1080
   JPEG, 2× zoom by default, about 70–170 KB) goes to the phone. If it's new material, the phone sends it to Claude as
   the next turn of the session's conversation. The notes stream onto
   the glasses as they are written, and appear on the phone next to the photo's thumbnail.
   Snapping again while notes are still being written queues the photo ("+1 queued").
   The glasses show the **whole session as one page that reads top to bottom**: each snap's
   notes under a small "Snap N" heading, the newest at the bottom, and the view follows new text as
   it streams. **Swipe along the temple** (the swipes arrive as D-pad keys) to scroll up to earlier
   notes and back down. While you're reading back, new text doesn't pull the view away;
   following resumes when you scroll to the bottom or the next snap starts.
   **Long-press the right temple to ask Claude by voice** (see [Asking by voice](#asking-by-voice)).
4. **End session** on the phone. The glasses clear and go back to "Ready", and the phone returns
   to the menu. Notes for any queued snaps are still written and saved. A session that ended
   without any snap is discarded.
5. **Continue “<title>”** resumes a session: the glasses show its whole notes page, and new snaps
   continue the same conversation, so Claude remembers the earlier slides. If the glasses aren't
   connected, the button opens the session's saved notes instead.
6. The **⋮** button next to each session offers **View notes** (photos and notes, read-only),
   **Rename** and **Delete**. Delete asks for confirmation, then permanently removes the session,
   its notes and its photos from the phone.

### Asking by voice

A **long-press on the right temple** (the Air2 sends it as its own key, `KEYCODE_INMO_S_LCLICK_R`
= 289, from the `goodix_ts_right` touchpad, at the moment the long-press registers) during a
session:

1. takes a photo straight away (silently) and plays a start tone;
2. records your question from the glasses' microphone: a **red dot and a timer** appear at the top
   right, with your words underneath as they're recognised. Auto-snap pauses meanwhile;
3. ends when you **long-press the right temple again** (a stop tone plays). If you forget, it ends
   after **10 s of silence**, and in any case at **30 s** (even mid-sentence). Taps are ignored
   while recording. Saying nothing at all for 10 s cancels it;
4. sends the photo plus your words to Claude **as the next note**, ahead of any queued snaps
   (queued notes wait while you speak). Claude does what you asked about what the photo shows
   (explain, simplify, give an example, quiz you...) in the usual short format. The note's heading
   shows what you asked ("Snap 12 · asked: “…”").

**Transcription is live:** the glasses stream 16 kHz audio to the phone in 100 ms chunks, and the
phone feeds it straight into Android's speech recognizer, Google's **on-device** recognizer on the
Pixel (offline, free), through `RecognizerIntent.EXTRA_AUDIO_SOURCE` (Android 13+). So the words
are recognised while you speak and the final text is ready within a fraction of a second after
recording stops; in testing, Claude's first words followed 1–2 s later. You don't hold the
temple: after the long-press you can take a moment before speaking, and pause mid-sentence.
**The glasses decide when the question is over**: your second long-press, or the fallback
silence detector (`common/SilenceDetector`: 10 s without speech; it ignores the mic's start-up
silence). The
recognizer runs a *segmented session* over the whole stream, reporting each stretch of speech
between pauses, and the question is all segments joined; if it finishes early anyway, it is
restarted on the ongoing audio. If the on-device recognizer can't start, the phone replays the
audio into the standard recognizer. If nothing was understood, the glasses show
"Didn't catch that" and the photo is kept as a skipped snap.

The glasses record from the `MIC` source: on the Air2, `VOICE_RECOGNITION` is a separate,
near-silent input (speech measured at -21 dBFS on `MIC`, -68 dBFS on `VOICE_RECOGNITION`).

### Auto-snap and the slide check

**Camera zoom:** the Air2's lens is wide-angle, so by default the glasses crop the centre half
of the 3264×2448 sensor (**2× digital zoom**). The crop has about as many pixels as the 1440×1080
photo, so slides get twice as big with almost no loss of detail. The **Camera zoom** choice on the
phone's live screen (1× / 1.5× / 2× / 2.5×) is remembered and applies immediately to photos and
to the view auto-snap watches. The glasses' header shows it ("· 2×"). Beyond 2× the camera only
enlarges pixels, so small text gets soft.

**On the glasses (`common/ViewChangeDetector`):** the camera preview (5–15 fps, same crop) is
shrunk to a 32×24 grayscale thumbnail per frame. A photo is taken automatically only when:
1. the view has been **steady** for 0.6 s (frame-to-frame change below a threshold), so head
   turns and glances don't count;
2. it has **contrast** (not a blank wall or a dark room);
3. its 64-bit **difference hash** differs from the **last photo's** by at least 14 bits (head
   movements on one slide shift it by 0–8, a new slide by 25+), so staring at the same slide
   doesn't re-trigger;
4. at least **3 s** have passed since the last photo.

A small change (one new bullet) may not move the hash enough, so while you keep looking at
readable content the glasses also take a **recheck** photo 8 s after the last one, then after
16 s and 32 s while the view stays the same (any real change resets this). The phone's slide check
skips rechecks of an unchanged slide, so they cost an upload and about 250 ms of on-phone text
recognition, never a Claude call.

Auto-snaps are silent. The detector's values are logged every 3 s (`adb logcat -s SGAI.GlassActivity`)
for tuning the thresholds at the top of `ViewChangeDetector`.

**On the phone (`common/SlideClassifier` + ML Kit text recognition, on-device, offline):**
the photo's text is read (about 150–300 ms) and compared with **every slide seen so far in the
session**, however long ago. Photos of one slide differ a lot in their text: the crop cuts lines
off at a different point each time ("receives segment fr" / "fro" / "from") and OCR misreads
letters differently ("recelves", "receves"). So words match fuzzily (a cut-off prefix, or one or
two misread letters), and each slide remembers the text of **every photo of it**, skipped ones
included. A new photo is matched against the most similar of those, which is usually the previous
photo of the same slide.

| Result | When | What happens |
|---|---|---|
| **NEW** | different text | notes as usual |
| **UPDATED** | the last noted slide's words are still there, plus at least 5 new ones (an animation build, more writing on a board) | Claude is told it's the same slide with additions and writes **only the new points** |
| **SAME** | matches the slide viewed most recently (fuzzy word overlap of 0.45+ with one of its photos) | skipped |
| **BACK** | matches any earlier slide, even many slides back | skipped ("Back to snap N"); the slide becomes the current one again, so an update to it is still noted |
| **NO_SLIDE** | fewer than 6 words | skipped ("No slide in view") |

Skipped photos send nothing to Claude and never appear in the notes on the glasses. As a
backstop, Claude is told to reply exactly `NOTHING NEW` when a photo shows a slide it already took
notes on (including one the lecturer went back to). This applies to auto-snaps only: manual
snaps are told to always get notes (a brief recap if the slide was covered before). The phone holds back the first word or two of
every reply, so such a reply never appears as notes; the snap is stored as skipped ("Claude found
nothing new"), with its token usage kept for the metrics. The glasses'
footer briefly shows the phone's verdict ("Same slide, skipped"), and the phone's live screen lists
them dimmed. They're kept in the database (with their classification) for the Part C metrics.
Manual snaps are classified too but always get notes. A screen full of changing text (your
laptop, your phone) also counts as new material; switch Auto-snap off while you use one.

### How notes are produced

* **Model:** `claude-opus-5-5` by default (Sonnet 5.5 can be chosen; see [Part D](#part-d-model-message-threads-compress-and-smooth-text)),
  streaming, **effort `low`** so the first words arrive sooner (about 1.5–1.8 s after the photo
  reaches the phone in testing with Opus). Change `NoteTaker.EFFORT` to `MEDIUM` or `HIGH` for
  deeper notes at higher latency.
* **One conversation per session:** every request contains the session's earlier photos and
  Claude's earlier replies, so notes build on each other instead of repeating. The history is
  rebuilt from the database byte-for-byte identically each time. That keeps **prompt caching**
  effective (in testing, the third snap read 4,500 of its ~4,500 input tokens from the cache), and
  it's required to continue a session, because Claude's earlier turns contain thinking blocks
  that must be replayed unchanged.
* **System prompt** (in `NoteTaker`): concise notes in **Markdown** (a bold topic line, `- `
  bullets with nested sub-points, **bold** key terms, *italic* definitions, `code`), no hard line
  breaks (the display wraps), no repetition across slides, and a one-line "retake" reply if the
  photo shows nothing lecture-related.
* **Markdown display:** `common/MarkdownLite` (plain Java, unit-tested) parses the subset Claude
  uses: bold, italics, bold-italic, inline code, headings, bulleted and numbered lists with
  nesting, code fences, rules and escapes. `MarkdownSpans` in each app turns that into Android
  text styling, with hanging indents so wrapped list items line up. Unclosed markers stay
  literal, so text that is still streaming renders sensibly. Hard-wrapped lines in older notes
  are rejoined.
* **Refusals:** server-side fallback is on (`fallbacks: "default"`), so a safety-classifier
  decline is retried by Anthropic on another model. A final refusal is shown as an error on that
  snap.

### What is saved (local database)

`SessionStore` (SQLite, private to the phone app; photos in `files/sessions/<id>/`):

| Table | Columns |
|---|---|
| `sessions` | id, title, created_at, ended_at, model |
| `snaps` | id, session_id, seq, created_at, image_path, status (pending/done/error/skipped), notes, assistant_json (Claude's exact reply, for continuing), error, input/output/cache-read/cache-write tokens, first_token_ms, total_ms, trigger (manual/auto/voice), kind (NEW/UPDATED/SAME/BACK/NO_SLIDE), ocr_text, ref_seq (the snap it matched), ocr_ms, prompt (voice: the transcribed question) |

The token and latency columns feed the Part C KPIs (cost per 5 minutes, time to first words).
The app's data isn't backed up (`allowBackup=false`), so uninstalling the phone app deletes the
sessions.

## Part D: model, message threads, Compress and Smooth text

Part C showed where a snapshot's time goes on the phone's hotspot (median 2.9 s from snapshot to
first word, 7.4 s for the slowest 10%): about 57% is waiting for Claude's first words and the
upload from the glasses to the phone dominates the slow cases (2 s on average in the slowest 10%,
against 0.3 s typically). Part D adds three switches to compare ways of cutting that time, and a
fourth that makes the faster notes display smoothly on the glasses. All four are on the phone's
home screen, remembered across launches and **off/Opus by default**, so the app behaves as in
Part B unless you change them. All Part D code is marked `BONUS-PartD`.

| Switch | What it changes | Applies to |
|---|---|---|
| **Claude model (new sessions)**: Opus 5.5 / Sonnet 5.5 | Which model writes the notes | Sessions started afterwards (each session keeps its model) |
| **Message threads** | Each request to Claude sends only the new photo | Every request from then on |
| **Compress** | The glasses shrink each photo before uploading it | Sessions started or continued afterwards |
| **Smooth text** | The glasses reveal streaming notes smoothly, word by word | Sessions started or continued afterwards |

Set them **before** starting a session. For an evaluation run, choose them in SA-ZL Evaluation's
**Name this run** dialog instead: Evaluation sends them with the run (launch extras `model`,
`threads`, `compress`, `smooth`), and the app applies and remembers them before the run's session
starts (`MainActivity.applyPartDExtras()`). The live screen shows the session's
settings under its title ("Claude Sonnet 5.5 · threads on · compress on · smooth on").

### Model: Opus 5.5 or Sonnet 5.5

`claude-sonnet-5-5` is faster to its first words and half the price of `claude-opus-5-5`; whether
its notes are good enough is part of the evaluation. Both run with the same settings (effort
`low`, streaming, prompt caching, server-side fallback), so a comparison measures only the model.
A session keeps the model it started with, because Claude's earlier reasoning in a conversation
can only be replayed to the same model; continuing an old session uses its own model whatever
the switch says. Changing the switch re-checks the key against the new model (the free Models
API call made at launch). Code: `ClaudeAccount` (the two models), `SessionStore.sessionModel()`.

### Message threads

Without threads, every request carries the whole session: all earlier photos and replies (prompt
caching saves Claude from re-reading them, but the phone still uploads them every time). With
**Message threads** on (Anthropic beta `message-threads-2026-08-12`), the API keeps the
conversation for a few minutes and each request after the first sends only the new photo. The
database stays the source of truth: the phone continues a thread only when its last turn is the
session's last completed snap, and otherwise (first snap, a skipped, failed or refused snap, a
"nothing new" reply, a reply from the fallback model, more than 4.5 minutes since the last reply,
since the API drops threads after 5) sends the whole conversation in a new thread. If the API
can't continue a thread, the phone resends the whole conversation once ("replay"); if it refuses
threads altogether, the phone stops using them ("unthreaded"). Code: `NoteTaker` (the "message
threads" section: `planThread`, `buildRequest`, `rememberThread`).

### Compress

With **Compress** on, the glasses scale each photo (auto-snaps, manual snaps and voice requests)
so its long edge is at most 1024 px (from up to 1568) and re-encode it at JPEG quality 70 (from
85) before uploading it. That shortens the upload over the glasses' Wi-Fi, and the phone stores
and sends Claude the smaller photo too (fewer bytes and image tokens). The cost is the time spent
compressing on the glasses, which is traced so the two can be weighed, and possibly worse
recognition of small text, by the slide check and by Claude. If compressing fails or wouldn't make
the photo smaller, the original is sent. The phone sends the setting with the session message
(`"compress":true`). Code: `PhotoCompressor` and `MainActivity.maybeCompress()` on the glasses.

### Smooth text

With the faster notes from the changes above, the notes display on the glasses looked choppy.
Notes stream from the phone in small, bursty pieces (a word or two each, several at once, then
none for a while), and by default (as in Part B) the glasses redraw on every piece by rebuilding
the whole session page: every snap's notes re-parsed from Markdown, the whole text laid out again,
and a jump to the bottom. On the glasses' slow CPU that gets heavier with every snap, redraws queue
up, and the text appears in uneven bursts.

With **Smooth text** on, the glasses instead:

* **Redraw at most once per screen frame**, however many pieces arrive in between
  (`MainActivity.scheduleRender()`, using `Choreographer`).
* **Draw finished notes once.** They live in their own text view, redrawn only when a note
  finishes (or after a reconnect); only the note being written is redrawn, so long sessions no
  longer slow the display down.
* **Reveal the note being written word by word at a steady pace**: at least 60 characters a
  second, faster when text is waiting, so the display never trails the received text by more than
  about 0.35 s; once the note is complete the rest appears within about 0.12 s. Only whole words
  are revealed, and an unclosed `**` or `` ` `` is closed temporarily, so bold and code show styled
  at once instead of raw Markdown.
* **Show the first piece of each note immediately**, as received, so the time from snapshot to
  first word on the glasses (the Part C metric) is unchanged. It is still traced when the words
  are actually drawn.

In a laptop simulation of a note arriving in bursty, network-sized pieces, the default drew in
clumps (several redraws within a millisecond, then nothing for up to 247 ms); Smooth text updated
at an even pace (median 48 ms, at most 112 ms between updates), with the first words at the same
moment and the note complete about 0.2 s after its last piece arrived. The pace is set by
`MIN_CHARS_PER_S`, `CATCH_UP_S` and `FINISH_S` in `NotesPage`. The phone sends the setting with the
session message (`"smooth":true`). Code: `NotesPage` (glasses), the default page in
`MainActivity.renderNotesPage()`.

### What the evaluation records (Part C)

* `phone/phone_events.csv`: a `settings` event at the start of a run
  (`model=... threads=on|off compress=on|off smooth=on|off`).
* `phone/snaps.csv`: per request, `model`, `thread_mode` (`off`, `create`, `continue`, `replay`,
  `unthreaded`), `request_images` and `request_kb` (photos sent to Claude and their size).
* `glasses/glasses_events.csv`: `photo_compressed` per photo with Compress on (bytes before,
  bytes after, ms spent).
* `partC/partC_ai_application/scripts/metrics.py` adds to each run's `metrics.json`: `model`,
  `threads` (`on`/`off`/`mixed`) and how many requests continued, created or replayed a thread,
  `request_kb_median`, `compress` (`on`/`off`), `smooth` (`on`/`off`), `photo_kb_median` (as taken), `upload_kb_median`
  (as uploaded), `compress_ms_median`, and a new **compress** stage in the per-snap breakdown
  (the **upload** stage is network time only, without compressing). Cost uses each request's
  model's prices.

To evaluate, record runs with the switches set and say so in the run name (e.g.
`sonnet-thread-compress-hotspot-01`), then compare groups with `plot_compare.py` from
`partC/partC_ai_application/`. For each change's own effect, also record runs with only that one
change.

### Status

Run in the field on the phone and the glasses against the live API: 10 runs on home Wi-Fi on
2026-11-19 with all four switches on (Sonnet 5.5, threads, compress, smooth;
`partC/partC_ai_application/runs/run*_partD_home_wifi`). Two of them recorded no snapshots, so 8
have data. In those, every request that reached Claude used Sonnet 5.5 and either created or
continued a thread (27 created, 49 continued, none replayed or unthreaded), and the photos were
uploaded at a median 34 KB (about 100 KB in the Part C runs).

Compared with the Part C runs on the same network
(`partC/partC_ai_application/analysis/compare_home_wifi_slides_vs_partD_home_wifi/`), the median
snapshot → first word fell from 2.83 s to 1.97 s. By stage: upload 245 → 91 ms, phone → first
word on the glasses 505 → 119 ms, while Claude's time to first text did not improve (1127 →
1253 ms). All four switches were changed together, so the runs do not show each switch's own
effect; runs with one switch on at a time are still to do. Three of the ten baseline runs are
from 2026-11-02, before the options were recorded in `meta.json`.

Message threads are an Anthropic beta; if the account can't use them the app falls back to
sending the whole conversation.

## Networks where the glasses can't find the phone (PAL3.0)

The glasses find the phone through a UDP broadcast from the phone. On Purdue's **PAL3.0** two
devices on the same access point can get addresses in different subnets (e.g. phone
`10.186.102.120`, glasses `10.186.15.134`), and a broadcast never crosses subnets, so the glasses
keep "looking for the phone". Direct traffic between them still works, so the glasses only need
the phone's address, **once**:

```bash
adb -s <glasses> shell am start -S -n edu.purdue.cs536.sgai.glass/.MainActivity --es host <phone's Wi-Fi IP>
```

The app remembers it (`RememberedPhone`). From then on a normal launch from the glasses' menu
tries the broadcast first (3 s), then the remembered address and the Wi-Fi gateway (the phone's
hotspot) in turn, keeping whichever works, so it reconnects by itself after restarts and on the
hotspot alike. Addresses found by broadcast are not remembered. Repeat the command only if the
phone's PAL3.0 address changes (`adb shell ip addr show wlan0` on the phone, or "phone IPs" on the
SA-ZL Video Stream screen). `--ez forget_host true` clears it. Each glasses app (SA-ZL Video
Stream, SA-ZL AI Notes) remembers its own address. Note that on PAL3.0 the glasses-phone traffic
goes through the campus router, so latency is higher than on the hotspot.

## The API key

The phone calls Claude with an **Anthropic API key** that is baked into the app at build time.
There is no sign-in screen. (A Claude.ai Pro/Max subscription can't be used: there's no public
sign-in API for it, and Anthropic's terms don't allow third-party apps to use subscription
credentials.)

**Where the key goes:** `ai-application/local.properties`, which is gitignored:

```properties
anthropic.apiKey=sk-ant-...
```

Or set the `ANTHROPIC_API_KEY` environment variable when building. The build turns it into
`BuildConfig.ANTHROPIC_API_KEY`. It never appears in tracked source, so the GitHub repo stays
clean. After changing the key, rebuild and reinstall (`scripts/deploy.sh`).

On launch (and when you change the model), the phone checks the key by asking the Models API
about the chosen model (`claude-opus-5-5` or `claude-sonnet-5-5`). That call
is free (no tokens), and it confirms both that the key works and that the account can use the
model sessions will run on. The phone's header shows the result, e.g. "Claude: connected
(Claude Opus 5.5, key sk-ant-…JwAA)".

**Handle the APK like the key.** Anyone with the installed app or its APK can extract the
key, so don't share builds. Set a monthly spend limit for the key in the Claude Console.

## Prerequisites

| What | Details |
|---|---|
| **Laptop** | JDK 17+, Android SDK (`ANDROID_HOME`, or `sdk.dir` in `local.properties`), `adb`. The Gradle wrapper fetches the rest. Only needed to build and install. |
| **Phone** | Android 9+, USB debugging on (for installing), internet access (cellular or Wi-Fi) to reach Anthropic. |
| **Glasses** | INMO Air2 with ADB debugging on, reachable by adb (USB once, then Wi-Fi; see below). |
| **Network** | Glasses and phone on the **same network**: the phone's hotspot (recommended; works anywhere) or a Wi-Fi network that allows device-to-device traffic. Campus networks such as PAL3.0 usually block that. |
| **Anthropic API key** | From <https://console.anthropic.com> → **API keys**, in `local.properties` (see above). The account needs billing set up or credits; sessions are billed per token. |

## Recommended launch flow

**The idea:** install once with adb, then use the apps like normal apps. Open **SA-ZL AI Notes** on
the phone and **SA-ZL AI Notes** on the glasses, in either order. The glasses find the phone by
themselves, with no IP addresses to type.

How they find each other: the phone broadcasts a small UDP beacon on every local network it's on,
every second. The glasses listen for it, then fall back to the Wi-Fi gateway (which *is* the
phone when the glasses are on its hotspot). If the connection drops, for example when you close
the phone app or Wi-Fi blips, the glasses go back to searching and reconnect automatically.

Why not have the phone launch the glasses app? The phone can't start apps on the glasses
(only adb can), and INMO's power manager kills background apps while the glasses' display is
asleep. Opening the glasses app yourself is simpler and more reliable than any auto-start
scheme.

### One-time setup: adb over Wi-Fi for both devices

Deploying uses adb, and both the phone and the glasses connect to it over Wi-Fi, so after this
setup no cables, `usbipd` or PowerShell are needed. The laptop must be on the same network as
the devices.

1. **Plug in the phone and the glasses by USB**, with USB debugging allowed on each. On WSL,
   attach them in PowerShell: run `usbipd list` to find each bus ID, then
   `usbipd attach --wsl --busid <BUSID>`.
2. **Switch both to adb over Wi-Fi:**
   ```bash
   scripts/wifi-adb.sh
   ```
   It reads each device's address on the network the laptop shares with it (any Wi-Fi, or the
   phone's hotspot), enables adb over the network, connects, and remembers the addresses in
   `bonus_project/scripts/.wifi-devices` (gitignored). When it says so, unplug the cables. The
   script is shared by all three projects: this one runs `../scripts/wifi-adb.sh`.
3. **Build, install and launch:**
   ```bash
   scripts/deploy.sh
   ```

Run `scripts/wifi-adb.sh` again when:
* **a device rebooted:** Android turns adb over Wi-Fi off on reboot, so plug that device in
  once more. The script sets up whatever is on USB and reconnects the rest.
* **the laptop or adb restarted, a device dropped off `adb devices`, or the devices moved to
  another network:** with nothing plugged in, it reconnects to the saved addresses, and finds
  any device whose address changed by scanning the laptop's network.

Over Wi-Fi a full deploy takes about 10 s. Over USB/IP the 49 MB phone APK sometimes stalls,
which `deploy.sh` handles by retrying.

### Every time

1. Put the glasses on the phone's hotspot (or the shared Wi-Fi network).
2. Open **SA-ZL AI Notes** on the phone.
3. Open **SA-ZL AI Notes** on the glasses, from the glasses' app list or from the laptop:
   ```bash
   scripts/launch.sh
   ```
   `launch.sh` also wakes the glasses and starts the phone app if the phone is on adb.
4. The phone connects to Claude by itself. Once the glasses connect too, **Start new session**
   is enabled, and the glasses read "Ready". See [Using it](#using-it).

Close both apps with `scripts/stop.sh`, or close them normally on each device.

| Phone screen | Glasses show |
|---|---|
| Waiting for glasses (with the phone's IPs) | "Looking for your phone..." |
| Connecting to Claude, or the error with a **Retry** button | "Connected to your phone. Connecting to Claude..." |
| Menu: **Start new session**, **Continue “<title>”** per session, ⋮ (view, rename, delete) | "Ready. Start or continue a session on your phone." |
| Live session: snaps and notes, **End session** | Top half clear; bottom-half white panel: title, **Snap** button, the session's notes page (newest at the bottom, swipe to scroll), "+N queued" |
| Saved session notes (read-only) | Unchanged |

To skip discovery (e.g. on a network that drops broadcasts), give the glasses the phone's IP,
which the phone's waiting screen shows:
```bash
GLASS_EXTRAS="--es host <phone-ip>" scripts/launch.sh
```

## Project layout

| Path | What it is |
|---|---|
| `common/` | Plain Java, unit-tested: `Link` (ports, message types, beacon), `MarkdownLite`, `ViewChangeDetector` (auto-snap decision), `SlideClassifier` (NEW/UPDATED/SAME/BACK/NO_SLIDE), `SilenceDetector` (end of a voice question). |
| `glass/` | Glasses app (`minSdk 28`): `PhoneLink` (discovery, connection, heartbeats, session/notes state, sending photos), `SnapCamera` (instant still capture, shutter sound, preview thumbnails for auto-snap), `VoiceRecorder` (microphone, 100 ms chunks, stop on silence), `MainActivity` (status screen; session screen with streaming notes, Snap, auto-snap and voice requests). |
| `phone/` | Phone app: `GlassesServer` (beacon, connection, sticky state replayed on reconnect), `ClaudeAccount` (built-in key, SDK client), `NoteTaker` (slide check, then queue, conversation history, streaming requests), `TextReader` (ML Kit OCR), `VoiceInput` (live speech-to-text of the glasses' audio), `SessionStore` (SQLite), `MainActivity` (Home, Live, Sessions and Detail screens). |
| `scripts/` | `wifi-adb.sh` (adb over Wi-Fi for both devices), `deploy.sh`, `launch.sh`, `stop.sh`. |

## Glasses-phone protocol

TCP port **8650**, one JSON object per line. Discovery beacon `SGAI-PHONE 8650` on UDP **8651**.

| Direction | Message |
|---|---|
| glasses → phone | `{"type":"hello","device":"INMO Air2","version":1}` once after connecting |
| glasses → phone | `{"type":"ping"}` every 2 s; the phone answers `{"type":"pong"}` |
| phone → glasses | `{"type":"state","auth":"signed_out"\|"signed_in","message":"..."}` on connect and on every change (`signed_in` = connected to Claude and ready) |
| phone → glasses | `{"type":"session","active":true,"title":"Lecture Oct 31, 13:35","auto":true,"zoom":2.0,"compress":false,"smooth":false}`; `active:false` ends session mode; `auto` = Auto-snap switch; `compress` and `smooth` = Part D Compress and Smooth text switches |
| glasses → phone | `{"type":"snap","id":7,"auto":true,"width":1440,"height":1080,"jpeg":"<base64>"}` |
| phone → glasses | `{"type":"snap_received","id":7,"queued":1}` |
| phone → glasses | `{"type":"snap_result","snap":4,"kind":"SAME","ref":2,"message":"Same slide, skipped"}`: the slide check's verdict |
| phone → glasses | `{"type":"notes","op":"start","snap":3,"queued":0}`, then `op:"delta"` with `text`, then `op:"done"` (or `op:"error"` with a message); appended at the bottom of the notes page |
| phone → glasses | `{"type":"notes","op":"history","items":[{"snap":1,"text":"...","status":"done"},...]}`: the whole notes page, sent when a session opens or continues and when the glasses reconnect mid-session. Notes `start` and history items carry `"prompt"` for voice requests. |
| glasses → phone | Voice request: `{"type":"voice","op":"start","id":8}`, the photo as a `snap` with `"voice":8`, then `{"type":"voice","op":"audio","id":8,"pcm":"<base64>"}` every 100 ms (16 kHz mono 16-bit PCM), then `op:"stop"` with a `reason` (press, silence, limit, no_speech), or `op:"cancel"` |
| phone → glasses | `{"type":"voice","op":"partial","id":8,"text":"..."}` (live words), then `op:"final"` with `text` and `snap`, or `op:"failed"` with a message |

Either side drops the link after 6 s of silence, and the glasses then rediscover the phone. The
ports differ from the Part A streaming app (8554/8555), so both can be installed and run
together.

## Build and test

```bash
./gradlew :common:test :glass:assembleDebug :phone:assembleDebug
```

Tested on an INMO Air2 and a Pixel 9 Pro on a shared home Wi-Fi network: discovery and
connection, starting a session, snapping with a real temple tap and with an injected key event,
notes streaming to the glasses and phone (first words about 1.5–1.8 s, complete in about 2.1–2.5 s for short
notes), ending a session (the glasses clear, the session is saved), the Sessions list and detail
screens, and continuing a session (history replayed, confirmed by prompt-cache hits). Before
that, it was tested on the Android emulator (API 36), with the phone app and either a simulated glasses client
or the real glasses app pointed at it via `--es host 127.0.0.1`. Covered: connecting, heartbeats, the
screen changes, state mirrored to the glasses, connecting to Claude with the built-in key (and
the error shown for an invalid key, a real HTTP 401 through the SDK), and automatic
reconnection after the phone app restarts.

The phone debug APK is about 49 MB because it bundles the Anthropic SDK and its dependencies
unminified; a minified release build will be much smaller.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Glasses stuck on "Looking for your phone..." | Phone app open and on screen? Same network? On PAL3.0 (or any network that splits devices into subnets), start the glasses app once with `--es host <phone-ip>`; it remembers the address (see [Networks where the glasses can't find the phone](#networks-where-the-glasses-cant-find-the-phone-pal30)). |
| "The built-in API key was rejected" / "No API key was built into this app" | Put a valid key in `local.properties` (`anthropic.apiKey=...`), then rebuild and reinstall with `scripts/deploy.sh`. |
| "This key isn't allowed to use claude-opus-5-5" / "isn't available to this account" | The Console workspace or organization restricts models; use a key from a workspace with Opus access. |
| "Couldn't reach Anthropic" | The phone has no internet. On its own hotspot it needs mobile data. |
| `deploy.sh`: "install stalled or failed; retrying" | The 49 MB phone APK sometimes stalls over USB/IP; the script retries automatically. Connecting the phone over Wi-Fi with `scripts/wifi-adb.sh` avoids it. |
| `deploy.sh`: "no phone found" / "no glass found" | Run `scripts/wifi-adb.sh`. If it says a device isn't reachable, that device rebooted: plug it in by USB once and run it again. |
| Swiping scrolls the wrong way, or not at all | Swipes are read as arrow or page keys (`MainActivity.scrollDirection` in `glass/`); flip the signs there if the direction feels reversed. `adb -s <glasses> logcat -s SGAI.GlassActivity` shows the key each swipe sends. |
| Auto-snap never fires | Look steadily for a second; the view needs contrast and to differ from the last photo, and 3 s must pass between photos. If the slide fills only part of the photo, raise **Camera zoom**. Check the switch on the phone's live screen and the `auto-snap detector:` log lines (motion, contrast, distance). |
| Auto-snap fires too often (e.g. at a screen of changing text) | That's new text as far as the slide check can tell; switch Auto-snap off meanwhile, or raise `CHANGE_BITS` / `MIN_GAP_MS` in `ViewChangeDetector`. |
| A slide build was skipped as "same slide" | It added fewer than 5 new words; lower `UPDATED_MIN_NEW_WORDS` in `SlideClassifier`, or tap to snap it manually. |
| Tapping the glasses does nothing | A session must be running (started on the phone). Check `adb -s <glasses> logcat -s SGAI.GlassActivity`: each tap logs `key KEYCODE_ENTER`. "Camera starting... try again" right after a session starts is normal for about a second. |
| A snap shows "Lost the connection to Claude" / "API error" | The phone's internet connection or the API key. Earlier snaps are unaffected; snap again. |
| Long-press does nothing | A session must be running. The long-press must be on the **right** temple (left-temple presses don't reach the app). `logcat -s SGAI.GlassActivity` logs `key KEYCODE_INMO_S_LCLICK_R (289) ... from goodix_ts_right`. |
| Voice: "Didn't catch that" | Speak at normal volume after the start tone, then long-press again. `logcat -s SGAI.VoiceRecorder` logs the mic level once a second (speech should be around -20 to -30 dBFS). |
| Voice: "No microphone permission" | Reinstall with `scripts/deploy.sh` (it grants permissions with `-g`). |
| Photos come out unzoomed | The Air2's camera driver ignores the zoom in its first request; `SnapCamera` warms up unzoomed for 3 frames, then zooms. Changing **Camera zoom** on the phone also re-applies it. |
| Logs | `adb -s <device> logcat -s 'SGAI.*'` (`SGAI.NoteTaker` logs latency and tokens per snap) |
