# Compile-only inputs

Java 21.0.8, Paper API 1.21.4 snapshot build 231. Use these exact coordinates and verify every file against SHA256SUMS. Put the JARs in a disposable directory outside the source tree and pass that directory as the Tools argument. The builder checks the pins and uses only the listed files.

- PaperMC repository `https://repo.papermc.io/repository/maven-public/` under `io/papermc/paper/paper-api/1.21.4-R0.1-SNAPSHOT/paper-api-1.21.4-R0.1-20250925.065901-231.jar` and `net/md-5/bungeecord-chat/1.20-R0.2-deprecated+build.19/bungeecord-chat-1.20-R0.2-deprecated+build.19.jar`.
- Maven Central `https://repo.maven.apache.org/maven2/` uses the paths below.

- `net/kyori/adventure-api/4.20.0/adventure-api-4.20.0.jar`
- `net/kyori/adventure-key/4.20.0/adventure-key-4.20.0.jar`
- `net/kyori/examination-api/1.3.0/examination-api-1.3.0.jar`
- `net/kyori/examination-string/1.3.0/examination-string-1.3.0.jar`
- `org/jetbrains/annotations/26.0.2/annotations-26.0.2.jar`
- `org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar`
- `com/google/code/gson/gson/2.11.0/gson-2.11.0.jar`
- `org/joml/joml/1.10.8/joml-1.10.8.jar`
- `com/google/guava/guava/33.3.1-jre/guava-33.3.1-jre.jar`

From the paper folder use PowerShell with `./build.ps1 -Test -Tools <dependency-directory> -JdkBin <jdk21-bin>`. Keep the toolchain out of the server plugin folder. No game server or client is packaged.
