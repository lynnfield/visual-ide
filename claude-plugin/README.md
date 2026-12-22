# Visual IDE for Claude Code

Write functions-based Kotlin with Claude and review it as a flow. Every logic step is an `Action`
(a function), functions compose into bigger ones, and every interaction with the outside world is
a T-function port. Visual IDE's engine reads that code as a diagram, so the plugin can check what
Claude writes and draw what it does.

## Install

```
/plugin marketplace add lynnfield/visual-ide
/plugin install visual-ide@visual-ide
```

Needs Java 21 or newer (`JAVA_HOME` or `java` on `PATH`), and macOS or Linux (the scripts are bash).
On first use the plugin downloads the engine (about 85 MB) into its data directory from the
repository's `engine-v<version>` GitHub release.

In a claude.ai project, add the marketplace on claude.ai's plugins page instead. If the project uses
Gradle, paste [`scripts/cloud-setup.sh`](scripts/cloud-setup.sh) into the environment's setup script,
and allow `dl.google.com` for an Android project
([why](../docs/claude-plugin.md#in-a-claudeai-project)).

## What you get

| Piece | What it does |
|---|---|
| Skill `functions-based` | Teaches Claude the shape the engine reads: ports, `run { }` steps, `a.to(b)`, `when (val branch = …)`, `updateLoopUntil`, T-functions, and the assembly and UI-state files around a class. |
| Skill `review-flow` | How to review a functions-based change as a flow: `check`, `flow_diff` against the right base, `show_flow`, then the questions that matter (T-function boundaries, ports and types, order, branches, loop exits, removed steps), and a short report. |
| Skill `replay` | Record a run at its ports, draw it on the flow and replay it as a regression test: `record`, a test that writes the journal, `trace_run`, `replay`, and what a divergence means. For reproducing a bug and proving its fix. |
| Agent `flow-reviewer` | Runs that review with fresh context and returns the report without editing anything. Claude can hand it a finished change, or you can ask for it on a branch or pull request. |
| Edit hook | After every `Write`/`Edit` of a `.kt` file in a project that uses `com.genovich.components`, checks the project and sends problems back to Claude with `file:line:column` and a hint. Silent when all is well. |
| MCP server `visual-ide` | `check`, `parse` (how the engine reads each class), `palette` (node kinds from the classpath), `generate` (assembly and UI-state flow, written next to the class), `graph` (graph JSON), `flow_diff` (what a change does to the flow, against a git revision), `record` (sets up recording a run in a test), `trace_run` (a recorded run drawn on the flow, and where the code now parts ways with it), `replay` (a recorded run as a regression test), `show_flow` (draws the flow in the chat as an MCP App where the host supports it, and writes `build/visual-ide/flow.html`, a self-contained viewer). |

## Non-interactive runs

In `claude -p` (CI, scripts) Claude Code refuses tools that weren't allowed in advance, so allow the
read-only ones the review uses, for example:

```bash
claude -p "Use the flow-reviewer agent to review this branch against origin/main." \
  --allowedTools "mcp__plugin_visual-ide_visual-ide__check,mcp__plugin_visual-ide_visual-ide__flow_diff,mcp__plugin_visual-ide_visual-ide__parse,Bash(git diff:*),Bash(git log:*)"
```

## Settings

| Variable | Effect |
|---|---|
| `VISUAL_IDE_ENGINE_HOME` | Use this unpacked engine (`engine-standalone/build/install/visual-ide-engine`) instead of downloading one. |
| `VISUAL_IDE_ENGINE_URL` | Download the engine from this base URL instead of the GitHub release. |
| `VISUAL_IDE_CACHE` | Where the per-project Gradle classpath cache lives (default: the plugin's data directory). |

Developing the plugin itself: build the engine once (`cd engine-standalone && ./gradlew installDist`)
and start Claude Code with `claude --plugin-dir ./claude-plugin`; the scripts find the built engine
in the checkout. See `docs/claude-plugin.md`.
