# Changelog

## [Unreleased]

## [0.8.0] - 2026-12-29

Closes the HTTP server to the network: it now listens only on your own machine and turns away web pages from other sites. If you run ClojureMCP over HTTP, upgrade. If you use the usual stdio setup (`clojure -Tmcp start`), you were not exposed and nothing changes. This release also adds support for MCP protocol 2026-07-28, next to the earlier versions.

### Upgrading
- **Stdio, the usual setup**: nothing to change. The protocol version is picked for each client.
- **HTTP, client on the same machine**: nothing to change in most cases. The server now listens on `127.0.0.1` only, so if a client can't connect through `localhost`, point it at `http://127.0.0.1:8078/mcp`.
- **HTTP, client on another machine or server in a container**: set the address to listen on, `clojure -X:mcp-http :mcp-http-host '"0.0.0.0"'`. The server has no login, so anyone who can reach that port can run `clojure_eval` and `bash`. For a container, publish the port to your own machine only, e.g. `docker run -p 127.0.0.1:8078:8078`.
- **HTTP, from a web page not served from localhost**: list its origin, `:mcp-http-allowed-origins '["https://example.com"]'`.
- **Custom servers**: see Custom servers under Changed.
- **Can't upgrade yet?** Stop the HTTP server when you don't need it, or block its port (8078 by default) in your firewall. Every earlier release with an HTTP or SSE server listens on all network interfaces.

### Security
- **Breaking** — **The HTTP server only listens on `127.0.0.1`**. Before, it listened on every network interface without authentication, so anyone on the same network could run `clojure_eval` and `bash`. To connect from another machine or into a container, set `:mcp-http-host '"0.0.0.0"'`.
- **Breaking** — **The HTTP server rejects web pages that weren't served from localhost**, by checking the `Origin` header. Before, a malicious site could reach it through DNS rebinding. Allow other origins with `:mcp-http-allowed-origins`. Clients that aren't web pages are unaffected.

### Added
- **MCP protocol 2026-07-28**: ClojureMCP now serves clients on this stateless protocol revision, over stdio and Streamable HTTP, next to clients on 2025-11-25 and earlier. Both get the same tools, prompts and resources, and nothing needs configuring: stdio picks the revision from how the client opens, HTTP from each request's headers on the same `/mcp` endpoint.
- **`:mcp-http-host` and `:mcp-http-allowed-origins`** options for the HTTP server; see Security above.

### Changed
- **MCP Java SDK** upgraded from 1.1.3 to 2.2.1.
- Tools, prompts and resources are registered before the stdio server answers its first request, so a client can no longer see a partial list at startup.
- **Custom servers**:
  - `core/mcp-server`, and `:mcp-server` in the maps returned by the HTTP server and kept in `core/nrepl-client-atom`, is now a `core/DualServer` record instead of the SDK's `McpAsyncServer`. `core/add-tool`, `add-prompt`, `add-resource` and `close-servers` work as before; code that calls SDK methods on it can use its `:legacy` key, but those calls only affect clients on 2025-11-25 and earlier.
  - The `exchange` passed to a tool, prompt or resource function is an `McpRequestContext` when the client is on 2026-07-28. That revision has no server-to-client requests, so functions that call the client through an `McpAsyncServerExchange` need to check for it.
  - Code that uses the SDK's Java classes directly should follow its [2.0 migration guide](https://github.com/modelcontextprotocol/java-sdk/blob/main/MIGRATION-2.0.md).

### Fixed
- **Files in tool results** (`file-content/->file-response`), such as images, failed with a `ClassCastException`. Text files are now sent as text, not base64.
- **Malformed JSON on stdio** gets a JSON-RPC error; before, it ended the server.
- `core/close-servers` now shuts the MCP server down; before, the shutdown was requested but never ran.
- **Server version**: clients now see the real ClojureMCP version in `serverInfo`; before, it was stuck at 0.1.11 (stdio) and 0.1.0 (HTTP).

## [0.7.0] - 2026-12-03

Makes `clojure_eval` harder to wedge and easier to recover with: calls against an unresponsive nREPL now give up instead of hanging, and when no nREPL port is found the error lists the running servers and how to start this project's REPL. Also fixes an out-of-memory hang in `clojure_edit_replace_sexp`.

### Added
- **Eval deadline**: `clojure_eval` and `clojure_inspect_project` give up after their timeout plus a 60 s grace period and report that the REPL looks wedged. Before, an nREPL that accepted connections but never answered could block a call for hours. Contributed by @yqrashawn.
- **No-nREPL help**: when `clojure_eval` resolves no port, the error lists the running nREPL servers (as `list_nrepl_ports` does) and the project's start command.
- **`:start-repl-hint` config key**: a string or vector of strings naming how to start this project's REPL, shown in the no-nREPL error. See [CONFIG.md](CONFIG.md).

