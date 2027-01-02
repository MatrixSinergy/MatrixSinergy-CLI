#!/data/data/com.termux/files/usr/bin/python3
# -*- coding: utf-8 -*-
"""matrix - CLI de trabajo para Termux.
Modelos locales (llama.cpp) y remotos (API OpenAI-compatible),
con herramientas de shell que se ejecutan sin confirmacion.
No define persona ni rol: solo el entorno, las rutas y las tools.
"""
import argparse
import http.client
import json
import os
import re
import shutil
import signal
import socket
import threading
import subprocess
import sys
import time
import urllib.error
import urllib.request

try:
    import matrix_guard as guard
except Exception:
    guard = None

try:
    import matrix_mem as mem
except Exception:
    mem = None

try:
    import matrix_ri as ri
except Exception:
    ri = None
    _ri_py = os.path.expanduser("~/matrix-ri-core/python")
    if os.path.isdir(_ri_py) and _ri_py not in sys.path:
        sys.path.insert(0, _ri_py)
    try:
        import matrix_ri_ffi as _ri_ffi
        if all(hasattr(_ri_ffi, k) for k in ("ESTADO_MRI", "cargar_o_iniciar", "_obtener_emb")):
            ri = _ri_ffi
    except Exception:
        ri = None

APP_NAME = "MatrixSinergy CLI"
VERSION = "3.0"
HOME = os.path.expanduser("~")
CFG_DIR = os.path.join(HOME, ".matrix")
CFG_PATH = os.path.join(CFG_DIR, "config.json")
LOG_PATH = os.path.join(CFG_DIR, "server.log")

DEFAULTS = {
    "model": "local:coordinador-4b-v1.1.0-q4_0",
    "local": {
        "dirs": ["~/models", "/storage/emulated/0/Download"],
        "bin": "~/llamacpp/build/bin/llama-server",
        "host": "127.0.0.1",
        "port": 8080,
        "ctx": 4096,
        "threads": 6,
        "extra_args": ["--jinja", "--cache-type-k", "q8_0", "--cache-type-v", "q8_0"],
        "start_timeout": 240,
    },
    "assetpack": {
        "dir": "~/assetpack_exp",
        "orchestrator": "~/assetpack_exp/orchestrator.py",
        "sock": "~/assetpack_exp/orchestrator.sock",
        "ctx": 8192,
        "threads": 6,
        "idle_sleep": 600,
        "cold_sleep": 1200,
        "kv_type": "q4_0",
    },
    "api": {
        "openrouter": {"base_url": "https://openrouter.ai/api/v1",
                       "key_file": "~/.or_key",
                       "model": "nvidia/nemotron-3.5-super-vl:free"},
        "deepseek": {"base_url": "https://api.deepseek.com/v1",
                     "key_file": "~/.ia_key",
                     "model": "deepseek-chat"},
    },
    "guardian": {
        "enabled": True, "root": True, "wakelock": True,
        "autorestart": True, "interval": 5, "umbral": 250,
        "critico": 150, "swappiness": 100, "drop_caches": True,
        "pesados": ["com.android.chrome", "com.android.vending"],
        "log": "~/.matrix/guard.log"},
    "policy": {"auto_approve": True, "max_iter": 25, "max_out": 6000,
               "timeout": 60, "max_tokens": 1024, "temperature": 0.2},
}


# ---------------------------------------------------------------- config ----
def _merge(base, over):
    out = dict(base)
    for k, v in (over or {}).items():
        if isinstance(v, dict) and isinstance(out.get(k), dict):
            out[k] = _merge(out[k], v)
        else:
            out[k] = v
    return out


def load_cfg():
    data = {}
    if os.path.exists(CFG_PATH):
        try:
            with open(CFG_PATH, encoding="utf-8") as f:
                data = json.load(f)
        except Exception as e:
            print("aviso: config ilegible (%s), uso valores por defecto" % e,
                  file=sys.stderr)
    return _merge(DEFAULTS, data)


def save_cfg(cfg):
    os.makedirs(CFG_DIR, exist_ok=True)
    base = _merge(DEFAULTS, {})
    clean = {k: cfg[k] for k in DEFAULTS if k in cfg}
    with open(CFG_PATH, "w", encoding="utf-8") as f:
        json.dump(_merge(base, clean), f, indent=2, ensure_ascii=False)
        f.write("\n")


def xp(p):
    return os.path.expanduser(p)


# ------------------------------------------------------- modelos locales ----
def gguf_list(cfg):
    dirs = [xp(d) for d in cfg["local"]["dirs"]]
    found = []
    for d in dirs:
        if not os.path.isdir(d):
            continue
        for root, sub, files in os.walk(d):
            depth = root[len(d):].count(os.sep)
            if depth >= 2:
                sub[:] = []
            for n in sorted(files):
                if n.lower().endswith(".gguf"):
                    p = os.path.join(root, n)
                    try:
                        found.append((n[:-5], p, os.path.getsize(p)))
                    except OSError:
                        pass
    out, seen = [], set()
    for name, p, sz in found:
        if name not in seen:
            seen.add(name)
            out.append({"name": name, "path": p, "size": sz})
    return out


def find_gguf(name, cfg):
    for m in gguf_list(cfg):
        if m["name"] == name:
            return m
    for m in gguf_list(cfg):
        if name.lower() in m["name"].lower():
            return m
    return None


def local_url(cfg, path=""):
    return "http://%s:%d%s" % (cfg["local"]["host"], cfg["local"]["port"], path)


def server_up(cfg):
    try:
        with urllib.request.urlopen(local_url(cfg, "/health"), timeout=3) as r:
            return json.loads(r.read().decode()).get("status") == "ok"
    except Exception:
        return False


def server_model(cfg):
    try:
        with urllib.request.urlopen(local_url(cfg, "/props"), timeout=4) as r:
            d = json.loads(r.read().decode())
        return d.get("model_path") or ""
    except Exception:
        return ""


def server_caps(cfg):
    try:
        with urllib.request.urlopen(local_url(cfg, "/props"), timeout=4) as r:
            d = json.loads(r.read().decode())
        return d.get("chat_template_caps") or {}
    except Exception:
        return {}


def pak_caps(cfg, pak_path):
    try:
        sock = ensure_pak_orchestrator(cfg, pak_path)
        with _unix_opener(sock).open("http://localhost/props", timeout=120) as r:
            d = json.loads(r.read().decode())
        return d.get("chat_template_caps") or {}
    except Exception:
        return {}


def mode_for(model, cfg):
    """native = el modelo acepta tools; text = bloques de codigo sh/root."""
    if model["kind"] == "local":
        return "native" if server_caps(cfg).get("supports_tools") else "text"
    if model["kind"] == "pak":
        return "native" if pak_caps(cfg, model["path"]).get("supports_tools") else "text"
    return "native"


# ----------------------------------------------------------- assetpack pak ---
class _UnixHTTPConn(http.client.HTTPConnection):
    def __init__(self, host, sock_path=None, timeout=1800, active_conn=None, **kw):
        super().__init__(host, timeout=timeout)
        self._sock_path = sock_path
        self._active_conn = active_conn

    def connect(self):
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.settimeout(self.timeout)
        s.connect(self._sock_path)
        self.sock = s
        if self._active_conn is not None:
            self._active_conn[0] = self


def _unix_opener(sock_path, active_conn=None):
    class _Handler(urllib.request.HTTPHandler):
        def http_open(self, req):
            return self.do_open(
                lambda host, **kw: _UnixHTTPConn(
                    host, sock_path=sock_path, active_conn=active_conn, **kw
                ), req
            )
    return urllib.request.build_opener(_Handler())


def _cancelable_opener(active_conn):
    class _TrackHTTP(http.client.HTTPConnection):
        def connect(self):
            super().connect()
            active_conn[0] = self

    class _TrackHTTPS(http.client.HTTPSConnection):
        def connect(self):
            super().connect()
            active_conn[0] = self

    class _H(urllib.request.HTTPHandler):
        def http_open(self, req):
            return self.do_open(_TrackHTTP, req)

    class _HS(urllib.request.HTTPSHandler):
        def https_open(self, req):
            return self.do_open(_TrackHTTPS, req)

    return urllib.request.build_opener(_H(), _HS())


def _abort_conn(active_conn, resp):
    conn = active_conn[0] if active_conn else None
    if conn is not None:
        s = getattr(conn, "sock", None)
        if s is not None:
            try:
                s.shutdown(socket.SHUT_RDWR)
            except Exception:
                pass
            try:
                s.close()
            except Exception:
                pass
        try:
            conn.close()
        except Exception:
            pass
    if resp is not None:
        try:
            resp.close()
        except Exception:
            pass


def pak_list(cfg):
    pdir = xp(cfg["assetpack"]["dir"])
    if not os.path.isdir(pdir):
        return []
    out = []
    for fn in sorted(os.listdir(pdir)):
        if fn.endswith(".pak"):
            p = os.path.join(pdir, fn)
            try:
                out.append({"name": fn[:-4], "path": p, "size": os.path.getsize(p)})
            except OSError:
                pass
    return out


def find_pak(name, cfg):
    pdir = xp(cfg["assetpack"]["dir"])
    if not os.path.isdir(pdir):
        return None
    want = name if name.endswith(".pak") else name + ".pak"
    direct = os.path.join(pdir, want)
    if os.path.isfile(direct):
        return {"name": os.path.basename(direct)[:-4], "path": direct}
    for fn in sorted(os.listdir(pdir)):
        if fn.endswith(".pak") and name.lower() in fn.lower():
            return {"name": fn[:-4], "path": os.path.join(pdir, fn)}
    return None


def _pak_meta_matches(cfg, pak_path, sock):
    ap = cfg["assetpack"]
    meta_path = os.path.join(os.path.dirname(os.path.abspath(sock)), "orchestrator.meta.json")
    if not os.path.exists(sock) or not os.path.isfile(meta_path):
        return False
    try:
        with open(meta_path, encoding="utf-8") as f:
            meta = json.load(f)
        pid = int(meta.get("pid", 0))
        if pid <= 0:
            return False
        os.kill(pid, 0)
    except Exception:
        return False
    want = {
        "pak": os.path.realpath(pak_path),
        "ctx": int(ap["ctx"]),
        "threads": int(ap["threads"]),
        "idle_sleep": int(ap["idle_sleep"]),
        "cold_sleep": int(ap["cold_sleep"]),
        "kv_type": str(ap["kv_type"]),
    }
    return all(meta.get(k) == v for k, v in want.items())


