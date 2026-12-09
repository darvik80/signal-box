GraalVM native image: no JVM on the host, and the same executable the container runs.

## Install the package

    sudo dpkg -i @DEB@
    sudo systemctl status signal-box

The master key and the administrator password are generated on the first install and printed once in the
terminal; both then live in `/etc/signal-box/application.properties`, which is the file an upgrade never
rewrites — replacing the key would leave the stored mail passwords undecryptable. The service listens on
8080 unless debconf was answered otherwise, keeps its data under `/var/lib/signal-box`, and is hardened with
`ProtectSystem=strict`, so those two paths are the only ones it can write to.

The binary is built on Ubuntu 24.04, so it needs glibc 2.39 or newer: Ubuntu 24.04+ or Debian 13+. Synology
DSM is not one of those hosts — it runs the container image instead.

## Or pull the image

    docker pull @IMAGE@:@VERSION@

One executable is inside both artifacts: the .deb is packed out of the same image build, so a version of this
release behaves identically under systemd and under Docker.

## Provenance

Commit @COMMIT@. The suite runs inside the image build stage, so this artifact exists only because the tests
were green on the compiler that produced the binary it ships.
