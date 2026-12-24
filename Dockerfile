# 后端镜像，多阶段构建：第一阶段用 Maven 打包，第二阶段只带 JRE 和 jar。
#
# - 依赖从 Maven Central 下载：Maven 镜像里没有配 mirror，宿主机的 ~/.m2/settings.xml 也不会进镜像。
# - 只用 Dockerfile 的基础语法（没有 RUN --mount、heredoc），没有 buildx 的 Docker 也能构建。
# - 镜像本身不带 profile。不带 profile 启动会失败（见 application.yml），docker-compose.yml 的 full profile
#   用 dev profile 启动它，只用于本机演示。
#
#   docker build -t fairdrop-app:local .

FROM maven:3.9.16-eclipse-temurin-21-noble AS build
WORKDIR /build

# 先只拷 pom.xml 下载依赖：只改了源码时，这一层用缓存，不重新下载
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -q -DskipTests package \
    && cp target/fairdrop-*.jar /build/app.jar

FROM eclipse-temurin:21.0.13_9-jre-noble
WORKDIR /app

# 基础镜像自带的普通用户（uid 1000），不用 root 跑
COPY --from=build /build/app.jar /app/app.jar
USER ubuntu

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
