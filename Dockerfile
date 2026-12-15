# Build the server
FROM gradle:9.9.4-jdk25@sha256:252142bf1c383d09281569bafad41e4cd4e5bb1e08f275fe3e735adb761e20e4 AS build
# Copy build files and source code
COPY . /work
WORKDIR /work
# Run gradle in the /work directory
RUN --mount=target=/home/gradle/.gradle,type=cache \
    /usr/bin/gradle --console=plain --stacktrace --no-daemon -x test installThinDist

# Run the built application
FROM eclipse-temurin:25-jre-alpine@sha256:e1898fd6a11fc965a994d8ace186fd3585aeb636cf8f05f47a723fcfee0b0918
EXPOSE 25565
EXPOSE 50051
EXPOSE 8081
WORKDIR /server

LABEL com.bluedragonmc.image=server
LABEL com.bluedragonmc.environment=development

# Copy config files and assets
COPY favicon_64.png /server/favicon_64.png

# Copy dependency JARs
COPY --from=build /work/build/thin-dist/lib /server/lib
# Copy the server itself
COPY --from=build /work/build/thin-dist/Server-*.jar /server/server.jar

# Run the server
CMD ["java", "-cp", "/server/server.jar:/server/lib/*", "com.bluedragonmc.server.ServerKt"]
