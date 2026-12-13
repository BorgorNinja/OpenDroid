# OpenDroid

An unofficial Android client for [OpenCode](https://opencode.ai) — a mobile port of the
OpenCode desktop experience, built with **Kotlin + Jetpack Compose (Material 3)**.

OpenDroid connects to a running OpenCode server (`opencode serve` / the OpenCode background
service) over HTTP + SSE and gives you the desktop session UI on your phone: session list,
streaming chat timeline with reasoning/tool-call cards, permission prompts, model/agent
pickers, and diff review. It also ships a fully scripted **Demo mode** (the default until a
server is configured) so the app is usable and testable with no server at all.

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
- **Permissions** — upstream-style dock above the composer: **Allow once / Always / Reject**.
- **Agents & models** — Build / Plan / Explore / General agent picker and a searchable
  model picker (grouped by the server's model list), applied from the next model call.
- **Review changes** — per-file unified diffs with upstream add/delete token colours.
- **Settings** — server URL + password/token, pairing-code redemption
  (`opencode pair` link/code → token), Demo-mode toggle, light/dark/system theme,
  default agent, and a **system-prompt preview** showing OpenCode's own prompt assembly.
- **Updater** — checks GitHub Releases, downloads the release APK, and installs it in place
  (see [Updating](#updating)).
- **Demo mode** — seeded sessions and a scripted agent run
  (reasoning → tool → permission pause → diff → final answer) exercising the real
  reducer/ViewModel paths. No network, no filesystem access.

## Connecting to a real OpenCode server

The phone executes nothing itself — the server runs the agent and all tools in its project
directory; OpenDroid is a remote terminal for it.

### Option A: pairing (recommended)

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

Releases are cut by pushing a version tag (`v0.2.1`); GitHub Actions builds the release
APK, attaches `OpenDroid-v0.2.1.apk` to the GitHub Release, and the app's built-in updater
(**Settings → Check for updates**) finds it via the GitHub API, downloads it, and hands it
to the Android package installer. First update from the phone asks you to allow
"install unknown apps" for OpenDroid.

For in-place updates across releases, sign releases with a stable key: add the repository
secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` (see
`.github/workflows/release.yml`). Without them CI falls back to debug signing, which is
installable for testing but cannot be updated in place by a differently-signed build.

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
data/remote     OpenCodeApi (REST + manual SSE), pairing redemption
data/demo       scripted DemoAgentRepository (same contract, real event shapes)
data/settings   DataStore-backed AppSettings (server, token, demo flag, theme)
data/Updater    GitHub-Releases check/download/install
```

Key decisions:

- **One `AgentRepository` interface, two implementations** (remote/demo), selected by
  settings. The ViewModels never know which is active.
- **Pure reducer** (`domain/Reducer.kt`) folds `session.*` SSE events into `ChatUiState`,
  mirroring upstream's explicit-state-machine style; exhaustively unit-tested.
- **Server is authoritative**: on `server.connected` and on idle the client refetches
  messages/permissions (SSE is live-only, no replay).
- **Tolerant wire parsing**: manual `JsonObject` reads with an unknown-part fallback —
  the `/api` surface is experimental upstream, so new server fields must never crash the app.
- **System prompt**: the upstream prompt files (`system.txt`, `gpt.txt`, …) are copied
  verbatim into `assets/prompts/` with a Kotlin port of `render()`/`optimize()` routing
  for Demo mode and the preview. Against a real server the server builds the prompt;
  the phone only picks agent/model.

## Port notes (what came from OpenCode)

See [docs/UPSTREAM.md](docs/UPSTREAM.md) for the full map: design tokens
(`theme.json` → `ui/theme/Theme.kt`), system-prompt files and assembly
(`packages/core/...`), and the `/api/...` + `/api/event` protocol
(`packages/protocol/...`, `packages/schema/...`), all from
[`anomalyco/opencode`](https://github.com/anomalyco/opencode) (MIT).

## Limitations (v1)

- Attachments are UI-only (the chip is shown; file upload is not wired yet).
- No push notifications (foreground SSE + refetch-on-resume covers v1; upstream's
  experimental push registration API is a follow-up).
- No terminal/file-tree panes (desktop-only surfaces).
- Password stored in plaintext DataStore preferences (Keystore-backed encryption is a
  planned follow-up).
- Rich rendering: no Markdown tables/images, no split diff, no syntax highlighting
  (code blocks are monospace).

## License

MIT — see [LICENSE](LICENSE). Upstream OpenCode is MIT
(Copyright (c) 2025 opencode); its license text ships in
`app/src/main/assets/prompts/UPSTREAM-LICENSE.txt`.
