FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY core/pom.xml core/pom.xml
COPY gateway/pom.xml gateway/pom.xml
COPY registrations/pom.xml registrations/pom.xml
RUN ./mvnw -B -q -pl core -am dependency:go-offline
COPY core core
RUN ./mvnw -B -q -pl core -am -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /src/core/target/core-*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
