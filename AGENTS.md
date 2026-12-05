# Agent Instructions

This file lives on the `mine` branch of the `knightSarai/KJB` fork and must **not** be included in upstream pull requests to `Mostafa-DE/KJB`.

## Fork & Branching Workflow

- **`origin`**: `knightSarai/KJB` (personal fork — push branches here)
- **`upstream`**: `Mostafa-DE/KJB` (original repo — pull updates from here, open PRs against `Mostafa-DE/KJB:main`)
- **`main`**: Clean mirror of `upstream/main`. Never commit fork-specific changes here.
- **`mine`**: Personal branch (`main` + fork-specific files/commits such as this file).

### Contributing Upstream

1. Start every PR branch from `upstream/main` (never from `mine`):
   ```bash
   git fetch upstream
   git checkout -b <branch-name> upstream/main
   ```
2. Before opening a PR, run `git log upstream/main..HEAD` to confirm no fork-only commits (including `AGENTS.md`) are included.
3. Push the branch to `origin` and open the PR against `Mostafa-DE/KJB:main`.

## Pull Request Guidelines

Keep every PR easy for the repo owner to understand at a glance:

- **Short, descriptive title**: Write a brief, specific title that makes the change immediately obvious (e.g., `Fix album art flicker when scrolling queue`).
- **Always include Before & After visuals**: Every PR must include before-and-after screenshots or a GIF demonstrating the change. Prefer a compact side-by-side table.
- **No walls of text**: Keep the description concise—1–3 short sentences or bullets explaining *what* changed and *why*. Avoid verbose explanations, file-by-file summaries, or unnecessary boilerplate.

### PR Format

```markdown
Brief 1–2 sentence summary of what changed and why.

| Before | After |
| --- | --- |
| ![Before](url) | ![After](url) |
```
