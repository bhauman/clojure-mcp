---
description: Cut a clojure-mcp release (changelog, tag, GitHub release)
disable-model-invocation: true
---

Users install with `clojure -Ttools install-latest`, which takes the newest git
tag, so **pushing the tag is the release**. There is no Clojars artifact. The
only version string is `clojure-mcp.version/version`, which clients see as
`serverInfo`.

## 1. Preflight

- Must be on `main` with a clean working tree; otherwise stop.
- `git fetch origin`. Stop if `main` is behind `origin/main`.
- Start `clojure -M:test` in the background now; it takes a couple of minutes.
- List what the push will publish: `git log --stat origin/main..main`. Flag anything
  that shouldn't go public (tool scaffolding, hooks, personal config).

## 2. Draft

- Read `git log v<last>..main` **and the diffs** of user-facing commits. One-line
  commit messages undersell changes.
- Suggest a version: minor for new features, breaking changes, or removals (we're
  pre-1.0); patch for fixes only.
- Add `## [X.Y.Z] - YYYY-MM-DD` under `## [Unreleased]` in `CHANGELOG.md`, moving in
  anything under Unreleased. Open with a short paragraph on what matters to users,
  then `### Major Changes` / `Added` / `Changed` / `Fixed` / `Removed` as needed.
  Leave out internal-only changes.
- Set `version` in `src/clojure_mcp/version.clj` to `X.Y.Z`. `version-test` fails
  until it matches the newest changelog release.

## 3. Confirm

Wait for the tests to pass. Then show the version, the changelog section, and the
commits that will be pushed, and **ask before going further**.

## 4. Publish

```bash
git commit -m "Release vX.Y.Z" CHANGELOG.md src/clojure_mcp/version.clj
git tag -a vX.Y.Z -m "Release vX.Y.Z"
git push origin main vX.Y.Z
```

Write the new changelog section to a temp file, rewriting relative links to
`https://github.com/bhauman/clojure-mcp/blob/vX.Y.Z/...`, then:

```bash
gh release create vX.Y.Z --title vX.Y.Z --notes-file <file>
```

## 5. Verify

From an empty directory:

```bash
clojure -Ttools install-latest :lib io.github.bhauman/clojure-mcp :as mcp-release-check
```

Start it with `-Tmcp-release-check start :config-profile :repl :fallback-nrepl true`,
send `initialize` and `tools/list` over stdio, and evaluate `(+ 1 2` with
`clojure_eval` (expect `=> 3`). Then `clojure -Ttools remove :tool mcp-release-check`.
Pass `-J-Duser.home=<empty dir>` so a personal `~/.clojure-mcp/config.edn` doesn't
mask the result.

Check CI on the release commit: `gh run list -R bhauman/clojure-mcp --branch main --limit 1`.

Report the release URL, the number of commits included, and the verification result.
