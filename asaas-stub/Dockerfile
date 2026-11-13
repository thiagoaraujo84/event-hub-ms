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
RUN ./mvnw -B -q -pl asaas-stub -am dependency:go-offline -DexcludeGroupIds=eventhub
COPY asaas-stub asaas-stub
RUN ./mvnw -B -q -pl asaas-stub -am -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /src/asaas-stub/target/asaas-stub-*.jar app.jar
COPY --from=build /src/asaas-stub/target/lib lib
EXPOSE 8090
ENTRYPOINT ["java", "-cp", "app.jar:lib/*", "eventhub.asaasstub.Main"]
