# Skills System & Installation

## Overview
- Skills live under `<workspace>/skills/<skillName>/SKILL.md`.
- Built-in skills directory defaults to `<workspace_parent>/jclaw/skills` unless overridden.
- Catalog fetch: default `https://raw.githubusercontent.com/skanga/jclaw-skills/main/skills.json`.
- Raw base for GitHub installs: default `https://raw.githubusercontent.com`.

## Installer
- Class: `com.jclaw.skills.SkillInstaller`
- HTTP: OkHttp client (15s timeouts, 2 MB cap) using shared pool.
- Methods:
  - `installFromGitHub(repo)` – downloads `manifest.json` and `SKILL.md` from `<rawBase>/<repo>/main/` into `<workspace>/skills/<name>`. Rejects if already exists.
  - `listAvailableSkills()` – reads catalog JSON from `catalogUrl`.
  - `listBuiltinSkills()` / `installBuiltinSkills()` – enumerate/copy built-ins from configured directory after manifest validation and scan.
  - `uninstall(name)` – deletes skill folder recursively.
- Input validation: blank repo/skill names are rejected; duplicate installs throw `IllegalArgumentException`.

## Security scan
- Downloads are scanned before `SKILL.md` is written into the workspace.
- Installed skills can be rescanned with `java -jar target/JClaw-0.0.1.jar skills audit`.
- Current finding types include:
  - missing frontmatter
  - dangerous shell patterns such as `curl | bash`, `wget | sh`, `rm -rf`, and `sudo`
  - remote URL references
- `high` and `critical` findings block remote install. Lower-severity findings are surfaced by `skills audit`.

## Config knobs
- Constructor args: `workspace`, optional `builtinSkillsDirectory`, `rawBaseUrl`, `catalogUrl`.
- Response size cap: 2 MB (`HttpResponseReader.DEFAULT_MAX_BYTES`).
- Timeouts: 15s connect/read/call.

## Trust & Security
- Treat downloaded skills as code: validate sources, pin to known repositories when possible.
- Catalog is unsigned; consider hosting behind authenticated endpoint if needed.

## Operational Tips
- Clean installs: ensure `<workspace>/skills` writable.
- To test installs offline: run a local HTTP server serving `SKILL.md` and `skills.json` (tests use `HttpServer`).
- Remove stale skills with `uninstall` before reinstalling.

