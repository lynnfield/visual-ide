# M3: the Claude plugin, v0

Milestone M3 of the Claude plugin pivot: Visual IDE ships as a Claude Code plugin. Claude writes
functions-based Kotlin, a hook checks every edit with the headless engine (M2), and an MCP server
gives Claude the engine's view of the code. The flow view is the standalone viewer
(`docs/viewer.md`) written to a file; M4 turns it into an MCP App.

## What was added

| Piece | Where | What it is |
|---|---|---|
| Marketplace | `.claude-plugin/marketplace.json` | The repo is its own plugin marketplace (`visual-ide`), with one plugin from `./claude-plugin`. |
| Plugin manifest | `claude-plugin/.claude-plugin/plugin.json` | `visual-ide` 0.1.0, declaring the hosts the launcher downloads from. |
| Skill `functions-based` | `claude-plugin/skills/functions-based/SKILL.md` | The concept, the files of a feature, the grammar of `invoke` (nine rules, GuessGame as the worked example), T-functions, the workflow, and this version's limits. |
| Edit hook | `claude-plugin/hooks/hooks.json`, `scripts/check-edit` | `PostToolUse` on `Write\|Edit\|MultiEdit`. For a `.kt` file in a Gradle project that mentions `com.genovich.components`, runs `visual-ide-engine check --focus <file> <root>`. Problems go back to Claude (exit 2 + stderr); success is silent; an engine failure is shown to the user and never blocks. |
| Prefetch | `scripts/prefetch` (`SessionStart`) | Starts the engine download in the background on first use, so the first check doesn't wait on it. |
| MCP server | `claude-plugin/.mcp.json` → `scripts/engine mcp` | `McpServer` in `engine-standalone`: JSON-RPC over stdio, tools only. |
| Launcher | `scripts/engine` | Finds the engine: `$VISUAL_IDE_ENGINE_HOME`, else a built `engine-standalone/` in the checkout the plugin sits in, else the release pinned in `scripts/engine-version`, downloaded once into `${CLAUDE_PLUGIN_DATA}` (sha256-checked when the release has a `.sha256`). A lock directory keeps the hook, the server and the prefetch from downloading twice. |
| Release workflow | `.github/workflows/engine-release.yml` | On a tag `engine-v<version>`: checks the three version strings agree, tests, and publishes `visual-ide-engine-<version>.tar.gz` and its `.sha256` as release assets. |

### MCP tools

| Tool | What it returns |
|---|---|
| `check` | The same report as the hook, plus `structuredContent` (`ok`, `problems[]` with file, line, column, kind, message). |
| `parse` | Per `Action` class: ports with inferred `Action<In, Out>` types, T-functions, drift, and the body as an indented node outline. |
| `palette` | The node kinds the classpath offers (`whileActive`, `updateLoopUntil` with its again/exit constructors). |
| `generate` | The canonical class, `<Name>Assembly.kt` and `<Name>UiStateFlow.kt`; `t_functions` overrides which ports are T-functions; `write: true` writes the two companion files next to the class, never the class itself. |
| `graph` | `visual-ide.graph` v1 JSON (`docs/graph-json.md`). |
| `show_flow` | Writes `<project>/build/visual-ide/flow.html` (the viewer, bundled into the engine as a resource, with the graph embedded) and returns its path. |

Every call opens a fresh analysis session, so the server always sees the files as they are: this
closes M2's "session freshness" gap without modification tracking. The slow part, reading the
Gradle classpath, is cached on disk per project (`ClasspathCache`) and read again only when a build
file (`*.gradle(.kts)`, `gradle.properties`, `*.versions.toml`) changes or a cached jar is gone.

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
problems), `--version`, plus M2's report and `--graph`.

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

Not done here: Claude Code with the plugin installed writing a GuessGame feature end to end (M3's
acceptance check). The container has no signed-in Claude Code; it needs a machine that has one,
after the first `engine-v0.1.0` release is published.

## Limitations, feeding M4

- **Structural types.** `generate` writes `Input`, `T1`…`Tn`; its assembly fits a class declared
  with type parameters in that form. A class with concrete types parses and checks, but its
  assembly is written by hand. Real port types are M4.
- **The grammar is still strict.** The hook says where and how to fix freely written code; it
  doesn't accept more of it. Relaxing the cheap points (step parameter name, infix `to`, `when`
  subject) is still open.
- **One JVM per edit.** The hook starts the engine per check (about 3.5 s). The MCP server is long
  lived; the hook could ask it instead once there's a way to reach it from a hook.
- **bash only.** The launcher and hook are bash scripts: macOS and Linux, not Windows without Git Bash or WSL.
- **No flow inside the chat yet.** `show_flow` writes a file; M4 serves the viewer as an MCP App.
- **No icon.** `claude plugin validate` warns that the plugin directory listing wants one.
