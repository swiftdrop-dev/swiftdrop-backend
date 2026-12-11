FROM eclipse-temurin:25-jdk-alpine AS builder
WORKDIR /workspace
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY src/ src/
RUN --mount=type=cache,target=/root/.m2,sharing=locked chmod +x mvnw && ./mvnw clean package -DskipTests -B
RUN cat > /tmp/HttpProbe.java <<'EOF'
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
EOF
RUN javac -d /opt/http-probe /tmp/HttpProbe.java && rm /tmp/HttpProbe.java

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
RUN addgroup -g 1000 -S spring && adduser -u 1000 -S -G spring spring
COPY --from=builder /opt/http-probe /opt/http-probe
COPY --from=builder /workspace/target/*.jar app.jar
USER 1000:1000
EXPOSE 8080
ENTRYPOINT ["java", "-Djava.security.egd=file:/dev/./urandom", "-jar", "app.jar"]
