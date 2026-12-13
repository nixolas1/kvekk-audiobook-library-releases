# Kvekk agent entry point (Gemini / Antigravity)

Start with [AGENTS.md](AGENTS.md) and [repo map & commands](docs/development/repo-map.md).

Read the relevant sections of [agent workflow](docs/development/agent-workflow.md) once before builds, device work, source changes, delegation or releases—not on every follow-up.

For delegated work, the coordinator's brief defines owned files and acceptance criteria. Do not expand scope, run competing builds/devices or publish independently. Use the [worker brief format](docs/development/agent-task-template.md) for a concise handoff.

In Gemini CLI, Gemini Code Assist, and Antigravity, use Gemini Carbon or Gemini Neon subagents with bounded briefs per [agent workflow](docs/development/agent-workflow.md#delegation-and-handoff), using `inherit` only when the current session already runs on one of those two models. User instructions override repository defaults.
