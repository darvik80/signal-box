[![Release](https://img.shields.io/github/v/release/darvik80/signal-box?label=release)](https://github.com/darvik80/signal-box/releases)
[![Release build](https://github.com/darvik80/signal-box/actions/workflows/release.yml/badge.svg)](https://github.com/darvik80/signal-box/actions/workflows/release.yml)
[![Docker pulls](https://img.shields.io/docker/pulls/darvik80/signal-box)](https://hub.docker.com/r/darvik80/signal-box)

# Signal Box

A single-user mail collection service. It polls any number of IMAP/POP3 mailboxes, keeps the raw
messages on disk as `.eml`, classifies them with pluggable detectors and user-defined rules, and
files them into virtual folders for later manual triage.

- **Database** — SQLite (WAL). Business data and Spring Batch metadata live in one file.
- **Transport** — Spring Integration mail adapters, one polling flow per account mailbox.
- **Processing** — Spring Batch chunk job over the durable `RECEIVED` queue.
- **Classification** — a hybrid pipeline: code detectors *and* rules edited in the UI.
- **Reports** — user-defined templates that extract named columns out of messages while they are processed, so
  the answers can be sorted, filtered and exported long after the mail was read.
- **UI** — server-side Thymeleaf over Bootstrap 5, packaged inside the jar as a webjar; plain forms, a
  few lines of vanilla JavaScript, a dark neon theme, works offline.
- **MCP** — the same operations published over the Model Context Protocol for agents and other clients,
  authenticated by bearer tokens instead of the browser session.

## Architecture

```
PollScheduler ──► ImapMailReceiver/Pop3MailReceiver (Spring Integration, 1 flow per account)
                        │
                        ▼  mailIngestChannel (single-threaded executor)
                 MailIngestService: dedupe by sha256 → EML to disk → INSERT mail_message(RECEIVED)
                        │
                        ▼  @Scheduled trigger (signalbox.processing.trigger-interval)
                 processMailJob (Batch): PendingMessagesReader → DetectorPipeline → MailMessageWriter
                        │
                        ▼
                 mail_message(PROCESSED) + mail_message_folder + processing_event
                        │
                        ▼
                 Thymeleaf UI: /, /messages, /folders, /rules, /reports, /processors, /accounts, /jobs, /settings
                        │
                        ▼  bearer token, its own servlet on /mcp
                 MCP client: 48 tools over the same services the pages call
```

The adapter is never the processing point: a message is persisted to the database (plus its EML file)
before anything else happens, so a restart cannot lose mail, a chunk can be restarted without
downloading again, and polling is decoupled from processing frequency.

A poll whose connection dies is asked once more before it is reported. A server that closes the folder halfway
through a message copy answered nothing, so without the retry the failure costs the whole poll interval; and a
folder the operator has to fix - a refused login, a name the server does not have - is still reported on the
spot. Retrying cannot duplicate anything either: a failed poll delivers no message, ingest dedupes by the
sha256 of the message, and `last_poll_at` only moves on success, so the next cycle re-reads the same window.

Ingest order is disk → INSERT. If the INSERT fails the file is removed; files that end up orphaned are
cleaned up by the nightly `storageAuditJob`.

## Requirements

- JDK 27 (the Gradle toolchain is pinned to it), or JDK 25 for a native build — GraalVM ships its compiler for
  its own LTS line only, and `-PnativeJava` is what names it
- No external services, no Docker, no network access at runtime other than your mail servers

## Quick start

```powershell
# 1. Generate the master key that protects the stored mail passwords (32 bytes, Base64)
$key = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($key)
[Convert]::ToBase64String($key)
```

```powershell
# 2. Start the service (Windows PowerShell)
$env:SIGNALBOX_MASTER_KEY = '<the base64 key>'
$env:SIGNALBOX_ADMIN_PASSWORD = 'change-me'
.\gradlew.bat bootRun
```

```bash
# the same on Linux/macOS
export SIGNALBOX_MASTER_KEY="$(openssl rand -base64 32)"
export SIGNALBOX_ADMIN_PASSWORD='change-me'
./gradlew bootRun
```

Open <http://localhost:8080>, log in as `admin` / your password, then:

1. **Folders** — the system folders `Unclassified` and `Archive` already exist; add the ones you need.
2. **Accounts** — add a mailbox (`New account`), use `Test connection`, save. The polling flow is
   registered without a restart.
3. **Accounts → Poll now** to fetch immediately instead of waiting for the poll interval.
4. **Dashboard → Process now** (or wait for the trigger) to run `processMailJob`.
5. **Messages** — filter, open a message, change `review status`, add/remove folders, download the EML.
6. **Reports** — open `linkedin-easy-apply`, sort a column, filter the rows that did not extract, download the
   CSV, or `Re-extract` to apply an edited template to the messages that arrived before it.
7. **Settings → MCP** — issue a token when an MCP client (an assistant on another machine) needs access.

### Reading a message

When a message carries an HTML part, its card shows it as the sender laid it out rather than as the plain text
alternative: the part is read from the stored `.eml` (not from the truncated preview the detectors work on),
cleaned of scripts, forms, event handlers and style sheets, and its `cid:` references are served from the inline
parts of the same message under `GET /messages/{id}/inline?cid=…` - images only, on a sandboxed origin. The plain
text part stays one tab away, the original is one download away, and a sender's global `<style>` is dropped on
purpose: kept, it would restyle the application rather than the letter.

### Run the packaged jar

```powershell
.\gradlew.bat bootJar
& "$env:JAVA_HOME\bin\java.exe" -jar build\libs\signal-0.0.1.jar
```

The jar is compiled for the JDK 27 toolchain, so the JVM that runs it must be 27 as well — Gradle
provisions 27 for the build, but a plain `java -jar` uses whatever is on `PATH`.

### Build a native image

The application also ships as a native executable: it starts in about a tenth of a second and needs no JVM on
the machine it runs on.

```powershell
# Windows PowerShell; GRAALVM_HOME points at a GraalVM for JDK 25, the current LTS line of GraalVM's own
$env:GRAALVM_HOME = 'C:\path\to\graalvm-community-jdk25'
.\gradlew.bat -PnativeJava=25 `
  "-Porg.gradle.java.installations.paths=$env:GRAALVM_HOME" nativeCompile
.\build\native\nativeCompile\signal.exe
```

```bash
export GRAALVM_HOME=/path/to/graalvm-community-jdk25
./gradlew -PnativeJava=25 "-Porg.gradle.java.installations.paths=$GRAALVM_HOME" nativeCompile
./build/native/nativeCompile/signal
```

`-PnativeJava=25` is what pins the class files to the JDK the image builder reads: a bytecode version newer
than the GraalVM in use is a hard error, and GraalVM skips the non-LTS releases 26, 27 and 28, so a plain
`nativeCompile` on the default 27 toolchain cannot work.

A closed world reads what it was told about at build time, so the parts of the application that are reached by
name rather than by code declare themselves: `DataLayerRuntimeHints` walks the mapper interfaces and the types
their signatures name, `TemplateRuntimeHints` names every class a page can address and the expression objects
of the template engine, `McpRuntimeHints` the message records of the protocol and `BatchRuntimeHints` the step
context an expression of a scoped bean walks. An image built without one of them fails at the first page,
statement or tool call that needs it, which is why the statements sit next to their interface and a map in a
template is read as `${values[key]}` instead of `${values.get(key)}`. The same reasoning reaches into the
statement files: a `<if test="keep != null">` reads a parameter out of the map MyBatis hands it, while
`keep.size()` is a call on a JDK list the image was never told about.

The container image is this binary. Its build stage is `gradle:<wrapper version>-jdk25-graal-<release>`, the
Gradle image whose GraalVM carries the `native-image` compiler, and its runtime stage is the `<release>` of the
same distribution: the executable is dynamically linked, so it has to meet the glibc it was linked against. The
last stage then starts the binary once against a throwaway database and looks for the line that says the
application came up, because nothing in the executable answers `--version` without booting Spring first. That
single start is what proves both the linking and the closed world on the machine the container will run on, and
it is also why a rotated certificate authority is a rebuild away: the TLS trust store is captured while the
image is compiled, not read from the host at startup.

### Running the suite inside the image

`gradlew -PnativeJava=25 nativeTest` builds the same suite into a native test binary and runs it there, which is
the only check that reaches the closed world of the test sources. It is not the gate of the container build: of
its 84 red cases, 73 are `Could not initialize class org.mockito.Mockito` — a class loader that boots libraries
by name has no place in an image — and the rest fall in the full-pipeline test. The gate is the JVM suite on the
JDK the binary is compiled for, which runs clean.

## Packaging and release

`version.txt` is the one place a release is named. Gradle reads it for the artifact it stamps, and both CI
trees read it for the image tag and the package filename, so bumping a version is a commit of one line and a
published file cannot claim a number the build did not carry. A tag push whose name is not `v` plus that
version fails the job rather than publishing an artifact named after something it is not.

Two artifacts come out of one compile. `Dockerfile` builds the native binary and runs the suite in its own
build stage, so a red test aborts before anything is tagged, pushed or attached; the release job then tags
that image for Docker Hub and asks `deb/build.sh` to take its binary out of the image it just built
(`SIGNAL_BOX_IMAGE`). Packing the package from the image instead of beside it is what makes "the .deb and the
image of version 0.0.2 are the same executable" a fact rather than a hope - and it halves the time a release
spends inside `nativeCompile`.

| Trigger | Result |
|---|---|
| push of tag `v*` | `darvik80/signal-box:<version>` and `:latest` on Docker Hub, the .deb into `Cogitor/cogitor-products` under `latest` and the version, and a Gitea Release with the .deb attached |
| push to `master` | `:latest` on Docker Hub and the .deb under `latest` only - a branch build has no version to be the release of |
| `workflow_dispatch` | builds and packs, publishes nothing, unless it is run from `master` or a `v*` tag |

Secrets the job asks for: `DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` (a Hub access token, not the account
password), `DEB_GITEA_TOKEN` (upload right on the `cogitor-products` generic registry) and `GITEA_TOKEN`
(write right on this repository, for the Release). `DOCKERHUB_IMAGE`, `DEB_REGISTRY_URL` and `GITEA_URL` are
variables, so the addresses are not welded into the file. A missing secret stops the step with its own name
in the log instead of pushing something half-built.

The Gitea release is made over the API rather than with `gitea.com/actions/release-action`, which is a Go
binary with no published tags: it cannot be pinned, and it wants a Go toolchain in a job whose remaining work
is one upload. Its asset is deleted before it is added, because an upload appends, and a re-run of a tag would
otherwise leave two files of one name in one release and a reader guessing which commit they are installing.
One template, `ci/release-notes.md`, is rendered by both trees, so the release of a version reads the same
wherever it is published.

`.github/workflows/release.yml` mirrors the pipeline for a copy of the repository on GitHub - same image, same
package, its own Release through `gh`. It cannot reach the internal package registry, so that one publish
stays on the Gitea side; while the repository lives on both hosts, keep one of the two workflows disabled, or
a tag is compiled twice and whichever push finishes last is the one on Docker Hub.

### What the .deb installs

```
/opt/signal-box/lib/signal                    the native binary
/usr/lib/systemd/system/signal-box.service    runs as the signal-box user, ProtectSystem=strict
/etc/signal-box/application.properties        generated on first install, mode 0640
/var/lib/signal-box                           the SQLite file and the mail/ tree, one folder to back up
/var/log/signal-box/signal-box.log            rotated by /etc/logrotate.d/signal-box
/usr/share/doc/signal-box/application.properties.example
```

The service passes `--spring.config.additional-location=optional:file:/etc/signal-box/`, which is the same
arrangement the container uses with `/app/etc`: the settings packaged in the binary stay in force and the
operator file only overrides the keys it repeats. `SIGNALBOX_DB` and `SIGNALBOX_STORAGE` are set in the unit
rather than as properties, because `application.yml` composes the SQLite URL - with its WAL and busy-timeout
query string - around the first one.

`postinst` appends the keys it is asked about and rewrites none it finds, so a master key generated by the
first install survives every upgrade, every `dpkg-reconfigure` and an edit made by hand; the administrator
password is generated once and printed once. That rule is the whole reason the installer does not own the
file: rotating the key would leave every mail password in the account table undecryptable, which is a loss no
package operation should be able to cause. `postrm` on purge removes the program and its logs but leaves
`/var/lib/signal-box` and `/etc/signal-box` where they are and says how to remove them - a package is not a
backup, and a mistyped `apt purge` should not read as an invitation to destroy years of collected mail.

The binary is compiled on Ubuntu 24.04, so the package requires glibc 2.39 or newer: Ubuntu 24.04+ and
Debian 13+. A Synology NAS is not such a host, which is why it runs the container image and the `.deb` is for
a plain server. `-march=compatibility` keeps the instruction set at an x86-64-v2 baseline, so an older CPU
without AVX2 still runs it.

```bash
./deb/build.sh                    # version from version.txt, binary from the image, output in dist/
SIGNAL_BOX_IMAGE=darvik80/signal-box:0.0.1 ./deb/build.sh 0.0.1
```

## Configuration

Everything has a working default except the master key and the admin password. Environment variables
always win over `application.yml`.

A `.env` file in the working directory is applied on startup (`DotEnvInitializer`), so an IDE run
configuration, `gradlew bootRun` and `java -jar` behave the same way. A real environment variable or a
command line argument still wins over the file, and an assignment left empty is skipped so the default in
the table below stays in charge.

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `SIGNALBOX_DB` | `spring.datasource.url` | `./data/signal-box.db` | SQLite file (WAL, `busy_timeout=5000`) |
| `SIGNALBOX_STORAGE` | `signalbox.storage-root` | `./data` | Root of the `.eml` tree |
| `SIGNALBOX_MASTER_KEY` | `signalbox.security.master-key` | — | Base64 32-byte AES key for mail passwords |
| `SIGNALBOX_ADMIN_USER` | `signalbox.security.admin-user` | `admin` | UI login |
| `SIGNALBOX_ADMIN_PASSWORD` | `signalbox.security.admin-password` | generated | UI password |
| `SIGNALBOX_MCP_ENABLED` | `signalbox.mcp.enabled` | `true` | Switches the MCP endpoint and its servlet on or off |

Behaviour worth knowing:

- **Master key.** Absent outside the `prod` profile → an ephemeral key is generated and a warning is
  logged; stored passwords then do not survive a restart. In the `prod` profile a missing, non-Base64
  or non-32-byte key aborts startup. A wrong key surfaces as `Unable to decrypt secret` on the account.
- **Admin password.** Absent → a random password is generated at startup and logged exactly once.
- **Storage audit.** `signalbox.storage-audit.enabled` (default `true`) and
  `signalbox.storage-audit.cron` (default `0 30 3 * * *`); `POST /jobs/audit` runs it on demand.

Further tuning in `application.yml`:

| Property | Default | Meaning |
|---|---|---|
| `signalbox.mail.poll-default-interval` | `300s` | Poll interval for accounts that leave it empty |
| `signalbox.mail.fetch-max-messages` | `100` | Messages fetched per poll when an account leaves its batch size empty |
| `signalbox.mail.initial-lookback-days` | `7` | First IMAP pass looks this far back, then `SINCE last_poll - 1 day` |
| `signalbox.mail.max-message-bytes` | `26214400` | Messages larger than this are rejected at ingest |
| `signalbox.processing.trigger-interval` | `60s` | How often the batch trigger looks at the queue |
| `signalbox.processing.chunk-size` | `25` | Batch chunk size |
| `signalbox.processing.max-body-chars` | `65536` | Body preview limit used by detectors |
| `signalbox.processing.skip-limit` | `10` | Unreadable messages are skipped, then marked `FAILED` |
| `signalbox.mcp.endpoint` | `/mcp` | Path of the protocol servlet; matched exactly, `Accept` needs both JSON and SSE |
| `signalbox.mcp.max-output-chars` | `40000` | Ceiling of one tool result, so a search cannot overflow a client context |

Use the `prod` profile for a real deployment: `java -jar ... --spring.profiles.active=prod`.

## Detectors and rules

Both kinds run in the same pipeline, ordered by the priority configured on `/processors`. If nothing
matches, the message is filed into the system folder `Unclassified`. `stop_on_match` halts the pipeline
for that message but does not undo matches that were already collected.

Every code detector but `rules` files its matches into the folder chosen as its default one, so a detector that is
enabled with no folder selected classifies nothing. The page and `processors_list` report that instead of staying
silent, because a pipeline of such detectors sorts nothing and still looks healthy.

| Detector key | Matches | Parameters (`params_json`) |
|---|---|---|
| `attachment` | messages that carry attachments | `minCount`, `namePattern` (regex), `contentTypePrefix` |
| `list-id` | mailing-list traffic (`List-Id` header) | `pattern` (regex, optional) |
| `sender-domain` | sender domain is in / is not in a list | `domains` (comma separated), `mode` (`allow`/`deny`) |
| `rules` | every enabled rule from the UI | — |

Rules live in the database and are edited on `/rules`: `match_mode` (`ALL`/`ANY`), priority, target
folder, `stop_on_match`, and any number of conditions.

| Condition field | Operators |
|---|---|
| `FROM`, `FROM_DOMAIN`, `TO`, `CC`, `SUBJECT`, `LIST_ID`, `BODY_TEXT`, `BODY_HTML`, `ATTACHMENT_NAME`, `ATTACHMENT_TYPE`, `ANY_HEADER` | `EQUALS`, `CONTAINS`, `STARTS_WITH`, `ENDS_WITH`, `REGEX`, `IN_LIST` |
| `SIZE`, `ATTACHMENT_COUNT` | `GT`, `LT` (plus the text operators) |
| `HAS_HTML` | `EQUALS` (`true`/`false`) |
| `FOLDER` (report conditions only) | `EQUALS`, `CONTAINS`, `REGEX`, `IN_LIST` over folder codes |

`ANY_HEADER` takes `Header-Name: pattern` as its value. `BODY_TEXT` reads the plain part, falling back to
markup with its tags stripped; `BODY_HTML` reads the HTML part exactly as it is sent, so a phrase a mailer
only ever writes into the markup is still found. Regexes are compiled once and cached; an
invalid pattern is rejected when the rule is saved.

`FOLDER` is the one predicate that does not read the message: it reads the codes of the virtual folders the
message was filed into. A rule cannot use it - it would ask about the assignment it is about to make - so the
rules page leaves it out of its dropdown and `RuleService` rejects it on save.

## Reports

A report is a template of questions rather than a saved query: its **conditions** decide which messages it is
about, its **columns** decide what is extracted from them. The condition language is the one of the rules page -
same fields, same operators, one evaluator - so a report scopes itself to messages exactly the way a folder rule
would.

The cheapest scope is the folder itself: a template that answers `FOLDER linkedin-easy-apply` asks the archive
what the rules have already decided, instead of running its expression over every mail of the same sender to
work out whether the mail is its business. This works because the pipeline files the message before it asks the
templates of the same pass; `reports_reextract` folds the same predicate into its candidate query, so replaying
a template walks the members of the folder rather than the archive.

Extraction runs inside `processMailJob`, in the same pass that files the message, and the values are written to
`message_report_value`. That is the whole point: the table on `/reports/{id}` reads stored rows, so a column is
sortable, the free-text filter searches the values, `CSV` exports them and the MCP tools return them - none of
which opens an `.eml` again.

| Column property | Meaning |
|---|---|
| `source` | where the pattern is applied: `SUBJECT`, `BODY`, `HTML`, `LINK`, `HEADER`, `FROM`, `LIST_ID` |
| `pattern` / `group_no` | the regex and which capture group to keep; group `0` is the whole match |
| `pick` / `separator` | `FIRST`, `LAST` or `ALL` hits, glued by `separator` when all of them are kept |
| `required` | a required column that found nothing marks the row incomplete |

An incomplete row is the useful signal: `not extracted` distinguishes "this sender no longer writes what the
pattern was written against" from "this message happens to have no such field", and the list page counts those
rows per template. A pattern that fails to compile matches nothing rather than failing the message.

`LINK` is the one source that reads structure instead of text: it collects the `href`/`src` of the HTML part and
the bare URLs written in the body, decodes the entities a mail client leaves inside an attribute and unfolds a
redirect wrapper whose query parameter says `url`, `u`, `link`, `target…` or `redirect…` - because in a job alert
the apply address is carried inside the campaign counter rather than spelled out in prose. Anchors, `mailto:` and
`cid:` references are left out: they address the message, not something a reader can act on.

One template ships with the database, `linkedin-easy-apply`: which post, at which company, and the link to apply,
over messages whose sender domain is a LinkedIn one. Editing it on `/reports/{id}/edit` does not rewrite the rows
it already produced, and a template created today says nothing about last month's mail until it is replayed:
**Re-extract** queues the stored rows of the template plus the newest messages its conditions can still claim,
with the same cap as the bulk reprocess of the message browser.

## MCP endpoint

Every operation of the UI is published over the Model Context Protocol as well, so an agent can search and triage
mail, maintain accounts, folders and rules, and start work - without a browser session and without the
administrator password. The endpoint is a streamable-HTTP servlet mapped on `/mcp` (protocol version
`2025-06-18`), served by the same process and port as the UI.

**Bearer tokens.** They are issued, limited and revoked on **Settings → MCP** (`/settings/mcp`). A secret is
`sbx_` plus 32 random Base64url bytes and appears in exactly one response: the one that created its token. The
database keeps the SHA-256 digest and a 16 character display prefix, so a leaked database or backup stays useless,
and a lost secret means issuing a new token. A token authenticates the protocol endpoint only - it never opens a
UI page, and never `/actuator`.

Present it as `Authorization: Bearer sbx_…`; a client that cannot set that header may use `X-API-Key`. A call
without a usable token is answered with `401` and JSON instead of a redirect to the sign-in page.

| Scope | Allows |
|---|---|
| `READ` | list, open, search, inspect, replay a rule against a stored message |
| `WRITE` | create, update, toggle, set review status, assign folders, delete |
| `RUN` | poll an account, test a connection, start `processMailJob` or the storage audit, reprocess |

Scopes are separate permissions rather than levels: `RUN` does not imply `WRITE`. A client is offered only the
tools its own token grants, and the scope is checked again on every call, so a hand-written request cannot reach a
tool that `tools/list` had hidden.

| Area | `READ` | `WRITE` | `RUN` |
|---|---|---|---|
| accounts | `accounts_list`, `accounts_get`, `accounts_mailboxes` | `accounts_create`, `accounts_update`, `accounts_toggle`, `accounts_delete` | `accounts_poll`, `accounts_test` |
| folders | `folders_list`, `folders_get` | `folders_create`, `folders_update`, `folders_delete` | — |
| messages | `messages_search`, `messages_get`, `messages_body`, `messages_eml`, `messages_attachment` | `messages_review`, `messages_assign`, `messages_unassign` | `messages_reprocess`, `messages_reprocess_filter` |
| rules | `rules_list`, `rules_get`, `rules_history`, `rules_test` | `rules_create`, `rules_update`, `rules_toggle`, `rules_delete` | — |
| processors | `processors_list` | `processors_update` | — |
| reports | `reports_list`, `reports_get`, `reports_rows` | `reports_create`, `reports_update`, `reports_delete` | `reports_toggle`, `reports_reextract` |
| jobs | `jobs_list`, `jobs_get` | — | `jobs_run_processing`, `jobs_run_audit` |
| status | `status_dashboard`, `status_storage` | — | — |

Each tool calls the same service that backs the corresponding page, so validation, audit rows, cache invalidation
and the flash message a human would read all still apply. The settings page lists the same tools with the same
descriptions a client reads, which keeps the two from drifting apart.

Point a client at it; the key names differ per client, the address and the header do not:

```json
{
  "mcpServers": {
    "signal-box": {
      "type": "streamable_http",
      "url": "http://localhost:8080/mcp",
      "headers": { "Authorization": "Bearer sbx_replace_with_an_issued_secret" }
    }
  }
}
```

Behaviour worth knowing:

- **Results.** A tool returns `structuredContent` with a declared output schema plus the text a person would see,
  so a client can parse the payload and still show a readable confirmation.
- **Failures stay inside the call.** A missing argument, an unusable enum value, an unknown id or a refused scope is
  reported as a tool error with the wording of the UI, `isError` set, and the session keeps working.
- **Size.** A result larger than `signalbox.mcp.max-output-chars` is refused with a hint to narrow the request, and
  a stored EML or attachment above the limit is reported instead of streamed - take it from `data/mail`.
- **Turning it off.** `SIGNALBOX_MCP_ENABLED=false` drops the servlet and the endpoint entirely. Tokens are kept so
  they can still be inspected and revoked, and the page says plainly that no tool is reachable.

## Jobs, metrics, logs

`/jobs` lists every execution of both jobs (`processMailJob`, `storageAuditJob`); `/jobs/{id}` shows the
step with its read/write/skip counters and the exit description. Reprocessing a message from
`/messages/{id}` simply moves it back to `RECEIVED`.

Actuator endpoints are exposed under `/actuator` behind the admin role:

| Metric | Meaning |
|---|---|
| `signalbox.messages.received` | messages persisted by ingest |
| `signalbox.messages.duplicate` | messages dropped by the dedupe key |
| `signalbox.messages.rejected` | messages refused because they exceed `max-message-bytes` |
| `signalbox.poll.errors` | failed polls |
| `signalbox.processing.duration` | `processMailJob` wall time |
| `signalbox.processing.read` / `.written` / `.skipped` | batch counters |
| `signalbox.storage.orphans.deleted` / `signalbox.storage.missing` | audit results, registered when non-zero |

Log lines carry the `jobExecutionId` and the `messageId` they belong to, so a single processing run can
be followed with `grep`. Mail bodies, passwords and the secret cipher are never logged.

## Data layout and backup

```
data/
├── signal-box.db                       # SQLite: business tables + BATCH_* tables
├── signal-box.db-wal, -shm             # WAL sidecar files
└── mail/acc-{accountId}/{yyyy}-{MM}/{sha256}.eml
```

The database stores relative paths only, so the `data/` directory is self-contained: stop the service
and copy it. `storageAuditJob` reconciles the tree against the database — it deletes orphans older than
one hour (skipping `.tmp` staging files younger than that), reports missing files, and clears stale
staging files.

## Tests

```powershell
.\gradlew.bat test
```

The suite is offline and uses throwaway directories: unit tests for the cipher, the condition matrix, the report
extractor, the EML store, the header extractor, the body reader and the HTML sanitizer that makes a mail body safe
to carry inside a signed-in page, the detector registry and the token lifecycle, plus one ordered integration test
that talks to an embedded GreenMail server (IMAP and POP3), runs the real batch job, exercises the storage audit
and asserts that every page renders for the administrator. A second one drives the MCP endpoint over real HTTP -
hand-written JSON-RPC, the session handshake, the per-token tool list and the scope check - because the transport
is a servlet of its own that MockMvc never reaches.

## Project layout

```
version.txt   the one place a release is named, read by Gradle, deb/build.sh and both CI trees
Dockerfile    native build with the suite as its gate, then the runtime stage
deb/          build.sh, DEBIAN/{control,config,postinst,prerm,postrm,templates}, the unit and logrotate
ci/           gitea-release.sh (the Release API) and release-notes.md (the body of a release)
.gitea/workflows/deploy.yml         the NAS container, from the local registry
.gitea/workflows/release.yml        image, .deb and Release
.github/workflows/release.yml       the same pipeline for a copy on GitHub
src/main/java/dev/cogitor/signal
├── config        AppProperties, SecurityConfig, DotEnvInitializer, BatchConfig, IntegrationConfig
├── domain        records: MailAccount, MailMessage, VirtualFolder, MailRule, ReportDefinition, Detection…
├── repository    MyBatis mapper interfaces, statements in the XML file of the same name beside them
├── mail          PasswordCipher, MailReceiverFactory, MailFlowRegistrar, MailIngestService, EmlStore
├── detect        MailDetector, DetectorRegistry, RuleDetector, RuleConditionEvaluator, ReportExtractor,
│                 ReportCache, detectors/
├── batch         ProcessMailJobConfig, readers/writers, JobLaunchService, storage audit
├── mcp           ApiTokenService, AccessTokenFilter, McpContext, tool/ (DSL, registry, one class per area)
├── scheduler     ProcessingTrigger, StorageAuditTrigger
└── web           controllers, forms, query services
src/main/resources
├── templates/    layout, dashboard, accounts, folders, rules, reports, processors, messages, jobs,
│                 settings (+ settings/mcp)
├── static/       css/app.css, js/app.js
└── db/           schema.sql, seed.sql, batch-schema-sqlite.sql
```

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `SIGNALBOX_ADMIN_PASSWORD is not set; generated password…` | read the password from the startup log, or set the variable |
| `.env` present but the login still fails | the run configuration starts in another working directory, so the file is not found; point its working directory at the project root or export the variables |
| sign-in returns to the form, or answers `403` right after a restart | the page carries the token of the session that rendered it; reload the form and sign in again — the credentials were never the problem |
| `SIGNALBOX_MASTER_KEY is not set` warning | set a key; passwords encrypted with the ephemeral key are unreadable after a restart |
| `Unable to decrypt secret (wrong master key?)` | re-enter the account password with the current key |
| `Unable to register mail flows for account …` | check host/port/security mode and `Test connection` on the account |
| `Test connection` passes but every poll fails on one mailbox | the test opens the folders the account polls as well; a name the server does not have is reported there, and `accounts_mailboxes` lists the ones it does |
| `failure occurred while polling for mail` with a `FolderClosedException` below it, once | the server dropped the socket mid-copy - often a session the previous start of the application left behind, or another client expunging the folder. The poll is retried immediately and the next cycle re-reads the window, so nothing is lost; if it recurs on every cycle, another program is reading the same mailbox |
| Folders stay empty although a detector is enabled | an enabled detector with no default folder classifies nothing; `/processors` marks the row and `processors_list` returns the same notice |
| Body preview shows a wall of URLs | the message was read before its HTML part was rendered, or it has none; the Formatted tab only appears when a cleaned HTML body exists, and `messages_body` with `part=html` returns the stored part |
| A report table stays empty, or every row shows `not extracted` | the template does not match the mail it is pointed at, or its pattern no longer compiles against the markup the sender uses: `Test the template on one message` shows what each column found, and Re-extract replays the saved template over the messages its conditions select |
| `SQLITE_BUSY` in the log | lower `hikari.maximum-pool-size`; writes are already serialized |
| Batch job stays `STARTED` | only one execution runs at a time; wait for it, or check the stale execution in `/jobs` |
| MCP client gets `401` | no token was presented, or it is unknown, disabled or expired; the token state is on `/settings/mcp`, and `signalbox.mcp.enabled=false` refuses every call |
| MCP client offers few tools | the token grants few scopes - a client is shown only the tools its own token may call |
