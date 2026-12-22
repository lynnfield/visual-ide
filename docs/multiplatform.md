# Kotlin Multiplatform projects

What it took for the engine to open a real Multiplatform app: a private wasmJs app with a JVM
server, written functions-based by hand on `com.genovich.components`. Its logic lives in a shared
module's `commonMain`, and that module has a `jvm()` target for the server.

## Before (engine 0.3.3)

The init script failed twice before any code was read: the Gradle configuration cache (on in the
project) forbids a task that reads the project model, and a Multiplatform module has no `main` source
set, only an `android` extension whose debug classpath doesn't resolve outside an Android build.
Reading the sources by hand gave 38 compiler errors in code that compiles.

## What was added

- **The init script reads a Multiplatform module through its JVM target**: that compilation's
  dependencies and source sets. Generated source folders and included builds' jars are built first,
  since they are on the classpath. A module without a JVM target is listed as skipped.
- **The configuration cache is off for that one Gradle run**, by property. The project's own setting
  and cache are untouched.
- **No jar of a module whose sources are read.** `:server` depends on `:shared`: both are read as
  sources, so Gradle doesn't have to compile `:shared` first.
- **Shared source sets are a module of their own** in the analysis session
  (`GradleClasspath.commonSourceRoots`), which the platform code refines. An `expect` and its `actual`
  in one module is a compiler error. Both are analysed for the JVM, against the JVM jars.
- **kotlinx.serialization's compiler plugin runs in the session** (`SerializationPlugin.kt`), so
  `Document.serializer()` resolves. The Analysis API has no stable way to add one, so that file uses
  its internals: check it first when bumping the Analysis API. Other compiler plugins still don't run.
- **The classpath cache notices included builds.** It keeps a fingerprint of their sources, because
  the project sees them as jars.
- **`flow_diff` keeps generated sources.** A source folder git ignores has no version at a revision,
  so the comparison reads it as it is now.
- **A block body with one call and no `return` is read** (any project, not only Multiplatform):
  `override suspend fun invoke(input: Int) { accept(input) }` used to show as an empty flow, with no
  error. If the statement can't be read, `check` now reports it.

## After

On that app, in a 4-core cloud container: 85 files (the shared module and the server), 0 compiler errors.
The edit hook takes 19 s the first time with Gradle already warm, then 12 s.

`MultiplatformTest` builds a small project with all of the above and opens it through its own Gradle.

## Limits

- **Modules without a JVM target aren't read**, such as a wasmJs app module. Neither is code in
  `wasmJsMain`, where such an app wires its flows. The CLI lists the skipped modules; the hook says nothing about edits in them.
- **Android targets of a Multiplatform module aren't read.**
- **Only classes extending `Action` are flows.** One extending `ActionBase`, `Action`'s own parent, or
  a `suspend` function type isn't recognized yet. That is the next step.
- The frozen IntelliJ plugin's adapter still drops a block body without a `return`.
