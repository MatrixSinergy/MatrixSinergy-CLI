#!/data/data/com.termux/files/usr/bin/python3
"""
orchestrator.py - Orquestador exclusivo de 2 niveles para Asset Pack (.pak):
  - Monta el .pak en modo zero-copy (mmap alineado a 4KB) via libassetpack_mount.so
  - Nivel 1 (reposo corto, --idle-sleep): llama-server duerme a ~166 MB
  - Nivel 2 (reposo largo, --cold-sleep): el proxy apaga llama-server -> ~15 MB totales
  - Expone un unico socket Unix privado (0600) con wakeup automatico y KV-cache en /data.
"""
import argparse
import http.client
import json
import os
import select
import signal
import socket
import subprocess
import sys
import threading
import time

from pack_model import inspect_pack

EXP_DIR = os.path.dirname(os.path.abspath(__file__))
SHIM_SO = os.path.join(EXP_DIR, "libassetpack_mount.so")
LLAMA_SERVER = os.path.expanduser("~/qvac-fabric-llm.cpp/build-vk/bin/llama-server")
DEFAULT_SOCK = os.path.join(EXP_DIR, "orchestrator.sock")
BACKEND_SOCK = os.path.join(EXP_DIR, "backend.sock")
KV_DIR = os.path.join(EXP_DIR, "kv_cache")
DEFAULT_PID = os.path.join(EXP_DIR, "orchestrator.pid")
DEFAULT_META = os.path.join(EXP_DIR, "orchestrator.meta.json")
DEFAULT_LOG = os.path.join(EXP_DIR, "orchestrator.log")
MAX_LOG_BYTES = 2 * 1024 * 1024


class UnixHTTPConnection(http.client.HTTPConnection):
    def __init__(self, sock_path, timeout=180):
        super().__init__("localhost", timeout=timeout)
        self.sock_path = sock_path

    def connect(self):
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.settimeout(self.timeout)
        s.connect(self.sock_path)
        self.sock = s


def unix_request(sock_path: str, method: str, path: str, body: dict = None, timeout: int = 180):
    conn = UnixHTTPConnection(sock_path, timeout=timeout)
    headers = {"Content-Type": "application/json"} if body is not None else {}
    payload = json.dumps(body).encode("utf-8") if body is not None else None
    try:
        conn.request(method, path, body=payload, headers=headers)
        resp = conn.getresponse()
        data = resp.read().decode("utf-8", errors="replace")
        return resp.status, data
    finally:
        conn.close()


def _rotate_log_if_needed():
    try:
        if os.path.exists(DEFAULT_LOG) and os.path.getsize(DEFAULT_LOG) > MAX_LOG_BYTES:
            os.replace(DEFAULT_LOG, DEFAULT_LOG + ".1")
    except OSError:
        pass


def _pid_alive(pid: int) -> bool:
    if pid <= 0:
        return False
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True


def _write_meta(meta: dict):
    try:
        tmp = DEFAULT_META + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(meta, f, indent=2)
        os.replace(tmp, DEFAULT_META)
    except OSError:
        pass


