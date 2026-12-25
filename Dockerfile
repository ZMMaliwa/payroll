FROM node:24-alpine AS web
WORKDIR /web
COPY web/package*.json ./
RUN npm ci
COPY web/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /app
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY src ./src
COPY --from=web /web/dist ./src/main/resources/static
# The tests need PostgreSQL, so they run before this, not inside it. See the README.
RUN mvn -B -q -DskipTests package && java -Djarmode=tools -jar target/payroll.jar extract --destination out

FROM eclipse-temurin:25-jre-alpine
RUN apk add --no-cache postgresql17 && adduser -D app && mkdir -p /data /run/postgresql && chown app /data /run/postgresql
WORKDIR /app
COPY --from=build /app/out ./
COPY start.sh ./
USER app
ENV PORT=8160
EXPOSE 8160
CMD ["sh", "start.sh"]
