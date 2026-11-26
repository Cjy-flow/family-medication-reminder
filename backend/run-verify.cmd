@echo off
rem 独立验证实例：跑在 8081，避免每次改代码都要打断 IDEA 里那个 8080
rem 用 spring-boot:run 从 target/classes 启动，等价于 IDEA 的 Run
cd /d "%~dp0"
mvn -s .mvn/settings.xml -DskipTests spring-boot:run -Dspring-boot.run.arguments=--server.port=8081 > verify-run.log 2>&1