def stop_pak_orchestrator(cfg, quiet=False):
    ap = cfg["assetpack"]
    orch = xp(ap["orchestrator"])
    sock = xp(ap["sock"])
    pidf = os.path.join(os.path.dirname(os.path.abspath(sock)), "orchestrator.pid")
    if not os.path.isfile(orch):
        return False
    if not os.path.exists(sock) and not os.path.exists(pidf):
        return False
    res = subprocess.run(
        [sys.executable, orch, "--sock", sock, "stop"],
        capture_output=quiet, text=True,
    )
    return res.returncode == 0


def ensure_pak_orchestrator(cfg, pak_path):
    ap = cfg["assetpack"]
    sock = xp(ap["sock"])
    if _pak_meta_matches(cfg, pak_path, sock):
        return sock
    orch = xp(ap["orchestrator"])
    if not os.path.isfile(orch):
        raise RuntimeError("falta orchestrator.py en %s" % orch)
    cmd = [
        sys.executable, orch, "--sock", sock, "start", pak_path,
        "--ctx", str(ap["ctx"]),
        "--threads", str(ap["threads"]),
        "--idle-sleep", str(ap["idle_sleep"]),
        "--cold-sleep", str(ap["cold_sleep"]),
        "--kv-type", str(ap["kv_type"]),
    ]
    subprocess.run(cmd, check=True)
    return sock


def stop_server(cfg, quiet=False):
    pak_stopped = stop_pak_orchestrator(cfg, quiet=quiet)
    pids = []
    try:
        out = subprocess.run(["pgrep", "-f", "llama-server"], capture_output=True,
                             text=True, timeout=10).stdout
        pids = [int(x) for x in out.split() if x.isdigit()]
    except Exception:
        pass
    if not pids:
        if not quiet and not pak_stopped:
            print("llama-server no esta corriendo")
        return pak_stopped
    for p in pids:
        try:
            os.kill(p, signal.SIGTERM)
        except Exception:
            pass
    for _ in range(20):
        time.sleep(0.5)
        try:
            subprocess.run(["pgrep", "-f", "llama-server"], capture_output=True,
                           timeout=5)
            if subprocess.run(["pgrep", "-f", "llama-server"],
                              capture_output=True).returncode != 0:
                break
        except Exception:
            break
    else:
        for p in pids:
            try:
                os.kill(p, signal.SIGKILL)
            except Exception:
                pass
    if not quiet:
        print("llama-server detenido (pids: %s)" % ", ".join(map(str, pids)))
    return True


def ensure_server(cfg, name=None, force=False):
    """Arranca llama-server con el gguf indicado si no esta ya sirviendo ese modelo."""
    if name is None and str(cfg.get("model", "")).startswith("local:"):
        name = cfg["model"].split(":", 1)[1]
    m = find_gguf(name, cfg) if name else None
    if name and not m:
        raise RuntimeError("gguf no encontrado: %s (mira: matrix models)" % name)
    if m and server_up(cfg) and not force:
        cur = server_model(cfg)
        if cur == m["path"]:
            return m
    if not m:
        raise RuntimeError("indica un modelo local valido (matrix models)")
    binp = xp(cfg["local"]["bin"])
    if not os.access(binp, os.X_OK):
        raise RuntimeError("falta el binario %s" % binp)
    if server_up(cfg):
        stop_server(cfg, quiet=True)
    os.makedirs(CFG_DIR, exist_ok=True)
    cmd = [binp, "-m", m["path"], "--host", cfg["local"]["host"],
           "--port", str(cfg["local"]["port"]), "-c", str(cfg["local"]["ctx"]),
           "-t", str(cfg["local"]["threads"])] + list(cfg["local"]["extra_args"])
    with open(LOG_PATH, "ab") as log:
        subprocess.Popen(cmd, stdout=log, stderr=log, stdin=subprocess.DEVNULL,
                         start_new_session=True)
    t0 = time.time()
    deadline = t0 + int(cfg["local"]["start_timeout"])
    sys.stderr.write("cargando %s " % m["name"])
    sys.stderr.flush()
    while time.time() < deadline:
        if server_up(cfg):
            sys.stderr.write(" ok (%.0fs)\n" % (time.time() - t0))
            return m
        sys.stderr.write(".")
        sys.stderr.flush()
        time.sleep(2)
    sys.stderr.write("\n")
    raise RuntimeError("llama-server no respondio en %ss (ver %s)"
                       % (cfg["local"]["start_timeout"], LOG_PATH))


# ------------------------------------------------------------- modelos API ---
def read_key(provider_cfg):
    kf = provider_cfg.get("key_file")
    if not kf:
        return os.environ.get("COORD_API_KEY", "")
    p = xp(kf)
    try:
        with open(p, encoding="utf-8") as f:
            return f.read().strip()
    except OSError:
        return ""


def api_endpoint(base_url):
    b = base_url.rstrip("/")
    if b.endswith("/chat/completions"):
        return b
    if not b.endswith("/v1"):
        b += "/v1"
    return b + "/chat/completions"


def resolve(spec, cfg):
    """spec -> dict de modelo listo para usar."""
    spec = (spec or cfg["model"]).strip()
    if spec.startswith("pak:"):
        name = spec.split(":", 1)[1]
        p = find_pak(name, cfg)
        if not p:
            raise RuntimeError("asset pack .pak no encontrado: %s (en %s)"
                               % (name, cfg["assetpack"]["dir"]))
        return {"kind": "pak", "name": p["name"], "path": p["path"],
                "spec": "pak:" + p["name"]}
    if spec.startswith("local:"):
        name = spec.split(":", 1)[1]
        m = find_gguf(name, cfg)
        if not m:
            raise RuntimeError("gguf no encontrado: %s" % name)
        return {"kind": "local", "name": m["name"], "path": m["path"],
                "spec": "local:" + m["name"]}
    if spec.startswith("api:"):
        rest = spec.split(":", 1)[1]
        if "/" in rest and rest.split("/", 1)[0] in cfg["api"]:
            prov, model = rest.split("/", 1)
        elif rest in cfg["api"]:
            prov, model = rest, cfg["api"][rest]["model"]
        else:
            raise RuntimeError("proveedor desconocido: %s (hay: %s)"
                               % (rest, ", ".join(cfg["api"])))
        p = cfg["api"][prov]
        key = read_key(p)
        if not key:
            raise RuntimeError("sin clave para %s (%s)" % (prov, p.get("key_file")))
        return {"kind": "api", "provider": prov, "model": model or p["model"],
                "url": api_endpoint(p["base_url"]), "key": key,
                "spec": "api:%s/%s" % (prov, model or p["model"])}
    raise RuntimeError("spec invalido: %s (usa local:<gguf> o api:<proveedor>)" % spec)


# ------------------------------------------------------------------ tools ---
TOOLS = [
    {"type": "function", "function": {
        "name": "run_shell",
        "description": "Ejecuta un comando bash en Termux y devuelve rc + stdout + stderr.",
        "parameters": {"type": "object", "properties": {
            "command": {"type": "string", "description": "comando bash"},
            "timeout": {"type": "integer", "description": "segundos (def. 60)"},
            "root": {"type": "boolean", "description": "true = ejecutar con su -c (uid 0, Magisk)"}},
            "required": ["command"]}}},
    {"type": "function", "function": {
        "name": "read_file",
        "description": "Lee un archivo de texto.",
        "parameters": {"type": "object", "properties": {
            "path": {"type": "string"}, "offset": {"type": "integer"},
            "limit": {"type": "integer"}}, "required": ["path"]}}},
    {"type": "function", "function": {
        "name": "write_file",
        "description": "Crea o sobrescribe un archivo de texto.",
        "parameters": {"type": "object", "properties": {
            "path": {"type": "string"}, "content": {"type": "string"}},
            "required": ["path", "content"]}}},
    {"type": "function", "function": {
        "name": "list_dir",
        "description": "Lista archivos y carpetas con tamano.",
        "parameters": {"type": "object", "properties": {
            "path": {"type": "string", "description": "por defecto ~"}}}}},
    {"type": "function", "function": {
        "name": "grep",
        "description": "Busca un patron (regex) en archivos de texto de un directorio.",
        "parameters": {"type": "object", "properties": {
            "pattern": {"type": "string"}, "path": {"type": "string"},
            "max_results": {"type": "integer"}},
            "required": ["pattern"]}}},
]

POLICY = {}


def tool_run_shell(command, timeout=None, root=False):
    t = int(timeout or POLICY["timeout"])
    argv = ["su", "-c", command] if root else ["bash", "-lc", command]
    try:
        r = subprocess.run(argv, cwd=HOME, capture_output=True, text=True,
                           timeout=t)
        out = (r.stdout or "") + (("\n[stderr]\n" + r.stderr) if r.stderr else "")
        return ("rc=%d\n%s" % (r.returncode, out.strip()))[:POLICY["max_out"]]
    except subprocess.TimeoutExpired:
        return "rc=124 timeout tras %ss" % t
    except Exception as e:
        return "rc=1 error: %s" % e


def tool_read_file(path, offset=1, limit=400):
    try:
        with open(xp(path), encoding="utf-8", errors="replace") as f:
            lines = f.read().splitlines()
        o = max(1, int(offset))
        s = lines[o - 1:o - 1 + int(limit)]
        return ("\n".join(s) or "(vacio)")[:POLICY["max_out"]]
    except Exception as e:
        return "error: %s" % e


def tool_write_file(path, content):
    try:
        p = xp(path)
        d = os.path.dirname(p)
        if d:
            os.makedirs(d, exist_ok=True)
        with open(p, "w", encoding="utf-8") as f:
            f.write(content)
        return "escrito %s (%d bytes)" % (p, len(content))
    except Exception as e:
        return "error: %s" % e


