# Pluggable node palette: `whileActive` inferred from the real library

Plan step "Now" 2–3 (next-steps plan, 2026-11-30): stop hardcoding library names; recognize nodes
by signature shape on the classpath. First proof: delete the hardcoded `RepeatWhileActive` node and
get `whileActive` back purely by inference from the real `com.genovich.components` 0.2.0 jar.

## Why

Every earlier node hardcoded one library FQN in both `generate` and `parse`. The plugin's test
stubs had drifted from the published library (`repeatWhileActive` vs. the real `whileActive`;
`retryUntilResult` doesn't exist at all), so generated code only compiled against the stubs.
Decision 2026-11-19: functions should be as pluggable as possible, with no runtime; the plugin
should learn the palette from attached libraries (design.md D9: "the descriptor is inferred from
the Kotlin signature").

## What was added

- **`analysis/FunctionSignature.kt`**: an IR for a function *declaration*: FQN, `inline`,
  top-level, extension, type parameters, value parameters and return type, with types reduced to a
  `TypeShape` (`Nothing`, a type parameter, a function type with its arity and return, or other).
- **`Call.signature`**: `KotlinAnalysis` attaches the resolved callee's signature to every call.
- **`KotlinAnalysis.discoverTopLevelFunctions(project, scope)`**: walks
  `KotlinTopLevelFunctionFqnNameIndex` (project sources and library binaries), pre-filters on PSI
  (`inline`, one parameter) and returns signatures.
- Both use the **Kotlin Analysis API**, not UAST. UAST shows a compiled library function only in
  its JVM form (`WhileActiveKt.whileActive(Function0, Continuation): Object`), which loses
  `inline`, the function type and `Nothing`, the three facts the shape test needs. This stays
  inside the host adapter; `actions/` still sees only IR.
- **`actions/ScopeCall.kt`**: the generic node `ScopeCall(kind, body)` plus `ScopeKind.of(signature)`,
  which accepts a top-level, non-extension `inline` function outside `kotlin.*` whose only
  parameter is `() -> R`, returning `Nothing` (`Returns.Nothing`) or that same `R`
  (`Returns.BlockResult`). `generate`, `parse` and `inferType` are the old loop node's, keyed by
  `kind` instead of a constant.
- **`actions/NodePalette.kt`**: `NodePalette.of(signatures)` is the library-derived half of the
  "add node" menu. The tool window computes it when a file opens and provides it as
  `LocalNodePalette`; `AddNewLayoutButton` lists each kind by its simple name.
- **Removed:** `RepeatWhileActive`, `RetryUntilResult` (no real target), and their stubs in
  `testData/specimen/Components.kt`.

## Expected generated code

Unchanged in shape; only the FQN is now the real one:

```kotlin
override suspend operator fun invoke(input: Input): Nothing =
    com.genovich.components.whileActive {
        run {
            val step1 = `readGuess`(input)
            val step2 = `checkGuess`(step1)
            step2
        }
    }
```

## Tests

- `plugin/build.gradle.kts` adds a non-transitive `componentsLibrary` configuration
  (`com.genovich.components:while-active-jvm:0.2.0`) whose jars reach the test JVM as
  `-Dvisualide.componentsLibrary`. They are attached to the light project as a library, not put on
  the test classpath, which would add a second kotlinx-coroutines next to the IDE's.
- `TestSupport.kt`: the shared `ComponentsProjectDescriptor` (stdlib plus components jars)
  replaces the per-test copies, and `WHILE_ACTIVE` is the kind tests expect.
- `ScopeKindDiscoveryTest`: discovery finds `whileActive` in the real jar; a project's own
  `inline fun <T> retrying(block: () -> T): T` is a node too, while a two-parameter inline helper is
  not; plus the shape rules (non-inline, `kotlin.*`, lambda with parameters, non-`Nothing`/`R`
  return are all rejected).
- `GuessLoopRoundTripTest` asserts that the reparsed loop's kind equals `WHILE_ACTIVE`, recovered
  from the call site's signature. `testGuessLoopTypeChecks` and the GuessGame tests type-check the
  generated code against the real `whileActive`.

Verification: the full `:plugin:test` passed (23 tests, 10 classes) on 2026-11-30.

## Limitations, feeding back into the plan

- Only one shape is inferred. Next: combinators (an `Action` subclass whose constructor takes
  `Action`s: `TryAgain`, `ShowProgress`), T-function bindings (`Show`), and `updateLoopUntil`
  (`(initial: S, step: (S) -> OneOf<S, R>): R`), which is the exitable loop.
- Generated assembly and `UiStateFlow` code still target the stubbed `Show`/`StateFlow`/`combine`
  and `@Node`/`@Diagram`, so the whole output does not yet compile against the real library.
- Discovery scans all top-level function keys in the index on each file switch. That is fine for
  the specimen; a large project may want it cached per module and invalidated on library changes.
- The kind is matched by signature shape alone, so any library function of the same shape
  becomes a node. That is intended (pluggable), but the menu has no grouping or filtering yet.
