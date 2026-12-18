# M6: JetNews with Claude as author

M6 checks the approach on a real app: JetNews (Google's Compose sample) rebuilt functions-based in
[`lynnfield/compose-samples`](https://github.com/lynnfield/compose-samples), branch `functions-based`
(step 1) and PR #3 (step 2: loading, errors with retry, pull to refresh), with a Decompose twin on
`decompose` for comparison. That code was written by Claude before this plugin existed, in free
style, so it shows what agent-written code looks like when nothing checks the shape.

The plan, in order: make the engine read JetNews (this step), turn the plugin on for JetNews and
bring its flows into the shape with the hook, have Claude write the next JetNews feature with the
plugin, then write the numbers up here.

## Step 1: the engine reads JetNews

### Baseline (engine 0.2.0)

`visual-ide-engine <JetNews>` in a cloud container with the Android SDK from `dl.google.com`
(`platforms;android-35`, `build-tools;35.0.0`, `sdk.dir` in `local.properties`):

- **Classpath: no work needed.** All 45 files, 0 compiler errors, 57 s cold. The app module's
  variants, AARs, the Compose compiler plugin and generated `R` all resolve through the existing
  init script. The spike's main Android risk (`docs/spike-headless-parse.md`) is retired for
  single-module apps; multi-module and KSP are still untested.
- **Parse coverage: 1 of 18 `Action` classes** (`LoadAndShow`, and that one was wrong, see below).

| Why it failed | Classes |
|---|---|
| A leaf: no `Action` ports, plain Kotlin over a store or repository | 9 (10 with `SharePost`) |
| `parallel(input, { … }, { … })`, a race | `JetNews`, `ArticleFeature`, inside `ShowHome` and `ShowArticle` |
| `updateLoop(initial) { … }`, a loop that never returns | `ShowHome`, `ShowArticle`, `ShowInterests` |
| Grammar: block bodies, `if`, operators, `when` without a bound subject, nested calls | `Refresh`, `ShowHome`, `LoadInterests`, `ShowInterests` |

### What changed

- **Leaves.** A class extending `Action` with no `Action` ports is a port's implementation, not a
  flow (`GetFavorites`: `store.favorites.value`). `StandaloneProject.Definition.leaf` marks it, its
  body isn't parsed, `check` doesn't report it, `parse` lists it as a leaf, and the graph JSON
  carries `"leaf": true` (the viewer shows a grey "leaf" badge instead of a red "error").
- **`Race`** (`actions/Race.kt`), D13's parallel operator as a race, inferred from the signature
  shape `fun <I, O> f(input: I, b1: (I) -> O, b2: (I) -> O, vararg more: (I) -> O): O`. It is the
  first library node that isn't `inline` (a race launches coroutines), so palette discovery now also
  looks at functions with three or more parameters, and `FunctionSignature.Parameter` has
  `isVararg`. Branch lambdas may name their parameter (`{ postId -> content(postId) }`) or use `it`;
  generation writes `it`. Its type is the first branch type that isn't `Nothing`.
- **`EndlessLoop`** (`actions/EndlessLoop.kt`), the never-returning sibling of `StateLoop`,
  inferred from `inline fun <S> f(initial: S, step: (S) -> S): Nothing` (the real `updateLoop`).
  The step is `{ state -> … }` as generated; a step that ignores its state may leave the parameter
  out, as JetNews does (`updateLoop(Unit) { … }`).
- **Three silent losses are now errors.** Reading JetNews showed the engine dropping code without a
  trace, so the flow a reviewer sees could miss a port call the app makes:
  - a port call inside another call's argument: `selectTopic(showInterests(…))` read as
    `selectTopic` alone. `Action` and `Construct` now refuse an argument that calls a port
    (`Expr.nestedPortCalls`), with the fix in the message;
  - `LoadAndShow`'s `OneOf.First(show(loaded.first))` read as a bare `Construct`, dropping `show`
    (the same rule), so the one class that "parsed" in the baseline was wrong;
  - a block-bodied `invoke` kept only its `return` expression, dropping the statements before it
    (`Refresh`'s `waitForRefresh(Unit)`). The standalone adapter now hands the whole block on, no
    parser accepts it, and `check` says to write `invoke` as one expression.
- The viewer draws `Race` as a frame with its branches side by side ("first to finish wins") and
  `EndlessLoop` like `StateLoop` with an "again" loop-back. `RunTrace` walks an endless loop; it
  stops at a race with "can't trace a race yet" (branches' calls interleave in the journal).

### After

Coverage: **10 leaves, 2 of 8 flows parse** (`JetNews`, `ArticleFeature`), and every one of the
other 6 now fails loudly with a pointed `check` message (17 in all), for example:

```
ShowInterests.kt:25:13: shape: ShowInterests.invoke doesn't match the functions-based shape at
  `selectTopic(showInterests(InterestsState(input, getSelectedTopics(Unit))))`: no node parser accepts it.
Refresh.kt:26:52: shape: write `invoke` as one expression, `= run { val step1 = ...; ...; stepN }`:
  the model would drop every statement before the `return`.
ShowHome.kt:51:13: shape: bind the subject: `when (val branch = next) {`.
```

Those six are language grammar (named steps, `when (val branch = …)`, no `if`), which the skill
already asks for, not library shapes; step 2 brings them into the shape with the hook running.

### Known limits found on the way

- A race branch's port is typed with the race's input even when the code passes something else
  (`ArticleFeature`'s `{ close(Unit) }` shows `close: String → Unit`): the model reads a branch's
  port call input as the race's input, as it does for every port call.
- Android's `androidx.compose.runtime.remember` has the scope-call shape and shows up in the palette.
- The IntelliJ plugin's UAST adapter still keeps only the `return` of a block body; it is frozen.

## Step 2: the forms JetNews is written in

Vladimir chose (2026-12-17) to have the engine read JetNews's library shapes as written, then
(recommended mix) the language forms agents commonly write, leaving the rare ones for Claude to
rewrite with the hook on.

### What the engine reads now

- **Nested calls.** `f(g(x))` is `g`, then `f`: a `Passing` built by `Passing.then`. Same for a
  constructor (`OneOf.First(show(x))`) and a `when` subject (`when (val loaded = load(input))`),
  which used to drop `load` silently. A plain name as the argument is still "the value flowing in".
- **Property reads**: `Project` (design.md §2.5), `loaded.first`. Generated as its own step.
- **Blocks anywhere.** `run { }`, a loop step, a race branch, a `when` arm and a multi-statement
  `invoke` body are all `Passing.parseBlock`: `val x = …` names a step (kept in `Passing.bindings`
  and regenerated as written), a bare statement is a step nobody reads.
- **Names as written.** Loops keep their parameter's name (`{ posts -> }`, or `it`), `Branch` its
  subject's (`when (val loaded = …)`, or the name in `when (next)`); refs to them resolve in the graph
  and in `RunTrace`.
- **Hidden port calls fail.** An expression the IR has no shape for (an operator, `if`) is now
  `Opaque`, which keeps the calls inside it, so `ArticleState(post, post.id in getFavorites(Unit))`
  fails instead of reading as a bare `showArticle` with `getFavorites` gone.

### After

**3 of 8 flows** parse correctly: `JetNews`, `ArticleFeature`, `LoadAndShow` (it parsed before
too, without its `show` port). Four of the five left fail on one construct each:

| Class | Construct | Fix in JetNews |
|---|---|---|
| `ShowArticle` | `ArticleState(post, post.id in getFavorites(Unit))` | a step for the favorites, a port that builds the state |
| `ShowHome` | `HomeState(p, getFavorites(Unit))` | same |
| `ShowInterests` | `InterestsState(input, getSelectedTopics(Unit))` | same |
| `Refresh` | `if (showError(…)) OneOf.First(Unit) else OneOf.Second(input)` | `showError` answers a sealed type, `when` over it |
| `LoadInterests` | `coroutineScope { async … await }` | three loads in sequence, or a library "all" node |

Free GuessGame (`CheckerTest`'s `AgentNatural`) now fails only on the infix `to` and its
object-equality arms, down from seven grammar points.

### What the first JetNews edits found

Vladimir picked the mix (2026-12-18), so Claude started rewriting the five, hook on. The first
edit, `ShowInterests` with its port call moved into a `val`, passed the hook, and shouldn't have:

- **A constructor of names vanished.** `showInterests(InterestsState(input, selected))` read as
  `showInterests` fed `selected`: an argument the engine couldn't read and that called no port was
  taken as "the value flowing in". Now only a constant (`Unit`, a literal) is; anything else that
  doesn't parse fails, naming it.
- **So the engine reads constructors of several values**, design.md §2.5's Construct proper:
  `Construct(kind, arguments)`, each argument a child node like a `Tuple`'s, for a class that
  isn't generic. The viewer frames it ("ArticleState  builds") around its values. That alone
  brought `ShowHome` and `ShowInterests` in, unchanged.
- **A name that reaches back was read as the previous step.** In `{ post -> showArticle(…);
  toggleFavorite(post.id) }` the graph fed `toggleFavorite` what `showArticle` returned. Names
  passed as arguments are now `Ref` steps, and a pass over the parsed definition
  (`actions/Flowing.kt`) drops the ones that name the value flowing in anyway: the generated code and
  every existing tree are unchanged, the reach-backs show as `↖ post` reads. Race branches keep
  their parameter names (`{ post -> … }`) for this, and regenerate with them.
- **`Passing.then` spliced a node's whole subtree into the sequence** when the first part was a
  sequence (`body + node`: a node is an `Iterable` of its subtree). Hidden until a `when` subject
  was a nested call.

### JetNews after the rewrite

[lynnfield/compose-samples](https://github.com/lynnfield/compose-samples), branch
`claude/m6-jetnews-shapes` on top of step 2's: **all 7 flows parse, 9 leaves, 0 compiler errors**,
47 unit tests green. What Claude changed in JetNews, each edit checked by the hook:

| Class | Change |
|---|---|
| `ShowArticle` | a new leaf port `isFavorite: Action<String, Boolean>` replaces `getFavorites` + `in` |
| `Refresh` | `showError` answers `RefreshErrorAnswer` (`Retry`/`Keep`), a `when` over it replaces the `if` |
| `LoadInterests` | a leaf over the repository (same parallel, fail-fast loading); the three single-load leaves went |
| `ShowHome`, `ShowInterests` | unchanged: the engine reads them now |

Hook runs: 7, rejections caused by the edit itself: 2 (the callers of a changed port type, which
the compiler half of the hook caught; no shape rejection). The hook still exits 2 while *any* file
in the project has a problem, so until the last flow was fixed every edit was "rejected" for the
others. Fixed here: with `--focus` the check now exits 3 only for a problem in the edited file or a
compiler error anywhere (an edit breaks its callers), and stays quiet about other files' shape
problems.

Constants are `Literal` steps now (`reload(Unit)` stays `reload(kotlin.Unit)`, found when the first
JetNews recording diverged at its first call, `docs/record-replay.md`). Still approximate: `LoadInterests` shows as one leaf rather than three parallel loads (an "all"
node needs a library function to recognize).

## Step 3: record and replay on JetNews

`docs/record-replay.md` has the details. Interests (`ShowInterests`) and Home (`ShowHome`, a race of
Home, open article and pull to refresh in an endless loop) are each recorded by a scripted test,
traced, and replayed by a generated test; a planted bug fails the replay and the trace in both.
What it took: constants as `Literal` steps (the first trace diverged at call #0 on
`getSelectedTopics(Unit)`), recording a hand-wired class through its constructor, the project's own
`@Test`, rebuilding sets, maps and data classes, unused type variables dropped from `<Name>Recording`,
and races in `RunTrace` and `RunReplay`.


## Step 4: Claude writes a feature with the plugin

The feature is upstream's next behaviour change after step 2, `f75013e6`: the screen the user is
on (Home, an article, Interests) survives process death. A fresh headless `claude -p` on a Mac,
with the plugin (engine 0.3.1) installed for a JetNews worktree only, got the feature and "write it
the functions-based way with the visual-ide plugin". The operator only watched.
Result: lynnfield/compose-samples#6.

| Measure (from the M6 plan) | Result |
|---|---|
| Coverage | 22 of 22 Action classes read: 11 flows, 11 leaves (4 new flows: `HomeFeature`, `InterestsFeature`, `InterestsScreen`, `RememberScreen`; 2 new leaves: `SaveScreen`, `RestoreScreen`) |
| Authoring friction | 9 min, 96 turns, $3.80; 0 interventions. Hook: 29 runs on `.kt` edits, 5 blocks, all compiler errors from half-done refactors, no shape error. 9 Bash permission denials worked around |
| Tools used | `functions-based` skill once; `parse` ×6, `check` ×3, `palette`, `flow_diff`, `show_flow` once each |
| Tests | 51 → 60 written by Claude (it planted a failing restore itself to show its tests can fail), 62 with the operator's replay |
| Review | Yes, from `flow_diff` against the base and the flow view first: `JetNews` gains `restoreScreen` before its race, the two branches take the restored `Screen`. Code read second, for the two decisions the flow can't show (dropping the `OnDemandFeature` library; a separate `JetNewsUiState.Article` case for a restored article) |
| Safety net | A restore onto an article recorded (2 calls) and replayed; planting "a restored article is ignored" fails the replay at call #0, and `trace_run` diverges at the same step |
| Cost against Decompose | Not measured: the Decompose twin doesn't have this feature yet |

### What the run found in the plugin, and the fixes (engine 0.3.2)

- `show_flow`, `flow_diff` and `trace_run` returned the whole graph as `structuredContent` (JetNews:
  ~75k characters). Claude Code hands that to the model, over the tool-result limit, so Claude got a
  "saved to file" notice and read it with `jq`. Now the graph goes only to a host that says in
  `initialize` that it draws MCP Apps (`capabilities.extensions["io.modelcontextprotocol/ui"]`);
  other hosts get the text and the HTML file's path.
- `parse` (and `generate`, `record`) took only a simple class name; a fully qualified one now works.
- `visual-ide-engine --help` took `--help` as a project path and printed a stack trace; it prints
  usage now, and an unknown option says so.
- The hook didn't catch a compiler error in `MainActivity.kt`, which isn't functions-based (Gradle
  did). The edited file is now compiled whether or not it uses `com.genovich.components`.
- Not fixed: `PostToolUse` hooks don't show in `claude -p`'s stream-json (only in the session
  transcript); `show_flow` has no diagram to show in a headless run, only the HTML file.
