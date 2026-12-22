# M3: the Claude plugin, v0

Milestone M3 of the Claude plugin pivot: Visual IDE ships as a Claude Code plugin. Claude writes
functions-based Kotlin, a hook checks every edit with the headless engine (M2), and an MCP server
gives Claude the engine's view of the code. The flow view is the standalone viewer
(`docs/viewer.md`) written to a file; M4 turns it into an MCP App.

## What was added

| Piece | Where | What it is |
|---|---|---|
| Marketplace | `.claude-plugin/marketplace.json` | The repo is its own plugin marketplace (`visual-ide`), with one plugin from `./claude-plugin`. |
| Plugin manifest | `claude-plugin/.claude-plugin/plugin.json` | `visual-ide` 0.1.1, declaring the hosts the launcher downloads from. |
| Skill `functions-based` | `claude-plugin/skills/functions-based/SKILL.md` | The concept, the files of a feature, the grammar of `invoke` (nine rules, GuessGame as the worked example), T-functions, the workflow, and this version's limits. |
| Edit hook | `claude-plugin/hooks/hooks.json`, `scripts/check-edit` | `PostToolUse` on `Write\|Edit\|MultiEdit`. For a `.kt` file in a Gradle project that mentions `com.genovich.components`, runs `visual-ide-engine check --focus <file> <root>`. Problems go back to Claude (exit 2 + stderr); success is silent; an engine failure is shown to the user and never blocks. |
| Prefetch | `scripts/prefetch` (`SessionStart`) | Starts the engine download in the background on first use, so the first check doesn't wait on it. Checks for Java 21+ and, without one, puts the launcher's message into Claude's context (a broken MCP server only shows "Failed to connect"). |
| MCP server | `claude-plugin/.mcp.json` → `scripts/engine mcp` | `McpServer` in `engine-standalone`: JSON-RPC over stdio, tools only. |
| Launcher | `scripts/engine` | Finds the engine: `$VISUAL_IDE_ENGINE_HOME`, else a built `engine-standalone/` in the checkout the plugin sits in, else the release pinned in `scripts/engine-version`, downloaded once into `${CLAUDE_PLUGIN_DATA}` (sha256-checked when the release has a `.sha256`). A lock directory keeps the hook, the server and the prefetch from downloading twice. Looks for a Java 21+ on every run (see "Follow-ups from the acceptance run"). |
| Release workflow | `.github/workflows/engine-release.yml` | On a push to `main` that changes the engine version (or a pushed `engine-v*` tag, or a manual run): checks the three version strings agree, tests, and publishes `visual-ide-engine-<version>.tar.gz` and its `.sha256` as release `engine-v<version>`, creating the tag on the tested commit. A version already released is skipped. So shipping is: bump the three versions in a PR, merge. |

### MCP tools

| Tool | What it returns |
|---|---|
| `check` | The same report as the hook, plus `structuredContent` (`ok`, `problems[]` with file, line, column, kind, message). |
| `parse` | Per `Action` class: ports with inferred `Action<In, Out>` types, T-functions, drift, and the body as an indented node outline. |
| `palette` | The node kinds the classpath offers (`whileActive`, `updateLoopUntil` with its again/exit constructors). |
| `generate` | The canonical class, `<Name>Assembly.kt` and `<Name>UiStateFlow.kt`; `t_functions` overrides which ports are T-functions; `write: true` writes the two companion files next to the class, never the class itself. |
| `graph` | `visual-ide.graph` v1 JSON (`docs/graph-json.md`). |
| `show_flow` | An MCP App (M4): its descriptor links `ui://visual-ide/flow` (`_meta.ui.resourceUri`, plus the older `_meta["ui/resourceUri"]`), and its result carries the graph as `structuredContent`, which the viewer draws in the conversation, for a host that declares MCP Apps in `initialize` (`capabilities.extensions["io.modelcontextprotocol/ui"]`); other hosts get only the text, since Claude Code hands `structuredContent` to the model and a real app's graph is too big for a tool result (M6). It also writes `<project>/build/visual-ide/flow.html` (the viewer with the graph embedded) and returns its path, for hosts without MCP Apps. |
| `flow_diff` | M4: the flow now against a git revision (`base`, default `HEAD`; `docs/flow-diff.md`). Text: definitions, ports and steps added, removed or changed. Also an MCP App: the new flow with the changes marked, and `build/visual-ide/diff.html`. |
| `record` | M5: writes the generated recorder (`RunJournal.kt`, `<Name>Recording.kt`) into the project's tests, so a test records a run as a journal (`docs/record-replay.md`). |
| `trace_run` | M5: a recorded run (`journal`, a `visual-ide.journal` file) placed on its class's flow: the node behind each recorded call, the T-function values, and whether it finished, stopped waiting at a T-function, or diverges from the code as it is now (`docs/record-replay.md`). Also an MCP App: the flow with the run drawn on it, and `build/visual-ide/run.html`. |
| `replay` | M5: a recorded run as a regression test, `<Name><Run>ReplayTest.kt` (every port answers from the journal; fails at the first call the code makes differently), plus whether the code as it is now still makes the run. |

