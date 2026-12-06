# syntax=docker/dockerfile:1.7
# The validator service with the ANAF mirror inside, on a trimmed Java 25 runtime: one image, ready to run.
#   docker build -f docker/service.Dockerfile --build-arg MIRROR=ghcr.io/incrementalcommunity/declaratii-anaf-mirror:<tag> .
# Needs ./gradlew :api:installDist first (its output includes the patched ANAF shared jars).
ARG MIRROR
FROM ${MIRROR} AS mirror

# Only the JDK modules the service and ANAF's jars use (docker/runtime-modules.txt, see the README): ~55 MB
FROM eclipse-temurin:25-jdk AS runtime
COPY docker/runtime-modules.txt /tmp/runtime-modules.txt
RUN jlink --add-modules "$(tr -d ' \n' < /tmp/runtime-modules.txt)" --include-locales=en,ro \
          --strip-debug --no-header-files --no-man-pages --compress zip-9 --output /opt/runtime

FROM debian:bookworm-slim
COPY --from=runtime /opt/runtime /opt/java
WORKDIR /app
COPY api/build/install/api /app
COPY --from=mirror /anaf /anaf
ENV JAVA_HOME=/opt/java \
    PATH=/opt/java/bin:$PATH \
    ANAF_MIRROR=/anaf \
    ANAF_WORKDIR=/tmp/anaf \
    HOST=0.0.0.0 \
    PORT=8080
EXPOSE 8080
USER 10001
# docker run <image>                     the service
# docker run <image> batch /date ...     a folder, without the service
ENTRYPOINT ["/app/bin/api"]
