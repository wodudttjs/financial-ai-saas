FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY . .
RUN chmod +x ./mvnw && ./mvnw -q -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends fonts-nanum && rm -rf /var/lib/apt/lists/*
COPY --from=build /workspace/target/credit-review-0.1.0.jar /app/credit-review.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/credit-review.jar"]
