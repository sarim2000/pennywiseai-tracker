# Agent Guide → see CLAUDE.md

The full, authoritative guide for coding agents lives in
**[CLAUDE.md](CLAUDE.md)** at the repository root. **Read it before making
changes** — it covers the hard constraints, the verification gate (`./init.sh`),
and links to every topic doc.

**Documentation, FAQ & web rule (always apply):** Whenever you add, change, or remove any
feature, setting, or user-visible behavior (as opposed to purely technical
refactoring), you **must** update all affected markdown docs (`README.md`,
`PRIVACY.md`, `docs/FORK_FEATURES.md`, `docs/*.md`, `CLAUDE.md`), the in-app
FAQ (`FAQScreen.kt` + strings), and `pennywise-web` (landing page features for
significant additions, help guide, and web FAQ) — and **ask the user for
screenshots** to populate slots for new screen-based features.

This file exists so agents that follow the `AGENTS.md` convention find the
guide. It is intentionally a thin pointer and a *real file* (not a symlink), so
it resolves the same on every checkout mode — Windows without symlink support,
sparse checkouts, the GitHub web UI, and archive/zip exports. `CLAUDE.md` is the
single source of truth; keep guidance there, not here.
