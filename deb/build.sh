#!/usr/bin/env bash
# Build dist/signal-box_<version>_amd64.deb around the native binary.
#
# The package ships the same executable the container runs: the Dockerfile compiles it with Gradle on the
# GraalVM of its build stage, so an image and a .deb built from one commit hold one and the same binary. The
# binary is therefore not compiled a second time here - it is taken out of the image named by SIGNAL_BOX_IMAGE,
# or out of a nativeCompile this checkout already ran, and only a plain local invocation starts its own build.
#
# Usage: deb/build.sh [version] [output-dir]
#   SIGNAL_BOX_IMAGE=image:tag   pack the binary of an image that exists on this host
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$ROOT"

if [ -n "${1:-}" ]; then
    VERSION="$1"
elif [ -f "$ROOT/version.txt" ]; then
    VERSION="$(tr -d '[:space:]' < "$ROOT/version.txt")"
else
    VERSION="0.0.0-$(date +%Y%m%d)"
fi
OUT_DIR="${2:-$ROOT/dist}"
PKG_NAME="signal-box"
DEB="${PKG_NAME}_${VERSION}_amd64.deb"
# Set this to an image the job has already built and tagged, and the binary is taken out of it instead of a
# second compilation being started: the release then ships the .deb and the pushed image as one build.
IMAGE="${SIGNAL_BOX_IMAGE:-${PKG_NAME}:deb}"

echo "==> Building ${DEB}"

STAGE="$(mktemp -d)"
CID=""
cleanup() {
    rm -rf "$STAGE"
    # A cp that failed halfway would otherwise leave the throwaway container behind on the runner.
    [ -n "$CID" ] && docker rm "$CID" >/dev/null 2>&1 || true
}
trap cleanup EXIT
NATIVE_DIR="${STAGE}/native"
mkdir -p "$NATIVE_DIR"

# A binary this checkout already compiled is the cheapest source, but only when the caller did not name an
# image: a release job that says "pack it out of the image I just built" has to be obeyed, or a workspace the
# runner reuses would contribute a binary of an older commit. The ELF check is what makes the local reuse
# safe at all, since a Windows build leaves a signal.exe of the same stem.
LOCAL_BIN="${ROOT}/build/native/nativeCompile/signal"
if [ -z "${SIGNAL_BOX_IMAGE:-}" ] && [ -f "$LOCAL_BIN" ] && [ -x "$LOCAL_BIN" ] \
        && file "$LOCAL_BIN" 2>/dev/null | grep -qi 'ELF'; then
    echo "==> Reusing the native binary of this checkout: ${LOCAL_BIN}"
    cp "$LOCAL_BIN" "${NATIVE_DIR}/signal"
else
    command -v docker >/dev/null 2>&1 || {
        echo "ERROR: no native binary and no docker to build one"
        echo "       run: ./gradlew -PnativeJava=25 nativeCompile   (or build the image first)"
        exit 1
    }
    echo "==> Taking the native binary out of ${IMAGE}"
    if ! docker image inspect "$IMAGE" >/dev/null 2>&1; then
        echo "==> Building it first from the Dockerfile (this also runs the test suite)"
        docker build -t "$IMAGE" "$ROOT"
    fi
    CID="$(docker create "$IMAGE")"
    docker cp "${CID}:/app/signal" "${NATIVE_DIR}/signal"
    docker rm "$CID" >/dev/null
fi

PKG="${STAGE}/${PKG_NAME}"
mkdir -p "${PKG}/DEBIAN"
mkdir -p "${PKG}/opt/${PKG_NAME}/lib"
mkdir -p "${PKG}/usr/lib/systemd/system"
mkdir -p "${PKG}/etc/logrotate.d"
mkdir -p "${PKG}/usr/share/doc/${PKG_NAME}"

install -m 0755 "${NATIVE_DIR}/signal" "${PKG}/opt/${PKG_NAME}/lib/signal"
install -m 0644 "${SCRIPT_DIR}/signal-box.service" "${PKG}/usr/lib/systemd/system/signal-box.service"
install -m 0644 "${SCRIPT_DIR}/logrotate" "${PKG}/etc/logrotate.d/${PKG_NAME}"
install -m 0644 "${SCRIPT_DIR}/application.properties" "${PKG}/usr/share/doc/${PKG_NAME}/application.properties.example"

sed "s|^Version:.*|Version: ${VERSION}|" "${SCRIPT_DIR}/DEBIAN/control" > "${PKG}/DEBIAN/control"
for script in config postinst prerm postrm; do
    install -m 0755 "${SCRIPT_DIR}/DEBIAN/${script}" "${PKG}/DEBIAN/${script}"
done
install -m 0644 "${SCRIPT_DIR}/DEBIAN/templates" "${PKG}/DEBIAN/templates"

mkdir -p "$OUT_DIR"
echo "==> dpkg-deb"
if command -v dpkg-deb >/dev/null 2>&1; then
    dpkg-deb --build --root-owner-group "$PKG" "${OUT_DIR}/${DEB}"
else
    # The runner that has no dpkg is the one that has Docker, so the packer comes from the distribution the
    # package is written for rather than being installed into the job.
    command -v docker >/dev/null 2>&1 || { echo "ERROR: neither dpkg-deb nor docker is available"; exit 1; }
    echo "==> dpkg-deb from debian:trixie-slim"
    docker run --rm \
        -v "${PKG}:/pkg:ro" \
        -v "${OUT_DIR}:/out" \
        debian:trixie-slim \
        sh -c "apt-get update -qq >/dev/null && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq dpkg >/dev/null && dpkg-deb --build --root-owner-group /pkg /out/${DEB}"
fi

echo ""
echo "==> ${OUT_DIR}/${DEB}"
ls -lh "${OUT_DIR}/${DEB}"
echo ""
echo "Install with:"
echo "  sudo dpkg -i ${DEB}"
echo "  sudo systemctl status signal-box"