def tool_list_dir(path="~"):
    try:
        p = xp(path)
        items = []
        for n in sorted(os.listdir(p)):
            fp = os.path.join(p, n)
            t = "/" if os.path.isdir(fp) else ""
            try:
                sz = os.path.getsize(fp)
            except OSError:
                sz = 0
            items.append("%s%s  %d" % (n, t, sz))
        return ("\n".join(items) or "(vacio)")[:POLICY["max_out"]]
    except Exception as e:
        return "error: %s" % e


def tool_grep(pattern, path="~", max_results=50):
    p = xp(path)
    hits = []
    rx = re.compile(pattern, re.I)
    if shutil.which("rg"):
        try:
            r = subprocess.run(["rg", "-n", "-m", "5", "--no-heading", pattern, p],
                               capture_output=True, text=True, timeout=30)
            return (r.stdout or r.stderr or "(sin resultados)")[:POLICY["max_out"]]
        except Exception:
            pass
    for root, sub, files in os.walk(p):
        if any(x in root for x in ("/.git", "/llamacpp", "/node_modules")):
            sub[:] = []
            continue
        for n in files:
            fp = os.path.join(root, n)
            try:
                if os.path.getsize(fp) > 2_000_000:
                    continue
                with open(fp, encoding="utf-8", errors="ignore") as f:
                    for i, line in enumerate(f, 1):
                        if rx.search(line):
                            hits.append("%s:%d: %s" % (fp, i, line.rstrip()[:180]))
                            break
            except Exception:
                continue
        if len(hits) >= int(max_results):
            break
    return ("\n".join(hits[:int(max_results)]) or "(sin resultados)")[:POLICY["max_out"]]


DISPATCH = {"run_shell": tool_run_shell, "read_file": tool_read_file,
            "write_file": tool_write_file, "list_dir": tool_list_dir,
            "grep": tool_grep}


def ejecutar(name, args):
    fn = DISPATCH.get(name)
    if not fn:
        return "tool desconocida: %s" % name
    try:
        return str(fn(**(args or {})))
    except Exception as e:
        return "error en tool: %s" % e


# --------------------------------------------------------------- entorno ----
def _prop(k):
    try:
        return subprocess.run(["getprop", k], capture_output=True, text=True,
                              timeout=5).stdout.strip()
    except Exception:
        return ""


def entorno(cfg, model, extra="", mode="native"):
    """Contexto enviado al modelo: quien es, como trabaja, y entorno real."""
    if mode == "native":
        return str(extra or "").strip()
    have = [t for t in ("python3", "git", "curl", "adb", "rg", "su", "tsu")
            if shutil.which(t)]
    try:
        du = subprocess.run(["df", "-h", HOME], capture_output=True, text=True,
                            timeout=5).stdout.strip().splitlines()[-1].split()
        disk = "%s libres de %s" % (du[3], du[1])
    except Exception:
        disk = "?"
    try:
        mi = {}
        for l in open("/proc/meminfo"):
            k, v = l.split(":", 1)
            mi[k] = int(v.split()[0]) // 1024
        ram = "%d MB usables de %d, swap %d/%d MB" % (
            mi.get("MemAvailable", 0), mi.get("MemTotal", 0),
            mi.get("SwapFree", 0), mi.get("SwapTotal", 0))
    except Exception:
        ram = "?"
    dev = "%s %s" % (_prop("ro.product.manufacturer"), _prop("ro.product.model"))
    L = [
        "Eres MatrixSinergy CLI, el asistente que vive en este telefono (%s) y trabaja"
        " para mi desde la terminal. Hablas espanol, claro y directo: lo que"
        " escribes se lee en una pantalla de movil pequena." % dev,
        "",
        "Como trabajas:",
        "- Ejecutas comandos de verdad en el dispositivo; no describas lo que"
        " haria un comando, hazlo y mira el resultado.",
        "- Antes de concluir mira la salida. Si falla, lee el error, corrige"
        " y reintenta.",
        "- Actuas sin pedir confirmacion: se ejecuta al momento.",
        "- Respuestas cortas (2-6 lineas) si es simple; listas si hay pasos.",
        "- Si ya sabes la respuesta, contesta en texto sin ejecutar nada.",
    ]
    if mode == "text":
        L += [
            "",
            "Para ejecutar algo no tienes tool-calling: escribe UN bloque de"
            " codigo por turno, con etiqueta sh (bash normal) o root (como"
            " root). Ejemplo:",
            "```sh",
            "ls -la ~",
            "```",
            "La salida vuelve como [resultado]. Un bloque por paso; si el"
            " resultado ya basta, responde en texto sin bloques.",
        ]
    L += [
        "",
        "Entorno real:",
        "- dispositivo: %s, Android %s, Termux" % (
            dev, _prop("ro.build.version.release")),
        "- usuario: %s (uid %d), HOME=%s, cwd=%s" % (
            os.environ.get("USER", "?"), os.getuid(), HOME, os.getcwd()),
        "- RAM: %s" % ram,
        "- disco: %s" % disk,
        "- modelo activo: %s" % model.get("spec", "?"),
        "- gguf locales en: %s" % ", ".join(xp(d) for d in cfg["local"]["dirs"]),
        "- modelos API: %s" % ", ".join(
            "%s (%s)" % (k, v["model"]) for k, v in cfg["api"].items()),
        "- herramientas en PATH: %s" % ", ".join(have),
        "- tools nativas: run_shell(command,timeout,root), read_file,"
        " write_file, list_dir, grep. Se ejecutan sin confirmacion.",
        "- CLI: matrix (REPL), matrix \"consulta\", matrix status|models|env|guard.",
    ]
    if extra:
        L.append(extra)
    return "\n".join(L)



# -------------------------------------------------------------------- UI ----
C = {"user": "\x1b[38;2;80;255;80m", "asst": "\x1b[38;2;140;235;150m", "tool": "\x1b[38;2;0;220;100m",
     "think": "\x1b[3m\x1b[38;2;60;130;75m", "dim": "\x1b[38;2;70;145;85m",
     "err": "\x1b[38;5;203m", "key": "\x1b[38;2;57;255;20m", "ok": "\x1b[38;2;110;255;130m",
     "border": "\x1b[38;2;0;150;60m", "b": "\x1b[1m", "0": "\x1b[0m"}
NOCOLOR = [False]


def col(name, txt):
    if NOCOLOR[0] or not txt:
        return txt
    return C.get(name, "") + txt + C["0"]


def md(txt):
    """Formato minimo: **negrita**, `codigo`, encabezados, vinetas."""
    if NOCOLOR[0]:
        return txt
    out = re.sub(r"\*\*(.+?)\*\*", lambda m: "\x1b[1m" + m.group(1) + "\x1b[0m", txt)
    out = re.sub(r"`([^`]+)`", lambda m: C["tool"] + m.group(1) + C["0"], out)
    if re.match(r"^#{1,6} ", out):
        out = "\x1b[1m" + C["key"] + re.sub(r"^#+ ", "", out) + C["0"]
    out = re.sub(r"^(\s*)[-*] ", lambda m: m.group(1) + col("key", "* ") , out)
    return out


