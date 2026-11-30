# Solo empaqueta el resultado de `./gradlew :server:installDist`; NO compila dentro de Docker
# (el proyecto tiene módulos Android y Gradle pediría el Android SDK).
#
# Contexto de build: la carpeta server/  →  docker build -t uno-server server/
FROM eclipse-temurin:21-jre

RUN useradd --system --uid 10001 --no-create-home uno
WORKDIR /app

# bin/server (script de arranque) + lib/*.jar generados por installDist
COPY build/install/server /app
RUN chmod -R a+rX /app && chmod a+x /app/bin/server

USER uno
ENV PORT=8080
EXPOSE 8080

ENTRYPOINT ["/app/bin/server"]
