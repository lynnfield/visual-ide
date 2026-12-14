# Spike: the engine headless, on the standalone Kotlin Analysis API

A throwaway spike for M2 of the Claude plugin pivot (see the "Visual IDE: next steps" plan): can the
parse/palette engine run outside IntelliJ, on the Kotlin Analysis API published on Maven Central,
with the classpath read from Gradle? Code: `spikes/headless-parse/`, a standalone Gradle build that
leaves the plugin's build alone.

**Answer: yes.** The plugin's engine sources (`actions/`, `analysis/` IR, `types/`) compile and run
unchanged except one file, behind a ~340-line second adapter (`StandaloneKotlinAnalysis`, PSI +
Analysis API → the same IR `KotlinAnalysis` builds from UAST). On `demo/GuessGameDemo` it parses
GuessGame into the same tree the round-trip tests expect, regenerates the file **byte for byte**,
reports no drift, recovers both T-function ports from `GuessGameAssembly.kt`, and infers the palette
(`updateLoopUntil` loop with `OneOf.First`/`OneOf.Second`, `whileActive`) from the jars Gradle reports.

## What was built

| Piece | What it does |
|---|---|
| `build.gradle.kts` | Compiles the plugin's `plugin/src/main/kotlin` minus `KotlinAnalysis.kt`, `toolWindow/`, `ui/`, on Kotlin 2.5.0 with `org.jetbrains.kotlin:kotlin-analysis-api:2.5.0` (one aggregate artifact on Maven Central), Compose desktop jars (the nodes still have `@Composable Render`), and a patched copy of `ActionLayout.kt` (below). |
| `stubs/` | 6 no-op stand-ins for `com.genovich.visualide.ui.*` and 2 for Jewel's `Checkbox`/`Text`: the UI symbols the nodes import. Nothing headless calls them. `runBlockingCancellable`/`getOrLogException` needed no stub: the Analysis API ships IntelliJ core. |
| `StandaloneKotlinAnalysis.kt` | The second adapter: `parseClass`, `parseFunction`, `toExpr`, palette discovery. The signature/type-shape half is copied from `KotlinAnalysis` verbatim, since it was already Analysis API. |
| `GradleClasspath.kt` + `visual-ide-classpath.init.gradle` | Runs the project's own `gradlew` with an injected init script that prints the main compile classpath, Kotlin source roots and JVM target. The analysed project's build files are untouched. |
| `Main.kt` | Builds a standalone session (JDK + classpath library + source module), prints the compiler's own errors per file, then feeds every `Action` class and `*Assembly` function to `ActionDefinition.parse`/`parseAssembly`, and the classpath to `NodePalette.of`. |
| `testdata/agent-style/` | GuessGame written the way people and agents write Kotlin (two variants, below). |
| `testdata/android-sample/` | A minimal Android library (AGP 8.13.1, compileSdk 36, an AAR dependency, a string resource). |

Run it: `cd spikes/headless-parse && ./gradlew installDist && build/install/headless-parse-spike/bin/headless-parse-spike ../../demo/GuessGameDemo [extra source root …]`.
`VISUAL_IDE_NORMALIZE_IMPORTS=1` turns on the import experiment. The Android sample needs `ANDROID_HOME` or a `local.properties` with `sdk.dir`.

## Results

GuessGame on the demo project (warm Gradle daemon, 4-core cloud container):

```
== Gradle: 9 classpath entries, 2 source roots (0.8 s)
== Standalone session built (1.1 s)
-- GuessGame.kt: 0 compiler errors            (all 5 files: 0)
-- class GuessGame (IR in 0.95 s)
   body: StateLoop > Passing > Action > Tuple > Ref > Ref > Action > Branch > Passing > Action > Ref > Construct > …
   ports: {askGuess=(Input, T1), compare=(kotlin.Pair<Input, T1>, T2), showResult=(T2, T3)}
   drifted: false  (checksum present)
   regenerate == file on disk: true
-- assembly GuessGameAssembly: T-function ports = [askGuess, showResult]
== Palette from the classpath (0.2 s)
   scope com.genovich.components.whileActive returns=Nothing
   scope kotlinx.coroutines.internal.loop returns=Nothing      <- false positive, see below
   loop  com.genovich.components.updateLoopUntil again=…OneOf.First exit=…OneOf.Second
```

