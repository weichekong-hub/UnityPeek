#!/bin/sh
# Gradle wrapper 启动脚本（精简版，便于在无 Android Studio 环境下构建）
set -e

APP_HOME=$(cd "$(dirname "$0")" && pwd)
CLASSPATH=$APP_HOME/gradle/wrapper/gradle-wrapper.jar

if [ ! -f "$CLASSPATH" ]; then
  echo "缺少 gradle/wrapper/gradle-wrapper.jar。" >&2
  echo "请用 Android Studio 打开工程，或执行 gradle wrapper 生成该文件。" >&2
  exit 1
fi

if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVACMD=$JAVA_HOME/bin/java
else
  JAVACMD=java
fi

exec "$JAVACMD" -Xmx64m -classpath "$CLASSPATH" org.gradle.wrapper.GradleWrapperMain "$@"
