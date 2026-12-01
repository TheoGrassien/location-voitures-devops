# --- Étape 1 : compilation du .jar avec le Maven wrapper du projet ---
# Le .jar ne dépend pas de l'architecture : on compile toujours sur la plateforme
# de la machine (BUILDPLATFORM), sans émulation, même pour une image amd64.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

# Les dépendances d'abord, pour profiter du cache Docker tant que le pom ne change pas
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline

COPY src src
RUN ./mvnw -B -q package -DskipTests && cp target/notifications-*.jar app.jar

# --- Étape 2 : image d'exécution, qui ne contient que le JRE et le .jar ---
FROM eclipse-temurin:21-jre
WORKDIR /app

# Ne pas tourner en root dans le conteneur
RUN useradd --system --uid 1001 spring
USER spring

COPY --from=build /workspace/app.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
