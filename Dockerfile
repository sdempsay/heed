# Runtime-only image: the -exec jar is built on the host and copied in.
#
# There is deliberately no Maven build stage. This project depends on
# sibling SNAPSHOT artifacts (aether, dempsay-felix-parent) that live in
# the host's ~/.m2 and are published nowhere a container can reach, so a
# Maven stage would need a bind-mounted local repository or private
# repository credentials. Copying the one host-built shaded jar keeps the
# image build hermetic and reproducible.
#
# Build the jar first with a clean target, then build the image. A clean
# build ensures the wildcard below matches exactly one executable jar:
#   JAVA_HOME=$(/usr/libexec/java_home -v 21) mvn clean install
#   docker build -t heed:local .

FROM eclipse-temurin:21-jre

RUN useradd --system --create-home --uid 10001 heed \
    && mkdir -p /data \
    && chown heed:heed /data
WORKDIR /app

# The wildcard keeps the version out of this file; it must match the exec
# jar shade in heed-app/pom.xml, not the plain bundle jar.
COPY --chown=heed:heed heed-app/target/*-exec.jar /app/heed.jar

USER heed
EXPOSE 18765
VOLUME ["/data"]

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD java -jar /app/heed.jar --probe || exit 1

ENTRYPOINT ["java", "-jar", "/app/heed.jar"]
