# Upstream port map — OpenCode → OpenDroid

OpenDroid is an Android (Kotlin/Jetpack Compose) re-implementation of the OpenCode
desktop client experience. It does not copy Rust/TypeScript engine code; it ports the
**design tokens**, **system prompts**, and **client/server protocol** from
[`anomalyco/opencode`](https://github.com/anomalyco/opencode) (MIT License,
`dev` branch @ `1a4312a` at time of porting; released desktop studied at tag `v2.5.1`).

## Design (packages/ui, packages/desktop)

| Upstream | OpenDroid |
| --- | --- |
| `packages/desktop/apps/desktop/assets/theme.json` (OC-2 tokens, generated from `@opencode/ui`) | copied to `app/src/main/assets/theme.json`; values ported in `ui/theme/Theme.kt` (`OcPalette`, dark/light schemes, agent colours, diff colours, radii: row 6dp, panel 10dp) |
| `packages/desktop/crates/opencode-ui/src/palette.rs` (`Pal`, token semantics) | token naming/comments in `Theme.kt` |
| `packages/ui/src/styles/theme.css` (released Electron/Solid desktop: brand lime/peach, text/border tokens, Inter/OpenMono, 13/14/16/20px scale) | `BrandLight #DCDE8D` / `BrandDark #FAB283` tertiary; compact type scale in `Theme.kt` (system sans stands in for Inter) |
| `packages/desktop/crates/session-view` (timeline: reasoning disclosures, tool cards) + `features/timeline-extras` (permission dock) | `ui/components/ChatComponents.kt` (`MessageRow`, `ReasoningDisclosure`, `ToolCard`, `PermissionDock`) |
| `packages/desktop/crates/opencode-code-view` (diff viewer) | `ui/components/DiffView.kt` (unified-only on mobile) |

Desktop UI that has **no mobile equivalent** and was intentionally not ported:
terminal surfaces, browser pane, office previews, window tabs, keyboard shortcuts.

## System prompt (packages/core)

| Upstream | OpenDroid |
| --- | --- |
| `packages/core/src/session/runner/prompt/system.txt` | `assets/prompts/system.txt` (verbatim) |
| `packages/core/src/plugin/system-prompt/{gpt,gpt-astra,gpt-6.2,anthropic,kimi,meta,meta-ember}.txt` | `assets/prompts/` (verbatim; `trinity.txt` skipped — CLI-specific) |
| `packages/core/src/session/system-prompt.ts` (`render()`: conditional tool guidance) | `domain/Prompts.kt` `toolGuidance()`/`render()` |
| `packages/core/src/plugin/optimize.ts` (model-family override/append routing) | `Prompts.resolve()` / `variantFileFor()` |
| `packages/core/src/plugin/agent.ts` (`PROMPT_EXPLORE`, title/summary), `plugin/plan.ts` | `Prompts.EXPLORE_SYSTEM`, `planSelected()`/`PLAN_UNSELECTED` |
| `packages/core/src/instructions/builtins.ts` (date + `<env>` block) | `Prompts.envBlock()` with Android values |

Important: against a real server, **the server** runs this assembly
(`SessionContext.select` + `baseTranscript`). OpenDroid's port powers Demo mode and the
Settings prompt preview; the client only selects agent/model.

## Protocol (packages/protocol, packages/schema, packages/client)

| Upstream | OpenDroid |
| --- | --- |
| `packages/protocol/src/groups/session.ts` (`/api/session`, `.../prompt`, `.../interrupt`, `.../agent`, `.../model`, `.../diff`) | `data/remote/RemoteAgentRepository.kt` |
| `packages/protocol/src/groups/message.ts` (`GET /api/session/{id}/message`, `{data, cursor}`) | same |
| `packages/protocol/src/groups/model.ts` (`/api/model`, `/api/model/default`), `agent.ts`, `provider.ts` | model picker (`ChatScreen` ModelSheet) |
| `packages/protocol/src/groups/permission.ts` (`.../permission/{id}/reply {decision}`), `packages/schema/src/permission.ts` (`once\|always\|reject`) | `PermissionDock` |
| `packages/protocol/src/groups/event.ts` (`GET /api/event`, SSE `V2Event`, `server.connected` resync) | manual `data:`-line SSE parser in `RemoteAgentRepository.events()` (mirrors the TS client's parser) |
| `packages/schema/src/session-message.ts` (`assistant.content[]`: text/reasoning/tool states) | `domain/WireParser.kt` (`parseMessage`) |
| `packages/schema/src/session-event.ts` (`session.text.*`, `session.tool.*`, `session.execution.*`) | `domain/Reducer.kt` (pure reducer; also accepts legacy V1 `message.part.*`) |
| `packages/schema/src/model.ts` (`Model.Ref{id,providerID,variant}`), `file-diff.ts` (`FileDiff.Info{file,patch,additions,deletions,status}`) | `parseModelRef()`, `DiffParser` |
| Pairing: `POST /api/pair`, `GET /auth/connect/{code}` → `{token}`; Basic auth `opencode:<password-or-token>` | Settings pairing redemption + preemptive Basic header |

## Upstream notes

- The V1 API (`/session`, `/event`, `message.part.*`, Electron/Solid-era routes under
  different names) is **not** targeted except for a defensive reducer fallback.
- The `/api` surface is experimental upstream and may change between releases;
  OpenDroid isolates all routes in `RemoteAgentRepository.kt` and parses tolerantly.
- Upstream README asks projects using "opencode" in their name to state they are not
  built by or affiliated with the OpenCode team — hence **OpenDroid**.
