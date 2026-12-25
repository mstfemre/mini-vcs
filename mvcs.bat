@echo off
java -cp "%~dp0out" Main %*
exit /b %errorlevel%
