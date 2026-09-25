# Claude Compatibility

`AGENTS.md` is the primary project instruction file, shared across Codex, Claude, and other
repository agents. Read it first; do not duplicate its rules here.

On-demand context (read only when the task calls for it):

- `.ai/context-scope.md` — context filter. There is **no** `.claudeignore` in this repo;
  `.repomixignore` is the real exclusion list used when packing.
- `.ai/repo-map.md` — module inventory, per-branch module divergence, where-to-look table.
- `.ai/branching.md` — branches, worktrees, remotes, dual-branch porting protocol.
- `.ai/procedures/*.md` — migrations, Compose dialog design, Crowdin.
- `doc/AGENTS.md` — hot zones and parallel-agent coordination.

## Claude-Specific Tooling

- **Targeted lookups**: Grep / Glob / Read with explicit line ranges. Prefer `ast-grep run -p ...`
  via Bash to get a symbol's line range before reading it.
- **Broad analysis**: repomix MCP (`pack_codebase`, `grep_repomix_output`, `read_repomix_output`)
  respecting `.repomixignore`. Do not pass `--compress` — it yields ~0% reduction on this repo's
  Kotlin and buys nothing.
- **Logs and BLE captures**: delegate to a haiku subagent rather than reading them inline.
- Do not spawn implementing subagents; the user dispatches those.

Add Claude-specific behavior here only when `AGENTS.md` cannot express it cleanly.