### Fixed
- **`clojure_edit_replace_sexp` with `replace_all` looped until `OutOfMemoryError`** when the replacement still matched the pattern (the same form reflowed, or one that wraps the match) and the match was the last child of its parent ([#167](https://github.com/bhauman/clojure-mcp/issues/167)).
- **Tool calls that throw an `Error`** now return an error result instead of leaving the request unanswered.
- **`read_file` on one- and two-line files** (minified or one-line JSON/EDN) no longer cuts lines at 1000 characters; the limit is 20000 for such files ([#58](https://github.com/bhauman/clojure-mcp/issues/58)). Line truncation is no longer reported for lines that merely contain `...`.

## [0.6.0] - 2026-10-03

Repositions ClojureMCP around the REPL. Current frontier models edit Clojure reliably with the built-in editors of Claude Code and Codex, so the new `:repl` profile, which gives the agent `clojure_eval`, `list_nrepl_ports` and `paren_repair` and leaves all reading and editing to the host, is now the recommended setup. The structure-aware editors and the rest of the full toolkit still work, but are now in maintenance mode. Also tightens `read_file` output with `cat -n` style line numbers and no markdown wrapping.

### Major Changes

#### New recommended `:repl` profile
- **`:config-profile :repl`**: REPL-only toolset for CLI coding agents: `clojure_eval`, `list_nrepl_ports` and `paren_repair`, with no prompts or resources. Uses allowlists, so tools added to ClojureMCP later stay off unless the profile lists them. Add structural editors back selectively with `:add-tools`, e.g. `:add-tools '[:clojure_edit]'`.
- **README rewritten** around the REPL: what ClojureMCP is now, where the project is headed, and `:repl` setup for Claude Code, Codex and Gemini CLI. Claude Desktop setup, the `:cli-assist*` profiles, agent-tool API keys, the full tool list and file-tool configuration moved to [doc/full-toolkit.md](doc/full-toolkit.md).

### Changed
- **`read_file` line numbers**: The raw view prefixes every line with a `cat -n` style line number (honoring `line_offset`). The collapsed Clojure view numbers every line of expanded forms and shows the starting line of collapsed signatures, including inside reader conditionals.
- **`read_file` output is plain**: Results no longer include markdown code fences, file-name preambles or repeated usage tips. Truncated reads start with `File truncated: showing N of M lines`, and collapsed text-file views start with a match count.

### Removed
- **Code indexer**: The `:index` alias (`clojure -X:index`) and `.clojure-mcp/code_index.txt` support are gone. Agent tools' default context is now `PROJECT_SUMMARY.md` (if present) plus the current project structure.

## [0.5.1] - 2026-06-19

Refines the `:cli-assist-full` profile's instructions so the assistant routes Clojure-file **reads** through `read_file` as firmly as it already routes edits through the structural tools, and rewrites the guidance to be harness-agnostic — referring to the host's native file tools by role rather than by name so it reads correctly under Claude Code, Codex, and Gemini CLI.

### Changed
- **`:cli-assist-full` instructions**: Strengthened the read-side steering (do *all* Clojure reads via `read_file`, not just edits via the structural tools) and removed Claude-Code-specific tool names (`Read`/`Edit`/`Write`) and error text, describing the host's generic file tools by role instead so the guidance applies across CLI harnesses (Claude Code, Codex, Gemini CLI).

## [0.5.0] - 2026-06-19

Modernizes the HTTP transport to the MCP Streamable HTTP spec (a single `/mcp` endpoint), adds a `:cli-assist-full` profile that brings ClojureMCP's structure-aware editing and smart file reading back as first-class tools for agent-driven CLI workflows, and introduces an opt-in `:fallback-nrepl` that auto-spawns a local nREPL when one isn't already running. Also adds configurable server instructions and an `:allowed-directories :all` escape hatch.

### Major Changes

#### HTTP transport replaced with Streamable HTTP
The legacy HTTP+SSE transport has been replaced with the MCP Streamable HTTP transport (`HttpServletStreamableServerTransportProvider`), which exposes a single `/mcp` endpoint for client POSTs, the server→client SSE stream (GET), and session termination (DELETE).
- **Breaking** — Namespaces renamed: `clojure-mcp.sse-core` → `clojure-mcp.streamable-http-core`, `clojure-mcp.sse-main` → `clojure-mcp.streamable-http-main`
- **Breaking** — Alias renamed: `:mcp-sse` → `:mcp-http`; option renamed: `:mcp-sse-port` → `:mcp-http-port`
- **Breaking** — Server function renamed: `mcp-sse-server` → `mcp-streamable-http-server`

### Added
- **`:cli-assist-full` config profile**: Like `:cli-assist`, but promotes ClojureMCP's `read_file`, `clojure_edit`, `clojure_edit_replace_sexp`, and `paren_repair` to **first-class** tools (no "fallback" framing) for agent-driven workflows where the agent drives and reviews later. Its instructions steer the assistant to route **all** Clojure-file edits through the Clojure tools, sidestepping the host editor's "file modified since read" conflict without any permission configuration. Activate with `:config-profile :cli-assist-full`.
- **Opt-in nREPL fallback**: New `:fallback-nrepl` option. When set, ClojureMCP first probes `:port` and attaches if reachable; if not, it spawns a local nREPL on an **ephemeral** port (never the configured `:port`, so a later editor session can still claim it). The default command is built from clojure-mcp's own nREPL dependency, so no version is hardcoded, and `~/.clojure/deps.edn` is still merged in. Companion options `:fallback-nrepl-cmd` (override default command) and `:fallback-nrepl-dir` (working dir; default `:project-dir` or `$HOME`) are also available. Default behavior is unchanged — the flag is opt-in.
- **Configurable MCP server instructions**: New `:mcp-instructions` config option sets the server-level instructions advertised to the MCP client during initialization, so you can tailor how the Clojure tooling is described to the LLM (or set `false` to disable it).
- **`:allowed-directories :all`**: Setting `:allowed-directories` to `:all` disables path containment entirely, allowing the file tools to read and edit anywhere on the filesystem (use with caution). A vector of paths continues to restrict access as before.

## [0.4.0] - 2026-06-17

Refreshes the built-in LLM model catalog for the latest provider releases: upgrades LangChain4j to 1.16.2 and adds the newest Anthropic (Claude Opus 4.8, Claude Fable 5), OpenAI (GPT-5.5 family), and Google (Gemini 3.5 Flash) models — 65 built-in models in total. You can now control reasoning depth on Anthropic's adaptive-thinking models via configurable effort levels. Also adds MCP tool annotations, ClojureDart (`.cljd`) support, and auto-correction of dash/underscore filename mismatches in path validation.

### Major Changes

#### LangChain4j 1.16.2 Upgrade & New Models
- Updated LangChain4j from 1.12.2 to 1.16.2 across all four artifacts (core, OpenAI, Anthropic, Google Gemini)
- **New Anthropic models**: `claude-opus-4-8`, `claude-opus-4-7`, and `claude-fable-5` (with reasoning variants). Aliases: `:opus` now resolves to Opus 4.8, plus `:fable`/`:fable-5`, `:opus-4-8`, `:opus-4-7`, and `:opus-reasoning`
- **New OpenAI models**: GPT-5.5, GPT-5.5 Pro, GPT-5.4 Mini, and GPT-5.3 Codex. Aliases: `:gpt-5-5`, `:gpt-5-5-pro`, `:gpt-5-4-mini`, `:gpt-5-3-codex`, and `:codex` now resolves to GPT-5.5
- **New Google models**: Gemini 3.5 Flash (`:flash`/`:gemini-flash` now resolve to it) and `gemini-3.1-flash-lite`
- **65 total built-in models** (up from 55)

#### Configurable Reasoning Effort for Anthropic Adaptive Thinking
- Anthropic adaptive-thinking models (Opus 4.7+, Fable 5) accept a reasoning effort level via `{:thinking {:effort ...}}` — `:low`, `:medium`, `:high`, `:xhigh`, or `:max` (`:xhigh`/`:max` are Anthropic-only)
- Adaptive-thinking models correctly omit sampling params (`:temperature`, `:top-p`, `:top-k`) and thinking `:budget-tokens`, which these models reject
- Partial `:thinking` overrides now merge with model defaults instead of replacing them, so refining one key (e.g. `{:thinking {:effort :high}}`) preserves the rest of the configuration

### Added
- **MCP tool annotations**: Built-in tools now expose MCP `ToolAnnotations` (read-only / destructive / idempotent hints) so clients can present and gate tools more accurately
- **ClojureDart support**: `.cljd` files are now recognized as Clojure files, with file-type detection consolidated across the codebase
- **`/release` slash command**: Automates cutting a release — branch check, changelog update, version tag, push, and GitHub release

### Changed
- **MCP Java SDK** updated to 1.1.3
- **cljfmt upgraded** from `0.13.1` to `0.16.4`. This unlocks new cljfmt options that users can opt into via their project's `cljfmt.edn` (or `.cljfmt.edn`) — notably `:align-form-columns?` (let/binding alignment), `:align-map-columns?`, `:blank-lines-separate-alignment?`, `:max-column-alignment-gap`, and `:align-single-column-lines?`. Defaults are unchanged; existing formatting behavior is preserved unless you opt in.
- **Breaking (cljfmt upstream, 0.16.0)**: cljfmt now ignores `.clj` config files by default. If your project uses `.cljfmt.clj` to configure cljfmt, rename it to `cljfmt.edn` or `.cljfmt.edn`.

### Fixed
- **Path validation**: File paths with dash/underscore mismatches are now auto-corrected, so a path like `my-ns/core.clj` resolves to `my_ns/core.clj` on disk when the underscore form exists (#48, #161)

## [0.3.1] - 2026-03-14

Tool filtering can now be controlled directly from `main/start` opts and the CLI, without needing config files. Also fixes `deps_grep` to require the `:type` parameter and filter out binary file entries.

### Added
- **Tool filtering CLI opts**: New `:enable-tools`, `:disable-tools`, `:add-tools`, and `:remove-tools` options for `main/start` and `clojure -Tmcp start`, allowing programmatic and CLI control over which tools are exposed
  - `:enable-tools`/`:disable-tools` — absolute overrides that replace config values
  - `:add-tools`/`:remove-tools` — relative modifiers applied after config resolution (`:add-tools` wins on overlap)
  - Useful for combining with `:config-profile :cli-assist` to selectively re-enable or disable tools

### Fixed
- **`deps_grep`**: Now requires the `:type` parameter and filters out binary file entries from results

## [0.3.0] - 2026-03-13

Major update to the LLM model ecosystem: upgrades LangChain4j to 1.12.2, adds 55 built-in model configurations across five providers (OpenAI, Anthropic, Google, Mistral, and reasoning variants), and introduces short model aliases for faster CLI usage. Mistral models now work out of the box with `MISTRAL_API_KEY`.

### Major Changes

#### LangChain4j 1.12.2 Upgrade
- Updated from 1.8.0 to 1.12.2, bringing improved Anthropic tool features, streaming error handling, OpenAI streaming fixes, and MCP spec updates

#### Built-in Mistral Support
- **7 Mistral models** available out of the box: `mistral-large`, `mistral-medium`, `mistral-small`, `codestral`, `devstral`, `magistral-medium`, `magistral-small`
- Automatically detects `MISTRAL_API_KEY` environment variable — no configuration needed
- Routes through the OpenAI-compatible API with Mistral's base URL

#### Model Alias System
- Short aliases resolve to full model keys — use `-m sonnet` instead of `-m :anthropic/claude-sonnet-4-6`
- Aliases for all providers: `:sonnet`, `:opus`, `:haiku`, `:flash`, `:gemini`, `:mistral`, `:codestral`, `:codex`, `:gpt-5-4`, and many more

### Added
- **New Anthropic models**: Claude Opus 4.6, Sonnet 4.6, Haiku 4.5 (with reasoning variants)
- **New OpenAI models**: GPT-5 Pro, GPT-5.1/5.2/5.4, GPT-5 Codex variants, o1-pro
- **New Google models**: Gemini 3 Flash, Gemini 3 Pro, Gemini 3.1 Flash Lite, Gemini 3.1 Pro
- **55 total built-in models** across all providers (up from 21)
- **`:shadow-cljs-repl-message` config flag**: Disable REPL mode status messages in shadow-cljs environments

### Changed
- **cli-assist profiles**: Enabled `clojure_edit_replace_sexp` as a fallback tool (same pattern as `clojure_edit`)
- **cli-assist profiles**: Disabled `Clojure Project Info` resource to reduce noise for CLI assistants

### Fixed
- Fixed `clojure_edit` reference to `clojure_edit_agent` in cli-assist-agent profile
- Fixed SSE core to use updated API in MCP Java SDK
- **cljfmt partial formatting**: New `:partial` mode formats only replaced forms, preserving surrounding formatting (#154, #155)

## [0.2.6] - 2026-02-15

Security hardening for the `deps_read` tool.

### Fixed
- **`deps_read` path validation**: Jar paths are now validated to ensure they reside under `~/.m2/repository` or `~/.clojure-mcp/deps_cache`, preventing path traversal attacks from reading arbitrary jar files outside dependency caches

## [0.2.5] - 2026-02-15

New tools for searching and reading dependency source code, plus a cli-assist configuration tweak.

### Added
- **`deps_grep` tool**: Search for patterns inside dependency jar files on the classpath, with support for regex, glob filtering, and multiple output modes (#147)
- **`deps_read` tool**: Read files from inside dependency jars using paths from `deps_grep` results (#147)
- **`deps_list` tool**: List all dependencies on the project classpath with Maven coordinates, useful for discovering library names for `deps_grep` (#147)

### Changed
- **cli-assist configs**: Disabled `clojure_inspect_project` tool in cli-assist profiles to keep the toolset minimal

## [0.2.4] - 2026-02-13

This release fixes MCP client compatibility for clients sending the newer `elicitation.form` capability field, and adds a new tool for repairing delimiter errors in Clojure files.

### Added
- **`paren_repair` MCP tool**: Fix unbalanced parentheses, brackets, and braces in Clojure files using parinfer (#144)

### Fixed
- **MCP client compatibility**: Updated MCP Java SDK to 0.17.2 to handle `elicitation.form` field from newer clients (e.g., OpenAI Codex)

## [0.2.3] - 2026-01-14

### Changed
- **MCP Java SDK update**: Updated to version 0.17.1 to handle unknown protocol fields (#146)

## [0.2.2] - 2026-01-06

### Fixed
- **`.org` file detection**: Fixed issue where Emacs Org-mode files were misdetected as Lotus Organizer binary format (#139)

### Documentation
- **Reorganized README** for two primary use cases: CLI assistants (Claude Code, Codex, Gemini CLI) and Claude Desktop
- **Clarified clojure-mcp-light vs ClojureMCP**: Added guidance on when to use each tool and how they complement each other
- **Extracted troubleshooting guide** to `doc/troubleshooting.md`
- **Added nREPL setup guide** at `doc/nrepl.md`
- **Streamlined table of contents** and fixed heading hierarchy

## [0.2.1] - 2026-01-06

### Added
- **`clojure -Ttools` installation**: ClojureMCP can now be installed globally via `clojure -Ttools install-latest :lib io.github.bhauman/clojure-mcp :as mcp`, making `clojure -Tmcp start` available from any directory

### Fixed
- Fixed git SHA in README install instructions

## [0.2.0] - 2026-01-02

This release focuses on developer experience improvements with new tools for nREPL discovery, enhanced configuration flexibility through config profiles and environment variables, and a structural editing agent for Clojure code.

### Major Changes

#### New Tools
- **`list_nrepl_ports` tool**: Discover all running nREPL servers on your machine with environment type detection (clj, bb, shadow, etc.) and project directory information
- **`clojure_edit_agent`**: New structural editing agent for Clojure code - use as a fallback when the Edit tool has trouble with delimiter matching

#### Configuration Enhancements
- **Config profiles**: New `:config-profile` CLI option for resource-based configuration overlays - easily switch between different tool configurations
- **Environment variable support**: `ENABLE_TOOLS` and `DISABLE_TOOLS` environment variables for controlling which tools are loaded

### Added
- **Environment/namespace reporting**: Eval tool output now includes environment and namespace information
- **Optional nREPL in prompt-cli**: nREPL connection is now optional for the prompt CLI

### Changed
- **Improved shadow-cljs detection**: Better detection in `list_nrepl_ports` with helpful messages about listing builds
- **Simplified nREPL output format**: Cleaner, more readable output from `list_nrepl_ports`

### Removed
- **`directory_tree` tool**: Removed in favor of other exploration methods
- **Unused tools**: Removed `unified_clojure_edit` tool and sexp/match utilities

## [0.1.13] - 2025-12-21

This release introduces lazy nREPL initialization, allowing ClojureMCP to start without an immediate REPL connection. It also includes logging improvements, SDK updates, and significant code cleanup.

### Major Changes

#### Lazy nREPL Initialization
- **Start without REPL connection**: ClojureMCP can now start without connecting to an nREPL server immediately. REPL initialization happens lazily on first `eval-code` call.
- **New entry point `clojure-mcp.main/start`**: Automatically sets `:project-dir` to current working directory. Use `:not-cwd true` to disable this behavior.
- **Per-port state tracking**: Each port now tracks its own `env-type`, `initialized?`, and `project-dir` state.
- **`.nrepl-port` file fallback**: The eval tool, bash tool, and inspect-project tool can discover the nREPL port from `.nrepl-port` file in the project directory when no port is configured.

#### Logging Migration
- **Migrated to Timbre**: Replaced `clojure.tools.logging` with `taoensso.timbre` for pure Clojure logging with better configuration options.
- **Centralized logging configuration**: New `clojure-mcp.logging` namespace with namespace filtering and customizable options.
- **Logging disabled by default**: Enable with `:enable-logging? true` in config.

### Added
- **`clojure-mcp.main/start` entry point**: Simplified startup for CLI tools running from project directory
- **Per-port lazy initialization**: `ensure-port-initialized!`, `with-port`, `with-port-initialized` functions
- **Port state accessors**: `get-port-env-type`, `set-port-env-type!`, `port-initialized?`, `get-port-project-dir`
- **`.nrepl-port` file reading**: `read-nrepl-port-file` function for automatic port discovery

### Changed
- **MCP SDK updated to 0.15.0**: Compatibility updates for latest SDK
- **UTF-8 encoding standardized**: File I/O now uses UTF-8 encoding across all platforms
- **Edamame for delimiter checking**: Replaced clj-kondo with edamame for more permissive parsing
- **deps.edn simplified**: Removed hardcoded `:port 7888` defaults, updated aliases to use new `start` function

### Removed
- **Unused tools**: Removed think tool, clojure-edit-agent, edit location tracking
- **Unused prompts**: Cleaned up unused prompt definitions
- **Unused functions**: Removed dead code from form_edit/core, form_edit/pipeline, paren-utils
- **other_tools directory**: Removed unused tools and associated tests
- **Emacs notification support**: Removed unused notification code
- **Comment forms**: Cleaned up development comment blocks

### Fixed
- **clj-kondo warnings**: Fixed unused imports, redundant let bindings, docstring placement
- **Error semantics**: Reverted error semantics change, made edamame more permissive

### Internal
- **Dialect functions moved**: `detect-nrepl-env-type`, `initialize-environment`, `load-repl-helpers` moved from `dialects.clj` to `nrepl.clj` to avoid circular dependencies
- **Simplified `create-additional-connection`**: Now uses lazy initialization pattern

## [0.1.12] - 2025-11-06

This release changes the project license to EPL 2.0, adds an experimental prompt CLI, and includes several configuration improvements and dependency updates.

### Major Changes

#### License Change
- **Changed license from AGPL 3.0 to Eclipse Public License 2.0** - The project now uses EPL 2.0, providing more flexibility for commercial use and integration with proprietary code while still requiring sharing of modifications

### Added
- **Experimental Prompt CLI** (`clojure -M:prompt-cli`) for command-line AI interaction with session persistence and resume functionality - See [documentation](doc/prompt-cli.md)
- **Prompt to save custom user prompts to config** (#117)
- **Babashka script detection**: Improved detection of Babashka scripts with regex pattern matching for shebangs
- **dry_run parameter** for file editing tools (#121, #122) - Allows preview of edits before applying, this is mainly for integration in to ECA https://github.com/editor-code-assistant/eca

### Changed
- **bash-over-nrepl default**: Changed default to `false` Bash commands now run locally by default instead of over nREPL.
- **LangChain4j update**: Updated to latest version
- **Model updates**: Updated model configurations and definitions

### Fixed
- **Test suite**: Fixed failing tests after model.clj changes
- **Form edit pipeline**: Simplified error messages
- **Port parsing**: Improved patterns to prevent FlowStorm false positives (#113)
- **Documentation**: Fixed inaccurate mentions and spelling issues

### Removed
- **clojure_edit_replace_comment_block**: Removed outdated tool references

## [0.1.11-alpha] - 2025-10-04 Error Handling Changes in ClojureMCP Tool Responses

Recent changes to Claude Desktop and Claude Code prompted me to
reconsider how ClojureMCP tools use the error flag in their responses.

Claude Desktop and Claude Code are now limiting the view of results
when a tool responds with the error flag set to true.

Before this commit, the error flag was incorrectly triggered for
errors arising from normal tool operation (such as invalid parameters
or expected failure conditions). This approach made tool results less
accessible when a tool was used incorrectly, even though the tool
itself was functioning properly.

Going forward, the error flag will only be set to true for runtime
Exceptions that indicate actual tool malfunctions. This change ensures
tool results remain legible and expandable when users make mistakes in
tool usage, while still clearly signaling genuine system errors.

### Fixed
- Prevent validation errors from sending MCP tool result error flag - validation/processing errors now appear in results without signaling protocol-level errors
- Fix truncation message showing file size in bytes instead of line count (#107)

## [0.1.10-alpha] - 2025-09-19

### Simplified nREPL Auto-Start 🚀

**Launching an nREPL server is now incredibly simple!** Just provide `:start-nrepl-cmd` and the MCP server handles everything else - perfect for Claude Code and other CLI-based AI tools.

#### Quick Start Examples

**From your project directory**, just run:

```bash
# For Leiningen projects
clojure -X:mcp :start-nrepl-cmd '["lein" "repl" ":headless"]'

# For deps.edn projects  
clojure -X:mcp :start-nrepl-cmd '["clojure" "-M:nrepl"]'

# For Babashka scripts
clojure -X:mcp :start-nrepl-cmd '["bb" "nrepl-server"]'
```

That's it! The MCP server will:
- Start your nREPL server automatically
- Discover the port from the output
- Connect and manage the process lifecycle
- Clean up when you're done

#### Perfect for Claude Code

This feature is especially valuable for **Claude Code** users who want to start coding immediately without managing separate terminal windows:

1. Open Claude Code in your Clojure project directory
2. The nREPL starts automatically when Claude connects
3. Start coding with full REPL support!

You can also configure this in `.clojure-mcp/config.edn`:
```edn
{:start-nrepl-cmd ["clojure" "-M:nrepl"]}
```

#### Note for Claude Desktop Users

**Important**: Claude Desktop does not start MCP servers from your project directory, so `:start-nrepl-cmd` will not work unless you also provide `:project-dir` pointing to your specific project:

```bash
# For Claude Desktop, you must specify the project directory:
clojure -X:mcp :start-nrepl-cmd '["lein" "repl" ":headless"]' :project-dir '"/path/to/your/clojure/project"'
```

This limitation does not affect Claude Code or other CLI-based tools that you run directly from your project directory.

#### Using a Fixed Port

If you prefer a specific port, just add it:
```bash
clojure -X:mcp :start-nrepl-cmd '["lein" "repl" ":headless"]' :port 7888
```

### Breaking Changes
- **Removed `:parse-nrepl-port`**: This confusing option has been eliminated. The MCP server now intelligently determines whether to parse the port based on whether `:port` is provided. Simple!

### Migration Note
If you were using `:parse-nrepl-port`, just remove it:
- Old: `:start-nrepl-cmd ["..."] :parse-nrepl-port true` 
- New: `:start-nrepl-cmd ["..."]`

## [0.1.9-alpha] - 2025-9-16

### Major Refactoring: Configuration-Based Agent Tools

* You can now define agents, prompts, and resources in the clojure-mcp config.edn file
* You can now have a user based ~/.clojure-mcp/config.edn file that will be merged into your project local config file.
* For Claude Code and other CLI based llm client users, clojure-mcp can now start your nrepl for you and pass off the dynamic port number to clojure-mcp.
* Let me repeat, **you can create sub-agents** in the clojure-mcp configuration [Configuring Agents](doc/configuring-agents.md). This coupled with being able to define LLM models allows a tremendous amount of flexibility in your tooling.

All this and much much more!

### Added
- **Automatic nREPL Server Startup**: New `:start-nrepl-cmd` configuration option to automatically start nREPL servers (#86)
  - Automatically starts nREPL when specified in CLI args or config file
  - Supports common nREPL commands like `lein repl :headless`, `clj -M:nrepl`, etc.
  - Port discovery from command output with `:parse-nrepl-port` option
  - Process management with graceful shutdown and timeout handling
  - Vector format required for commands (e.g., `["lein" "repl" ":headless"]`)
- **Home Directory Config Support**: Config files can now be loaded from `~/.config/clojure-mcp/config.edn` (#99)
  - Provides user-level default configuration across all projects
  - Project-level `.clojure-mcp/config.edn` takes precedence over home directory config
  - Supports merging of configurations with proper precedence
- **Configuration Validation**: Malli based configuration validation to help with configuration errors
- **Agent Tool Builder System**: Dynamic agent creation from configurations
  - Configuration-based agent definitions via `:agents` in `.clojure-mcp/config.edn`
  - Tool-specific configurations merge with default agents via `:tools-config`
  - Supports custom model selection per agent
  - See [Configuring Agents](doc/configuring-agents.md) and [Tools Configuration](doc/tools-configuration.md) guides
- **Resource Configuration System**: New ability to control which files are exposed as resources
  - `:enable-resources` and `:disable-resources` for selective resource exposure
  - Control which documentation, project files, and prompts are available to AI assistants
  - Filter resources by name to reduce context and focus on relevant materials
  - See [Configuring Resources](doc/configuring-resources.md) guide
- **Prompt Configuration System**: Fine-grained control over AI prompts
  - `:enable-prompts` and `:disable-prompts` for prompt filtering
  - Selectively enable only the prompts needed for your workflow
  - See [Configuring Prompts](doc/configuring-prompts.md) and [Component Filtering](doc/component-filtering.md) guides
- **REPL Helpers Improvements**: Enhanced REPL interaction utilities (#98)
- **Agent Context Management**: Better isolation for file operations and conversation context
  - Agents now properly reset context between conversations
  - Improved file operation tracking

### Changed
- **Configuration Documentation**: Reorganized and cleaned up configuration documentation in README (#99)
  - Improved clarity and organization of configuration options
  - Better examples and explanations for common use cases
- **MCP SDK Dependency**: Updated to version 0.12.1
- **Agent Architecture**: Refactored all agents to use generalized agent library
  - Dispatch agent system message moved to resource file
  - Centralized tool construction via `tools.clj`
  - Eliminated circular dependencies
- **SQL File Support**: Mitigated errors when reading SQL files (#91)

### Fixed
- Agent context management now properly handles reset on every chat
- Test suite updated for refactored agent system

### Documentation
- Added namespace editing example to `clojure_edit` tool description
- Updated PROJECT_SUMMARY.md to reflect agent tools refactoring
- Initial draft of new configuration documentation (#97)
- Various documentation improvements and noise reduction

### Internal
- Removed 600+ lines of redundant hardcoded agent implementations
- Refactored `tools.clj` to eliminate circular dependencies
- Consolidated agent functionality into generalized agent library

### Contributors

Special thanks to all the contributors who made this release possible:

- **Hugo Duncan** (@hugoduncan) - For implementing the automatic nREPL server startup feature with port discovery (#86)
- **Jonathon McKitrick** (@jmckitrick) - For configuration improvements, home directory config support, and documentation (#97, #99)
- **Kenny Williams** (@kennyjwilli) - For numerous REPL helpers improvements (#98)
- **Mark Stuart** (@markaddleman) - For fixing SQL file reading support (#91)

## [0.1.8-alpha] - 2025-08-13

### What's New

This release brings major configuration enhancements and improved
Clojure code editing.

In terms of Clojure editing, these improvements are significant. There
used to be some edit thrashing when editing functions with comments
that directly preceed them. This is now fixed. When the LLM wants to
replace a function along with its preceeding comments, clojure-mcp does
the right thing.

The sexp replacement has been revamped yet again. Sexpr replacement
will now succeed most of the time while being preceeding comment aware
as well.

The other big step forward is the addition of custom model
configuration in the `config.edn`. This is a direct result of
`langchain4j` improving its model support. Now you can define custom
model configurations to be used by the agent tools.

Other `.clojure-mcp/config.edn` configuration improvements allow you to 
* `:enable-tools` `:disable-tools`
* `:enable-prompts` `:disable-prompts`
* `:enable-resources` `:disable-resources`
* add tool specific configuration in `:tools-config`

With all these changes, I'm going to be removing the `-alpha` from the next release tag.

** Key Highlights:**
- **Custom LLM Models** - Define your own model configurations in `.clojure-mcp/config.edn` with environment variable support for API keys
- **Scittle Support** - Connect directly to Scittle nREPL without configuration - fun stuff!
- **Component Filtering** - Choose exactly which tools, prompts, and resources your server exposes
- **Improved Code Editing** - Much better handling of preceeding comments and sexp editing
- **Tool Configuration** - Configure individual tools with custom settings including model selection

**Example Model Configuration:**
```edn
:models {;; use the OpenAI client to connect to other models
         :openai/glm {:model-name "z-ai/glm-4.5"
                      :api-key [:env "OPENROUTER_API_KEY"]
                      :base-url [:env "OPENROUTER_BASE_URL"]
                      :temperature 1}
         :anthropic/my-claude {:model-name "claude-3-5-sonnet-20241022"
                               :temperature 0.7}}

:tools-config {:dispatch_agent {:model :openai/my-fast}}
```

Currently these defined models are mainly used for the built-in agents, but if clojure-mcp had a cli that you could send prompts to...

**Documentation:**

These docs are incomplete but should get you started...

- [Component Filtering Guide](https://github.com/bhauman/clojure-mcp/blob/main/doc/component-filtering.md) - Control which components are exposed
- [Model Configuration Guide](https://github.com/bhauman/clojure-mcp/blob/main/doc/model-configuration.md)
- [Tools Configuration Guide](https://github.com/bhauman/clojure-mcp/blob/main/doc/tools-configuration.md)
- [Default Models](https://github.com/bhauman/clojure-mcp/blob/main/src/clojure_mcp/agent/langchain/model.clj)

**Coming Soon:**
- Editing agent for cleaner context management
- Expanded tool configuration options
- Custom resources, prompts, tools, and agents definable in config

#### Custom Model Configuration System
Complete support for user-defined LLM model configurations via `.clojure-mcp/config.edn`:
- **Named model definitions**: Define custom models under the `:models` key with provider-specific settings
- Environment API key support with `[:env "VAR_NAME"]` syntax
- Support for OpenAI, Anthropic, Google Gemini including setting the `:base-url` for the OpenAi client
- Built-in default models remain available when custom ones aren't defined

#### Tool-Specific Configuration System
New `:tools-config` key for configuring individual tools:
- **Per-tool settings**: Configure tools like `dispatch_agent`, `architect`, and `code_critique` with custom models
- **Example**: `:tools-config {:dispatch_agent {:model :openai/o3}}`

#### Component Filtering System
Fine-grained control over which components are enabled:
- **Tool filtering**: `:enable-tools` and `:disable-tools` configuration options
- **Prompt filtering**: `:enable-prompts` and `:disable-prompts` for controlling AI prompts
- **Resource filtering**: `:enable-resources` and `:disable-resources` for managing exposed files

#### S-Expression Editing Improvements (#77)
Major revamp of how s-expression editing works:
- **Better pattern matching**: More reliable matching of Clojure forms
- **Private function support**: `clojure_edit` now matches private `def-` and `defn-` forms flexibly
- **Comment-aware editing**: Improved handling of comments in top-level forms

#### Multi-dialect
- **Scittle support**: Initial support for Scittle (browser Clojure) files
- **Basilisp extension**: `.lpy` files now recognized as Clojure for editing

### Added
- **Claude 4.1 and GPT-5 models**: Support for latest AI models
- **5 additional OpenAI models**: Expanded model selection with simplified names
- **Code index documentation**: Initial documentation for code indexing feature (#76)
- **Bash tool enhancements**:
  - Configurable timeout with `timeout_ms` parameter
  - Additional configuration options for execution control

### Changed
- **Write-file-guard default**: Changed from `:full-read` to `:partial-read` for better usability
- **LangChain4j upgrade**: Updated to version 1.2.0 for improved model support
- **Dispatch agent context**: Added project info to dispatch agent context (#78, fixes #71)
- **Tool call prefixing**: Added note about correctly prefixing tool calls to system prompt

## [0.1.7-alpha] - 2025-07-22

Note the major changes listed in `0.1.7-alpha-pre` below which are part of this release.

Moving out of pre-release with several code fixes. A new configuration option allows the dispatch_agent to load files as context. The `:dispatch-agent-context` setting accepts either:
- `true` - automatically loads `PROJECT_SUMMARY.md` (if available) and `./.clojure-mcp/code_index.txt` (the new default output location for `clojure-mcp.code-indexer`)
- A vector of file paths - loads the specified files into the dispatch_agent context

This enables dispatch_agent to have better project awareness through pre-loaded context files.

### Fixed
- **Race condition in nREPL session creation** - Fixed critical race condition in `clojure-mcp.nrepl/new-session` that could cause session initialization failures
- **Working directory handling** - Shell commands now properly use the working directory when executing

### Added
- **:mcp-client-hint configuration** - New config option for providing hints to MCP clients about tool capabilities, used in scratch_pad tool schema - currently this allows me to experiment with using the more specific scratch_pad schema on claude desktop...
- **:dispatch-agent-context configuration** - New config option for providing context to dispatch agents 

### Changed
- **Updated to latest Clojure version** - Project now uses the most recent Clojure release
- **Code simplification** - Various internal simplifications to improve maintainability

### Documentation
- **Dual Shadow mode documentation** - Added documentation for dual Shadow CLJS mode setup
- **Minor grammar fixes** - Improved clarity in various documentation sections
- **Updated PROJECT_SUMMARY prompt** - Corrected command name in documentation

### Internal
- Fixed nREPL server function invocation
- Moved default code indexer output in preparation for dispatch-agent-content configuration
- Minor deps.edn configuration adjustments

### Contributors
Thanks to Jonathon McKitrick for documenting dual Shadow mode and Thomas Mattacchione for the PROJECT_SUMMARY prompt update.

## [v0.1.7-alpha-pre] - 2025-07-08

### Major Improvements

#### Performance Fix: Startup Speed
Fixed critical issue where ClojureMCP was scanning the home directory, causing extremely slow startup times. The fix includes:
- **Project inspection optimization**: Reduced from multiple glob calls to a single optimized call
- **Path validation**: Fixed bad paths being passed to glob functions that caused excessive filesystem scanning

#### Multi-Dialect Support
Initial support for non-JVM Clojure dialects including Babashka and Basilisp:
- **Reduced Initializing Clojure Evals**: Minimized reliance on Clojure code evaluation on startup
- **Multimethod dispatch**: Added `:nrepl-env-type` based dispatch for dialect-specific behavior
- **Configuration**: Use `:project-dir` command-line option to specify working directory for alternative dialects
- **Note**: Disable `:bash-over-nrepl` in `.clojure-mcp/config.edn` for non-JVM environments

#### Scratch Pad Persistence 
The scratch pad now automatically saves to `.clojure-mcp/scratch_pad.edn` on every change:
- **Explicit loading**: Use `scratch_pad_load` prompt to load saved data
- **Snapshot saving**: Use `scratch_pad_save_as` prompt to save snapshots to named files
- **Configurable filename**: Set `:scratch-pad-file` in config to use different filenames
- **Auto-load on startup**: Enable with `:scratch-pad-load true` in config
Many thanks to Mark Addleman for working on this.

### Added
- **Multi-dialect support infrastructure**:
  - `:nrepl-env-type` configuration parameter for dialect detection
  - Multimethod dispatch system for dialect-specific behavior
  - Support for Babashka, and Basilisp environments
- **Scratch pad persistence** with flexible configuration via `.clojure-mcp/config.edn`:
  - `:scratch-pad-load` boolean flag for auto-loading on startup (default: `false`)
  - `:scratch-pad-file` to specify filename within `.clojure-mcp/` directory (default: `"scratch_pad.edn"`)
  - Automatic saving on every change
- **New prompts for scratch pad file operations**:
  - `ACT/scratch_pad_load` prompt for loading EDN files into scratch pad
  - `ACT/scratch_pad_save_as` prompt for saving scratch pad snapshots to named files
- **Project directory override** with `:project-dir` command-line option
- **Pattern-based collapsed view for text files** in `read_file` tool:
  - Shows only lines matching patterns with 20 lines of context
  - Works with `content_pattern` or `name_pattern` parameters
- **Bash execution isolation**:
  - `:bash-over-nrepl` config option to control execution mode (default: `true`)
  - Separate nREPL session for bash commands to prevent REPL pollution
  - Output truncation for local bash execution

### Changed
- **Project inspection performance**: Optimized glob operations from multiple calls to single call
- **grep and glob_files tools** now properly launch from working directory
- **Bash tool** enhanced with configurable execution modes
- Configuration loading no longer attempts to fetch remote configs

### Documentation
- Added table of contents to README
- Hopefully improved setup instructions
- Added Shadow CLJS section to README
- Updated README with `:project-dir` usage information

### Internal
- Improved string building performance in various tools
- Enhanced configuration handling for cleaner code structure

## [v0.1.6-alpha] - 2025-06-30

### Performance Improvements
- **Optimized `clojure_inspect_project`** with ~3.8x speedup by reducing glob operations from 5 calls to 1 using brace expansion patterns 
- **Added ripgrep recommendation** to README prerequisites for better `grep` and `glob_files` performance

### Fixed
- **Issue #13**: Replaced external diff utility with native Java library (java-diff-utils) to eliminate shell command dependencies (Many thanks to @burinc for this!)
- **Project inspection file discovery** - Fixed issue where the tool was failing to find files in some configurations
- **Grep tool** now properly handles file patterns
- **Scratch pad schema** simplified to resolve issue #42, improving compatibility with tool description overrides

### Internal
- Added comprehensive test suite for diff.clj with 38 assertions covering edge cases
- Removed debug printlns from codebase
- Minor description revert for clarity

## [v0.1.5-alpha] - 2025-06-22

### Major Refactoring: Simplified Custom MCP Server Creation

The project has undergone a significant refactor to make creating custom MCP servers dramatically easier. The new pattern uses factory functions and a single entry point, reducing custom server creation to just a few lines of code.

### Added
- **Factory function pattern** for creating custom MCP servers with `make-tools`, `make-prompts`, and `make-resources` functions
- **Code indexer tool** (`clojure -X:index`) for creating condensed codebase maps showing function signatures
- **Reader conditional support** in collapsed view for `.cljc` files with platform-specific code
- **Multi-tool support** in `glob_files` with intelligent fallback (ripgrep → find → Java NIO)
- **Add-dir prompt** allowing you to add directories to allowed paths

### Changed
- **Project inspection tool** completely refactored for 97% reduction in nREPL payload by moving file operations to local execution
- **Unified read_file tool** replacing legacy implementations with pattern-based code exploration
- **Main entry point** simplified to use `core/build-and-start-mcp-server` with factory functions
- **glob_files** enhanced with better truncation messages and cross-platform compatibility
- File collection in project tool now uses local glob operations instead of remote nREPL
- Documentation updated throughout to reflect new patterns and accurate tool information

### Fixed
- **Issue #43**: grep tool now correctly handles patterns starting with `-` character
- Path existence validation in file operations
- MCP server closing behavior when client atom is not set

### Removed
- Legacy `read_file` tool implementations
- Unused collapsed file view code
- Complex manual setup patterns in favor of simplified factory approach

### Configuration
- Added `:cljfmt` option to `.clojure-mcp/config.edn` to disable code formatting when set to `false`

### Documentation
- PROJECT_SUMMARY.md updated with accurate tool names and descriptions
- Custom server guide rewritten for new simplified pattern
- Added examples for SSE transport and pattern variations

### Internal
- File timestamp behavior improved with better logging
- Code organization enhanced with docstrings for core functions
- Examples updated to use new interface patterns

## [v0.1.4-alpha] - 2025-06-11

### The scratch_pad Tool: Persistent AI Workspace

After a bunch of refinements the scratch_pad tool has matured into a
very interesting tool - a freeform **JSON data structure** shared
across all chat sessions in chat client.

#### What It Does

- **Persistent memory**: Data survives across conversations
- **Flexible storage**: Any JSON data (objects, arrays, strings, numbers)
- **Path operations**: Use `set_path`/`get_path`/`delete_path` for precise data manipulation
- **AI workspace**: Serves as both thinking tool and progress tracker

#### Structured Planning

For complex features, use the new `plan-and-execute` prompt which leverages scratch_pad to:
- Research problems thoroughly
- Break down tasks into manageable subtasks  
- Track progress with structured todo lists
- Maintain context throughout development

### Added
- **Ripgrep (rg) support** in grep tool with intelligent fallback hierarchy (rg > grep > Java)
- **Smart path operations** in scratch_pad tool for automatic string-to-number conversion and data structure initialization

### Changed
- **Tool rename**: `fs_grep` → `grep` for better consistency
- Enhanced scratch_pad with smart path munging for vector indices
- Improved error handling for streaming operations with null parameters

### Fixed
- Streaming errors when receiving null parameters in MCP operations
- Schema validation errors in tool operations

### Internal
- General code linting and cleanup across multiple files
- Improved documentation and README content

## [v0.1.3-alpha] - 2025-06-09

### Added
- **Configurable file timestamp tracking** via `:write-file-guard` option (`:full-read`, `:partial-read`, or `false`)
- File existence validation in `unified_read_file` tool
- FAQ.md documenting file timestamp tracking behavior
- Docker support (`:dkr-nrepl` alias)
- `plan-and-execute` prompt for structured planning workflows
- Test coverage for new features

### Changed
- Enhanced scratch_pad prompt to encourage planning usage
- Clojure files always read as text format
- nREPL aliases now bind to 0.0.0.0 for network access
- Cleaned up unused prompt definitions

### Documentation
- FAQ with table of contents explaining timestamp tracking
- Updated system prompts and README with Wiki link

### Internal
- Added configuration helper functions (`get-write-file-guard`, `write-guard?`)
- File validation utilities (`path-exists?`)
