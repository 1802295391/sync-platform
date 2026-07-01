#!/usr/bin/env python3
"""
Service Control Panel — manages Docker, Backend, OCR, Frontend with:
- Port cleanup on startup (kill any process occupying the port)
- Health monitoring with offline detection
- Separate Start / Stop per service

Usage:
    python control.py          # start the control server
    open http://localhost:9091  # open the dashboard
"""
import os
import signal
import socket
import subprocess
import sys
import time
from pathlib import Path

import uvicorn
from fastapi import FastAPI
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles

# ── Project paths ─────────────────────────────────────────────────────────────
PROJECT  = Path(__file__).resolve().parent.parent
JAR_DIR  = Path("/tmp/jar-fix")
VENV_PY  = "/Users/lxh/.workbuddy/binaries/python/envs/sync-ocr/bin/python"
NODE_BIN = "/Users/lxh/.workbuddy/binaries/node/versions/22.22.2/bin/node"
JAVA_HOME = "/Users/lxh/.workbuddy/binaries/java/amazon-corretto-17.jdk/Contents/Home"
JAVA_BIN  = f"{JAVA_HOME}/bin/java"

# ── Port killer ────────────────────────────────────────────────────────────────

def kill_port(port: int) -> bool:
    """Kill any process listening on the given port. Returns True if something was killed."""
    try:
        result = subprocess.run(
            ["lsof", "-ti", f":{port}"],
            capture_output=True, text=True, timeout=5,
        )
        pids = [p for p in result.stdout.strip().split("\n") if p]
        if pids:
            subprocess.run(["kill", "-9"] + pids, capture_output=True, timeout=5)
            time.sleep(0.5)
            return True
    except Exception:
        pass
    return False

def check_port(port: int) -> bool:
    """Check if a port is open / listening."""
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.settimeout(1)
    try:
        s.connect(("localhost", port))
        s.close()
        return True
    except Exception:
        s.close()
        return False

# ── Service definitions ───────────────────────────────────────────────────────

class ServiceDef:
    __slots__ = ("id", "name", "icon", "desc", "health_port", "health_url",
                 "health_verify_ssl", "start_cmd", "kill_cmds", "order")
    def __init__(self, **kw):
        for k in self.__slots__:
            setattr(self, k, kw.get(k))

SERVICES: dict[str, ServiceDef] = {}

def _define_services():
    jar_files = sorted(JAR_DIR.glob("BOOT-INF/lib/*.jar"))
    cp = f"{JAR_DIR}/BOOT-INF/classes:" + ":".join(str(f) for f in jar_files)

    svcs = [
        ServiceDef(
            id="docker", name="Docker 基础设施", icon="🐳",
            desc="MySQL:3307  Redis:6379  RabbitMQ:5672",
            health_port=3307, order=1,
            start_cmd=["docker", "compose", "up", "-d"],
            kill_cmds=[],
        ),
        ServiceDef(
            id="backend", name="后端 API", icon="☕",
            desc="Spring Boot 3.2 · 端口 8080",
            health_port=8080, health_url="http://localhost:8080/api/sessions",
            order=2,
            start_cmd=[JAVA_BIN, "-cp", cp, "-Dserver.port=8080",
                       "com.sync.api.SyncApiApplication"],
            kill_cmds=[["pkill", "-f", "com.sync.api.SyncApiApplication"]],
        ),
        ServiceDef(
            id="ocr", name="OCR 识别", icon="🔍",
            desc="PaddleOCR + ONNX + CoreML · 端口 8000",
            health_port=8000, health_url="http://localhost:8000/docs",
            order=3,
            start_cmd=[VENV_PY, "-m", "uvicorn", "app.main:app",
                       "--host", "0.0.0.0", "--port", "8000", "--log-level", "warning"],
            kill_cmds=[["pkill", "-f", "uvicorn.*app.main"]],
        ),
        ServiceDef(
            id="frontend", name="前端页面", icon="🌐",
            desc="Vite + Vue 3 · 端口 5173",
            health_port=5173, health_url="https://localhost:5173",
            health_verify_ssl=False, order=4,
            start_cmd=[NODE_BIN, "node_modules/.bin/vite", "--host"],
            kill_cmds=[["pkill", "-f", "node.*vite"]],
        ),
    ]
    for s in svcs:
        SERVICES[s.id] = s

_define_services()

# ── Health & history ───────────────────────────────────────────────────────────

import urllib.request, ssl

def check_health(svc_id: str) -> str:
    """Check if a service is running. Returns 'running' or 'stopped'."""
    svc = SERVICES[svc_id]
    url = svc.health_url
    if url:
        ctx = None
        if svc.health_verify_ssl is False:
            ctx = ssl.create_default_context()
            ctx.check_hostname = False
            ctx.verify_mode = ssl.CERT_NONE
        try:
            req = urllib.request.Request(url, method="HEAD")
            urllib.request.urlopen(req, timeout=3, context=ctx)
            return "running"
        except Exception:
            pass
    # port-only fallback
    if svc.health_port and check_port(svc.health_port):
        return "running"
    return "stopped"

# Track last known status to detect offline events
_status_history: dict[str, str] = {svc_id: "stopped" for svc_id in SERVICES}
_offline_events: list[dict] = []  # [{svc_id, name, time}]

