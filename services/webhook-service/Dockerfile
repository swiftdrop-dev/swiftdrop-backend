FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /build
ENV MAVEN_OPTS="-Xms32m -Xmx256m"
COPY pom.xml .
COPY src ./src
RUN mvn -B -ntp verify
RUN cat > /tmp/HttpProbe.java <<'PROBE'
public final class HttpProbe {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.exit(2);
        }
        java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(3))
                .build();
        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(args[0]))
                .timeout(java.time.Duration.ofSeconds(3))
                .GET()
                .build();
        int code = client.send(request, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode();
        if (code < 200 || code >= 300) {
            System.exit(1);
        }
    }
}
PROBE
RUN javac -d /opt/http-probe /tmp/HttpProbe.java && rm /tmp/HttpProbe.java

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
RUN addgroup -g 1000 -S spring && adduser -u 1000 -S -G spring spring
COPY --from=build /opt/http-probe /opt/http-probe
COPY --from=build /build/target/webhook-service-0.0.1-SNAPSHOT.jar app.jar
USER 1000:1000
EXPOSE 8089
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/app/app.jar"]
