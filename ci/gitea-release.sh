#!/usr/bin/env sh
# Publish one .deb as an asset of a Gitea release, creating the release on first use.
#
# The API is called with curl rather than gitea.com/actions/release-action: that action is a Go binary with
# zero tags and releases, so it cannot be pinned to a version and it needs a Go toolchain in the job that
# calls it. Both are worth avoiding in a job whose only remaining work is one upload.
#
# Env, all required:
#   GITEA_URL   base URL of the instance as this runner reaches it, e.g. http://gitea:3000
#   GITEA_TOKEN a token with write access to the repository (the workflow's GITEA_TOKEN secret)
#   REPOSITORY  owner/name
#   TAG         the git tag the release is named after
#   VERSION     the release number without the leading v
#   DEB         path to the .deb to attach
#   NOTES_FILE  rendered markdown for the release body
set -eu

API="${GITEA_URL%/}/api/v1"
AUTH="Authorization: token ${REL_GITEA_TOKEN}"
FILE="$(basename "$DEB")"
[ -f "${NOTES_FILE:-}" ] || { echo "ERROR: NOTES_FILE has to name the rendered release notes"; exit 1; }
# One template in the repository (ci/release-notes.md) is rendered by the job, so the release of a tag reads
# the same wherever it is published.
NOTES="$(cat "$NOTES_FILE")"

json_escape() {
    printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' \
        | awk 'NR > 1 { printf "\\n" } { printf "%s", $0 }'
}

# The first "id" of a release document is the release itself: Gitea serialises the struct fields in order and
# puts "assets" last, so nothing before it can be a nested id.
first_id() {
    grep -o '"id":[[:space:]]*[0-9]\{1,\}' | head -n 1 | grep -o '[0-9]\{1,\}'
}

# The 404 of an unknown tag is the expected first case, so its stderr is dropped: a "curl: (22)" line in a green
# job reads like a failure to whoever opens the log.
RELEASE="$(curl -k -sS -f -H "$AUTH" "${API}/repos/${REPOSITORY}/releases/tags/${TAG}" 2>/dev/null || true)"
if [ -n "$RELEASE" ]; then
    REL_ID="$(printf '%s' "$RELEASE" | first_id)"
    echo "Release ${TAG} already exists as ${REL_ID}; the asset is replaced."
else
    BODY="{\"tag_name\":\"$(json_escape "$TAG")\",\"name\":\"$(json_escape "signal-box ${VERSION}")\",\"body\":\"$(json_escape "$NOTES")\",\"draft\":false,\"prerelease\":false}"
    REL_ID="$(printf '%s' "$BODY" \
        | curl -k -sS -f -X POST -H "$AUTH" -H 'Content-Type: application/json' -d @- \
              "${API}/repos/${REPOSITORY}/releases" | first_id)"
    echo "Created release ${REL_ID} for ${TAG}."
fi
[ -n "$REL_ID" ] || { echo "ERROR: no release id came back from ${API}"; exit 1; }

# A re-run of the same tag has to replace its asset: an upload adds rather than overwrites, and two files of
# one name in one release leaves the reader guessing which commit they are installing.
OLD_ID="$(curl -k -sS -H "$AUTH" "${API}/repos/${REPOSITORY}/releases/${REL_ID}/assets" \
    | awk -v RS='{"id":' -v name="\"name\":\"${FILE}\"" \
          'NR > 1 && index($0, name) { sub(/[^0-9].*$/, ""); print; exit }')"
if [ -n "$OLD_ID" ]; then
    curl -k -sS -X DELETE -H "$AUTH" \
        "${API}/repos/${REPOSITORY}/releases/${REL_ID}/assets/${OLD_ID}" >/dev/null
    echo "Replaced asset ${OLD_ID}."
fi

curl -k -sS -f -X POST -H "$AUTH" -F "attachment=@${DEB}" \
    "${API}/repos/${REPOSITORY}/releases/${REL_ID}/assets?name=${FILE}" >/dev/null
echo "Attached ${FILE} to release ${REL_ID}."
