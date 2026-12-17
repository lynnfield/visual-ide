---
name: replay
description: Record a run of functions-based Kotlin (com.genovich.components Action classes) at its ports, show it on the flow, and replay it as a regression test. Use when asked to reproduce or pin down a bug in such a flow, to prove a fix, to explain what a run did, or to turn a good run into a test.
---

# Record and replay a run

Every effect in a functions-based flow goes through a port, and every port is a constructor
argument. So a run is fully described by its port calls: what each port got and what it answered.
Record those calls once and the run can be drawn on the flow, compared with changed code, and played
back as a test, with no mocks written by hand. The Visual IDE MCP server does the work; this skill is
the order to do it in.

## Steps

1. **Check first.** Call `check`. The class must parse and its `<Name>Assembly.kt` must exist
   (`generate` with `write=true` makes it).
2. **Set up recording.** Call `record` with the class name. It writes two generated files into the
   project's tests, in the class's package: `RunJournal.kt` (the recorder, no library needed) and
   `<Name>Recording.kt` (the assembly with every port and the run recorded). Don't edit them; call
   `record` again after the class's ports change.
3. **Record the run.** In a test, build the class with `<Name>Recording(journal = journal, …)`
   instead of `<Name>Assembly(…)`, with the same arguments, and drive it the way the bug happens:
   for T-functions, the scripted-player pattern from the `functions-based` skill. Write the journal
   in a `finally`, so a run that hangs or throws is still recorded:

   ```kotlin
   val journal = RunJournal("specimen.GuessGame")
   val game = GuessGameRecording(journal = journal, uiStateFlow = ui, compare = realCompare)
   try { withTimeout(5_000) { game(42) } }
   finally { journal.writeTo(File("journals/too-low-loops-forever.journal.json")) }
   ```

   Name the file after what the run shows. Keep journals the user may want to keep under
   `journals/` in the project, and throwaway ones under `build/`.
4. **Show it.** Call `trace_run` with the journal. It places every recorded call on the flow (node
   ids like `0.0.2`) and says whether the run finished, stopped while waiting at a T-function, or
   diverges from the code as it is now. Where the host shows MCP Apps the flow is drawn with the run
   on it; otherwise give the user `build/visual-ide/run.html`. Explain the run from it: which
   answers the outside world gave, which arm each `when` took, where it stopped.
5. **Pin it down.** Call `replay` with the journal. It writes `<Name><Run>ReplayTest.kt`: every port
   answers from the recording, and the test fails at the first call the code makes differently.
   If the tool lists values it couldn't write as Kotlin, fill in each `TODO(…)` it left.
6. **Fix and prove.** For a bug, the replay of the buggy run is the test to turn green, but only once
   it says what the correct run is. A recording of a buggy run records the bug, so either record the
   run again after the fix (step 3) and replay that, or edit the generated test's expected calls to
   the correct ones and say so. `trace_run` on the old journal shows exactly where the fixed code
   parts ways with the buggy run; that divergence, at the step you changed, is the evidence the fix
   does what it should. Run the project's tests and report.

## What a divergence means

`trace_run` and the replay test report the same thing, at the same call:

- "the flow calls `x` here, the recording has `y`": the code now calls ports in another order, or a
  step was added or removed.
- "`x` gets A here, the recording has B": the code feeds the port something else (often a pair in
  the wrong order, or the wrong step's value).
- "none of the cases": a port answered with a case the `when` doesn't handle.
- "the recorded run had returned" / "the recording goes on": the loop exits earlier or later.

## Limits

- Values are compared as `toString()` text. A class without a readable `toString()` (not a data
  class or object) records as its class name and can't be told apart.
- The replay answers every port from the recording, the logic ports too. To run a port for real,
  pass its implementation in the generated test instead of `replay.port("…")`; it is then no longer
  checked.
