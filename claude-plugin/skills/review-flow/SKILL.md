---
name: review-flow
description: Review a change to functions-based Kotlin (com.genovich.components Action classes) as a flow, not as a text diff. Use when asked to review, explain or check such a change, a branch or a pull request, or before saying a functions-based change is done.
---

# Reviewing a change as a flow

In functions-based code the logic is the flow: which steps run, in what order, where it branches and
loops, and where it stops to wait on the outside world (the T-functions). A reviewer should be able
to answer "what does this change do?" from the flow alone. The Visual IDE MCP server gives you that
flow; this skill is how to read it.

## Steps

1. **Check first.** Call `check` for the project. Compiler errors and shape problems come before any
   review: a class that doesn't parse has no flow to review. Report them and stop if there are any.
2. **Get the change.** Call `flow_diff` with `base` set to what the change is measured against:
   `HEAD` for uncommitted work (the default), the branch's base (`main`, or `git merge-base HEAD
   main`) for a branch or a pull request. Read the whole result.
3. **Show it.** Call `show_flow` (or rely on `flow_diff`'s own view) so the user can see the flow
   with the changes marked. In a host without MCP Apps, give them the path of the HTML file `flow_diff`
   wrote (`build/visual-ide/diff.html`: the flow with the changes marked); in a cloud session publish that file
   as a private artifact or attach it, since they can't open it from there.
4. **Walk the questions below** for every changed definition, using `parse` for the full outline of a
   class when the diff alone doesn't say enough.
5. **Report** (format below).

The tools take the project directory as `path` (leave it out for the session's project). For git,
run plain single commands (`git diff origin/main`, `git log --oneline -5`), not `cd … && git …`
chains: in a session that pre-approves read-only commands, a compound command needs approval.

## Questions to ask of a changed flow

- **T-functions** (ports with `[T-function]`): every added, removed or changed one is a change in
  what the user sees or what the program waits on. Is each one meant to be a UI or outside-world
  boundary? Does a step that should be pure logic wait on the outside world, or the other way round?
  Is a port that lost its `Show` default now required from the caller, and is it wired?
- **Ports and types**: does each new port's `In → Out` say what it does? A port whose input is a
  big tuple, or whose output is `Unit` where a value was expected, often hides logic in the wrong
  place. Type variables (`T1`, `T2`) instead of real types make the review weaker: ask for real types.
- **Order**: does every step get the value it needs? Each step reads the previous step's result
  unless it re-reads a name (`Ref`). A new step inserted in a sequence changes what the next step
  receives.
- **Branches**: is every case of the sealed type handled on purpose? An arm that lost its T-function
  call, or a new case that falls into `else -> TODO(...)`, is a behaviour change.
- **Loops**: can the loop still exit (`OneOf.Second`), and does every arm that should loop again
  pass the right state (`OneOf.First`)? `whileActive` never ends.
- **Removed steps**: was the removed behaviour moved somewhere else, or is it gone?
- **Drift**: a class marked as edited since generation is fine in an agent-written project, but its
  companion files (`<Name>Assembly.kt`, `<Name>UiStateFlow.kt`) must still match its ports: run
  `generate` and compare if ports changed.

## Report

Lead with one or two sentences in plain words: what the flow does differently now, from the user's
point of view (what they see, what the program waits for, what it decides). Then list findings, most
important first, each pointing at a class and a step (the node id from the diff, e.g. `0.0.2`) and
saying why it matters. Say plainly when you found nothing to fix. Don't restate the whole diff: the
user has the marked flow in front of them.