The whole process takes about 4 s end to end. The first class pays the analysis warm-up (~1 s); the
next ones take 0.08 to 0.15 s.

**Does standalone resolve everything UAST resolved?** Yes, for everything here: every file in the
demo, both agent-style variants and the Android sample report **0 compiler errors** once the JVM
target and the R class are supplied (below). A side effect worth keeping: the same session gives the
compiler's diagnostics, so M3's `check` can say "this edit doesn't type-check" without running Gradle.

**How big is it?** The runtime classpath is 105 MB in 72 jars: the Analysis API is ~76 MB of it
(`kotlin-analysis-api-implementation` alone is 50 MB) and Compose ~15 MB, which the M2 split
removes. So ~90 MB for the headless engine.

### Imports (how agents write code)

| Variant | As is | With `VISUAL_IDE_NORMALIZE_IMPORTS=1` |
|---|---|---|
| **A. Imports only** (`ImportsOnly.kt`): the generated GuessGame, same structure, but with imports, no backticks, normal formatting, no `@Node`/`@Diagram` | Fails at the top: `StateLoop` (and `ScopeCall`) require the `pkg.f(…)` qualified-call shape | **Parses** into the identical tree, 0 drift |
| **B. Agent natural** (`AgentNatural.kt`): same game written freely | Fails at the top | Still fails |

The normalization is adapter-only, about 20 lines: an unqualified call to a top-level function or
constructor from another package is reported as if written fully qualified. It is off by default
because it changes what "canonical" means; flag 1 should decide whether it becomes the rule. With it
on, the generated `GuessGameAssembly` still round-trips (same-package calls are left alone).

Variant B fails for reasons that are grammar, not imports. From the parsers' checks, each of these
would fail on its own:

1. The loop lambda's parameter is `secret`; `StateLoop` requires it to be named `state` (observed: this is the first failure once imports are normalized).
2. No `run { }` wrapper: the lambda body is several statements; `StateLoop` wants one expression.
3. `showResult(comparison)` is a bare statement; `Passing` wants every statement but the last to be a `val`.
4. The block ends in a `when`, not in a reference to the last `val`.
5. `secret to guess` is infix: a binary expression, not the `a.to(b)` call `Tuple` matches.
6. `when (comparison)` binds no `val`; `Branch` requires `when (val branch = …)`.
7. `TooLow, TooHigh ->` is equality on objects, not `is` checks; those arms have no case type and get dropped.

That list is what the `functions-based` skill has to teach, or what the grammar has to relax. Names
(1), infix `to` (5) and the `when` subject (6) look cheap to accept in the parsers; 2 to 4 are the
SSA normal form itself and are better taught.

### Android

The sample library resolves completely, including `android.content.Intent` (from `android.jar`) and
`androidx.core.app.ShareCompat` (from an AAR), and `R.string.share_title` once R is generated. What
it took, all in the init script:

