# Keep the runtime distroless while supplying the Linux ICMP probe and its shared libraries.
FROM debian:bookworm-slim AS ping-runtime
RUN set -eu; \
    apt-get update; \
    apt-get install -y --no-install-recommends iputils-ping; \
    mkdir /ping-root; \
    cp --parents --dereference /usr/bin/ping /ping-root; \
    ldd /usr/bin/ping > /tmp/ping-libraries; \
    awk '$2 == "=>" && $3 ~ /^\// { print $3 } $1 ~ /^\// { print $1 }' /tmp/ping-libraries \
        | xargs -r -I '{}' cp --parents --dereference '{}' /ping-root


FROM gcr.io/distroless/java21-debian12:nonroot

COPY --from=ping-runtime /ping-root/ /

WORKDIR /app

# Copy the built application JAR (supports CI app.jar or Maven service-pulse-app-*.jar)
COPY target/service-pulse-app-*.jar service-pulse-app.jar

EXPOSE 9092

ENTRYPOINT ["java", "-jar", "service-pulse-app.jar"]
