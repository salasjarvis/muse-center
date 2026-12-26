@echo off
chcp 65001 >nul
cd /d %~dp0\..\server
echo 正在编译电脑服务器...
go build -o 电脑服务器.exe .
if %errorlevel%==0 (echo 编译成功：server\电脑服务器.exe) else (echo 编译失败，请确认已安装 Go)
pause
