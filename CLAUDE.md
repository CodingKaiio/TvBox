# CLAUDE.md — AI Agent Entry Instructions

All project architecture rules, build/run commands, binary compatibility red lines, file maps, and **mandatory doc-code synchronization rules** are maintained in [AGENTS.md](./AGENTS.md) (with deep subsystem diagrams in [ARCHITECTURE.md](./ARCHITECTURE.md)).

1. **Read `@AGENTS.md` immediately** before planning or editing any code in this repository.
2. **Mandatory Sync Rule**: Whenever you add/remove/rename files, change routes, bump Room DB versions, modify build flavors, or alter core playback/spider/download/UI flows, you **MUST update `AGENTS.md` (and `ARCHITECTURE.md` when applicable) in the same task** so the documentation always stays 100% in sync with the codebase.