Every call opens a fresh analysis session, so the server always sees the files as they are: this
closes M2's "session freshness" gap without modification tracking. The slow part, reading the
Gradle classpath, is cached on disk per project (`ClasspathCache`) and read again only when a build
file (`*.gradle(.kts)`, `gradle.properties`, `*.versions.toml`) or an included build's source changes,
or a cached jar is gone.

## Engine changes

1. **Line-anchored problems** (`Checker`). Compiler errors come with their first text range. A body
   that doesn't parse is anchored at the deepest `while parsing <code>` frame of the dispatcher's
   exception tree, located in the file by walking the chain of codes from the `invoke` body down,
   with each node parser's reason at that frame. Then a PSI lint over `invoke` adds a hint at its
   own line for each way freely written Kotlin misses the grammar: the step lambda's parameter
   name, multi-statement lambdas outside `run { }`, infix `to`, other operators, `if`, an unbound
   `when` subject, arms that aren't one `is` check, bare statements, and a block that doesn't end
   in its last `val`. Compiler errors are reported first, and in a file that has them the parser
   reasons are dropped (they mostly say "did not resolve").
2. **Implicit inputs are checked.** A step's input isn't in the model: `Action`, `Construct`,
   `StateLoop` and `Branch` all take the previous step's value, and regeneration writes exactly
   that. So `val step3 = compare(step1)` after `val step2 = state` parsed, while the diagram showed
   `compare` reading `step2`. The check now flags any port call, one-argument constructor, loop
   initial value or `when` subject that doesn't pass the previous step (or, for a block's first
   step, the enclosing `input`/`state`/`branch`).
3. **Infix `to` no longer parses as `Ref("to")`.** Both adapters reported any unrecognised
   expression as a `Reference` resolved to whatever it resolved to; `a to b` resolves to
   `kotlin.to`, which `Ref` accepted. The standalone adapter now resolves only names and `this`;
   the UAST adapter leaves binary and infix expressions unresolved. Either way they fail the parse.
   Accepting infix `to` as a `Tuple` is still the separate grammar decision the spike doc names.
4. **Scope.** Compiler errors are only reported for files that mention `com.genovich.components`:
   the session doesn't run compiler plugins (kotlinx.serialization, Parcelize), so other files can
   show false errors.

CLI: `visual-ide-engine mcp`, `visual-ide-engine check [--focus <file>] <path>` (exit 3 on
problems; with `--focus`, only on a problem in that file or a compiler error anywhere, since
another file's shape problem isn't the edit's, M6; the focused file is compiled even when it isn't functions-based), `--version`, `--help`, plus M2's report and `--graph`.

## Verification

- `cd engine-standalone && ./gradlew test` (21 tests): `CheckerTest` (GuessGame as generated is
  clean; GuessGame written freely gets seven anchored problems, one per grammar point it misses; infix `to` fails; a skipped input
  is flagged), `McpServerTest` (the stdio framing, every tool, `generate` writing the demo's
  `GuessGameAssembly.kt` and `GuessGameUiStateFlow.kt` byte for byte, `show_flow`, a failing tool
  staying a tool error), `ClasspathCacheTest`, and M2's suites unchanged.
- The hook, run by hand the way Claude Code runs it, on the demo: silent; with GuessGame's pair
  written infix: exit 2 and `GuessGame.kt:13:21: shape: write the pair as a dot call,
  `state.to(step1)`, not infix `to`.` About 3.5 s per check with a warm Gradle daemon and a cached
  classpath (JVM start plus a fresh session), on a 4-core container. CI runs both cases.
- The launcher from a copy of the plugin with no checkout beside it: downloads and unpacks the
  engine from a local release (`VISUAL_IDE_ENGINE_URL=file://…`), checks the sha256, then reuses it.
- `claude plugin validate --strict` passes for the plugin and the marketplace (CI runs both).
- `./gradlew :engine:test :plugin:test` (26 plugin tests): still green with the UAST adapter change.

M3's acceptance check (Claude Code with the plugin installed writing a GuessGame feature end to
end) ran on 2026-12-17 against the `engine-v0.1.0` release and passed; its three problems are fixed
below.

## Follow-ups from the acceptance run (engine and plugin 0.1.1)

1. **Java 21+ is found, or the failure says why, every time.** The engine needs Java 21; a machine's
   default `java` may be older (19 on the acceptance Mac), and then the MCP server only showed
   "Failed to connect" and the hook failed, with the one warning printed during the download.
   `scripts/engine` now looks for a JDK 21+ on every run: `$VISUAL_IDE_JAVA_HOME`, `$JAVA_HOME`,
   `java` on PATH, `/usr/libexec/java_home -v 21+`, Gradle's provisioned JDKs (`~/.gradle/jdks`),
   then Homebrew, SDKMAN, `~/.jdks`, `/Library/Java`, `/usr/lib/jvm` and Android Studio's or
   IntelliJ's bundled runtime. A JDK's version is read from its `release` file, so no JVM starts
   unless `java` on PATH has to be asked. When the JDK it picks isn't `$JAVA_HOME`, it sets
   `JAVA_HOME` for the engine and passes the user's own as `VISUAL_IDE_PROJECT_JAVA_HOME`;
   `GradleClasspath` restores it for the project's Gradle, so an older Gradle that can't run on 21
   keeps working (the second engine change, after item 3). With no JDK 21+ the launcher prints what it found
   and what to install, and exits 4, on every call; `check-edit` shows that message, and `prefetch`
   puts it into Claude's context at session start. `scripts/engine java` prints the JDK it would use.
