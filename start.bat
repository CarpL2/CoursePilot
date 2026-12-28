@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion

echo ==================================================
echo   CoursePilot · 课航 本地一键启动脚本
echo ==================================================

if exist ".env" (
    echo [1/3] 正在加载本地 .env 配置...
    for /f "usebackq tokens=1,* delims==" %%A in (".env") do (
        set "line=%%A"
        if not "!line!"=="" if not "!line:~0,1!"=="#" (
            set "%%A=%%B"
        )
    )
) else (
    echo [提示] 未检测到 .env 文件，可复制 .env.example 为 .env 并填入 DEEPSEEK_API_KEY
)

if "%DEEPSEEK_API_KEY%"=="" (
    echo [警告] DEEPSEEK_API_KEY 尚未配置，问答/考纲对齐将自动降级为纯本地词法定位模式。
) else (
    echo [2/3] 已检测到模型 API Key（Provider: %BILISTUDY_LLM_PROVIDER%）
)

echo [3/3] 正在启动 CoursePilot 后端与工作台（http://localhost:8080）...
start "" cmd /c "timeout /t 4 >nul && start http://localhost:8080"
mvn spring-boot:run
