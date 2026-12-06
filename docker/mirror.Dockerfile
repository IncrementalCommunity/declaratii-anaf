# syntax=docker/dockerfile:1.7
# The ANAF mirror as a data image: /anaf holds catalog.json and static/10/Anaf/... exactly as lib/ does.
# Built by docker/build-mirror-image.sh, either whole (BASE=scratch) or as one new layer on top of the previous
# image with only the files that are new or changed since (BASE=<previous image>).
ARG BASE=scratch
FROM ${BASE}
COPY . /anaf/
LABEL org.opencontainers.image.title="declaratii-anaf mirror" \
      org.opencontainers.image.description="What static.anaf.ro publishes for DUKIntegrator, every version (see /anaf/catalog.json)"