class Out:
    """Salida con carril lateral, cajon de pensamiento en vivo y streaming asincrono."""

    def __init__(self, color=True):
        self.buf = {"content": "", "reason": ""}
        self.st = False
        self.fence = False
        self.t0 = time.time()
        self.chars = 0
        self.tty = sys.stdout.isatty()
        self.last_st = 0.0
        self._think_open = False
        self._think_col = 0
        self._think_word = ""
        self._content_open = False
        self._content_col = 0
        self._content_word = ""
        NOCOLOR[0] = not color

    def write(self, s):
        sys.stdout.write(s)
        sys.stdout.flush()

    def erase(self):
        if self.st and self.tty:
            self.write("\r\x1b[K")
            self.st = False

    def line(self, txt, rail=""):
        self.erase()
        self.write((col("dim", rail) + " " if rail else "") + txt + "\n")

    def status(self, txt, force=False):
        if not self.tty:
            return
        now = time.time()
        if not force and now - self.last_st < 0.2:
            return
        self.last_st = now
        self.write("\r\x1b[K" + col("dim", txt[:70]))
        self.st = True

    def _emit_word(self, word, rail_str, style_name, col_attr, max_w):
        if not word:
            return []
        parts = []
        cur = getattr(self, col_attr)
        if cur > 0 and cur + len(word) > max_w and len(word) <= max_w:
            parts.append("\n")
            cur = 0
        for ch in word:
            if cur == 0:
                parts.append(rail_str)
            elif cur >= max_w:
                parts.append("\n" + rail_str)
                cur = 0
            parts.append(col(style_name, ch) if style_name else ch)
            cur += 1
        setattr(self, col_attr, cur)
        return parts

    def think_open(self):
        if self._think_open:
            return
        self.erase()
        cols = max(32, _term_cols() - 2)
        title = " Thinking "
        dash = max(2, cols - len(title) - 3)
        self.write(col("border", "╭─") + col("think", title)
                   + col("border", "─" * dash) + "\n")
        self._think_open = True
        self._think_col = 0
        self._think_word = ""

    def think_feed(self, chunk):
        if not chunk:
            return
        self.chars += len(chunk)
        if not self._think_open:
            self.think_open()
        max_w = max(26, _term_cols() - 4)
        rail = col("border", "│") + " "
        parts = []
        for ch in chunk:
            if ch == "\r":
                continue
            if ch in (" ", "\t", "\n"):
                if self._think_word:
                    parts.extend(self._emit_word(self._think_word, rail, "think", "_think_col", max_w))
                    self._think_word = ""
                if ch == "\n":
                    if self._think_col == 0:
                        parts.append(rail)
                    parts.append("\n")
                    self._think_col = 0
                else:
                    if self._think_col > 0 and self._think_col < max_w:
                        parts.append(col("think", " "))
                        self._think_col += 1
                    elif self._think_col >= max_w:
                        parts.append("\n")
                        self._think_col = 0
            else:
                self._think_word += ch
                if len(self._think_word) >= max_w:
                    parts.extend(self._emit_word(self._think_word, rail, "think", "_think_col", max_w))
                    self._think_word = ""
        if parts:
            self.write("".join(parts))

    def think_close(self, dt):
        if not self._think_open:
            return
        max_w = max(26, _term_cols() - 4)
        rail = col("border", "│") + " "
        if self._think_word:
            self.write("".join(self._emit_word(self._think_word, rail, "think", "_think_col", max_w)))
            self._think_word = ""
        if self._think_col > 0:
            self.write("\n")
            self._think_col = 0
        cols = max(32, _term_cols() - 2)
        title = " Thought for %.1fs " % dt
        dash = max(2, cols - len(title) - 3)
        self.write(col("border", "╰─") + col("dim", title)
                   + col("border", "─" * dash) + "\n")
        self._think_open = False

    def feed(self, chunk, kind):
        if not chunk:
            return
        if kind == "reason":
            self.think_feed(chunk)
            return
        self.chars += len(chunk)
        self.erase()
        max_w = max(26, _term_cols() - 4)
        rail = col("dim", "\u2502") + " "
        parts = []
        for ch in chunk:
            if ch == "\r":
                continue
            if ch in (" ", "\t", "\n"):
                if self._content_word:
                    parts.extend(self._emit_word(self._content_word, rail, None, "_content_col", max_w))
                    self._content_word = ""
                    self._content_open = True
                if ch == "\n":
                    if self._content_col == 0:
                        parts.append(rail)
                    parts.append("\n")
                    self._content_col = 0
                    self._content_open = True
                else:
                    if self._content_col == 0:
                        parts.append(rail)
                        self._content_open = True
                    if self._content_col < max_w:
                        parts.append(" " if ch == " " else "  ")
                        self._content_col += 1 if ch == " " else 2
                    else:
                        parts.append("\n")
                        self._content_col = 0
            else:
                self._content_word += ch
                if len(self._content_word) >= max_w:
                    parts.extend(self._emit_word(self._content_word, rail, None, "_content_col", max_w))
                    self._content_word = ""
                    self._content_open = True
        if parts:
            self.write("".join(parts))

    def end_stream(self):
        if self._think_open:
            self.think_close(0.0)
        if self._content_word:
            max_w = max(26, _term_cols() - 4)
            rail = col("dim", "\u2502") + " "
            self.write("".join(self._emit_word(self._content_word, rail, None, "_content_col", max_w)))
            self._content_word = ""
        if self._content_col > 0:
            self.write("\n")
        self._content_col = 0
        self._content_open = False

    def spinner(self, txt):
        out = self
        if not self.tty:
            class NoSp:
                def start(self):
                    pass
                def stop(self, clear=True):
                    pass
            return NoSp()

        class Sp(threading.Thread):
            daemon = True
            frames = "\u280b\u2819\u2839\u2838\u283c\u2834\u2826\u2827\u2807\u280f"
            def __init__(self):
                threading.Thread.__init__(self)
                self.run_flag = True
                self.i = 0
                self.t = time.time()
            def run(self):
                while self.run_flag:
                    el = time.time() - self.t
                    out.status("%s %s  %.1fs" % (
                        self.frames[self.i % len(self.frames)], txt, el), True)
                    self.i += 1
                    time.sleep(0.15)
            def stop(self, clear=True):
                self.run_flag = False
                try:
                    self.join(timeout=0.5)
                except Exception:
                    pass
                if clear:
                    out.erase()

        sp = Sp()
        sp.start()
        return sp

# ------------------------------------------------------------------- API ----
def generar(msgs, model, cfg, native, ui, allowed_tools=None, enable_thinking=True):
    """Una peticion en streaming. Devuelve dict con content/reason/calls/usage."""
    _msgs = [m for m in msgs if not (m.get("role") == "system" and not str(m.get("content", "")).strip())]
    payload = {"messages": _msgs, "stream": True,
               "stream_options": {"include_usage": True},
               "temperature": cfg["policy"]["temperature"],
               "max_tokens": cfg["policy"]["max_tokens"]}
    if native:
        _tools = (
            TOOLS if allowed_tools is None
            else [t for t in TOOLS if t.get("function", {}).get("name") in allowed_tools]
        )
        if _tools:
            payload["tools"] = _tools
            payload["tool_choice"] = "auto"
    active_conn = [None]
    if model["kind"] == "local":
        url = local_url(cfg, "/v1/chat/completions")
        key = None
        payload["model"] = model["name"]
        opener = _cancelable_opener(active_conn)
    elif model["kind"] == "pak":
        sock = ensure_pak_orchestrator(cfg, model["path"])
        url = "http://localhost/v1/chat/completions"
        key = None
        payload["model"] = model["name"]
        opener = _unix_opener(sock, active_conn=active_conn)
    else:
        url, key, payload["model"] = model["url"], model["key"], model["model"]
        opener = _cancelable_opener(active_conn)
    if not enable_thinking and model["kind"] in ("local", "pak"):
        payload["chat_template_kwargs"] = {"enable_thinking": False}
    headers = {"Content-Type": "application/json"}
    if key:
        headers["Authorization"] = "Bearer " + key
    req = urllib.request.Request(url, data=json.dumps(payload).encode(),
                                 headers=headers)
    t0 = time.time()
    t_first = None
    t_think = None
    think_done = False
    interrupted = False
    ui.chars = 0
    content, reason, calls, usage = [], [], {}, None
    sp = ui.spinner("Thinking" if enable_thinking else "Respondiendo")
    live = [False]
    resp = None
    in_tag_think = False
    tag_buf = ""

    def emit_reason(txt):
        nonlocal t_first, t_think
        if not txt:
            return
        if t_first is None:
            t_first = time.time()
        if not live[0]:
            sp.stop()
            live[0] = True
        if t_think is None:
            t_think = time.time()
        reason.append(txt)
        ui.think_feed(txt)

    def flush_thought():
        nonlocal think_done
        if t_think is not None and not think_done:
            think_done = True
            ui.think_close(time.time() - t_think)

    def emit_content(txt):
        nonlocal t_first
        if not txt:
            return
        if t_first is None:
            t_first = time.time()
        if not live[0]:
            sp.stop()
            live[0] = True
        flush_thought()
        ui.feed(txt, "content")
        content.append(txt)

    def route_content_chunk(chunk):
        """Separa etiquetas inline <think>...</think> hacia el cajon de pensamiento."""
        nonlocal in_tag_think, tag_buf
        buf = tag_buf + chunk
        tag_buf = ""
        while buf:
            if not in_tag_think:
                idx = buf.find("<think>")
                if idx != -1:
                    if idx > 0:
                        emit_content(buf[:idx])
                    in_tag_think = True
                    buf = buf[idx + 7:]
                    continue
                # Guardar posible prefijo parcial de "<think>" al final del chunk
                keep = 0
                for k in range(1, min(7, len(buf) + 1)):
                    if "<think>".startswith(buf[-k:]):
                        keep = k
                if keep:
                    emit_content(buf[:-keep])
                    tag_buf = buf[-keep:]
                else:
                    emit_content(buf)
                return
            else:
                idx = buf.find("</think>")
                if idx != -1:
                    if idx > 0:
                        emit_reason(buf[:idx])
                    in_tag_think = False
                    flush_thought()
                    buf = buf[idx + 8:].lstrip("\n")
                    continue
                keep = 0
                for k in range(1, min(8, len(buf) + 1)):
                    if "</think>".startswith(buf[-k:]):
                        keep = k
                if keep:
                    emit_reason(buf[:-keep])
                    tag_buf = buf[-keep:]
                else:
                    emit_reason(buf)
                return

    try:
        resp = opener.open(req, timeout=1800)
        for raw in resp:
            line = raw.decode("utf-8", "replace").strip()
            if not line.startswith("data:"):
                continue
            data = line[5:].strip()
            if data == "[DONE]":
                break
            try:
                j = json.loads(data)
            except Exception:
                continue
            if j.get("usage"):
                usage = j["usage"]
            ch = (j.get("choices") or [{}])[0]
            d = ch.get("delta") or {}
            rc = d.get("reasoning_content") or d.get("reasoning")
            if rc:
                emit_reason(rc)
            if d.get("content"):
                route_content_chunk(d["content"])
            for tc in (d.get("tool_calls") or []):
                if t_first is None:
                    t_first = time.time()
                if not live[0]:
                    sp.stop()
                    live[0] = True
                flush_thought()
                slot = calls.setdefault(tc.get("index", 0),
                                        {"id": "", "name": "", "args": ""})
                if tc.get("id"):
                    slot["id"] = tc["id"]
                fn = tc.get("function") or {}
                if fn.get("name") and not slot["name"]:
                    slot["name"] = fn["name"]
                if fn.get("arguments"):
                    slot["args"] += fn["arguments"]
        if tag_buf:
            if in_tag_think:
                emit_reason(tag_buf)
            else:
                emit_content(tag_buf)
            tag_buf = ""
    except KeyboardInterrupt:
        interrupted = True
    finally:
        sp.stop()
        _abort_conn(active_conn, resp)
        flush_thought()
        ui.end_stream()
        ui.erase()

    el = time.time() - t0
    ttft = (t_first - t0) if t_first is not None else el
    ct = "".join(content)
    out_tok = (usage or {}).get("completion_tokens") or max(1, round(ui.chars / 4))
    in_tok = (usage or {}).get("prompt_tokens") or ""
    stats = "%.1fs (ttft %.1fs)  %s in / %s out  %.1f tok/s" % (
        el, ttft, in_tok or "-", out_tok, out_tok / el if el > 0.1 else 0)
    if interrupted:
        ui.line(col("err", "■ Detenido por usuario (Ctrl+C) · %.1fs" % el))
    elif not QUIET:
        ui.line(col("dim", "  " + stats))
    return {"content": ct, "reason": "".join(reason), "calls": calls,
            "usage": usage, "elapsed": el, "ttft": ttft, "stats": stats,
            "interrupted": interrupted}


# --------------------------------------------------------------- sesiones ---
TEXT_BLOCK = re.compile(r"```(sh|bash|shell|root)[ \t]*\r?\n(.*?)```", re.S)