- **Platform classes** come from `android.bootClasspath` (the SDK's `android.jar`), not from any configuration.
- **AARs** only become jars through AGP's artifact transform: `debugCompileClasspath` viewed with `artifactType = android-classes-jar` (an AGP-internal attribute name, not public API). It yields `*-api.jar` files.
- **R is generated**: unresolved until `generateDebugRFile` (library) or `processDebugResources` (app) has run. The init script now depends on it and adds the resulting `R.jar`. It's ~1.5 s, but reading the classpath is no longer side-effect free.
- **The JVM target must be passed through**: with the default (1.8) every call to an inline library function compiled for 11+ is an `INLINE_FROM_HIGHER_PLATFORM` error. The init script reads it from the Kotlin compile task.
- Resolving the classpath made AGP **download Build-Tools 35 and Platform-Tools** into the SDK on first run, and fail outright until `android.useAndroidX=true` was set. A tool that "only reads" can still mutate the user's SDK.

## Findings that feed back into M2

1. **The engine isn't host-free yet, in two ways the IR boundary (H5) didn't catch.**
   - `ActionLayout.parse` uses IntelliJ's `runBlockingCancellable`, which throws headless ("There is no ProgressIndicator or Job in this thread"): the parsers run on `Dispatchers.Default` workers that only carry an IntelliJ job context inside the IDE.
   - With plain `runBlocking` it **deadlocks** instead: each nesting level of the parser race parks a `Dispatchers.Default` worker in a blocking wait, and GuessGame nests deeper than the 4 workers of a 4-core machine. The spike patches the copy to run the race on the calling thread (`runBlocking` + plain `async`), with identical results. The same structure may be able to starve the IDE's pool on a low-core machine; not checked. M2 should make `parse` plain sequential code: the parsers are pure and take microseconds.
2. **The IR carries a UAST quirk.** For a call, UAST resolves to the JVM light method, so `Passing` matches `kotlin.StandardKt.run` (the file facade), while `Tuple` matches `kotlin.to` from a qualified expression. The standalone adapter reproduces this with `containingJvmClassName`. M2 should normalize the IR to Kotlin FQNs (`kotlin.run`) in both adapters.
3. **Palette false positive:** `kotlinx.coroutines.internal.loop` is classified as a scope node. It's `internal` (and inline, `() -> Unit`, returns `Nothing`). Discovery should skip non-public functions, in both adapters.
4. **Discovery needs another index headless.** IntelliJ's `KotlinTopLevelFunctionFqnNameIndex` doesn't exist standalone; the spike lists the packages in the classpath jars and walks `findPackage(…).packageScope`. 0.2 s on the demo, 0.5 s with the Android classpath.
5. **Compose and Jewel in the nodes** are the remaining coupling (`Render`, `MutableState`, `mutableStateOf` in constructors). The stubs show exactly which symbols the split has to move out.

## Risks

- **Android (main risk).** The library sample works, but these are untested: app modules with many variants and flavors, multi-module projects (a project dependency's `android-classes-jar` makes Gradle compile that module first), generated sources (BuildConfig, view binding, KSP/kapt output), compiler plugins whose synthesized members the session won't see without `registerCompilerPluginServices` (Parcelize, kotlinx.serialization), and Kotlin Multiplatform projects (no `sourceSets.main`; the init script prints nothing). The next check is JetNews itself, on Vladimir's Mac where Android Studio and the SDK already are.
- **Distribution size, ~90 MB.** Too big to commit into a plugin marketplace repo. M3 needs to download the engine on first run (a release asset) or build it from source with Gradle on first run.
- **Freshness.** A standalone session snapshots the files when it's built. For an MCP server that lives across edits, the session has to be rebuilt per check (~1 s plus warm-up) or the Analysis API's modification tracking wired in. The spike didn't try either.
- **Version coupling.** Analysis API 2.5.0 analyses the project's Kotlin 2.2.21 code fine, and the published artifacts only exist from 2.5.0-Beta2 on. The engine must be built with Kotlin 2.5+ (2.2.21 can't read 2.5 metadata), so the M2 engine module needs its own Kotlin version, separate from the frozen IntelliJ plugin's.
- **Gradle cost.** About 1 s with a warm daemon here. A cold daemon starts slower, and a first run on a fresh machine also downloads the project's Gradle plugins and dependencies before it can answer. The hook in M3 should cache the classpath and re-read it only when build files change.

## Limitations of the spike

- One JVM project, one Android library, one agent-style file pair. No timing on a large codebase.
- `ActionLayout.kt` is patched at build time, not changed in the plugin; the plugin is untouched.
- The import normalization is an experiment behind an environment variable, not a decision.
- No tests: it's a `main` that prints. M2 should turn the GuessGame checks into round-trip tests that run against both adapters.
