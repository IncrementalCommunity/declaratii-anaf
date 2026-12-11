# syntax=docker/dockerfile:1.7
# The validator service with only lib/catalog.xml: the jars of a version are fetched from static.anaf.ro the first
# time a declaration needs them (sha256 checked against the catalog) and kept under /anaf/static, a volume.
#   docker build -f docker/lazy.Dockerfile -t easyforme-server:lazy .
#   docker run -p 8080:8080 --tmpfs /tmp/anaf -v anaf-cache:/anaf/static easyforme-server:lazy
# Needs ./gradlew :api:installDist first (its output includes the patched ANAF shared jars).

FROM eclipse-temurin:25-jdk AS runtime
COPY docker/runtime-modules.txt /tmp/runtime-modules.txt
RUN jlink --add-modules "$(tr -d ' \n' < /tmp/runtime-modules.txt)" --include-locales=en,ro \
          --strip-debug --no-header-files --no-man-pages --compress zip-9 --output /opt/runtime

FROM debian:bookworm-slim
# p11-kit's client for a card shared from another computer (see service.Dockerfile)
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates p11-kit-modules && rm -rf /var/lib/apt/lists/* \
 && ln -s "$(ls /usr/lib/*/pkcs11/p11-kit-client.so | head -1)" /usr/local/lib/p11-kit-client.so \
 && mkdir -p /anaf/static && chown 10001 /anaf/static
COPY --from=runtime /opt/runtime /opt/java
WORKDIR /app
COPY api/build/install/api /app
COPY lib/catalog.xml /anaf/catalog.xml
ENV JAVA_HOME=/opt/java \
    PATH=/opt/java/bin:$PATH \
    ANAF_MIRROR=/anaf \
    ANAF_WORKDIR=/tmp/anaf \
    HOST=0.0.0.0 \
    PORT=8080
VOLUME /anaf/static
EXPOSE 8080
LABEL org.opencontainers.image.source="https://github.com/IncrementalCommunity/easyforme-app"
USER 10001
ENTRYPOINT ["/app/bin/api"]
