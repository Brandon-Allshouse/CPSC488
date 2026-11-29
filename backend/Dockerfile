# Builds and runs the backend. Used by docker-compose.yml; you normally don't run this directly.
# Tool versions are pinned here so every machine builds with the same Maven and Java.

# ---- Build stage: compile with Maven ----
FROM maven:3.9.15-eclipse-temurin-25 AS build
WORKDIR /app

# Download dependencies first, in their own layer. Docker reuses this layer until pom.xml
# changes, so editing Java code doesn't re-download every library.
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

# Compile, then copy the runtime libraries next to the classes. Tests aren't run here; run them
# with `docker compose run --rm backend-tests` (see README) and in CI.
COPY src ./src
RUN mvn -B -q compile dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory=target/lib

# ---- yt-dlp, for video transcripts (study/TranscriptFetcher) ----
# The standalone Linux build, so the image needs no Python. It's the folder version (.zip), not the
# one-file binary: that one unpacks itself to /tmp on every run, 4.5 s each time against 0.7 s.
# Pinned to an exact release at least two weeks old, and Docker checks the download against the
# SHA-256 that yt-dlp publishes (SHA2-256SUMS on the release page). To update, change both.
FROM maven:3.9.15-eclipse-temurin-25 AS yt-dlp
ARG YT_DLP_VERSION=2026.10.26
ARG YT_DLP_SHA256=f34053415136e55073dd64ba5326d161ecc23ce0e98c081d8752867b37809450
ADD --checksum=sha256:${YT_DLP_SHA256} \
    https://github.com/yt-dlp/yt-dlp/releases/download/${YT_DLP_VERSION}/yt-dlp_linux.zip /tmp/yt-dlp_linux.zip
# jar can unzip (the JDK is already here), but it drops file modes, so they're set after:
# readable by everyone, only the program itself executable, nothing writable but by root.
RUN mkdir /opt/yt-dlp && cd /opt/yt-dlp && jar xf /tmp/yt-dlp_linux.zip \
    && chmod -R u=rwX,go=rX /opt/yt-dlp && chmod 755 /opt/yt-dlp/yt-dlp_linux

# ---- Run stage: only the Java runtime and the compiled app, no Maven or source code ----
FROM eclipse-temurin:25-jre
# Run as an unprivileged user rather than root, so a bug in the app can't take over the container.
RUN useradd --system --create-home app
WORKDIR /app
# The security log file goes here (see SecurityLogFile). The app user can write to this folder
# only, not the rest of /app.
RUN mkdir logs && chown app:app logs
# Owned by root, so the app user can run yt-dlp but can't change it.
COPY --from=yt-dlp /opt/yt-dlp /opt/yt-dlp
COPY --from=build /app/target/classes ./classes
COPY --from=build /app/target/lib ./lib
USER app
EXPOSE 7070
CMD ["java", "-cp", "classes:lib/*", "edu.cpsc488.brainfeed.App"]
