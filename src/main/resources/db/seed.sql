-- System virtual folders: they cannot be deleted from the UI.
INSERT INTO virtual_folder (code, name, description, system, sort_order, created_at)
VALUES ('unclassified', 'Unclassified', 'Messages no detector matched', 1, 1000, strftime('%Y-%m-%dT%H:%M:%SZ', 'now'))
ON CONFLICT (code) DO NOTHING;

INSERT INTO virtual_folder (code, name, description, system, sort_order, created_at)
VALUES ('archive', 'Archive', 'Manually archived messages', 1, 1010, strftime('%Y-%m-%dT%H:%M:%SZ', 'now'))
ON CONFLICT (code) DO NOTHING;

-- The report a job alert is worth reading for: which post, at which company, and where to apply. Written
-- here rather than in Java because the patterns are wording, and an outdated pattern is edited like one.
INSERT INTO report_definition (code, name, enabled, priority, match_mode, link_field, created_at, updated_at)
VALUES ('linkedin-easy-apply', 'LinkedIn - job applications', 1, 100, 'ALL', 'apply_link',
        strftime('%Y-%m-%dT%H:%M:%SZ', 'now'), strftime('%Y-%m-%dT%H:%M:%SZ', 'now'))
ON CONFLICT (code) DO NOTHING;

INSERT INTO report_condition (report_id, field, operator, value, case_sensitive, negate, position)
SELECT id, 'FROM_DOMAIN', 'IN_LIST', 'linkedin.com,linkedinservice.com', 0, 0, 0
FROM report_definition WHERE code = 'linkedin-easy-apply'
  AND NOT EXISTS (SELECT 1 FROM report_condition WHERE report_id = report_definition.id);

INSERT INTO report_field (report_id, field_key, label, source, header_name, pattern, group_no, pick,
                          separator, required, position)
SELECT id, 'position', 'Position', 'SUBJECT', NULL,
       '(?i)(?:job|вакансия)[^:]*[:\-–—]\s*(.+?)\s+(?:at|в)\s+.+', 1, 'FIRST', ', ', 1, 0
FROM report_definition WHERE code = 'linkedin-easy-apply'
  AND NOT EXISTS (SELECT 1 FROM report_field WHERE report_id = report_definition.id);

INSERT INTO report_field (report_id, field_key, label, source, header_name, pattern, group_no, pick,
                          separator, required, position)
SELECT id, 'company', 'Company', 'SUBJECT', NULL,
       '(?i)(?:job|вакансия)[^:]*[:\-–—]\s*.+?\s+(?:at|в)\s+(.+)$', 1, 'FIRST', ', ', 1, 1
FROM report_definition WHERE code = 'linkedin-easy-apply'
  AND NOT EXISTS (SELECT 1 FROM report_field WHERE report_id = report_definition.id AND position = 1);

-- The address lives in a tracker link rather than in the text, so it is read from the links of the body and
-- marked required: an alert without an apply link is a row nobody can act on.
INSERT INTO report_field (report_id, field_key, label, source, header_name, pattern, group_no, pick,
                          separator, required, position)
SELECT id, 'apply_link', 'Apply', 'LINK', NULL,
       '(?i)(https?://[^\s"]*linkedin\.com/(?:jobs|apply|company)[^\s"]*)', 1, 'FIRST', ', ', 1, 2
FROM report_definition WHERE code = 'linkedin-easy-apply'
  AND NOT EXISTS (SELECT 1 FROM report_field WHERE report_id = report_definition.id AND position = 2);