def read_meta() -> dict:
    try:
        with open(DEFAULT_META, encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


class BackendManager:
    """Gestiona el ciclo de vida de llama-server (arranque bajo demanda + apagado en frio)."""

    def __init__(self, pak_path, ctx=8192, threads=6, idle_sleep=600, cold_sleep=1200,
                 low_ram=True, kv_type="q4_0", moe_cache_mib=0):
        self.pak_path = os.path.realpath(pak_path)
        self.offset, self.size = inspect_pack(self.pak_path)
        if self.offset % 4096 != 0:
            raise RuntimeError(f"Asset no alineado a 4096 bytes (offset={self.offset})")
        self.ctx = ctx
        self.threads = threads
        self.idle_sleep = idle_sleep
        self.cold_sleep = cold_sleep
        self.low_ram = low_ram
        self.kv_type = kv_type
        self.moe_cache_mib = moe_cache_mib
        self.proc = None
        self.last_used = 0.0
        self.active_conns = 0
        self.lock = threading.Lock()
        self.stop_evt = threading.Event()
        os.makedirs(KV_DIR, exist_ok=True)

    def _is_alive(self):
        return self.proc is not None and self.proc.poll() is None

    def ensure_running(self, timeout=180):
        with self.lock:
            self.last_used = time.time()
            if self._is_alive() and os.path.exists(BACKEND_SOCK):
                return
            if os.path.exists(BACKEND_SOCK):
                try:
                    os.unlink(BACKEND_SOCK)
                except OSError:
                    pass

            vpath = "/assetpack/model.gguf"
            env = os.environ.copy()
            env.update({
                "LD_PRELOAD": SHIM_SO,
                "ASSETPACK_VPATH": vpath,
                "ASSETPACK_FILE": self.pak_path,
                "ASSETPACK_OFFSET": str(self.offset),
                "ASSETPACK_SIZE": str(self.size),
            })
            gen_threads = min(4, self.threads)
            cmd = [
                LLAMA_SERVER,
                "-m", vpath,
                "--host", BACKEND_SOCK,
                "-c", str(self.ctx),
                "-b", "512",
                "-ub", "128",
                "-t", str(gen_threads),
                "-tb", str(self.threads),
                "--cpu-range", "4-7",
                "--cpu-range-batch", "2-7",
                "--poll", "0",
                "-np", "1",
                "--jinja",
                "--flash-attn", "on",
                "--cache-type-k", self.kv_type,
                "--cache-type-v", self.kv_type,
                "--slot-save-path", KV_DIR,
            ]
            if self.idle_sleep > 0:
                cmd.extend(["--sleep-idle-seconds", str(self.idle_sleep)])
            if self.low_ram:
                cmd.append("--no-repack")
            if self.moe_cache_mib > 0:
                cmd.extend(["--moe-cache-host-mib", str(self.moe_cache_mib)])

            _rotate_log_if_needed()
            with open(DEFAULT_LOG, "ab") as log_f:
                self.proc = subprocess.Popen(
                    cmd, env=env, stdin=subprocess.DEVNULL,
                    stdout=log_f, stderr=subprocess.STDOUT,
                )

            t0 = time.time()
            while time.time() - t0 < timeout:
                if self.proc.poll() is not None:
                    raise RuntimeError(f"llama-server salio con codigo {self.proc.returncode}")
                if os.path.exists(BACKEND_SOCK):
                    try:
                        os.chmod(BACKEND_SOCK, 0o600)
                        st, _ = unix_request(BACKEND_SOCK, "GET", "/health", timeout=5)
                        if st == 200:
                            self.last_used = time.time()
                            return
                    except Exception:
                        pass
                time.sleep(0.2)
            raise RuntimeError("Timeout esperando backend llama-server")

    def shutdown_backend(self):
        with self.lock:
            if self._is_alive():
                try:
                    self.proc.terminate()
                    self.proc.wait(timeout=10)
                except Exception:
                    try:
                        self.proc.kill()
                    except Exception:
                        pass
            self.proc = None
            if os.path.exists(BACKEND_SOCK):
                try:
                    os.unlink(BACKEND_SOCK)
                except OSError:
                    pass

    def watchdog_loop(self):
        while not self.stop_evt.is_set():
            time.sleep(1.0)
            if self.cold_sleep <= 0:
                continue
            with self.lock:
                alive = self._is_alive()
                active = self.active_conns
                idle_for = time.time() - self.last_used if self.last_used > 0 else 0
            if alive and active == 0 and idle_for >= self.cold_sleep:
                self.shutdown_backend()


def relay_connection(client_sock: socket.socket, mgr: BackendManager):
    backend_sock = None
    with mgr.lock:
        mgr.active_conns += 1
        mgr.last_used = time.time()
    try:
        mgr.ensure_running()
        backend_sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        backend_sock.connect(BACKEND_SOCK)
        sockets = [client_sock, backend_sock]
        while not mgr.stop_evt.is_set():
            r, _, _ = select.select(sockets, [], [], 1800)
            if not r:
                break
            for s in r:
                data = s.recv(65536)
                if not data:
                    return
                dst = backend_sock if s is client_sock else client_sock
                dst.sendall(data)
                mgr.last_used = time.time()
    except Exception:
        pass
    finally:
        with mgr.lock:
            mgr.active_conns = max(0, mgr.active_conns - 1)
            mgr.last_used = time.time()
        for s in (backend_sock, client_sock):
            if s:
                try:
                    s.shutdown(socket.SHUT_RDWR)
                except Exception:
                    pass
                try:
                    s.close()
                except Exception:
                    pass


def run_proxy_server(args):
    mgr = BackendManager(
        pak_path=args.pak,
        ctx=args.ctx,
        threads=args.threads,
        idle_sleep=args.idle_sleep,
        cold_sleep=args.cold_sleep,
        low_ram=not args.repack,
        kv_type=args.kv_type,
        moe_cache_mib=args.moe_cache_mib,
    )
    if os.path.exists(args.sock):
        try:
            os.unlink(args.sock)
        except OSError:
            pass

    srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    srv.bind(args.sock)
    os.chmod(args.sock, 0o600)
    srv.listen(16)
    srv.settimeout(1.0)

    _write_meta({
        "pid": os.getpid(),
        "sock": os.path.abspath(args.sock),
        "pak": mgr.pak_path,
        "ctx": mgr.ctx,
        "threads": mgr.threads,
        "idle_sleep": mgr.idle_sleep,
        "cold_sleep": mgr.cold_sleep,
        "kv_type": mgr.kv_type,
        "moe_cache_mib": mgr.moe_cache_mib,
        "repack": not mgr.low_ram,
    })

    def handle_sig(signum, frame):
        mgr.stop_evt.set()

    signal.signal(signal.SIGTERM, handle_sig)
    signal.signal(signal.SIGINT, handle_sig)

    wd = threading.Thread(target=mgr.watchdog_loop, daemon=True)
    wd.start()

    try:
        while not mgr.stop_evt.is_set():
            try:
                client, _ = srv.accept()
            except socket.timeout:
                continue
            t = threading.Thread(target=relay_connection, args=(client, mgr), daemon=True)
            t.start()
    finally:
        mgr.shutdown_backend()
        srv.close()
        for p in (args.sock, DEFAULT_META):
            if os.path.exists(p):
                try:
                    os.unlink(p)
                except OSError:
                    pass


def _stop_existing(sock_path: str, quiet: bool = False):
    if os.path.exists(DEFAULT_PID):
        try:
            pid = int(open(DEFAULT_PID).read().strip())
        except Exception:
            pid = 0
        if pid > 0 and _pid_alive(pid):
            try:
                os.kill(pid, signal.SIGTERM)
                for _ in range(50):
                    if not _pid_alive(pid):
                        break
                    time.sleep(0.1)
                if _pid_alive(pid):
                    os.kill(pid, signal.SIGKILL)
                if not quiet:
                    print(f"[orch] Detenido proxy PID {pid}")
            except ProcessLookupError:
                pass
        elif not quiet and pid > 0:
            print(f"[orch] PID {pid} ya no existia")
        try:
            os.unlink(DEFAULT_PID)
        except OSError:
            pass
    # Limpiar cualquier backend llama-server huerfano de este backend.sock
    try:
        out = subprocess.run(["pgrep", "-f", BACKEND_SOCK], capture_output=True, text=True, timeout=5).stdout
        for x in out.split():
            if x.isdigit() and int(x) != os.getpid():
                try:
                    os.kill(int(x), signal.SIGTERM)
                except Exception:
                    pass
    except Exception:
        pass
    for p in (sock_path, BACKEND_SOCK, DEFAULT_META):
        if os.path.exists(p):
            try:
                os.unlink(p)
            except OSError:
                pass


def cmd_start(args):
    if not os.path.isfile(SHIM_SO):
        raise SystemExit(f"Falta {SHIM_SO}; compila primero libassetpack_mount.so")
    if not os.path.isfile(args.pak):
        raise SystemExit(f"No existe el Asset Pack: {args.pak}")

    if args.foreground:
        run_proxy_server(args)
        return

    _stop_existing(args.sock, quiet=True)

    cmd = [
        sys.executable, os.path.abspath(__file__),
        "--sock", args.sock,
        "start", args.pak,
        "--ctx", str(args.ctx),
        "--threads", str(args.threads),
        "--idle-sleep", str(args.idle_sleep),
        "--cold-sleep", str(args.cold_sleep),
        "--kv-type", args.kv_type,
        "--moe-cache-mib", str(args.moe_cache_mib),
        "--foreground",
    ]
    if args.repack:
        cmd.append("--repack")

    proc = subprocess.Popen(
        cmd, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL, start_new_session=True,
    )
    with open(DEFAULT_PID, "w") as f:
        f.write(str(proc.pid))

    t0 = time.time()
    while time.time() - t0 < 10:
        if proc.poll() is not None:
            raise SystemExit(f"[orch] Error: proxy salio con codigo {proc.returncode}")
        if os.path.exists(args.sock) and os.path.exists(DEFAULT_META):
            print(f"[orch] Proxy 2-niveles LISTO en {time.time()-t0:.2f}s (PID {proc.pid})")
            print(f"[orch] Socket privado: {args.sock} | ctx={args.ctx} | idle-sleep={args.idle_sleep}s | cold-sleep={args.cold_sleep}s")
            return
        time.sleep(0.05)
    raise SystemExit("[orch] Error: no se creo el socket del proxy")


def cmd_stop(args):
    _stop_existing(args.sock, quiet=False)


def cmd_status(args):
    if not os.path.exists(DEFAULT_PID):
        print("[orch] Estado: DETENIDO")
        return
    try:
        ppid = int(open(DEFAULT_PID).read().strip())
    except Exception:
        print("[orch] Estado: PID invalido")
        return

    def mem_info(pid):
        d = {}
        try:
            with open(f"/proc/{pid}/status") as f:
                for line in f:
                    for k in ("VmRSS:", "RssAnon:", "RssFile:", "VmSwap:"):
                        if line.startswith(k):
                            d[k[:-1]] = int(line.split()[1]) / 1024.0
        except Exception:
            return None
        return d

    pm = mem_info(ppid)
    if not pm:
        print(f"[orch] Estado: PID {ppid} no existe (obsoleto)")
        return
    meta = read_meta()
    tag = ""
    if meta:
        tag = f" | pak={os.path.basename(meta.get('pak', '?'))} ctx={meta.get('ctx', '?')}"
    kids = []
    for name in os.listdir("/proc"):
        if not name.isdigit():
            continue
        try:
            with open(f"/proc/{name}/status") as f:
                for line in f:
                    if line.startswith("PPid:") and int(line.split()[1]) == ppid:
                        kids.append(int(name))
                        break
        except Exception:
            pass
    if not kids:
        print(f"[orch] Estado: NIVEL 2 (Frio){tag} | proxy PID {ppid} = {pm.get('VmRSS',0):.1f} MB | backend = 0 MB")
    else:
        bm = mem_info(kids[0]) or {}
        brss = bm.get("VmRSS", 0)
        nivel = "NIVEL 1 (Sleep)" if brss < 350 else "ACTIVO"
        print(f"[orch] Estado: {nivel}{tag} | proxy={pm.get('VmRSS',0):.1f} MB | "
              f"backend PID {kids[0]}: VmRSS={brss:.1f} MB (Anon={bm.get('RssAnon',0):.1f} MB, "
              f"File={bm.get('RssFile',0):.1f} MB, Swap={bm.get('VmSwap',0):.1f} MB)")


def cmd_query(args):
    body = {
        "messages": [{"role": "user", "content": args.prompt}],
        "max_tokens": args.max_tokens,
        "temperature": 0.2,
    }
    st, data = unix_request(args.sock, "POST", "/v1/chat/completions", body=body, timeout=180)
    if st != 200:
        print(f"HTTP {st}: {data}", file=sys.stderr)
        sys.exit(1)
    obj = json.loads(data)
    print(obj["choices"][0]["message"]["content"])


def main():
    ap = argparse.ArgumentParser(description="Orquestador 2-niveles para Asset Pack (OBB-style)")
    ap.add_argument("--sock", default=DEFAULT_SOCK)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_start = sub.add_parser("start", help="Iniciar proxy orquestador bajo demanda")
    p_start.add_argument("pak", help="Ruta al archivo .pak")
    p_start.add_argument("--ctx", type=int, default=8192)
    p_start.add_argument("--threads", type=int, default=6)
    p_start.add_argument("--idle-sleep", type=int, default=600, help="Nivel 1: sleep a ~166MB")
    p_start.add_argument("--cold-sleep", type=int, default=1200, help="Nivel 2: apagado total a ~15MB")
    p_start.add_argument("--kv-type", default="q4_0", help="Cuantizacion KV-cache (q8_0 o q4_0 para poca RAM)")
    p_start.add_argument("--moe-cache-mib", type=int, default=0, help="Limite MiB en RAM para expertos MoE (0=default)")
    p_start.add_argument("--repack", action="store_true", help="Activar repack (por defecto usa --no-repack)")
    p_start.add_argument("--foreground", action="store_true", help=argparse.SUPPRESS)
    p_start.set_defaults(func=cmd_start)

    p_stop = sub.add_parser("stop", help="Detener proxy y backend")
    p_stop.set_defaults(func=cmd_stop)

    p_st = sub.add_parser("status", help="Ver estado actual (Frio / Nivel 1 / Activo) y RAM real")
    p_st.set_defaults(func=cmd_status)

    p_q = sub.add_parser("query", help="Consultar al orquestador via socket privado")
    p_q.add_argument("prompt", help="Prompt a enviar")
    p_q.add_argument("--max-tokens", type=int, default=128)
    p_q.set_defaults(func=cmd_query)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
