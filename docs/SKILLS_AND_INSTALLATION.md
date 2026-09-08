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
- Skill names must be single filename components; traversal, drive/UNC paths, alternate data streams, reserved device names, and linked skill directories are rejected. Duplicate installs throw `IllegalArgumentException`.
- Skill lookup and removal validate canonical roots; neither accepts an arbitrary path as a skill name. `SKILL.md` and manifest paths cannot escape the selected skill directory.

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

## Runtime authorization
- `use_skill` activates a skill for the assistant tool-execution turn; the main and delegated loops use identical activation/clear transitions.
- Child tasks inherit the parent's capability ceiling. Local skill replacement or clearing cannot widen inherited privileges.
- `transcribe_audio` requires `media`; command-bearing cron jobs require `shell` as well as `cron`.
- Explicitly configured global/builtin roots are additional read roots for skill loading only; filesystem denies still apply.
- See [upgrade and security semantics](HARDENING_UPGRADE.md).

## Operational Tips
- Clean installs: ensure `<workspace>/skills` writable.
- To test installs offline: run a local HTTP server serving `SKILL.md` and `skills.json` (tests use `HttpServer`).
- Remove stale skills with `uninstall` before reinstalling.