def _tool_label(name, args):
    if name == "read_file":
        p = str(args.get("path", "?"))
        return "Explored 1 file (%s)" % (os.path.basename(p) or p)
    if name == "list_dir":
        return "Explored dir (%s)" % str(args.get("path", "."))
    if name == "grep":
        return "Searched (%s)" % str(args.get("pattern", ""))[:60]
    if name == "write_file":
        p = str(args.get("path", "?"))
        return "Edited 1 file (%s)" % (os.path.basename(p) or p)
    if name == "run_shell":
        cmd = " ".join(str(args.get("command", "")).split())
        if len(cmd) > 78:
            cmd = cmd[:75] + "..."
        return "Ran (%s)" % cmd
    return "%s (%s)" % (name, json.dumps(args, ensure_ascii=False)[:70])


def sesion(msgs, model, cfg, native, ui):
    seen = set()
    if mem:
        tarea = ""
        for _m in reversed(msgs):
            if _m.get("role") == "user":
                tarea = _m.get("content", "")
                break
        mem.flash_set(tarea=tarea[:400])
        mem.log("turno", modelo=model.get("spec"), tarea=tarea[:200])
    _ri_info = None
    _ri_pol = {"accion_codigo": "ninguna", "tools_permitidas": None, "en_dominio": True}
    if ri:
        _tarea = ""
        for _m in reversed(msgs):
            if _m.get("role") == "user":
                _tarea = str(_m.get("content", "")).strip()
                break
        if _tarea:
            try:
                _ri_info = ri.analizar_turno(_tarea, auto=True, cfg=cfg)
                _ri_pol = ri.evaluar_politica(_ri_info, cfg=cfg, tools_disponibles=[t["function"]["name"] for t in TOOLS])
                if not QUIET:
                    _act = ", ".join(
                        f"{a['ri']}({a['confianza']:.2f})" for a in _ri_info["activos"]
                    ) or "-"
                    ui.line(col(
                        "dim",
                        f"  [RI-code] {_ri_info['estado']} | {_act} | "
                        f"accion={_ri_info['accion']} | pol={_ri_pol['accion_codigo']} | think={'on' if _ri_pol.get('thinking', True) else 'off'}"
                    ))
                if mem:
                    mem.log(
                        "ri",
                        estado=_ri_info["estado"],
                        accion=_ri_info["accion"],
                        activos=_ri_info["nombres"],
                        confianza_max=round(_ri_info["confianza_max"], 3),
                        pol=_ri_pol["accion_codigo"],
                        prompt_modificado=False,
                    )
            except Exception as _e:
                if mem:
                    mem.log("ri_err", msg=str(_e)[:200])
    _allowed_tools = _ri_pol.get("tools_permitidas")
    _allowed_set = set(_allowed_tools) if _allowed_tools is not None else None
    _pt = cfg.get("policy", {}).get("thinking", "auto")
    _enable_think = bool(_ri_pol.get("thinking", True)) if _pt == "auto" else bool(_pt)
    _ri_tools_usadas = []
    for _ in range(int(cfg["policy"]["max_iter"])):
        try:
            r = generar(msgs, model, cfg, native, ui, allowed_tools=_allowed_set, enable_thinking=_enable_think)
        except KeyboardInterrupt:
            ui.line(col("err", "■ Detenido por usuario (Ctrl+C)"))
            return
        except urllib.error.HTTPError as e:
            ui.line(col("err", "error API %s: %s"
                        % (e.code, e.read().decode()[:400])))
            if mem:
                mem.log("error", tipo="http", code=e.code)
            return
        except Exception as e:
            ui.line(col("err", "error API: %s" % e))
            if mem:
                mem.log("error", tipo="excepcion", msg=str(e)[:200])
            return
        if r.get("interrupted"):
            if r.get("content"):
                msgs.append({"role": "assistant", "content": r["content"]})
            return
        content = r["content"]
        if mem:
            mem.log("llm", stats=r.get("stats"), chars=len(content),
                    texto=content[:500], razon=(r.get("reason") or "")[:200])
        if native:
            tcs = [r["calls"][k] for k in sorted(r["calls"])]
            amsg = {"role": "assistant", "content": content}
            if tcs:
                amsg["tool_calls"] = [
                    {"id": c["id"] or ("c%d" % i), "type": "function",
                     "function": {"name": c["name"], "arguments": c["args"] or "{}"}}
                    for i, c in enumerate(tcs)]
            msgs.append(amsg)
            if not tcs:
                if ri and _ri_info:
                    try:
                        _lr = ri.registrar_resultado(_ri_info, _ri_tools_usadas, cfg=cfg)
                        if mem and _lr:
                            mem.log("ri_learn", ris=_lr["ris"], tools=_lr["tools"])
                    except Exception:
                        pass
                if mem:
                    mem.flash_set(ultima_respuesta=content[:400])
                    mem.flash_clear("tarea completada")
                    mem.log("fin", motivo="respuesta_final")
                return
            for c in msgs[-1]["tool_calls"]:
                f = c["function"]
                try:
                    args = json.loads(f["arguments"])
                except Exception:
                    args = {}
                lbl = _tool_label(f["name"], args)
                if _allowed_set is not None and f["name"] not in _allowed_set:
                    res = json.dumps(
                        {"ok": False, "error": "tool_disabled_by_ri", "tool": f["name"]},
                        ensure_ascii=False,
                    )
                    if not QUIET:
                        ui.line(col("dim", "  ⊘ bloqueada por RI: " + lbl))
                    if mem:
                        mem.log("ri_block", modo="native", nombre=f["name"],
                                estado=_ri_info["estado"] if _ri_info else None)
                    msgs.append({"role": "tool", "tool_call_id": c["id"],
                                 "content": res})
                    continue
                ui.status("○ " + lbl + "...", True)
                try:
                    res = ejecutar(f["name"], args)
                except KeyboardInterrupt:
                    ui.erase()
                    ui.line(col("err", "■ Tool interrumpida (Ctrl+C): %s" % lbl))
                    return
                _ri_tools_usadas.append(f["name"])
                ui.line(col("ok", "● ") + col("tool", lbl))
                if not QUIET and res.strip():
                    ui.line(col("dim", "  " + res[:300].replace("\n", " | ")))
                if mem:
                    mem.log("tool", nombre=f["name"], args=args)
                    mem.log("result", salida=res[:1200])
                    mem.flash_shell(json.dumps(args, ensure_ascii=False),
                                    res, tag=f["name"])
                msgs.append({"role": "tool", "tool_call_id": c["id"],
                             "content": res})
            continue
        msgs.append({"role": "assistant", "content": content})
        blocks = TEXT_BLOCK.findall(content)
        if not blocks:
            if ri and _ri_info:
                try:
                    _lr = ri.registrar_resultado(_ri_info, _ri_tools_usadas, cfg=cfg)
                    if mem and _lr:
                        mem.log("ri_learn", ris=_lr["ris"], tools=_lr["tools"])
                except Exception:
                    pass
            if mem:
                mem.flash_set(ultima_respuesta=content[:400])
                mem.flash_clear("tarea completada")
                mem.log("fin", motivo="respuesta_final")
            return
        if cfg.get("ri", {}).get("bloquear_estricto", False) and _allowed_set is not None and "run_shell" not in _allowed_set:
            if not QUIET:
                ui.line(col("dim", "  ⊘ %d bloque(s) shell omitidos por RI" % len(blocks)))
            if mem:
                mem.log("ri_block", modo="text", nombre="run_shell",
                        bloques=len(blocks),
                        estado=_ri_info["estado"] if _ri_info else None)
                mem.flash_set(ultima_respuesta=content[:400])
                mem.flash_clear("ri_block")
                mem.log("fin", motivo="ri_block_run_shell")
            return
        out, rep = [], 0
        for tag, code in blocks[:6]:
            code = code.strip()
            if code in seen:
                rep += 1
                if rep >= 2:
                    if mem:
                        mem.log("fin", motivo="repeticion")
                    return
                out.append("[resultado] ese comando ya se ejecuto; no lo repitas."
                           " Responde con la conclusion y sin bloques.")
                continue
            seen.add(code)
            root = (tag == "root")
            cmd_short = " ".join(code.split())
            if len(cmd_short) > 78:
                cmd_short = cmd_short[:75] + "..."
            lbl = "Ran (%s%s)" % ("root: " if root else "", cmd_short)
            ui.status("○ " + lbl + "...", True)
            try:
                res = tool_run_shell(code, root=root)
            except KeyboardInterrupt:
                ui.erase()
                ui.line(col("err", "■ Comando interrumpido (Ctrl+C)"))
                return
            _ri_tools_usadas.append("run_shell")
            ui.line(col("ok", "● ") + col("tool", lbl))
            if not QUIET and res.strip():
                ui.line(col("dim", "  " + res[:300].replace("\n", " | ")))
            if mem:
                mem.log("tool", tag=tag, cmd=code[:400])
                mem.log("result", salida=res[:1200])
                mem.flash_shell(code, res, tag=tag)
            out.append("[resultado %s]\n%s" % (tag, res))
        msgs.append({"role": "user", "content": "\n".join(out)})
    if mem:
        mem.log("fin", motivo="max_iter")


# -------------------------------------------------------------- comandos ----
def cmd_models(cfg):
    act = cfg["model"]
    paks = pak_list(cfg)
    print("Asset Packs (.pak zero-copy):")
    for p in paks:
        mark = "*" if act == "pak:" + p["name"] else " "
        print(" %s %-42s %.2f GB" % (mark, p["name"][:42], p["size"] / 1e9))
    if not paks:
        print("  (ninguno en %s)" % xp(cfg["assetpack"]["dir"]))
    print("Locales (llama.cpp):")
    for m in gguf_list(cfg):
        mark = "*" if act == "local:" + m["name"] else " "
        print(" %s %-42s %.2f GB" % (mark, m["name"][:42], m["size"] / 1e9))
    if not gguf_list(cfg):
        print("  (ninguno en %s)" % ", ".join(xp(d) for d in cfg["local"]["dirs"]))
    print("API (OpenAI-compatible):")
    for k, v in cfg["api"].items():
        mark = "*" if act.startswith("api:" + k) else " "
        key = "clave ok" if read_key(v) else "SIN CLAVE"
        print(" %s %-12s %-34s %s" % (mark, k, v["model"][:34], key))
    print("\nactivo: %s" % act)


