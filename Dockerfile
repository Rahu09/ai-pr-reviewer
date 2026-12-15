# syntax=docker/dockerfile:1
# Runtime only (ADR-0015): the jar is built and tested before this runs (./mvnw -B verify), never in here.
#   docker build -t ai-pr-reviewer:local .

# Split the jar into layers, so a release that changes only our code pushes and pulls a few hundred KB, not 295 MB.
# $BUILDPLATFORM: this step runs natively even when the arm64 image is being built.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jre AS layers
WORKDIR /build
COPY backend/target/prreviewer-*.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --destination extracted

FROM eclipse-temurin:25-jre
# A fixed uid: the GitHub App key on the server must be readable by exactly this user (docs/deployment.md §7).
# /cache exists here with the right owner, because a new named volume copies the owner of the folder it covers.
RUN useradd --uid 10001 --create-home --shell /usr/sbin/nologin app \
    && install -d -o app -g app /cache
WORKDIR /app
COPY --from=layers /build/extracted/dependencies/ ./
COPY --from=layers /build/extracted/spring-boot-loader/ ./
COPY --from=layers /build/extracted/snapshot-dependencies/ ./
COPY --from=layers /build/extracted/application/ ./

# Downloaded on first use and kept on a volume: the ONNX model (~90 MB), and the PyTorch library that Spring AI's
# embedding model uses to average the token vectors (~450 MB).
ENV EMBEDDING_CACHE_DIR=/cache/embedding DJL_CACHE_DIR=/cache/djl
USER app
EXPOSE 8080
# A third of the container's memory for the heap: live data is under 100 MB, but the ONNX and PyTorch native code needs
# about 500 MB OUTSIDE the heap, and a bigger heap would get the container killed (measured, journal 14).
# The exec form makes java PID 1, so it receives Docker's SIGTERM and the worker can release its reviews (ADR-0021).
ENTRYPOINT ["java", "--enable-native-access=ALL-UNNAMED", "-XX:MaxRAMPercentage=33", "-XX:+ExitOnOutOfMemoryError", "-jar", "app.jar"]
