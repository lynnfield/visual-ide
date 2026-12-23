# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this
repository.

## What this project is

An IntelliJ/Android Studio plugin that lets a developer author programs as diagrams and generates
Kotlin code from them (and parses generated code back into the diagram), for a specific
function-composition architecture where every unit of logic is an `Action` (a `suspend (Input) ->
Output` functional object carrying its dependencies in its constructor).

Read `docs/design.md` first — it is the authoritative architecture spec (core model, operator
catalog, diagram↔code round-trip contract, two-file `fn:`/`asm:` generation scheme, decisions log
D1–D17, and the rung-by-rung implementation ladder in §6). The root `README.md` is
the newcomer's introduction and install guide for the Claude plugin. `docs/devlog.md` is a
chronological dev diary/stream-of-consciousness, not documentation — don't treat it as a spec, but
it's useful for *why* a given piece of code looks the way it does.

## Code exploration

This repo is indexed with `codebase-memory-mcp`. Use it **first** for any structural code
question — before grepping or reading files blind:

- `search_graph` / `search_code` to find functions, classes, or text across the project.
- `trace_path` to follow call chains (e.g. who calls `ActionLayout.parse`, or how a
  `generate()`/`inferType()`/`parse()` triple connects).
- `get_code_snippet` for exact symbol source.
- `get_architecture` for the project-wide structure/cluster/hotspot overview.
- `manage_adr(mode='get')` to pull the stored Architecture Decision Record for this project
  instead of re-deriving the architecture from scratch — update it (`mode='update'`) when a
  change meaningfully shifts the architecture, patterns, or tradeoffs described in it.
  If the index looks stale (recent commits not reflected), re-run `index_repository`.

## `docs/` folder

- **`docs/design.md`** — the architecture spec, see above. Read this before making any change to
  the `ActionLayout` model, codegen, or parsing.
- **`docs/example-rung0.md`** — rung 0 write-up: the first end-to-end round-trip milestone
  (`GuessLoop` = `RepeatWhileActive(Passing[Action, Action])`), validating H1 (round-trip
  idempotence) with a shared `<Input, Output>` placeholder type. Explains why parsers require
  fully-qualified calls.
- **`docs/example-rung1.md`** — rung 1 write-up: replaces the placeholder types with real
  per-port structural type inference, validating H2 (the generated code type-checks, not just
  parses). Documents the `inferType` scheme per node type and its known limitations (no
  unification across repeated port names).
- **`docs/example-rung2.md`** — rung 2 / step 1: assembly file generation
  (`ActionDefinition.generateAssembly()`), the wiring half of H3.
- **`docs/example-rung3.md`** — rung 2 / step 2: T-function ports (`Show`) and the derived
  `<Name>UiStateFlow` projection, the projection half of H3, plus H7.
- **`docs/example-rung4.md`** — rung 2 / step 3: `@Node`/`@Diagram(checksum)` annotations and
  drift detection, validating H4.
- **`docs/example-rung5.md`** — rung 4: the engine IR / `KotlinAnalysis` UAST-adapter boundary,
  validating H5 (no `org.jetbrains.uast` imports left in the node parsers).
- **`docs/example-rung6.md`** — rung 5: named SSA `val`s replacing `Passing`'s `.let{}` pipe
  (the predicted H6 break), `Tuple`/`Ref` value-plumbing nodes, `Branch` over a sealed type, and
  the full `GuessGame` specimen (H6, completes H7).
- **`docs/example-palette.md`** — the pluggable node palette: `ScopeCall`/`ScopeKind` inferred
  from library signatures via the Kotlin Analysis API; `whileActive` recovered from the real
  components 0.2.0 jar, replacing the hardcoded `RepeatWhileActive`/`RetryUntilResult`.