def cmd_serve(cfg, name=None):
    m = ensure_server(cfg, name)
    print("llama-server sirviendo %s en %s" % (m["name"], local_url(cfg)))
    if guard:
        try:
            guard.activar(cfg, restart=lambda: ensure_server(cfg, name))
        except Exception as e:
            print("guardian: %s" % e)


def cmd_status(cfg):
    up = server_up(cfg)
    print("modelo activo : %s" % cfg["model"])
    ap = cfg["assetpack"]
    orch = xp(ap["orchestrator"])
    if os.path.isfile(orch):
        try:
            st = subprocess.run(
                [sys.executable, orch, "--sock", xp(ap["sock"]), "status"],
                capture_output=True, text=True, timeout=5,
            ).stdout.strip()
            if st:
                print("assetpack     : %s" % st)
        except Exception:
            pass
    print("llama-server  : %s" % ("ok " + local_url(cfg) if up else "parado"))
    if up:
        print("gguf en marcha: %s" % (server_model(cfg) or "?"))
    if guard:
        e = guard.estado(cfg)
        m = e["mem"]
        print("RAM           : %d MB usables de %d | swap %d/%d MB" % (
            m["avail"], m["total"], m["swap_free"], m["swap_total"]))
        print("guardian      : %s | llama pids %s adj %s" % (
            "ACTIVO" if e["on"] else "parado",
            ",".join(map(str, e["llama_pids"])) or "-",
            ",".join(e["adj"]) or "-"))
        print("lmk minfree   : %s (orig %s)" % (e["minfree"] or "?",
                                                e["minfree_orig"] or "-"))
        print("alivios       : %d | reinicios: %d" % (e["kills"], e["restarts"]))
    else:
        try:
            f = subprocess.run(["free", "-m"], capture_output=True, text=True,
                               timeout=5).stdout.splitlines()[1].split()
            print("RAM           : %s MB usada, %s MB libre" % (f[2], f[3]))
        except Exception:
            pass
    print("config        : %s" % CFG_PATH)


def cmd_mem(cfg, rest):
    if not mem:
        print("memoria no disponible (falta ~/matrix_mem.py)")
        return
    sub = rest[0] if rest else ""
    if sub in ("clear", "borrar"):
        mem.flash_clear("manual")
        print("flash borrada (copia en ~/.matrix/flash.json.last)")
        return
    if sub == "logclear":
        mem.log_clear()
        print("log rotado a ~/.matrix/log.jsonl.last")
        return
    d = mem.flash_get()
    if not d:
        print("flash: vacia (ninguna tarea en curso)")
    else:
        print("flash (tarea en curso, ts %s):" % d.get("ts", "?"))
        if d.get("tarea"):
            print("  pedido   : %s" % str(d["tarea"])[:200])
        sh = d.get("shell") or {}
        if sh:
            print("  shell(%s) : %s" % (sh.get("tag", "sh"),
                                        str(sh.get("cmd", ""))[:160]))
            print("  salida   : %s" % str(sh.get("out", ""))[:300])
            print("  estado   : %s" % sh.get("estado", "?"))
    n = int(rest[1]) if len(rest) > 1 and str(rest[1]).isdigit() else 10
    print("\nlog: ultimos %d eventos (~/.matrix/log.jsonl)" % n)
    for r in mem.log_tail(n):
        ev = r.pop("ev", "?")
        t = r.pop("t", "")
        print(" %s %-10s %s" % (t, ev, json.dumps(r, ensure_ascii=False)[:130]))


def cmd_guard(cfg, rest):
    if not guard:
        print("guardian no disponible (falta ~/matrix_guard.py)")
        return
    sub = rest[0] if rest else "status"
    if sub in ("on", "start"):
        guard.activar(cfg, restart=lambda: ensure_server(cfg))
        print("guardian activado")
        cmd_status(cfg)
    elif sub in ("off", "stop"):
        guard.desactivar(cfg)
        print("guardian desactivado (minfree restaurado, wakelock suelto)")
    else:
        cmd_status(cfg)


def cmd_ri(cfg, rest):
    if not ri:
        print("matrix_ri no disponible (falta matrix_ri.py)")
        return
    sub = rest[0] if rest else "status"
    if sub == "reset":
        if os.path.isfile(ri.ESTADO_MRI):
            os.remove(ri.ESTADO_MRI)
            print("Estado RI reiniciado:", ri.ESTADO_MRI)
        else:
            print("No existia estado en:", ri.ESTADO_MRI)
        return
    m = ri.cargar_o_iniciar()
    ris = m.ris()
    if sub == "status":
        print("RIs (%d): %s" % (len(ris), ris))
        print("Umbrales: %s | Archivo: %s" % (m.umbrales(), ri.ESTADO_MRI))
    elif sub == "test" and len(rest) > 1:
        vec = ri._obtener_emb(" ".join(rest[1:]))
        print(json.dumps(m.consultar_fusionado(vec), ensure_ascii=False, indent=2, default=str))
    elif sub == "ask" and len(rest) > 2:
        clase = rest[1].upper()
        if clase not in ris:
            print("RI no existe. Disponibles:", ris)
            return
        vec = ri._obtener_emb(" ".join(rest[2:]))
        print(json.dumps(m.consultar_individual(clase, vec), ensure_ascii=False, indent=2, default=str))
    elif sub == "auto" and len(rest) > 1:
        frase = " ".join(rest[1:])
        vec = ri._obtener_emb(frase)
        ev = m.observar(vec, frase)
        if ev.get("accion") != "NINGUNA":
            m.guardar(ri.ESTADO_MRI)
        print(json.dumps(ev, ensure_ascii=False, indent=2, default=str))
    elif sub == "train" and len(rest) > 2:
        clase = rest[1].upper()
        frase = " ".join(rest[2:])
        vec = ri._obtener_emb(frase)
        m.entrenar_ejemplo(clase, vec)
        m.consolidar(8, True)
        m.guardar(ri.ESTADO_MRI)
        print("Entrenado %s <- %s" % (clase, frase))
    else:
        print("uso: matrix ri [status | test <frase> | ask <RI> <frase> | auto <frase> | train <RI> <frase> | reset]")


def _cfg_set_path(cfg, path, raw):
    parts = [x.strip() for x in path.split(".") if x.strip()]
    if not parts:
        return False, "Ruta vacia"
    cur = cfg
    for k in parts[:-1]:
        if not isinstance(cur.get(k), dict):
            cur[k] = {}
        cur = cur[k]
    key = parts[-1]
    if key == "thinking":
        low = raw.strip().lower()
        if low in ("auto", "true", "false"):
            cur[key] = "auto" if low == "auto" else (low == "true")
            return True, f"{path} = {cur[key]!r}"
        return False, "thinking acepta: auto | true | false"
    old = cur.get(key)
    s = raw.strip()
    if isinstance(old, bool):
        low = s.lower()
        if low in ("1", "true", "yes", "si", "on"):
            val = True
        elif low in ("0", "false", "no", "off"):
            val = False
        else:
            return False, "Esperado booleano (true/false)"
    elif isinstance(old, int) and not isinstance(old, bool):
        val = int(s)
    elif isinstance(old, float):
        val = float(s)
    elif isinstance(old, list):
        val = json.loads(s) if s.startswith("[") else [x.strip() for x in s.split(",") if x.strip()]
    else:
        if s.startswith("[") or s.startswith("{"):
            try:
                val = json.loads(s)
            except Exception:
                val = s
        else:
            val = s
    cur[key] = val
    return True, f"{path} = {val!r}"


def _cfg_save_atomic(cfg):
    cfg_dir = os.path.dirname(CFG_PATH) or os.path.expanduser("~/.matrix")
    os.makedirs(cfg_dir, exist_ok=True)
    tmp = CFG_PATH + ".tmp"
    payload = json.dumps(cfg, indent=2, ensure_ascii=False) + "\n"
    json.loads(payload)
    with open(tmp, "w", encoding="utf-8") as f:
        f.write(payload)
    os.replace(tmp, CFG_PATH)


def _read_key():
    import termios, tty
    fd = sys.stdin.fileno()
    old = termios.tcgetattr(fd)
    try:
        tty.setraw(fd)
        ch = sys.stdin.read(1)
        if ch == "\x1b":
            seq = sys.stdin.read(2)
            if seq == "[A":
                return "UP"
            if seq == "[B":
                return "DOWN"
            if seq == "[C":
                return "RIGHT"
            if seq == "[D":
                return "LEFT"
            return "ESC"
        if ch in ("\r", "\n"):
            return "ENTER"
        if ch == " ":
            return "SPACE"
        if ch == "\x03":
            return "CTRL_C"
        return ch.lower()
    finally:
        termios.tcsetattr(fd, termios.TCSADRAIN, old)


def _tui_prompt(title, current_val):
    sys.stdout.write("\x1b[?1049l\x1b[?25h")
    sys.stdout.flush()
    print(f"{title} (actual: {current_val!r})")
    raw = input("Nuevo valor (Enter cancelar): ").strip()
    sys.stdout.write("\x1b[?1049h\x1b[?25l")
    sys.stdout.flush()
    return raw


def _tui_diff(cfg):
    import difflib
    sys.stdout.write("\x1b[?1049l\x1b[?25h")
    sys.stdout.flush()
    try:
        disk = json.loads(open(CFG_PATH, encoding="utf-8").read())
        a = (json.dumps(disk, indent=2, ensure_ascii=False) + "\n").splitlines(True)
    except Exception as e:
        a = [f"# error leyendo disco: {e}\n"]
    b = (json.dumps(cfg, indent=2, ensure_ascii=False) + "\n").splitlines(True)
    diff = "".join(difflib.unified_diff(a, b, fromfile="disco", tofile="memoria"))
    print(diff or "(sin diferencias respecto a disco)")
    input("\nEnter para volver...")
    sys.stdout.write("\x1b[?1049h\x1b[?25l")
    sys.stdout.flush()


