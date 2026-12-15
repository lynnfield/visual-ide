# M2: the headless engine

Milestone M2 of the Claude plugin pivot: the engine runs outside IntelliJ, on the standalone Kotlin
Analysis API from Maven Central, with the analysed project's classpath read from Gradle. It turns
the findings of the headless-parse spike (`docs/spike-headless-parse.md`) into the real thing, and
is what M3's MCP server and `PostToolUse` hook will call.

## What was added

| Piece | What it is |
|---|---|
| `engine/` | A module of the root build with no dependency but the stdlib: the `ActionLayout` nodes, `ActionDefinition`, codegen, type inference, the palette's shape rules and the expression IR. Nodes are immutable data classes, so trees compare structurally. |
| `plugin/` | Keeps the UAST adapter (`analysis/KotlinAnalysis.kt`) and the diagram UI. `ui/NodeViews.kt` renders the engine's nodes, which no longer carry `@Composable Render` or `MutableState`; an edit builds a new node and reports it through `onChange`. |
| `engine-standalone/` | A Gradle build of its own, on Kotlin 2.5.0, that compiles `engine/`'s sources next to the second adapter: `StandaloneKotlinAnalysis` (PSI + Analysis API → IR), `GradleClasspath` (the project's wrapper plus an injected init script), `StandaloneProject` (opens a session; `definitions()`, `palette()`, `compilerErrors()`), and a `visual-ide-engine` CLI that prints what the engine sees. |

Why a separate build: the Analysis API is only published from 2.5.0 and needs a 2.5 compiler, while
the frozen IntelliJ plugin stays on 2.2.21 to match its platform. The engine is pure Kotlin, so both
builds compile the same sources.

## Engine fixes (the spike's findings)

1. **Parsing is sequential.** `ActionLayout.parse` tries each node parser in turn on the calling
   thread. The old `async(Dispatchers.Default)` race inside IntelliJ's `runBlockingCancellable` threw
   headless and, with plain `runBlocking`, deadlocked once the tree nested deeper than the pool had
   workers. `ActionLayoutParseTest` parses 64 levels on one thread.
2. **The IR carries Kotlin FQNs.** The UAST adapter asks the Analysis API for a call's callee instead
   of reporting UAST's JVM light method, so `Passing` matches `kotlin.run`, not
   `kotlin.StandardKt.run`. The standalone adapter never had the facade name.
3. **No internal functions in the palette.** `FunctionSignature.isPublic` (from Kotlin metadata,
   since `internal` is public in bytecode) keeps `kotlinx.coroutines.internal.loop` out. Both
   adapters also skip non-public functions during discovery.
4. **Imports parse.** `Expr.topLevelCall` lets `ScopeCall`, `StateLoop`, `Construct` and `Show`
   accept a top-level function or constructor call written imported (`updateLoopUntil(…)`,
   `OneOf.First(…)`) as well as fully qualified. The signature checks already guarantee the callee is
   top-level, so this adds no ambiguity. Generation stays canonical and fully qualified.

## Verification

- `./gradlew :engine:test`: generation, the parser dispatcher on hand-built IR, palette shape rules.
- `./gradlew :plugin:test` (UAST): all round-trip tests, plus `GuessGame` written with imports
  (`testData/specimen/GuessGameWithImports.kt`) parsing to the same tree as the generated one, and
  `internal` functions kept out of discovery.
- `cd engine-standalone && ./gradlew test`: the same GuessGame checks headless. Every demo file
  type-checks with 0 compiler errors; GuessGame parses into the tree `StateLoopTest` expects and
  regenerates **byte for byte**; no drift; `askGuess` and `showResult` come back as T-functions from
  `GuessGameAssembly.kt`; the imports variant parses to the same tree; the palette is exactly
  `whileActive` and `updateLoopUntil`. `GradleClasspathTest` reads the demo project's classpath
  through its own Gradle wrapper and opens it from that alone.
- `build/install/visual-ide-engine/bin/visual-ide-engine ../demo/GuessGameDemo` prints the report in
  about 5 s on a 4-core container, Gradle included. The distribution is 90 MB of jars (Compose is
  gone from it).

CI runs all three.

## Limitations, feeding M3

- **Free-form code still doesn't parse.** Imports are fine; the rest of the grammar isn't relaxed:
  the step lambda must be `{ state -> }`, steps are named `val`s in `run { }` ending in the last
  one, `a.to(b)` not infix `a to b`, `when (val branch = …)` with `is` arms. The spike doc lists the
  seven points. The `functions-based` skill teaches them; relaxing the cheap ones (lambda name, infix
  `to`, `when` subject) is a separate decision.
- **Parse errors are coarse.** `StandaloneProject.Definition.bodyError` is the dispatcher's
  exception tree (every parser's reason as a suppressed exception). M3's `check` needs a
  line-anchored message from it.
- **Session freshness.** A `StandaloneProject` snapshots the files when opened. A long-lived MCP
  server must reopen per check (about 1 s plus warm-up) or wire in modification tracking.
- **Android** is as the spike left it: the init script handles a library module; apps, multiple
  modules, generated sources and compiler plugins are untested (JetNews, M6).
- **Distribution:** 90 MB is too big to commit into the plugin marketplace repo; M3 downloads a
  release asset or builds `engine-standalone/` on first run.
- **Two copies of the signature code.** `typeShapeOf`/`sealedCasesOf`/`signatureOf` are the same
  Analysis API code in both adapters. They can't share a module while the plugin and the standalone
  build use different Kotlin and Analysis API versions; once the IntelliJ plugin is retired, the
  UAST copy goes with it.
