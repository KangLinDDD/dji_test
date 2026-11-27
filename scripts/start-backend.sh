#!/usr/bin/env bash
# 启动后端（9080）。
#
# 注意：不能用 java -jar target/*.jar —— FlightHub SDK 的 SWIG director 会在
# native 线程里加载 com/dji/flighthubsdk/generated/* 类，Spring Boot 可执行 jar
# 的嵌套类加载器对 native 线程不可见，会直接触发 JVM 崩溃（Swig::DirectorException）。
# 这里使用平铺 classpath：target/classes + target/lib/*。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/backend"

# AI Agent 的 MCP 地址 / Token 与模型 Key 放在项目根目录 .env.local（已 gitignore），按需加载。
if [[ -f "$ROOT/.env.local" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$ROOT/.env.local"
  set +a
fi

if [[ -f "$ROOT/logs/backend.pid" ]]; then
  OLD_PID="$(cat "$ROOT/logs/backend.pid" 2>/dev/null || true)"
  if [[ -n "$OLD_PID" ]] && kill -0 "$OLD_PID" 2>/dev/null; then
    echo "后端已在运行（pid=$OLD_PID），如要重启请先 kill $OLD_PID" >&2
    exit 1
  fi
fi

mvn -q -DskipTests package

mkdir -p "$ROOT/logs"
LOG="$ROOT/logs/backend.log"

nohup java -cp "target/classes:target/lib/*" \
  com.skyfalcon.platform.SkyFalconApplication >> "$LOG" 2>&1 &

APP_PID=$!
echo "$APP_PID" > "$ROOT/logs/backend.pid"
echo "后端已启动：pid=$APP_PID，日志=$LOG"