def get_status_snapshot() -> dict:
    """Get full status for all services, detecting offline transitions."""
    result = {}
    now = time.time()
    for svc_id in sorted(SERVICES, key=lambda k: SERVICES[k].order):
        svc = SERVICES[svc_id]
        current = check_health(svc_id)
        prev = _status_history.get(svc_id, "stopped")
        if prev == "running" and current == "stopped":
            _offline_events.append({
                "svc_id": svc_id, "name": svc.name, "time": now,
                "time_str": time.strftime("%H:%M:%S"),
            })
        _status_history[svc_id] = current
        result[svc_id] = {
            "name": svc.name, "icon": svc.icon, "desc": svc.desc,
            "status": current, "order": svc.order,
        }
    # keep only last 20 events
    while len(_offline_events) > 20:
        _offline_events.pop(0)
    result["_alerts"] = list(_offline_events[-5:])
    return result

# ── Start / Stop ───────────────────────────────────────────────────────────────

def _env_for(svc: ServiceDef) -> dict:
    env = os.environ.copy()
    if svc.id == "backend":
        env["JAVA_HOME"] = JAVA_HOME
    elif svc.id == "ocr":
        env["PADDLE_HOME"] = "/tmp/sync-paddle"
        env["PADDLEX_HOME"] = "/tmp/sync-paddlex"
    return env

def _cwd_for(svc: ServiceDef) -> str:
    mapping = {
        "docker":    str(PROJECT),
        "backend":   str(PROJECT),
        "ocr":       str(PROJECT / "sync-ocr"),
        "frontend":  str(PROJECT / "sync-frontend"),
    }
    return mapping.get(svc.id, str(PROJECT))

def start_service(svc_id: str) -> tuple[str, str]:
    """Start a service. Kills port first. Returns (message, new_status)."""
    svc = SERVICES[svc_id]
    current = check_health(svc_id)
    if current == "running":
        return f"{svc.name} 已在运行", "running"

    # Kill any process occupying the port
    port = svc.health_port
    if port:
        killed = kill_port(port)
        if killed:
            time.sleep(1)

    # Kill any stray processes from previous runs
    for kill_cmd in svc.kill_cmds:
        try:
            subprocess.run(kill_cmd, capture_output=True, timeout=5)
        except Exception:
            pass
    time.sleep(0.5)

    # Start the service
    try:
        subprocess.Popen(
            svc.start_cmd,
            cwd=_cwd_for(svc),
            env=_env_for(svc),
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
        return f"{svc.name} 启动中...", "starting"
    except Exception as e:
        return f"启动失败: {e}", "stopped"

def stop_service(svc_id: str) -> tuple[str, str]:
    """Stop a service. Kills port + kill commands. Returns (message, new_status)."""
    svc = SERVICES[svc_id]
    current = check_health(svc_id)
    if current == "stopped":
        return f"{svc.name} 已停止", "stopped"

    # Kill via custom commands first, then port
    for kill_cmd in svc.kill_cmds:
        try:
            subprocess.run(kill_cmd, capture_output=True, timeout=5)
        except Exception:
            pass
    time.sleep(0.3)

    if svc.health_port:
        kill_port(svc.health_port)

    # Docker stop is special
    if svc_id == "docker":
        try:
            subprocess.run(
                ["docker", "compose", "stop"],
                cwd=str(PROJECT), capture_output=True, timeout=10,
            )
        except Exception:
            pass

    time.sleep(1)
    status = check_health(svc_id)
    if status == "stopped":
        return f"{svc.name} 已停止", "stopped"
    return f"{svc.name} 正在停止（端口仍占用）", "running"

# ── FastAPI app ───────────────────────────────────────────────────────────────

app = FastAPI(title="Sync Platform Control", docs_url=None, redoc_url=None)
static_dir = Path(__file__).parent / "static"

@app.get("/")
async def dashboard():
    return FileResponse(str(static_dir / "index.html"))

app.mount("/static", StaticFiles(directory=str(static_dir)), name="static")

@app.get("/api/status")
async def api_status():
    return JSONResponse(get_status_snapshot())

@app.post("/api/start/{svc_id}")
async def api_start(svc_id: str):
    if svc_id not in SERVICES:
        return JSONResponse({"error": "unknown"}, 404)
    msg, status = start_service(svc_id)
    return JSONResponse({"message": msg, "status": status})

@app.post("/api/stop/{svc_id}")
async def api_stop(svc_id: str):
    if svc_id not in SERVICES:
        return JSONResponse({"error": "unknown"}, 404)
    msg, status = stop_service(svc_id)
    return JSONResponse({"message": msg, "status": status})

@app.post("/api/start-all")
async def api_start_all():
    results = []
    for svc_id in sorted(SERVICES, key=lambda k: SERVICES[k].order):
        msg, status = start_service(svc_id)
        results.append({"id": svc_id, "name": SERVICES[svc_id].name, "message": msg, "status": status})
        if svc_id in ("docker", "backend"):
            time.sleep(3)  # wait for DB/backend to boot
    return JSONResponse(results)

@app.post("/api/stop-all")
async def api_stop_all():
    results = []
    for svc_id in sorted(SERVICES, key=lambda k: -SERVICES[k].order):
        msg, status = stop_service(svc_id)
        results.append({"id": svc_id, "name": SERVICES[svc_id].name, "message": msg, "status": status})
    return JSONResponse(results)

@app.post("/api/clear-alerts")
async def clear_alerts():
    _offline_events.clear()
    return JSONResponse({"ok": True})

if __name__ == "__main__":
    print("🚀 Control Panel → http://localhost:9091")
    uvicorn.run(app, host="0.0.0.0", port=9091, log_level="warning")
