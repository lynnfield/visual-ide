# M4 step 3: flow_diff

Review mode's main question is "what does this change do to the logic?". `flow_diff` answers it on
the flow instead of the text diff: the project's flow graph now (the working tree) against the same
project at a git revision.

## What was added

- **`FlowDiff`** (`engine/…/graph/FlowDiff.kt`), pure engine code over two `FlowGraph`s.
  Definitions and ports match by name. A port changes when its types, T-function flag or default
  change. Bodies are compared top-down. A sequence's steps match by content: the longest common
  subsequence of whole-subtree hashes, so inserting a step reports one added step instead of a
  shifted tail. Other children (a `when`'s cases, a pair's `first`/`second`, a loop's step) match by
  slot. In each gap between matched steps, leftovers of the same kind pair up as one changed node and
  are compared further down; the rest are added or removed. A change names the node by its id in
  the new graph, and a removed node by its old id plus the new id of the parent it left.
  Attributes that are ids (`source`, `loop`) don't count. Types do, so a type change shows (a `Ref`
  is compared on what it yields only, since it ignores its input).
- **`FlowDiff.format(base)`**: the text the tool returns, one block per changed definition.
- **`FlowDiff.annotate(graph)`**: the new graph with `attrs.diff` on added/changed nodes and a `diff`
  object per definition (`docs/graph-json.md`); additive, still `visual-ide.graph` v1.
- **`GitRevision`** (`engine-standalone`): writes the `.kt` files under each source root as they are
  at a revision (`git ls-tree`, `git show`) into a scratch directory, which opens against the
  project's current classpath. No checkout, no second Gradle run. A root outside the repository
  is used as it is.
- **The `flow_diff` MCP tool**: `path`, `base` (default `HEAD`). Text for the agent, the annotated
  graph as `structuredContent`, and the same `ui://visual-ide/flow` MCP App as `show_flow`, so a
  host with MCP Apps draws the new flow with the changes marked. Since 0.3.4 it also writes that view
  to `build/visual-ide/diff.html` and returns the path, for hosts without MCP Apps (a terminal).
- **The viewer**: teal outline for added boxes, amber for changed, a "Changes since the base" list
  in the side panel with links (removed steps link to the box they were in), legend entries only on
  a diff graph.
- **The skill** asks Claude to run `flow_diff` after a change and report it.

## Example

GuessGame with an `audit` step inserted before `compare`, and the `TooHigh` arm no longer showing
the result:

```
Flow changes since HEAD:

GuessGame: changed
  port added: audit (kotlin.Pair<kotlin.Int, kotlin.Int> → kotlin.Pair<kotlin.Int, kotlin.Int>)
  added 0.0.2: Action audit
  removed (was 0.0.3.1.0): Action showResult
```

## Verification

- `./gradlew :engine:test`: `FlowDiffTest` (no change, an inserted step, a removed step under a
  case, a port becoming a T-function, added/removed definitions, the annotated JSON).
- `cd engine-standalone && ./gradlew test`: `McpServerTest`'s `flow_diff` case commits a demo copy
  to a fresh git repo, edits it, and checks the text, the annotated graph and a bad revision.
- The built CLI on a real git checkout of the demo, its result rendered in a stub MCP Apps host with
  Playwright.

## Limits

- Classes written with type parameters (`T1`, `T2`…) renumber their variables when a port is added,
  so every later step shows a type change. Real types (the skill's default) don't.
- A renamed port is a removed and an added port; a moved step is a removed and an added step.
- Ids are structural, so a changed node's id can differ before and after; both are given.
- Drift (`@Diagram` checksum) isn't part of the diff.
