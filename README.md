# OpenDroid

An unofficial Android client for [OpenCode](https://opencode.ai) — a mobile port of the
OpenCode desktop experience, built with **Kotlin + Jetpack Compose (Material 3)**.

OpenDroid runs **standalone on your phone** with an
[OpenCode Go](https://opencode.ai/go) subscription: paste your Go API key (`oc_sk_…` from
[opencode.ai/console](https://opencode.ai/console) → Account → Personal API keys), the app
loads your Go models automatically, you pick one, and chat — with OpenCode's own system
prompt, streamed token-by-token into the desktop-style timeline. The endpoint is fixed
(`https://opencode.ai/inference/go/openai/v1`). No computer, no pairing, no server required.

It can *also* connect to a running OpenCode server (`opencode serve` / the background
service) over HTTP + SSE for full tool execution (file edits, shell, diffs) on that machine,
and ships a scripted **Demo mode** for trying the UI with no key at all.

> OpenDroid is not built by or affiliated with the OpenCode team. It reuses OpenCode's
> design tokens, system prompts and API contracts under the MIT license (see
> [docs/UPSTREAM.md](docs/UPSTREAM.md)).

## Screenshots

| Sessions | Chat | Permission dock |
| --- | --- | --- |
| _session list with agent colours_ | _timeline: reasoning, tool cards, markdown_ | _Allow once / Always / Reject above the composer_ |

## Features

- **Sessions** — searchable session list with agent-coloured avatars, relative times,
  status line (Demo / server URL), pull-free refresh on resume & settings changes.
- **Chat timeline** — user prompt blocks, assistant Markdown (headings, lists, inline code,
  links, fenced code with copy), collapsible **Thought** (reasoning) disclosures, and
  collapsible **tool-call cards** (streaming input → running → completed/error, output caps).
- **Prettified tool logs** — collapsed tool calls show a one-line, human-readable summary
  (display-only; tap to expand the full input/output).
- **Task-done feedback** — a toast and a local notification when the agent finishes a task.
- **Start on boot (opt-in)** — when enabled, the agent service is started on boot
  (service start only).
- **Clarification questions** — the agent can ask a question with 2–4 options via
  `ask_user_question`; you may also type your own custom answer.
- **Shared folder** — pick a folder on `/sdcard` via the system file picker (SAF) in
  Settings; file tools can then reach it via `shared/` paths when configured.
- **Animated transitions** — sliding/animated transitions between screens.
- **Permissions** — upstream-style dock above the composer: **Allow once / Always / Reject**.
- **Agents & models** — Build / Plan / Explore / General agent picker and a searchable
  model picker, applied from the next model call. In Standalone mode the picker lists your
  OpenCode Go models (loaded automatically from the Go endpoint once you paste your key)
  and can be switched from chat as well; in Server mode it is grouped by the server's
  model list.
- **Review changes** — per-file unified diffs with upstream add/delete token colours.
- **Settings** — Standalone: paste your OpenCode Go API key, then pick a model from the
  searchable list the app loads for you (the endpoint
  `https://opencode.ai/inference/go/openai/v1` is fixed and shown for reference only — it
  is not editable) · Server: server URL + password/token, pairing-code redemption
  (`opencode pair` link/code → token) · Demo-mode toggle, light/dark/system theme,
  default agent, and a **system-prompt preview** showing OpenCode's own prompt assembly.
- **Agent-managed Debian** — in Standalone mode the agent can manage a Debian 12
  environment itself via `debian_status` / `debian_install` / `debian_exec` /
  `debian_remove` (agent-only management — no UI controls; Settings status is
  display-only): a 16MB one-time download hosted as a release asset, run under
  proot with apt/dpkg/bash and the workspace bound at `/workspace`. The toybox
  shell remains the default for quick commands without Debian.
- **Updater** — checks GitHub Releases, downloads the release APK, and installs it in place
  (see [Updating](#updating)).
- **Demo mode** — seeded sessions and a scripted agent run
  (reasoning → tool → permission pause → diff → final answer) exercising the real
  reducer/ViewModel paths. No network, no filesystem access.

## Getting started — Standalone (recommended, no computer needed)

1. Get an OpenCode Go subscription and API key: subscribe to Go, sign in at
   [opencode.ai/console](https://opencode.ai/console), then **Account → Personal API
   keys → Add API key**. The key looks like `oc_sk_…`.
2. In OpenDroid: **Settings → Standalone** (the default mode) → paste the key. The app
   immediately loads your Go models from the endpoint — pick the one you want from the
   searchable list (if you don't pick, the default is `deepseek-v4.1-flash`) → **Save &
   use standalone**. The endpoint, `https://opencode.ai/inference/go/openai/v1`, is fixed
   and shown in Settings for reference only — there is no endpoint field to edit and no
   model name to type by hand.
3. Start chatting, and switch models any time from the chat model picker. Sessions are
   stored on-device; requests go phone → the fixed Go endpoint over HTTPS with
   `Authorization: Bearer <key>` and an `x-opencode-session` header, using OpenCode's
   ported system prompt. The model can talk and reason and use the on-device
   tools; when asked, it can also manage a Debian 12 environment via the
   `debian_*` tools (see Features), with the toybox shell remaining the default
   for quick commands. Server mode below gives full tool execution on that machine.
   If a connection drops before any response arrives, the app automatically retries once;
   if a stream is reset mid-response, your message is saved and you can send again to retry.

## Connecting to an OpenCode server (advanced — full tool execution)

The phone executes nothing itself — the server runs the agent and all tools in its project
directory; OpenDroid is a remote terminal for it. Switch to **My computer** mode in Settings.

### Option A: pairing

On the computer running OpenCode:

```sh
opencode pair            # prints http://<host>:<port>/auth/connect/<code> (+ QR, 5 min)
```

In OpenDroid: **Settings → paste the link or code → Redeem pairing code**. The returned
token is stored and sent as the HTTP Basic password (`opencode:<token>`). Note the link
host must be reachable from the phone (LAN IP, Tailscale name, tunnel/proxy) — a
`127.0.0.1` link only works from the same machine.

### Option B: serve + password

```sh
OPENCODE_PASSWORD=a-long-secret opencode serve --hostname 0.0.0.0 --port 4096
```

Then in OpenDroid: **Settings → Server URL** `http://<lan-ip>:4096`,
**Server password** `a-long-secret` → **Save & connect** (or **Test connection** first).
On an emulator use `http://10.0.2.2:4096`, or `adb reverse tcp:4096 tcp:4096` and
`http://127.0.0.1:4096`.

> Never expose `opencode serve` directly to the internet. Use a trusted LAN, Tailscale,
> the OpenTunnel relay (`opencode pair --remote`), or an HTTPS reverse proxy.
> The password/token is stored in app preferences (plaintext) in v1.

## Building locally

Requires JDK 17+ (JDK 21 works; bytecode targets 17) and Android SDK platform 35.

```sh
git clone https://github.com/<owner>/OpenDroid.git
cd OpenDroid
./gradlew testDebugUnitTest assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Windows (PowerShell), with JAVA_HOME pointing at your JDK:

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-21"
.\gradlew.bat testDebugUnitTest assembleDebug
```

Versioning for release builds (CI does this automatically from the git tag):

```sh
./gradlew assembleRelease -PappVersionName=0.2.1 -PappVersionCode=2001 -PupdateRepository=<owner>/OpenDroid
```

## Updating

Every successful push to `main` also publishes a rolling **Nightly** prerelease
(tag `nightly`, asset `OpenDroid-nightly.apk`, debug-signed) under Releases, replaced
with the fresh build each run. Nightly is a prerelease, so the in-app updater (which
reads the GitHub "latest release") ignores it and keeps offering tagged releases.

Releases are cut by pushing a version tag (`v0.2.1`); GitHub Actions builds the release
APK, attaches `OpenDroid-v0.2.1.apk` to the GitHub Release, and the app's built-in updater
(**Settings → Check for updates**) finds it via the GitHub API, downloads it, and hands it
to the Android package installer. First update from the phone asks you to allow
"install unknown apps" for OpenDroid.

For in-place updates across releases, sign releases with a stable key: add the repository
secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` (see
`.github/workflows/release.yml`). Without them CI falls back to debug signing, which is
installable for testing but cannot be updated in place by a differently-signed build.

## Reporting problems

Crashes are captured **on-device automatically** — the stack trace plus device/app info
(Android version, app version, ABI, locale, …) needed to reproduce the problem. API keys
and request/response bodies are not logged. On the next launch the app offers one-tap
sending via a pre-filled [GitHub issue](https://github.com/BorgorNinja/OpenDroid/issues/new):
the report only opens as a pre-filled form in your browser and **nothing is sent until you
submit it on GitHub** — the app contains no GitHub token and submits nothing on your behalf.

You can also report a problem manually at any time: **Settings → Report a problem**, or the
**Report this error** button on an error message. Manual reports and per-error reports
include the recent on-device diagnostics log, which helps maintainers see what the app was
doing when the problem occurred.

> Privacy note: stack traces and file paths in a report may contain local paths from your
> device (for example `/sdcard/Android/data/…` or workspace paths). The pre-filled issue
> text is editable — review it and remove anything you would rather not share before
> submitting.

## Architecture

Single-activity Compose app, no DI framework (manual `AppContainer`), packages under
`dev.opendroid.app`:

```
ui/screens      Sessions, Chat (+Diff), Settings (+PromptViewer)
ui/components   MessageRow, ToolCard, ReasoningDisclosure, PermissionDock, DiffFileView
ui/markdown     SimpleMarkdown (block parser + inline spans)
ui/theme        OC-2 tokens -> Material 3 colour schemes (exact upstream hex values)
viewmodel       SessionList / Chat / Settings ViewModels
domain          wire/domain models, tolerant WireParser, pure Reducer, Prompts port
data/direct     Standalone DirectLlmRepository (OpenAI-compatible streaming, user's API key)
data/local      on-device JSON session store for standalone mode
data/remote     OpenCode server client (REST + manual SSE), pairing redemption
data/demo       scripted DemoAgentRepository (same contract, real event shapes)
data/settings   DataStore-backed AppSettings (server, token, demo flag, theme)
data/reporting  on-device crash capture + pre-filled GitHub-issue reports
data/Updater    GitHub-Releases check/download/install
```

Key decisions:

- **One `AgentRepository` interface, three implementations** (standalone direct-LLM /
  remote server / demo), selected by the Settings mode picker. The ViewModels never
  know which is active.
- **Pure reducer** (`domain/Reducer.kt`) folds `session.*` SSE events into `ChatUiState`,
  mirroring upstream's explicit-state-machine style; exhaustively unit-tested.
- **Server is authoritative**: on `server.connected` and on idle the client refetches
  messages/permissions (SSE is live-only, no replay).
- **Tolerant wire parsing**: manual `JsonObject` reads with an unknown-part fallback —
  the `/api` surface is experimental upstream, so new server fields must never crash the app.
- **System prompt**: the upstream prompt files (`system.txt`, `gpt.txt`, …) are copied
  verbatim into `assets/prompts/` with a Kotlin port of `render()`/`optimize()` routing.
  Standalone mode builds the prompt on-device (no tools advertised) and sends it with
  every request; Server mode's server builds its own.

## Port notes (what came from OpenCode)

See [docs/UPSTREAM.md](docs/UPSTREAM.md) for the full map: design tokens
(`theme.json` → `ui/theme/Theme.kt`), system-prompt files and assembly
(`packages/core/...`), and the `/api/...` + `/api/event` protocol
(`packages/protocol/...`, `packages/schema/...`), all from
[`anomalyco/opencode`](https://github.com/anomalyco/opencode) (MIT).

## Limitations (v1)

- Attachments are UI-only (the chip is shown; file upload is not wired yet).
- No remote push notifications (only the local task-done toast/notification above;
  foreground SSE + refetch-on-resume covers v1; upstream's experimental push
  registration API is a follow-up).
- No terminal/file-tree panes (desktop-only surfaces).
- Password stored in plaintext DataStore preferences (Keystore-backed encryption is a
  planned follow-up).
- Rich rendering: no Markdown tables/images, no split diff, no syntax highlighting
  (code blocks are monospace).

## License

MIT — see [LICENSE](LICENSE). Upstream OpenCode is MIT
(Copyright (c) 2025 opencode); its license text ships in
`app/src/main/assets/prompts/UPSTREAM-LICENSE.txt`.