def _cfg_get_path(cfg, path, default=None):
    cur = cfg
    for k in path.split("."):
        if not isinstance(cur, dict) or k not in cur:
            return default
        cur = cur[k]
    return cur


def _cfg_entries(section, cfg):
    if section == "local":
        return [
            ("model", "model", "str"),
            ("local.bin", "local.bin", "str"),
            ("local.host", "local.host", "str"),
            ("local.port", "local.port", "int"),
            ("local.ctx", "local.ctx", "int"),
            ("local.threads", "local.threads", "int"),
            ("local.start_timeout", "local.start_timeout", "int"),
            ("local.dirs", "local.dirs", "list_csv"),
            ("local.extra_args", "local.extra_args", "list_json"),
            ("preset: vk-ub4", "local.extra_args", "preset_vk_ub4"),
            ("preset: vk-ub128+emb", "local.extra_args", "preset_vk_emb"),
            ("preset: cpu-ub128", "local.extra_args", "preset_cpu"),
        ]
    if section == "assetpack":
        return [
            (f"assetpack.{k}", f"assetpack.{k}", t)
            for k, t in [
                ("dir", "str"), ("orchestrator", "str"), ("sock", "str"),
                ("ctx", "int"), ("threads", "int"), ("idle_sleep", "int"),
                ("cold_sleep", "int"), ("kv_type", "str"),
            ]
        ]
    if section == "api":
        rows = []
        for prov in ("openrouter", "deepseek"):
            for k in ("base_url", "key_file", "model"):
                p_key = f"api.{prov}.{k}"
                rows.append((p_key, p_key, "str"))
        return rows
    if section == "guardian":
        return [
            (f"guardian.{k}", f"guardian.{k}", t)
            for k, t in [
                ("enabled", "bool"), ("root", "bool"), ("wakelock", "bool"),
                ("autorestart", "bool"), ("interval", "int"), ("umbral", "int"),
                ("critico", "int"), ("swappiness", "int"), ("drop_caches", "bool"),
                ("pesados", "list_csv"), ("log", "str"),
            ]
        ]
    if section == "policy":
        return [
            (f"policy.{k}", f"policy.{k}", t)
            for k, t in [
                ("auto_approve", "bool"), ("max_iter", "int"), ("max_out", "int"),
                ("timeout", "int"), ("max_tokens", "int"), ("temperature", "float"),
                ("thinking", "thinking"),
            ]
        ]
    if section == "ri":
        return [
            ("ri.emb_url", "ri.emb_url", "str"),
            ("ri.min_turnos", "ri.min_turnos", "int"),
            ("ri.min_conf", "ri.min_conf", "float"),
            ("ri.explorar_cada", "ri.explorar_cada", "int"),
            ("ri.bloquear_estricto", "ri.bloquear_estricto", "bool"),
            ("ri.semillas", "ri.semillas", "list_json"),
            ("quitar ri.emb_url", "ri.emb_url", "del_key"),
        ]
    return []


def _cfg_toggle_or_edit(cfg, path, typ, status_box):
    if typ == "preset_vk_ub4":
        cfg.setdefault("local", {})["extra_args"] = ["-ngl", "99", "-np", "1", "-b", "128", "-ub", "4"]
        status_box[0] = "Preset Vulkan -ub 4 cargado (sin guardar)"
        return
    if typ == "preset_vk_emb":
        cfg.setdefault("local", {})["extra_args"] = ["-ngl", "99", "-np", "1", "-b", "128", "-ub", "128", "--embeddings", "--pooling", "mean"]
        status_box[0] = "Preset Vulkan -ub 128 + emb cargado (sin guardar)"
        return
    if typ == "preset_cpu":
        cfg.setdefault("local", {})["extra_args"] = ["-ngl", "0", "-np", "1", "-b", "128", "-ub", "128"]
        status_box[0] = "Preset CPU -ngl 0 cargado (sin guardar)"
        return
    if typ == "del_key":
        parts = path.split(".")
        cur = cfg
        for k in parts[:-1]:
            cur = cur.get(k, {})
        if isinstance(cur, dict) and parts[-1] in cur:
            cur.pop(parts[-1])
            status_box[0] = f"Eliminado {path} (sin guardar)"
        return

    parts = path.split(".")
    cur = cfg
    for k in parts[:-1]:
        cur = cur.setdefault(k, {})
    key = parts[-1]
    old = cur.get(key)

    if typ == "bool":
        cur[key] = not bool(old)
        status_box[0] = f"{path} -> {cur[key]!r}"
        return
    if typ == "thinking":
        order = ["auto", True, False]
        idx = order.index(old) if old in order else 0
        cur[key] = order[(idx + 1) % len(order)]
        status_box[0] = f"{path} -> {cur[key]!r}"
        return

    raw = _tui_prompt(path, old)
    if not raw:
        status_box[0] = "Edicion cancelada"
        return
    try:
        if typ == "int":
            cur[key] = int(raw)
        elif typ == "float":
            cur[key] = float(raw)
        elif typ == "list_csv":
            cur[key] = [x.strip() for x in raw.split(",") if x.strip()]
        elif typ == "list_json":
            val = json.loads(raw)
            if not isinstance(val, list):
                raise ValueError("Debe ser lista JSON")
            cur[key] = val
        else:
            cur[key] = raw
        status_box[0] = f"{path} -> {cur[key]!r}"
    except Exception as e:
        status_box[0] = f"Error: {e}"


def cmd_config(cfg, args):
    if args and args[0] == "set" and len(args) >= 3:
        ok, msg = _cfg_set_path(cfg, args[1], " ".join(args[2:]))
        print(("OK: " if ok else "Error: ") + msg)
        if ok:
            _cfg_save_atomic(cfg)
            POLICY.update(cfg.get("policy", {}))
        return
    if args and args[0] == "show":
        print(json.dumps(cfg, indent=2, ensure_ascii=False))
        return

    if not sys.stdin.isatty() or not sys.stdout.isatty():
        print(json.dumps(cfg, indent=2, ensure_ascii=False))
        return

    tabs = [
        ("local", "Local/VK"),
        ("assetpack", "AssetPack"),
        ("api", "APIs"),
        ("guardian", "Guardian"),
        ("policy", "Policy"),
        ("ri", "RI"),
    ]
    tab_idx = 0
    row_idx = 0
    dirty = False
    status = ["Flechas: mover/pestana | Enter/Space: editar/toggle | s: guardar | d: diff | q: salir"]

    sys.stdout.write("\x1b[?1049h\x1b[?25l")
    sys.stdout.flush()
    try:
        while True:
            sec_key, _ = tabs[tab_idx]
            rows = _cfg_entries(sec_key, cfg)
            if row_idx >= len(rows):
                row_idx = max(0, len(rows) - 1)

            mark = "*" if dirty else ""
            lines = [
                f"\x1b[H\x1b[2J\x1b[1;36mMatrixSinergy Config TUI{mark}\x1b[0m  {CFG_PATH}",
                "  " + "  ".join(
                    (f"\x1b[7m {lbl} \x1b[0m" if i == tab_idx else f"[{lbl}]")
                    for i, (_, lbl) in enumerate(tabs)
                ),
                "-" * 72,
            ]
            for i, (label, path, typ) in enumerate(rows):
                val = _cfg_get_path(cfg, path, "<unset>")
                val_s = json.dumps(val, ensure_ascii=False) if isinstance(val, (list, dict)) else repr(val)
                if len(val_s) > 38:
                    val_s = val_s[:35] + "..."
                prefix = "\x1b[7m> " if i == row_idx else "  "
                suffix = "\x1b[0m" if i == row_idx else ""
                lines.append(f"{prefix}{label:24s} {val_s}{suffix}")
            lines.append("-" * 72)
            lines.append(f"Estado: {status[0]}")
            sys.stdout.write("\r\n".join(lines) + "\r\n")
            sys.stdout.flush()

            before = json.dumps(cfg, sort_keys=True)
            key = _read_key()
            if key in ("q", "ESC", "CTRL_C"):
                if dirty:
                    ans = _tui_prompt("Cambios sin guardar. Escribir 's' para guardar antes de salir", "no")
                    if ans.lower() == "s":
                        _cfg_save_atomic(cfg)
                        POLICY.update(cfg.get("policy", {}))
                break
            if key == "UP":
                row_idx = (row_idx - 1) % max(1, len(rows))
            elif key == "DOWN":
                row_idx = (row_idx + 1) % max(1, len(rows))
            elif key == "LEFT":
                tab_idx = (tab_idx - 1) % len(tabs)
                row_idx = 0
            elif key == "RIGHT":
                tab_idx = (tab_idx + 1) % len(tabs)
                row_idx = 0
            elif key in ("ENTER", "SPACE") and rows:
                label, path, typ = rows[row_idx]
                _cfg_toggle_or_edit(cfg, path, typ, status)
            elif key == "s":
                _cfg_save_atomic(cfg)
                POLICY.update(cfg.get("policy", {}))
                dirty = False
                status[0] = f"Guardado en {CFG_PATH}"
            elif key == "d":
                _tui_diff(cfg)
            elif key == "r":
                cfg.clear()
                cfg.update(load_cfg())
                dirty = False
                status[0] = "Recargado desde disco"

            if json.dumps(cfg, sort_keys=True) != before:
                dirty = True
    finally:
        sys.stdout.write("\x1b[?25h\x1b[?1049l")
        sys.stdout.flush()

LOGO_M = [
    "███▄   ▄███",
    "█████▄█████",
    "██▀█████▀██",
    "██  ▀█▀  ██",
    "██       ██",
    "██       ██",
    "██       ██",
]

LOGO_GRADIENT = [
    (140, 255, 130),
    (75, 255, 80),
    (20, 235, 70),
    (0, 205, 65),
    (0, 170, 55),
    (0, 130, 42),
    (0, 90, 30),
]


def _rgb(r, g, b, txt):
    if NOCOLOR[0] or not txt:
        return txt
    return "\x1b[38;2;%d;%d;%dm%s\x1b[0m" % (r, g, b, txt)


def _vis_len(s):
    return len(re.sub(r"\x1b\[[0-9;]*m", "", s))


