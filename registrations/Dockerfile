FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY common/pom.xml common/pom.xml
COPY core/pom.xml core/pom.xml
COPY gateway/pom.xml gateway/pom.xml
COPY registrations/pom.xml registrations/pom.xml
COPY asaas-stub/pom.xml asaas-stub/pom.xml
COPY payments/pom.xml payments/pom.xml
RUN ./mvnw -B -q -pl registrations -am dependency:go-offline -DexcludeGroupIds=eventhub
COPY common common
COPY registrations registrations
RUN ./mvnw -B -q -pl registrations -am -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /src/registrations/target/registrations-*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
