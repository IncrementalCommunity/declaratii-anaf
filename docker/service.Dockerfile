# syntax=docker/dockerfile:1.7
# The validator service with the ANAF mirror inside: one image, ready to run.
#   docker build -f docker/service.Dockerfile --build-arg MIRROR=ghcr.io/<owner>/declaratii-anaf-mirror:<tag> .
# Needs ./gradlew :api:installDist first (its output includes the patched ANAF shared jars).
ARG MIRROR
FROM ${MIRROR} AS mirror

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY api/build/install/api /app
COPY --from=mirror /anaf /anaf
ENV ANAF_MIRROR=/anaf \
    ANAF_WORKDIR=/tmp/anaf \
    HOST=0.0.0.0 \
    PORT=8080
EXPOSE 8080
USER 10001
CMD ["/app/bin/api"]
