FROM maven:3.9.11-eclipse-temurin-21 AS build

WORKDIR /src
COPY . .
RUN mvn -pl karate-core -am -DskipTests -Pfatjar package
RUN find karate-core/target -maxdepth 1 -name 'karate-*.jar' ! -name '*sources.jar' -exec cp {} /karate.jar \;

FROM eclipse-temurin:21

WORKDIR /bench
COPY --from=build /karate.jar /opt/karate/karate.jar
COPY docs/benchmark/mock-server/mock.feature /bench/mock.feature

EXPOSE 8443
ENTRYPOINT ["java", "-jar", "/opt/karate/karate.jar", "mock", "-m", "/bench/mock.feature", "-p", "8443", "--ssl"]