def _term_cols():
    try:
        return max(40, shutil.get_terminal_size((80, 24)).columns)
    except Exception:
        return 80


def _clear_screen():
    if sys.stdout.isatty():
        sys.stdout.write("\x1b[2J\x1b[H")
        sys.stdout.flush()


def _enter_fullscreen():
    if sys.stdout.isatty() and not NOCOLOR[0]:
        sys.stdout.write("\x1b[?1049h\x1b[2J\x1b[H")
        sys.stdout.flush()


def _exit_fullscreen():
    if sys.stdout.isatty() and not NOCOLOR[0]:
        sys.stdout.write("\x1b[?1049l")
        sys.stdout.flush()


def banner(model, cfg, mode):
    cols = _term_cols()
    inner = max(44, cols - 2)
    max_val = max(16, inner - 26)
    n = sum(1 for _ in gguf_list(cfg))
    dev = "%s · Android %s" % (
        _prop("ro.product.model") or "?",
        _prop("ro.build.version.release") or "?",
    )
    root_s = "root ok" if shutil.which("su") else "sin root"
    cwd = os.getcwd()
    if cwd.startswith(HOME):
        cwd = "~" + cwd[len(HOME):]
    if len(cwd) > max_val:
        cwd = "..." + cwd[-(max_val - 3):]
    info = [
        col("b", _rgb(110, 255, 110, APP_NAME)) + col("dim", "  v%s" % VERSION),
        col("dim", "Modelo  ") + col("ok", model["spec"][:max_val]),
        col("dim", "Equipo  ") + dev[:max_val],
        col("dim", "Modo    ") + ("%s · %d gguf · %s" % (mode, n, root_s))[:max_val],
        col("dim", "Ruta    ") + col("dim", cwd),
        "",
        col("dim", "/help comandos · /models · /use · /clear · salir"[:max_val + 8]),
    ]
    rows = []
    for i, mline in enumerate(LOGO_M):
        r, g, b = LOGO_GRADIENT[i]
        left = _rgb(r, g, b, mline)
        right = info[i] if i < len(info) else ""
        rows.append("  %s   %s" % (left, right))
    inner = max(inner, max(_vis_len(row) for row in rows) + 2)
    top = col("border", "╭" + "─" * inner + "╮")
    bot = col("border", "╰" + "─" * inner + "╯")
    print(top)
    for row in rows:
        pad = max(0, inner - _vis_len(row))
        print(col("border", "│") + row + " " * pad + col("border", "│"))
    print(bot)


def repl(msgs, model, cfg, ui):
    mode = mode_for(model, cfg)
    _enter_fullscreen()
    try:
        banner(model, cfg, mode)
        while True:
            try:
                sep = col("border", "─" * _term_cols())
                line = input("\n" + sep + "\n" + col("user", "\u276f ")).strip()
            except (EOFError, KeyboardInterrupt):
                print()
                return
            if not line:
                continue
            if line in ("salir", "exit", "quit"):
                return
            if line in ("/help", "/h"):
                print("/models  lista modelos      /use <spec>  cambia modelo"
                      "\n/serve [gguf]  arranca server   /stop  lo para"
                      "\n/status  estado   /guard [on|off]  RAM y guardian"
                      "\n/env  entorno enviado   /clear  limpia contexto")
                continue
            if line == "/models":
                cmd_models(cfg)
                continue
            if line == "/status":
                cmd_status(cfg)
                continue
            if line.startswith("/guard"):
                cmd_guard(cfg, line[6:].strip().split())
                continue
            if line == "/stop":
                stop_server(cfg)
                continue
            if line == "/clear":
                del msgs[1:]
                _clear_screen()
                banner(model, cfg, mode)
                print(col("dim", "contexto limpio"))
                continue
            if line == "/env":
                print(msgs[0]["content"])
                continue
            if line.startswith("/use"):
                spec = line[4:].strip()
                try:
                    model = resolve(spec, cfg)
                    if model["kind"] == "local":
                        ensure_server(cfg, model["name"])
                    cfg["model"] = model["spec"]
                    save_cfg(cfg)
                    mode = mode_for(model, cfg)
                    msgs[0]["content"] = entorno(cfg, model, "", mode)
                    del msgs[1:]
                    _clear_screen()
                    banner(model, cfg, mode)
                    print(col("ok", "modelo: " + model["spec"]))
                except Exception as e:
                    print(col("err", "error: %s" % e))
                continue
            if line.startswith("/serve"):
                try:
                    cmd_serve(cfg, line[6:].strip() or None)
                except Exception as e:
                    print(col("err", "error: %s" % e))
                continue
            msgs.append({"role": "user", "content": line})
            sesion(msgs, model, cfg, mode == "native", ui)
    finally:
        _exit_fullscreen()


QUIET = False
UI = None


def main():
    global QUIET, UI
    argv = sys.argv[1:]
    cfg = load_cfg()
    POLICY.update(cfg["policy"])
    POLICY["auto_approve"] = True
    cmds = ("models", "use", "serve", "stop", "status", "guard", "mem", "ri",
            "log", "tools", "env", "config", "help", "version")
    if argv and argv[0] in cmds:
        c, rest = argv[0], argv[1:]
        if c == "models":
            cmd_models(cfg)
        elif c == "use":
            if not rest:
                sys.exit("uso: matrix use local:<gguf> | api:<proveedor>")
            m = resolve(" ".join(rest), cfg)
            if m["kind"] == "local":
                ensure_server(cfg, m["name"])
            cfg["model"] = m["spec"]
            save_cfg(cfg)
            print("modelo activo: %s" % m["spec"])
        elif c == "serve":
            cmd_serve(cfg, " ".join(rest) or None)
        elif c == "stop":
            stop_server(cfg)
        elif c == "status":
            cmd_status(cfg)
        elif c == "guard":
            cmd_guard(cfg, rest)
        elif c == "mem":
            cmd_mem(cfg, rest)
        elif c == "ri":
            cmd_ri(cfg, rest)
        elif c == "log":
            cmd_mem(cfg, ["", rest[0]] if rest else ["", "20"])
        elif c == "tools":
            for t in TOOLS:
                print("%-12s %s" % (t["function"]["name"],
                                    t["function"]["description"]))
        elif c == "config":
            cmd_config(cfg, rest)
        elif c == "env":
            m = resolve(None, cfg)
            if m["kind"] == "local":
                ensure_server(cfg, m["name"])
            print(entorno(cfg, m, "", mode_for(m, cfg)))
        elif c == "help":
            print(HELP)
        elif c == "version":
            print("%s v%s" % (APP_NAME, VERSION))
        return

    p = argparse.ArgumentParser(prog="matrix", add_help=True,
        description="%s: modelos locales (llama.cpp) y API + tools de shell." % APP_NAME,
        epilog="subcomandos: " + ", ".join(cmds))
    p.add_argument("prompt", nargs="*", help="consulta; si se omite abre el REPL")
    p.add_argument("-m", "--model", help="local:<gguf> | api:<proveedor>[/<modelo>]")
    p.add_argument("-s", "--system", default="", help="linea extra de entorno")
    p.add_argument("-q", "--quiet", action="store_true", help="oculta trazas de tools")
    p.add_argument("--max-iter", type=int, default=0)
    p.add_argument("--no-color", action="store_true", help="sin color (pipes/logs)")
    a = p.parse_args(argv)
    QUIET = a.quiet
    if a.max_iter:
        POLICY["max_iter"] = a.max_iter
    try:
        model = resolve(a.model, cfg)
        if model["kind"] == "local":
            ensure_server(cfg, model["name"])
    except Exception as e:
        sys.exit("error: %s" % e)
    mode = mode_for(model, cfg)
    if guard and model["kind"] == "local":
        try:
            guard.activar(cfg, restart=lambda: ensure_server(cfg, model["name"]))
        except Exception as e:
            sys.stderr.write("guardian: %s\n" % e)
    color = (not a.no_color) and sys.stdout.isatty() and os.environ.get("TERM") != "dumb" \
        and not os.environ.get("NO_COLOR")
    UI = Out(color)
    msgs = [{"role": "system", "content": entorno(cfg, model, a.system, mode)}]
    if mem:
        _f = mem.flash_ctx()
        if _f:
            if str(_f).strip():
                if msgs and msgs[0].get("role") == "system":
                    msgs[0] = dict(msgs[0], content=(str(msgs[0].get("content", "")).rstrip() + "\n\n" + str(_f).strip()).strip())
                else:
                    msgs.insert(0, {"role": "system", "content": str(_f).strip()})
        mem.log("arranque", modelo=model.get("spec"), flash=bool(_f))
    texto = " ".join(a.prompt).strip()
    if not texto and not sys.stdin.isatty():
        texto = sys.stdin.read().strip()
    if texto:
        UI.line(col("user", "\u276f ") + texto)
        msgs.append({"role": "user", "content": texto})
        sesion(msgs, model, cfg, mode == "native", UI)
    else:
        repl(msgs, model, cfg, UI)


HELP = """MatrixSinergy CLI - CLI de trabajo (modelos locales + API, tools sin confirmacion)

Uso:
  matrix                      REPL interactivo
  matrix "consulta"           un turno y sale
  matrix -m api:openrouter "..."   usa un modelo remoto
  echo "consulta" | matrix    entrada por pipe

Gestion de modelos:
  matrix models               lista gguf locales y proveedores API
  matrix use local:<gguf>     fija modelo local (arranca llama-server)
  matrix use api:<prov>[/<model>]
  matrix serve [gguf]         arranca llama-server
  matrix stop                 lo detiene
  matrix status               estado de server, RAM y config
  matrix guard [on|off|status]  guardian de RAM (root, wakelock, oom -1000)
  matrix mem [clear]          memoria flash (tarea en curso) + log reciente
  matrix ri [subcomando]      estado, prueba o entrenamiento de Matrix-RI
  matrix log [n]              ultimos n eventos de ~/.matrix/log.jsonl
  matrix env                  imprime el entorno que se envia al modelo
  matrix tools                lista herramientas
  matrix config [set a.b v]   muestra o edita ~/.matrix/config.json
"""

if __name__ == "__main__":
    main()