- **`docs/example-rung7.md`** — not a new §6 rung (the ladder ended at rung 5); closes rung 2 /
  step 1's `parseAssembly` stretch goal (design.md §2.8's dependency-plane round-trip): a new
  `FunctionInfo` IR shape for top-level functions, `KotlinAnalysis.parseFunction`, and
  `ActionDefinition.parseAssembly` recover `portDefaults` from a parsed `<Name>Assembly.kt`.

- **`docs/spike-headless-parse.md`** — the M2 spike: the engine on the standalone Kotlin Analysis
  API, classpath from Gradle (JVM and Android), import tolerance, and the engine couplings M2 removed.
- **`docs/graph-json.md`** — the engine's graph JSON (`visual-ide.graph` v1, `engine/…/graph/`): a
  coordinate-free compound graph with structural node ids, what every non-IDE renderer reads. Also the
  `wiring` (`WiringReader`): which flow each port runs, what the viewer unfolds a call into.
- **`docs/viewer.md`** — the standalone HTML flow viewer (`viewer/`): what it shows, the five ways a
  graph gets in (embedded, MCP Apps, postMessage, JS, file), how it reaches Claude, editing deferred.
- **`docs/claude-plugin.md`** — M3, the Claude plugin v0 (`claude-plugin/`): the `functions-based` skill,
  the edit hook, the MCP server's tools, the engine launcher and release, line-anchored checks.
- **`docs/port-types.md`** — M4 step 1: real port types. `DeclaredTypes` on the class IR, read by the
  standalone adapter; `signature()` starts from them, generation and every graph node carry them.
  Also which classes are flows (`Action`/`ActionBase`) and what counts as a port.
- **`docs/flow-diff.md`** — M4 step 3: `FlowDiff` (graph tree diff, steps matched by content),
  the `flow_diff` MCP tool (working tree vs a git revision via `GitRevision`), the viewer's marks.
