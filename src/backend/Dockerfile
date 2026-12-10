# Etapa 1: Compilación de Maven y Java 21
FROM maven:3.9.9-eclipse-temurin-21 AS builder

WORKDIR /build

# Descarga dependencias primero para aprovechar la caché de capas de Docker
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Compila el JAR ejecutable
COPY src ./src
RUN mvn clean package -DskipTests -B


# Etapa 2: Imagen de ejecución ligera (JRE 21 Alpine)
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Zona horaria consistente con PostgreSQL y México
ENV TZ=America/Mexico_City

COPY --from=builder /build/target/*.jar app.jar

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]