2. **The skill shows how a test answers a T-function**: `UiState` is `input` plus
   `action: (Out) -> Unit`, and a scripted player collects each `<port>Flow` and calls `action`
   (GuessGame's `askGuess`/`showResult` as the example). The same test is in the demo,
   `GuessGameScriptedPlayerTest`, so CI keeps the example compiling and passing.
3. **The companion files come out formatted.** `generateAssembly` and `generateUiStateFlow` were
   `trimIndent()`ed templates with multi-line interpolations, which left them unindented (the IDE
   plugin reformatted them; the headless engine writes them as they are). They are built line by
   line now; the demo's two files are regenerated, and `GuessGameHeadlessTest` compares them byte
   for byte. The class file itself (`generate`, which the MCP tool shows but never writes) is
   unchanged: its body indentation is part of the `@Diagram` checksum, so reformatting it would
   mark every generated class as drifted.

Releasing: the engine changed, so the version is 0.1.1 in `engine-standalone/build.gradle.kts`,
`scripts/engine-version` and `plugin.json`, and tag `engine-v0.1.1` has to be pushed after merge
(until it is, a plugin installed from `main` can't download its engine).

## M4 review mode

- Real port types (`docs/port-types.md`), `show_flow` as an MCP App (`ui://visual-ide/flow`), and
  `flow_diff` (`docs/flow-diff.md`).
- **`review-flow` skill** (`skills/review-flow/SKILL.md`): check, `flow_diff` against the right base
  (`HEAD` for uncommitted work, the base branch for a pull request), `show_flow`, then a fixed set of
  questions about T-function boundaries, ports and types, step order, branch arms, loop exits,
  removed steps and companion files; the report leads with what the flow does differently in plain
  words.
- **`flow-reviewer` agent** (`agents/flow-reviewer.md`): the same review from a fresh context, read
  only, returning the report. No `tools` list, so it inherits the session's tools including the
  plugin's MCP server.
- Run live on the Mac (Claude Code 2.1.288, `--plugin-dir`, 2026-12-17): the plugin's MCP server
  connected, `flow-reviewer` loaded the `review-flow` skill, called `check` and `flow_diff` against
  `origin/main`, edited nothing, and returned a correct report on #23's change. In `-p` mode MCP
  tools need `--allowedTools` (README, "Non-interactive runs"); without it the agent fell back to
  `git diff`. The terminal shows no MCP App UI: `show_flow` answers with the file link there.

## In a claude.ai project

In a claude.ai project the chats run in cloud containers. What that changes (engine and plugin 0.3.8):

- **The plugin comes from the account**, added on claude.ai's plugins page from the marketplace
  `lynnfield/visual-ide`. A repository's `.claude/settings.json` doesn't add it there.
- **The network is limited.** Android projects need `dl.google.com` among the environment's allowed
  domains (Google's Maven repository redirects to it), also when only the JVM target is read.
- **Maven Central answers cloud containers with HTTP 429.** `scripts/cloud-setup.sh` is a setup script
  for the environment: it writes a Gradle init script that reads Google's mirror of Maven Central first.
- **Submodules aren't checked out.** `prefetch` tells Claude when the build includes an empty one.
- **`gradle-daemon-jvm.properties` with a vendor** makes Gradle download that JDK through
  `api.foojay.io`, which the network blocks. Leave `toolchainVendor` out.
- **The user can't open files in the container**, so `show_flow`, `flow_diff` and `trace_run` tell
  Claude to publish the HTML they wrote as a private artifact or attach it.
- **An engine failure reaches Claude too**, with Gradle's reason, as the hook's `additionalContext`. It
  still never blocks.

## Limitations, feeding M4

- ~~**Structural types.**~~ Done in M4's first step (`docs/port-types.md`): the class's own types
  carry through `generate`, the assembly, the UI-state flow and the graph.
- **The grammar is still strict.** The hook says where and how to fix freely written code; it
  doesn't accept more of it. Relaxing the cheap points (step parameter name, infix `to`, `when`
  subject) is still open.
- **One JVM per edit.** The hook starts the engine per check (about 3.5 s). The MCP server is long
  lived; the hook could ask it instead once there's a way to reach it from a hook.
- **bash only.** The launcher and hook are bash scripts: macOS and Linux, not Windows without Git Bash or WSL.
- ~~**No flow inside the chat yet.**~~ M4: `show_flow` is an MCP App; the server serves the viewer
  as `ui://visual-ide/flow` (`resources/list`, `resources/read`, `text/html;profile=mcp-app`).
- **No icon.** `claude plugin validate` warns that the plugin directory listing wants one.