- **`docs/record-replay.md`** — M5, record and replay at T-functions: the `visual-ide.journal`
  format, `RunTrace` (a recorded run's port calls placed on the flow by walking the graph, and where
  a change makes the code diverge from it), the `trace_run` MCP tool, and the recorder (`record`
  writes a generated `RunJournal.kt` + `<Name>Recording.kt` into the project's tests), the run view
  (`trace_run` as an MCP App) and `replay` (a journal as a generated regression test), plus the
  `replay` skill.
- **`docs/jetnews.md`** — M6, JetNews with Claude as author: the engine on the real Android app
  (`lynnfield/compose-samples`), coverage numbers, the `Race`/`EndlessLoop` nodes, leaf classes, and
  the parse failures that used to drop code silently (nested port calls, statements before `return`).
- **`docs/multiplatform.md`** — Kotlin Multiplatform projects: the JVM target's classpath, shared source
  sets as their own analysis module, the serialization plugin, included builds, what isn't read.
- **`docs/headless-engine.md`** — M2 itself: the `engine/` split, the `engine-standalone/` build and
  adapter, the four engine fixes, how GuessGame is verified headless, and what's left for M3.

These example docs are progress logs for the rung ladder in `docs/design.md` §6 — see
"Implementation status" below for what's done vs. still open. When a new rung is completed, add a
matching `docs/example-rungN.md` following the same structure (what was added, expected generated
code, files changed, verification notes, limitations feeding back into §6).

## Repository layout

This is a Kotlin Multiplatform Gradle project; the modules with real work in them:

- **`engine/`** — the host-free engine (M2 of the Claude plugin pivot): the `ActionLayout` model
  (immutable node values), `ActionDefinition`, codegen, structural type inference, the palette's
  shape rules and the expression IR (`com.genovich.visualide.analysis`). Depends on nothing but the
  stdlib, so an import of Compose, IntelliJ or UAST doesn't compile there — that boundary is what
  lets the same engine run in the IDE and headless. Pure JUnit tests: `./gradlew :engine:test`.
- **`plugin/`** — the IntelliJ platform plugin (Kotlin/JVM + Compose via Jewel), frozen after M1
  (the Claude plugin replaces it) and kept for its UAST-adapter tests. It holds the UAST adapter
  (`analysis/KotlinAnalysis.kt`) and the diagram UI (`ui/NodeViews.kt` renders the engine's nodes;
  an edit builds a new node through `onChange`). Entry point is
  `VisualIdeToolWindowFactory` (registers a Compose tool window tab, parses the currently open
  file's `Action` classes into diagram models via UAST, and renders them). Save goes through
  `DefinitionWriter`: the class is replaced in place in the file it came from (or written to a new
  `<Name>.kt` next to the file that was open), with `<Name>Assembly.kt`/`<Name>UiStateFlow.kt`
  beside it in the same package, all reformatted.
- **`engine-standalone/`** — a separate Gradle build (Kotlin 2.5.0; the Analysis API is only
  published from 2.5) that compiles `engine/`'s sources behind the second adapter,
  `StandaloneKotlinAnalysis` (PSI + standalone Analysis API → the same IR), plus `GradleClasspath`
  (reads a project's classpath through its own wrapper and an injected init script),
  `StandaloneProject` (definitions, palette, compiler errors) and the `visual-ide-engine` CLI. What
  the Claude plugin (M3) runs. `cd engine-standalone && ./gradlew test`. Changes to the IR or a node
  must keep both adapters' tests green.
- **`claude-plugin/`** — the product (M3): a Claude Code plugin with the `functions-based` skill, a
  `PostToolUse` hook (`scripts/check-edit`) and an MCP server (`.mcp.json` → `scripts/engine mcp`),
  both running `engine-standalone/`'s `visual-ide-engine`, which `scripts/engine` downloads from the
  `engine-v<version>` release (pinned in `scripts/engine-version`, kept equal to
  `engine-standalone/build.gradle.kts`'s `version`) or finds built in the checkout. The repo root's
  `.claude-plugin/marketplace.json` makes the repo its marketplace. CI runs the hook on the demo and
  `claude plugin validate --strict`. See `docs/claude-plugin.md`.
- **`viewer/`** — `visual-ide-viewer.html`, one self-contained page (no network, no libraries) that
  draws the engine's graph JSON; `embed.mjs` bakes a graph into it; `examples/` holds GuessGame's
  real graph (`visual-ide-engine --graph`), which CI regenerates and diffs. Foundation of M4's
  `show_flow`. See `docs/viewer.md`.
- **`annotations/`** — `@Node`/`@Diagram` (package `com.genovich.components`, source retention),
  which generated classes carry but components 0.2.0 doesn't publish yet. The plugin tests attach
  its jar; `demo/GuessGameDemo` compiles its source.
- **`composeApp/`, `shared/`, `server/`** — leftover scaffolding from the KMP project template
  used to bootstrap the repo before the decision to pivot to an IntelliJ plugin (see docs/devlog.md).
  Not part of the active product; don't extend these unless specifically asked to.

## Git workflow

`.codebase-memory/` (the `codebase-memory-mcp` index artifact) is tracked in git. Whenever you
make a commit, stage and include any pending changes under `.codebase-memory/` alongside the code
changes, so the checked-in index stays in sync with the commit it describes.

## Commands

All commands run from the repo root using the Gradle wrapper.

```bash
# Run the plugin in a sandbox IDE instance
./gradlew :plugin:runIde

# Run all plugin tests
./gradlew :plugin:test

# Run a single test class
./gradlew :plugin:test --tests "com.genovich.visualide.GuessLoopRoundTripTest"

# Build the plugin distribution
./gradlew :plugin:buildPlugin

# Engine unit tests (no IDE, seconds)
./gradlew :engine:test

# Headless engine (separate build): tests, and the CLI on the demo project
cd engine-standalone && ./gradlew test installDist
build/install/visual-ide-engine/bin/visual-ide-engine ../demo/GuessGameDemo
```

Notes:

- `:plugin:test` uses `TestFrameworkType.Platform` (IntelliJ's test framework), which downloads a
  full IDE distribution on first run — this can be slow/impossible in sandboxed CI-like
  environments; if a test run can't complete here, say so rather than assuming green.
- The plugin targets Android Studio Otter 2025.2.1+ / IntelliJ Platform 2025.2.1 (see
  `gradle.properties`: `platformType=IC`, `platformVersion=2025.2.1`), Kotlin 2.2.21, JVM
  toolchain 21.
- UI in the plugin module uses Jewel components (`org.jetbrains.jewel.ui.component`), not
  Compose Material3 — Material3 crashes at runtime inside the IntelliJ platform classloader
  (`ComposerImpl` cast exception across classloaders). Any new plugin UI must use Jewel.

## Architecture of the engine and the `plugin` module

### The `ActionLayout` model (`engine/src/main/kotlin/com/genovich/visualide/actions/`)

Everything the diagram can represent implements `ActionLayout`, a closed but growing set of node
types. Nodes are immutable data classes (structural equality, so tests compare whole trees), and
each is simultaneously:

1. a Kotlin code generator (`generate`),
2. a structural type-inference step (`inferType` — mints per-port type variables so generated
   code actually type-checks instead of sharing one placeholder `<Input, Output>`), and
3. a parser over the engine IR (`companion object : ActionLayout.ExpressionParser<T>`, `parse`)
   that recognizes its own shape in source and reconstructs the model from it.

Rendering is not the node's job: the IntelliJ plugin's `ui/NodeViews.kt` draws them.

Current node types, each in its own file:

- `Action` — a leaf port call (`` `name`(input) ``).
- `Passing` — a linear pipeline of named SSA `val`s wrapped in `run { }` (reworked in rung 5 from
  a `.let { }` chain, confirming the predicted H6 break); models the Sequence operator.
- `Ref` — names/re-reads a value already in scope (needed under `Tuple` to recover an earlier
  value after a later step consumes it).
- `Tuple` — pairs two in-scope values via the dot-call `a.to(b)` form (not the infix `a to b`
  operator, so it stays a resolvable qualified call).
- `Branch` — n-way dispatch over a named sealed type; generates an exhaustive `when` with a
  required trailing `else -> TODO(...)` arm (structural type inference only mints opaque type
  variables, so Kotlin can't prove exhaustiveness itself).
- `ScopeCall` — a **library-derived** node: a call to any `inline` top-level function whose only
  parameter is a no-argument lambda (e.g. the real `com.genovich.components.whileActive { }`). Its
  `ScopeKind` (FQN + whether it returns `Nothing` or the block's result) is inferred from the
  callee's signature, never hardcoded — see "Pluggable node palette" below. Replaced the old
  hardcoded `RepeatWhileActive`/`RetryUntilResult`, whose FQNs didn't exist in the published
  library. `whileActive` never returns; use `StateLoop` for a loop that ends.
- `StateLoop` — a **library-derived**, exitable state loop (design.md §1.4's Loop): e.g. the real
  `updateLoopUntil(input) { state -> … }`. `LoopKind` is inferred from the shape
  `inline fun <S, R> f(initial: S, step: (S) -> Sum<S, R>): R` with `Sum` sealed, one case carrying
  `S` (loop again) and one carrying `R` (exit) — i.e. `OneOf.First`/`OneOf.Second`, unnamed by the
  plugin. The step lambda's parameter is always `state`; the result type is the exit case's
  wrapped type (recorded by `Construct.inferType` in the `scope` map).
- `EndlessLoop` — a **library-derived** state loop that never returns (M6, JetNews): e.g. the real
  `updateLoop(input) { state -> … }`, the step's result being the next state. `EndlessLoopKind` is
  inferred from `inline fun <S> f(initial: S, step: (S) -> S): Nothing`; the step may also leave its
  parameter implicit.
- `Race` — a **library-derived** race (design.md D13, M6): e.g. the real
  `parallel(input, { … }, { … }, …)`, every branch on the same input, the first to finish wins.
  `RaceKind` is inferred from `fun <I, O> f(input: I, b1: (I) -> O, b2: (I) -> O, vararg …): O`
  (not inline); branch lambdas may name their parameter freely. `RunTrace` walks each branch as its
  own coroutine and places their interleaved calls (`docs/record-replay.md`).
- `Construct` — design.md §2.5's Construct: a built-in Kotlin construct. Single-argument form
  (`pkg.Case(x)`) wraps the value flowing in and ends a `StateLoop` step with its again/exit case;
  with `arguments` (M6) it builds a non-generic class from several values, each a child node like
  a `Tuple`'s (`ArticleState(post, favorite)`).
- `Copy` — design.md §2.5's Copy: `form.copy(link = editLink(form.link))`, a data class's `copy` with
  every field named, recognized by the callee's shape. The source and every new value are children on
  the same incoming value, like a `Tuple`'s. Needs `Call.argumentNames`, which only the standalone
  adapter fills.
- `Literal` — a constant step (M6): `Unit`, `42`, `"x"`; what a port call's constant argument
  (`getSelectedTopics(Unit)`) or a loop's constant initial state reads as, so the flow doesn't feed
  the port the previous step's value. `Unit` generates `kotlin.Unit`.
- `Project` — design.md §2.5's Project (M6): reads one property of the value flowing in
  (`loaded.first`); generated as its own step, `val step2 = step1.first`.

Since M6 step 2 the parsers also read the forms agents write (`docs/jetnews.md`): a nested call
`f(g(x))` is a `Passing` of `g` then `f` (`Passing.then`/`argumentStep`), any block of statements
(`run { }`, a loop step, a race branch, a `when` arm, a multi-statement `invoke`) is a `Passing`
whose `bindings` keep the code's own `val` names (`Passing.parseBlock`), loops keep their lambda's
parameter name (`stateName`), `Branch` keeps its subject's name (`subjectName`) and reads an
unbound `when (x)` (`WhenExpr.subject`). A name passed as an argument is a `Ref` step, and
`flowing` (`actions/Flowing.kt`, run once by `ActionDefinition.parse`) drops it where it only names
the value already flowing in, so a reach-back (`toggleFavorite(post.id)` after `showArticle(…)`)
stays visible; race branches keep their parameter names for that (`Race.parameterNames`). A
constant is a `Literal` step; a loop's initial state and a race's input are read the same way as a
port call's argument. Any other argument the model
can't read (an operator, `if`: the IR's `Opaque` keeps the calls inside it) fails the parse instead
of being dropped.
- `TodoStub` — placeholder generated/rendered when a slot is empty.

Of design.md §2.5's full value-plumbing palette, `Tuple`, `Ref`, `Construct`, `Copy` and `Project` are
implemented; `Select`/`Guard`/`Not` are not — each is an independent, bounded
follow-up in the same shape as the existing nodes.

`ActionLayout.parse` (the dispatcher in `ActionLayout.kt`) tries every node parser in turn, on the
calling thread, against an IR expression and requires **exactly one** to succeed — zero or
multiple matches are both errors (ambiguous grammar is a bug, not a feature). It used to race them
on `Dispatchers.Default` inside IntelliJ's `runBlockingCancellable`, which threw headless and
deadlocked on deep trees (`docs/spike-headless-parse.md`). Parsers match on resolved Kotlin FQNs
(e.g. `kotlin.run`, never UAST's JVM facade name `kotlin.StandardKt.run`) or, for library-derived
nodes and `Construct`, on the resolved callee's signature shape. A call to a top-level function or
constructor parses the same written fully qualified (generated) or imported (how people and agents
write it: `Expr.topLevelCall`), so `GuessGame` with imports, no backticks and no annotations parses
to the same tree. Generation stays canonical and fully qualified, and the rest of the grammar
(named SSA `val`s in `run { }`, `a.to(b)`, `when (val branch = …)`, `{ state -> }`) is still
required — see the spike doc's list of what free-form code trips on.

`ActionDefinition` is the top-level container (maps to a generated Kotlin class): it holds a
name, a `body: ActionLayout?`, derives constructor dependency ports automatically by
walking the body's leaf `Action`s, threads type variables through `inferType` to produce a
type-checking generated class, and (`portDefaults: Map<String, PortDefault>`)
attaches each derived port's assembly-plane default, when it has one other than "required" (design.md
§1.6, §5.1) — see "T-function recognition" below. `declaredTypes` (set by `parse` from the class's own
source) seeds that inference, so a class written with real types keeps them (`docs/port-types.md`).

### Pluggable node palette (`actions/ScopeCall.kt`, `actions/NodePalette.kt`)

Decision (2026-11-19): no hardcoded library names, no runtime. Built-in nodes exist only for
Kotlin language constructs (`Passing`/`run`, `Tuple`, `Ref`, `Branch`/`when`) and the leaf
`Action`; everything else is recognized by the *shape* of whatever is on the classpath (design.md
D9). `KotlinAnalysis` builds a `FunctionSignature` IR (`analysis/FunctionSignature.kt`) via the
Kotlin Analysis API — both for a parsed call site (`Call.signature`) and for discovery
(`discoverTopLevelFunctions`, over `KotlinTopLevelFunctionFqnNameIndex`, sources and library
binaries alike). UAST can't be used for this: it only shows the JVM view of a compiled function
(facade class name, `Function0`, an extra `Continuation`, `Object` for `Nothing`). `ScopeKind.of`
classifies a signature; `NodePalette.of` collects the kinds; the tool window provides the palette
to the "add node" menu via `LocalNodePalette`. Two shapes exist today (`ScopeKind`, `LoopKind` —
the latter also exposes its again/exit `ConstructKind`s, which `KotlinAnalysis` finds by expanding
the step type's sealed cases one level, `TypeShape.Class.sealedCases`); combinators
(an `Action` subclass taking `Action`s, e.g. `TryAgain`) and T-function bindings (`Show`) are the
next shapes. Kotlin's own stdlib (`kotlin.*`) never contributes kinds. See `docs/example-palette.md`.

### T-function recognition (`actions/Show.kt`)

A port is a T-function purely by its `ActionDefinition.portDefaults` entry being `Show` — attached
at the *definition* level, not baked into a leaf node's type or a flag (two earlier designs tried
both; see `docs/example-rung3.md`). `PortDefault` is a sealed interface (`ActionDefinition.kt`)
with `Show` (`actions/Show.kt`) as its only implementation today — `com.genovich.components.Show`
is the only recognized T-function binding, matched by `Show.parse`, a standalone recognizer,
**not** an `ActionLayout.UExpressionParser` and not registered in `ActionLayout.parse`'s
dispatcher, since `Show` marks a *dependency-plane* (assembly) default value, not a function-body
node. `ActionDefinition.parseAssembly` (design.md §2.8, `docs/example-rung7.md`) calls `Show.parse`
per assembly parameter with a default expression, to recover `portDefaults` when a project is
reopened — see "Dependency-plane round-trip" below. The standalone engine also marks ports from code
wired by hand: a `Pair` with a `UiState` flow, or a `Show(…)` handed over where the app is built
(`WiringReader`, `docs/port-types.md`). Whether T-function recognition should be
customizable (a registry, not one hardcoded FQN) or support multiple T-function *kinds* is an open
hypothesis — see design.md §5.1's "Open question" note — not implemented.

### Dependency-plane round-trip (`ActionDefinition.parseAssembly`)

`portDefaults` (which ports are T-functions) lives only at the definition level, never in the body
tree — so re-parsing `<Name>.kt` alone always yields `portDefaults = emptyMap()`.
`ActionDefinition.parseAssembly(functionInfo, definition)` recovers it from a parsed
`<Name>Assembly.kt`: `KotlinAnalysis.parseFunction(uMethod: UMethod): FunctionInfo` is the IR
adapter for a **top-level function** (a shape no prior parser needed, since every node parser
matches an expression inside a class's `invoke()` body) — note Kotlin surfaces a top-level
function's UAST node as a `UMethod` of a synthetic `<FileName>Kt` facade `UClass`, not directly off
`UFile`. `parseAssembly` is scoped to exactly what `generateAssembly` emits today (a required
parameter vs. a `Show`-defaulted one), not design.md §2.8's fuller dependency-plane grammar
(child-assembly wiring, decorators, shared singletons), which `generateAssembly` doesn't produce
yet either. `VisualIdeToolWindowFactory`'s file-scan calls it via `withRecoveredPortDefaults` to
merge recovered T-function attachment into a freshly reparsed definition. See
`docs/example-rung7.md`.

### Round-trip contract

The diagram is the source of truth (`docs/design.md` D6): `generate` is deterministic, `parse`
reconstructs the model from generate's own canonical output, and `generate ∘ parse ∘ generate`
must be a fixed point (H1). When changing any node's `generate()`, its `parse()` must be updated
in lockstep, and vice versa — they are two halves of one contract, verified by round-trip tests
(see `GuessLoopRoundTripTest`).

### Implementation status (the design doc's rung ladder, §6)

- **Rung 0 (done)** — round-trip works (H1) for `RepeatWhileActive(Passing[Action, Action])`
  using a shared `<Input, Output>` placeholder type.
- **Rung 1 (done)** — real per-port type inference (H2): each port gets its own inferred
  `Action<In, Out>` type via `inferType`, and the generated code actually type-checks.
- **Rung 2 / Step 1 (done)** — assembly file generation (`ActionDefinition.generateAssembly()`),
  the wiring half of H3. See `docs/example-rung2.md`. `parseAssembly` (dependency-plane
  round-trip) is now done too — see "Dependency-plane round-trip" above and `docs/example-rung7.md`.
- **Rung 2 / Step 2 (done)** — T-function ports (`ActionDefinition.portDefaults`, recognized via
  `com.genovich.components.Show` — see "T-function recognition" above) and the derived
  `<Name>UiStateFlow` projection (`ActionDefinition.generateUiStateFlow()`), the projection half of
  H3, plus H7. See `docs/example-rung3.md`.
- **Rung 2 / Step 3 (done)** — `@Node`/`@Diagram(checksum)` emitted on every generated class;
  drift detection (`ActionDefinition.isDrifted`) recomputes the checksum on parse and flags
  hand-edited bodies, though it isn't surfaced in any UI yet. `layout` stays an unimplemented
  stub. Validates H4. See `docs/example-rung4.md`.
- **Rung 4 (done)** — the engine IR / `KotlinAnalysis` UAST-adapter boundary (D12) is interposed;
  node parsers consume the IR (`com.genovich.visualide.analysis`), not raw UAST. Validates H5.
  See `docs/example-rung5.md`.
- **Rung 5 (done)** — named SSA `val`s (the predicted H6 break), `Tuple`/`Ref` value-plumbing
  nodes, `Branch` over a sealed type, and the full `GuessGame` specimen (two T-functions)
  round-trip and type-check. Validates H6, completes H7. See `docs/example-rung6.md`.
- **Known gaps, called out explicitly in the rung docs (not silently missing)**:
  - Loop exit: done via `StateLoop` (`updateLoopUntil`); see `docs/example-palette.md`.
  - Optional Parallel rung (D13, timeout-racing node) never attempted.
  - `Select`/`Guard`/`Not` value-plumbing nodes not built.
  - `parseAssembly` only round-trips what `generateAssembly` emits (required + `Show`-defaulted
    ports) — design.md §2.8's fuller grammar (child-assembly wiring, decorators, shared
    singletons) is generated by neither side yet.
  - Drift detection has no UI surface, and doesn't cover the assembly file (only the function
    file's body has a checksum).
  - Customizable/multi-kind T-function recognition (design.md §5.1) is still a hardcoded FQN.
  - See `docs/implementation-plan.md` for the full step-by-step history and
    `docs/design.md` §6.3–6.4 for the ladder these rungs climbed.

### Engine IR / `KotlinAnalysis` boundary, not raw UAST

Node parsers consume the engine's own IR (`com.genovich.visualide.analysis`: a sealed `Expr` with
call/qualified-call/lambda/reference shapes, plus `WhenExpr`/`WhenCase` for `Branch` and a
`ClassInfo` for the `ActionDefinition.parse` entry point), not `org.jetbrains.uast` directly —
`KotlinAnalysis` (`parseClass`/`toExpr`) is the sole UAST↔IR adapter, interposed in rung 4 to keep
the engine portable beyond IntelliJ (`docs/design.md` §4.5, D12). Resolution
(`resolvedName`/`resolvedQualifiedName`) is computed eagerly by the adapter and carried as a field
on every `Expr` variant; `resolvedQualifiedName` is always the Kotlin FQN (the UAST adapter asks
the Analysis API for a call's callee rather than reporting UAST's JVM light method). The IR lives
in `engine/`, the adapter in `plugin/`, so a node can't import UAST at all — extend the IR instead
if it can't express a new shape. `FunctionSignature.isPublic` keeps `internal` library functions
(public in bytecode, e.g. `kotlinx.coroutines.internal.loop`) out of the palette.

### Tests

`plugin/src/test/kotlin/.../GuessLoopRoundTripTest.kt` and `StateLoopTest.kt` are the reference
tests for the round-trip contract, built around a synthetic "guess the number" specimen. Tests
that need no host (generation, the parser dispatcher on hand-built IR, the palette's shape rules)
live in `engine/src/test` and run in seconds.
Every fixture test uses the shared `ComponentsProjectDescriptor` (`TestSupport.kt`), which attaches
the real `kotlin-stdlib.jar` (the default light project has no Kotlin runtime, so `run` wouldn't
resolve) **and the real published `com.genovich.components` jars** from the `componentsLibrary`
Gradle configuration (passed to the test JVM as `-Dvisualide.componentsLibrary`; never put them on
the test classpath itself, they'd bring a second kotlinx-coroutines next to the IDE's).
Library-derived nodes are tested against those real jars (`ScopeKindDiscoveryTest`, and
`WHILE_ACTIVE` in every loop test). `@Node`/`@Diagram` (not published yet) come from the repo's
`annotations/` module, whose jar is part of `componentsLibrary` too; everything else (`Action`, `Show`, `UiState`,
`combine`, `emitSelfWhenHaveValue`, `updateLoopUntil`, `OneOf`, kotlinx `StateFlow`) is the real
0.2.0 library. Note the real `Show` has two constructors, so a `Show(uiStateFlow.xFlow)` default
only resolves (and is recognized) when the `<Name>UiStateFlow` class exists. Follow this pattern
for new node-type round-trip tests.

`demo/GuessGameDemo` is a standalone Gradle project holding the plugin's raw generated GuessGame
files on the real library; its `GuessGamePlaysToAWinTest` plays them to a win (CI runs it). If you
change generation, regenerate those three files and keep that test green.

`demo/talk` is the talk's demo: `prepare` writes three copies of a readable GuessGame outside the
repo (the start, a commit with a planted bug, a finished feature), `make-gif` cuts the README's GIF
from the recording. CI runs `prepare` and checks the copies. See `demo/talk/README.md`.
