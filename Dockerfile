# Gradle 9.8.2 and JDK 27 match the wrapper version and the Java toolchain in build.gradle, so the build
# uses the image's own gradle: no distribution download, no toolchain provisioning.
FROM gradle:9.8.2-jdk27 AS build

WORKDIR /workspace

# COPY lands as root while this image runs as the "gradle" user, which has to write build/.
COPY --chown=gradle:gradle build.gradle settings.gradle lombok.config ./
COPY --chown=gradle:gradle src/ src/

# The test task gates the image: a failing suite aborts before anything is tagged or pushed. build/libs can
# also hold a plain (non-repackaged) jar, so the boot jar is picked by exclusion and given a stable name.
RUN gradle --no-daemon --console=plain test bootJar \
    && cp "$(ls build/libs/signal-*.jar | grep -v plain | head -1)" /workspace/app.jar

FROM eclipse-temurin:27-jre AS runtime

WORKDIR /app

RUN mkdir -p /app/data

COPY --from=build /workspace/app.jar /app/app.jar

ENV SIGNALBOX_DB=/app/data/signal-box.db \
    SIGNALBOX_STORAGE=/app/data

EXPOSE 8080

# 75% of the container memory limit, so the heap follows whatever Container Manager assigns.
# additional-location only adds to the packaged application.yml: an operator file under /app/etc overrides
# the keys it repeats, and "optional:" keeps a container without that mount readable.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar", \
            "--spring.config.additional-location=optional:file:/app/etc/"]
