-- Signal Box domain schema (SQLite).
-- All timestamps are stored as ISO-8601 UTC strings (e.g. 2026-11-16T10:15:30Z).

CREATE TABLE IF NOT EXISTS mail_account
(
    id                INTEGER PRIMARY KEY AUTOINCREMENT,
    name              TEXT    NOT NULL UNIQUE,
    protocol          TEXT    NOT NULL CHECK (protocol IN ('IMAP', 'POP3')),
    host              TEXT    NOT NULL,
    port              INTEGER NOT NULL,
    username          TEXT    NOT NULL,
    secret_cipher     TEXT    NOT NULL,
    security          TEXT    NOT NULL CHECK (security IN ('SSL', 'STARTTLS', 'NONE')),
    auth_type         TEXT    NOT NULL DEFAULT 'PASSWORD',
    mailbox_list      TEXT,
    extra_props       TEXT    NOT NULL DEFAULT '{}',
    poll_interval_sec INTEGER NOT NULL DEFAULT 300,
    read_batch_size   INTEGER NOT NULL DEFAULT 50,
    post_action       TEXT    NOT NULL DEFAULT 'KEEP' CHECK (post_action IN ('KEEP', 'MARK_SEEN', 'DELETE')),
    enabled           INTEGER NOT NULL DEFAULT 1,
    last_poll_at      TEXT,
    last_success_at   TEXT,
    last_error        TEXT,
    created_at        TEXT    NOT NULL,
    updated_at        TEXT    NOT NULL,
    version           INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS mailbox_state
(
    account_id   INTEGER NOT NULL REFERENCES mail_account (id) ON DELETE CASCADE,
    mailbox      TEXT    NOT NULL,
    uid_validity INTEGER,
    last_uid     INTEGER,
    last_poll_at TEXT,
    PRIMARY KEY (account_id, mailbox)
);

CREATE TABLE IF NOT EXISTS virtual_folder
(
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    code        TEXT    NOT NULL UNIQUE,
    name        TEXT    NOT NULL,
    description TEXT,
    system      INTEGER NOT NULL DEFAULT 0,
    sort_order  INTEGER NOT NULL DEFAULT 100,
    created_at  TEXT    NOT NULL
);

CREATE TABLE IF NOT EXISTS processor_config
(
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    processor_key    TEXT    NOT NULL UNIQUE,
    enabled          INTEGER NOT NULL DEFAULT 1,
    priority         INTEGER NOT NULL DEFAULT 100,
    target_folder_id INTEGER REFERENCES virtual_folder (id) ON DELETE SET NULL,
    stop_on_match    INTEGER NOT NULL DEFAULT 0,
    params_json      TEXT    NOT NULL DEFAULT '{}',
    updated_at       TEXT    NOT NULL
);

CREATE TABLE IF NOT EXISTS mail_rule
(
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    name             TEXT    NOT NULL,
    enabled          INTEGER NOT NULL DEFAULT 1,
    priority         INTEGER NOT NULL DEFAULT 100,
    match_mode       TEXT    NOT NULL DEFAULT 'ALL' CHECK (match_mode IN ('ALL', 'ANY')),
    target_folder_id INTEGER NOT NULL REFERENCES virtual_folder (id) ON DELETE CASCADE,
    stop_on_match    INTEGER NOT NULL DEFAULT 0,
    -- the triage a match sets; NULL means the rule files the message and leaves the review status alone
    review_status    TEXT CHECK (review_status IN ('NEW', 'IN_REVIEW', 'DONE', 'ARCHIVED')),
    created_at       TEXT    NOT NULL,
    updated_at       TEXT    NOT NULL
);

CREATE TABLE IF NOT EXISTS mail_rule_condition
(
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    rule_id        INTEGER NOT NULL REFERENCES mail_rule (id) ON DELETE CASCADE,
    field          TEXT    NOT NULL,
    operator       TEXT    NOT NULL,
    value          TEXT,
    case_sensitive INTEGER NOT NULL DEFAULT 0,
    negate         INTEGER NOT NULL DEFAULT 0,
    position       INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_rule_condition_rule ON mail_rule_condition (rule_id);

-- One row per saved state of a rule, so a folder assignment or a triage made months ago can still be explained.
-- The definition is rendered at write time and kept verbatim: editing a rule must not rewrite history.
CREATE TABLE IF NOT EXISTS mail_rule_revision
(
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    rule_id          INTEGER NOT NULL,
    action           TEXT    NOT NULL CHECK (action IN ('CREATED', 'UPDATED', 'ENABLED', 'DISABLED', 'DELETED')),
    name             TEXT    NOT NULL,
    match_mode       TEXT    NOT NULL CHECK (match_mode IN ('ALL', 'ANY')),
    priority         INTEGER NOT NULL,
    target_folder_id INTEGER,
    enabled          INTEGER NOT NULL,
    stop_on_match    INTEGER NOT NULL,
    review_status    TEXT CHECK (review_status IN ('NEW', 'IN_REVIEW', 'DONE', 'ARCHIVED')),
    definition       TEXT    NOT NULL,
    created_at       TEXT    NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_rule_revision_rule ON mail_rule_revision (rule_id, id);

CREATE TABLE IF NOT EXISTS mail_message
(
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    account_id       INTEGER NOT NULL REFERENCES mail_account (id) ON DELETE CASCADE,
    mailbox          TEXT    NOT NULL,
    uid_validity     INTEGER,
    imap_uid         INTEGER,
    rfc_message_id   TEXT,
    dedupe_key       TEXT    NOT NULL,
    subject          TEXT,
    from_addr        TEXT,
    from_name        TEXT,
    to_addrs         TEXT,
    cc_addrs         TEXT,
    sent_at          TEXT,
    received_at      TEXT    NOT NULL,
    size_bytes       INTEGER NOT NULL,
    attachment_count INTEGER NOT NULL DEFAULT 0,
    eml_path         TEXT    NOT NULL,
    state            TEXT    NOT NULL DEFAULT 'RECEIVED' CHECK (state IN ('RECEIVED', 'PROCESSED', 'FAILED')),
    review_status    TEXT    NOT NULL DEFAULT 'NEW' CHECK (review_status IN ('NEW', 'IN_REVIEW', 'DONE', 'ARCHIVED')),
    matched_summary  TEXT,
    job_execution_id INTEGER,
    error            TEXT,
    created_at       TEXT    NOT NULL,
    processed_at     TEXT,
    updated_at       TEXT    NOT NULL,
    UNIQUE (account_id, dedupe_key)
);

CREATE INDEX IF NOT EXISTS idx_message_state ON mail_message (state, id);
CREATE INDEX IF NOT EXISTS idx_message_account ON mail_message (account_id, created_at);
CREATE INDEX IF NOT EXISTS idx_message_mailbox ON mail_message (mailbox, imap_uid);
CREATE INDEX IF NOT EXISTS idx_message_from ON mail_message (from_addr);
CREATE INDEX IF NOT EXISTS idx_message_sent ON mail_message (sent_at);

CREATE TABLE IF NOT EXISTS mail_message_folder
(
    message_id INTEGER NOT NULL REFERENCES mail_message (id) ON DELETE CASCADE,
    folder_id  INTEGER NOT NULL REFERENCES virtual_folder (id) ON DELETE CASCADE,
    source     TEXT    NOT NULL,
    confidence REAL    NOT NULL DEFAULT 1.0,
    reason     TEXT,
    added_at   TEXT    NOT NULL,
    PRIMARY KEY (message_id, folder_id)
);

CREATE INDEX IF NOT EXISTS idx_message_folder_folder ON mail_message_folder (folder_id);

CREATE TABLE IF NOT EXISTS processing_event
(
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    message_id       INTEGER NOT NULL REFERENCES mail_message (id) ON DELETE CASCADE,
    stage            TEXT    NOT NULL CHECK (stage IN ('DETECTOR', 'RULE')),
    ref_key          TEXT    NOT NULL,
    matched          INTEGER NOT NULL,
    target_folder_id INTEGER,
    reason           TEXT,
    job_execution_id INTEGER,
    created_at       TEXT    NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_processing_event_message ON processing_event (message_id);

-- Bearer tokens of the MCP endpoint. The secret itself is never stored: token_hash is the SHA-256
-- fingerprint of it, and token_prefix keeps the first characters purely so the settings page can tell
-- two tokens apart.
CREATE TABLE IF NOT EXISTS api_token
(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    name         TEXT    NOT NULL UNIQUE,
    token_hash   TEXT    NOT NULL UNIQUE,
    token_prefix TEXT    NOT NULL,
    scopes       TEXT    NOT NULL DEFAULT 'READ,WRITE,RUN',
    enabled      INTEGER NOT NULL DEFAULT 1,
    expires_at   TEXT,
    last_used_at TEXT,
    created_at   TEXT    NOT NULL
);

-- A report is a question asked of the archive: which messages it is about, and which values a message of
-- that kind carries. Conditions use the same language as mail_rule_condition, so a report can be written
-- against the same predicates the folders are filed by.
CREATE TABLE IF NOT EXISTS report_definition
(
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    code        TEXT    NOT NULL UNIQUE,
    name        TEXT    NOT NULL,
    enabled     INTEGER NOT NULL DEFAULT 1,
    priority    INTEGER NOT NULL DEFAULT 100,
    match_mode  TEXT    NOT NULL DEFAULT 'ALL' CHECK (match_mode IN ('ALL', 'ANY')),
    -- The column whose value is the interesting link of the row (a job posting, an invoice). It names a
    -- report_field.field_key rather than pointing at a row, because a saved report outlives the edits of its
    -- columns and a dangling key is simply shown as no link at all.
    link_field  TEXT,
    -- The part written in front of a link value that is a path rather than an address. The text part of a
    -- campaign mail spells its links as paths, so without a base the column is unreadable as a link.
    link_base   TEXT,
    -- One message can carry several things a report is about: a digest of twenty projects is twenty rows.
    -- Every match of this expression is one row, and the text it matched is the region its columns read.
    row_pattern TEXT,
    created_at  TEXT    NOT NULL,
    updated_at  TEXT    NOT NULL
);

CREATE TABLE IF NOT EXISTS report_condition
(
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    report_id      INTEGER NOT NULL REFERENCES report_definition (id) ON DELETE CASCADE,
    field          TEXT    NOT NULL,
    operator       TEXT    NOT NULL,
    value          TEXT,
    case_sensitive INTEGER NOT NULL DEFAULT 0,
    negate         INTEGER NOT NULL DEFAULT 0,
    position       INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_report_condition_report ON report_condition (report_id);

-- One column of a report. field_key is the stable name the extracted values are stored under, which is why
-- it is a slug written once rather than the label a reader may rename later.
CREATE TABLE IF NOT EXISTS report_field
(
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    report_id   INTEGER NOT NULL REFERENCES report_definition (id) ON DELETE CASCADE,
    field_key   TEXT    NOT NULL,
    label       TEXT    NOT NULL,
    source      TEXT    NOT NULL CHECK (source IN ('SUBJECT', 'BODY', 'HTML', 'LINK', 'HEADER', 'FROM', 'LIST_ID')),
    header_name TEXT,
    pattern     TEXT    NOT NULL,
    group_no    INTEGER NOT NULL DEFAULT 1,
    pick        TEXT    NOT NULL DEFAULT 'FIRST' CHECK (pick IN ('FIRST', 'LAST', 'ALL')),
    separator   TEXT    NOT NULL DEFAULT ', ',
    required    INTEGER NOT NULL DEFAULT 0,
    position    INTEGER NOT NULL DEFAULT 0,
    UNIQUE (report_id, field_key)
);

CREATE INDEX IF NOT EXISTS idx_report_field_report ON report_field (report_id, position);

-- The answers, written by the batch job next to the folder assignments. complete is what lets the UI say
-- "this row is missing something" instead of showing an empty cell nobody notices. A message a report splits
-- into several rows holds one row per piece of it, numbered in the order the pieces were found.
CREATE TABLE IF NOT EXISTS message_report
(
    message_id       INTEGER NOT NULL REFERENCES mail_message (id) ON DELETE CASCADE,
    report_id        INTEGER NOT NULL REFERENCES report_definition (id) ON DELETE CASCADE,
    row_no           INTEGER NOT NULL DEFAULT 0,
    complete         INTEGER NOT NULL DEFAULT 1,
    extracted_at     TEXT    NOT NULL,
    job_execution_id INTEGER,
    PRIMARY KEY (message_id, report_id, row_no)
);

CREATE INDEX IF NOT EXISTS idx_message_report ON message_report (report_id, complete, message_id, row_no);

CREATE TABLE IF NOT EXISTS message_report_value
(
    message_id INTEGER NOT NULL REFERENCES mail_message (id) ON DELETE CASCADE,
    report_id  INTEGER NOT NULL REFERENCES report_definition (id) ON DELETE CASCADE,
    row_no     INTEGER NOT NULL DEFAULT 0,
    field_key  TEXT    NOT NULL,
    value      TEXT,
    matched    INTEGER NOT NULL DEFAULT 0,
    position   INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (message_id, report_id, row_no, field_key)
);

-- Sorting and filtering a report column is the whole point of keeping values in rows rather than in one
-- document per message, so the index leads with the column being sorted.
CREATE INDEX IF NOT EXISTS idx_message_report_value ON message_report_value (report_id, field_key, matched);
