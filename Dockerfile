# The container runs a native binary, so the build stage has to be a GraalVM. Gradle 9.8.2 matches the wrapper,
# and the -graal variant of that image carries the Native Image compiler next to Gradle itself, so the build
# needs no distribution download. The noble suffix is a promise the runtime stage keeps: the binary is linked
# against this distribution's glibc, so it has to be met by the same one. The number after -jdk is named once,
# because it is both the image tag and the release the class files are pinned to.
ARG nativeJava=25

FROM gradle:9.8.2-jdk${nativeJava}-graal-noble AS build

# An ARG above FROM only reaches the FROM lines, so the stage names it again before the shell reads it. Left
# out, -PnativeJava arrives at Gradle empty, Groovy's default kicks in, and the build asks for the 27 toolchain
# that no image in here has.
ARG nativeJava=25

WORKDIR /workspace

# COPY lands as root while this image runs as the "gradle" user, which has to write build/.
# version.txt belongs here too: build.gradle reads it as the project version, so a context without it fails at
# configuration time, before a single task runs.
COPY --chown=gradle:gradle build.gradle settings.gradle lombok.config version.txt ./
COPY --chown=gradle:gradle src/ src/

# The suite gates the image, the way it gated the jar: a red test aborts before anything is tagged or pushed.
# It runs here on the JDK of this image, which is the release the shipped binary is built from, and
# nativeCompile leaves the executable under build/native/nativeCompile/, named after the root project.
RUN gradle --no-daemon --console=plain -PnativeJava=${nativeJava} test nativeCompile

FROM ubuntu:noble AS runtime

WORKDIR /app

RUN mkdir -p /app/data

COPY --from=build /workspace/build/native/nativeCompile/signal /app/signal

# Nothing in the binary answers a flag before Spring starts, so the only cheap proof that this distribution
# still carries what the image was linked against is to start it once - here, on a throwaway database, so a
# missing library or a missing hint fails the build instead of the next restart. The timeout is the end of the
# test, not a failure of it: the process is expected to still be running when it is killed. The password is
# named because a start without one generates it, and a generated credential has no business in a build log.
RUN SIGNALBOX_DB=/tmp/signal-box.db SIGNALBOX_STORAGE=/tmp/mail \
        timeout --signal=KILL 60 /app/signal --signalbox.security.admin-password=build-time-placeholder \
        > /tmp/boot.log 2>&1 || true; \
    if grep -q "Started SignalBoxApplication" /tmp/boot.log; then \
        rm --recursive --force /tmp/boot.log /tmp/signal-box.db /tmp/mail; \
    else \
        tail --lines 30 /tmp/boot.log; exit 1; \
    fi

ENV SIGNALBOX_DB=/app/data/signal-box.db \
    SIGNALBOX_STORAGE=/app/data

EXPOSE 8080

# There is no heap to size any more - the image carries its own memory. additional-location still adds to the
# packaged application.yml: an operator file under /app/etc overrides the keys it repeats, and "optional:"
# keeps a container without that mount readable.
ENTRYPOINT ["/app/signal", "--spring.config.additional-location=optional:file:/app/etc/"]
