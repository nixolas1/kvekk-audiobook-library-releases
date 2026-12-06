# Bounded worker brief

Use for work large enough to repay delegation overhead. Routing, ownership, checks and escalation rules live in [agent workflow](agent-workflow.md#delegation-and-handoff); this is a template, not a second policy document.

```text
Objective: One concrete outcome.
Context: Relevant behavior and constraints; normally 3–6 sentences.
Change: The requested delta; default to refinement, not redesign.
Preserve: Established grouping, alignment, hierarchy and behavior outside that delta.
Reference: Current complete-screen image/state plus DESIGN.md and matching surface brief;
           identify component-only evidence and synthetic data.
Read: Exact files/symbols or bounded excerpts; no whole-chat dump.
Own: Exact writable files. Everything else is read-only.
Acceptance: 2–5 observable conditions, including important edge cases.
Checks: What the worker may run; what the coordinator will verify.
Do not: Expand scope, delegate recursively, touch secrets/user data,
        build/install/use devices/publish unless expressly assigned.
Escalate: Return one concrete blocker if the contract cannot be met.
Return (normally <=300 words):
- Changed files and behavior.
- Decisions or assumptions requiring coordinator review.
- Separate functional, visual and request-adherence results; name inspected artifact/state.
- Checks actually run; say "not run" or "component-only" when appropriate.
- Remaining blocker, or "none".
```

Example: a bounded worker (GPT-6.1 Sol when available) can audit the three specified workflow documents for contradictory release instructions and return up to five findings with section references. It must not infer that historical evidence is current policy or edit unrelated documents. The coordinator verifies each claim against source before adopting it.

For implementation, assign independent files after settling the shared interface. A worker owning a UI component must not also edit root navigation if the coordinator owns it. If two tasks need the same file, serialize them or let the coordinator integrate their proposed changes.

For a design critique, set ownership to read-only and supply the goal, user constraints, rendered screenshots and interaction evidence. Follow the [design critique step](agent-workflow.md#design-critique-and-visual-verification). Return up to three findings with severity, observed issue, concrete alternative, benefit/tradeoff and verification; state which visuals were actually inspected. The coordinator chooses and implements changes, then rechecks the result.
