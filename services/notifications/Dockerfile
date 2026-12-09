# --- Étape 1 : compilation du .jar avec le Maven wrapper du projet ---
# Le .jar ne dépend pas de l'architecture : on compile toujours sur la plateforme
# de la machine (BUILDPLATFORM), sans émulation, même pour une image amd64.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk@sha256:e96f80a2a47215f3bab2927bbdae032cbd0bee7a402a5efd0a6b55e8dc55771a AS build
WORKDIR /workspace

# Les dépendances d'abord, pour profiter du cache Docker tant que le pom ne change pas
COPY mvnw pom.xml ./
COPY .mvn .mvn
# Miroir de Maven Central, facultatif : la CI le fournit (--build-arg) pour éviter
# la limitation de débit de Maven Central ; en local, téléchargement direct
ARG MAVEN_MIRROR=""
RUN chmod +x mvnw \
    && if [ -n "$MAVEN_MIRROR" ]; then \
         mkdir -p ~/.m2 \
         && printf '<settings><mirrors><mirror><id>mirror</id><mirrorOf>central</mirrorOf><url>%s</url></mirror></mirrors></settings>' "$MAVEN_MIRROR" > ~/.m2/settings.xml \
         && export MVNW_REPOURL="$MAVEN_MIRROR"; \
       fi \
    && ./mvnw -B -q dependency:go-offline

COPY src src
RUN ./mvnw -B -q package -DskipTests && cp target/notifications-*.jar app.jar

# --- Étape 2 : image d'exécution, qui ne contient que le JRE et le .jar ---
FROM eclipse-temurin:21-jre@sha256:deee19a121792ea973a52def16ed7c845f981a594df0d6a2720023b0d1ea256b
WORKDIR /app

# Ne pas tourner en root dans le conteneur
RUN useradd --system --uid 1001 spring
USER spring

COPY --from=build /workspace/app.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
