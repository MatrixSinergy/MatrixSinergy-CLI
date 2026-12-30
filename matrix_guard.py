"""Guardian de RAM y supervivencia para matrix (Termux + root).
Daemon persistente: mantiene llama-server con oom_score_adj -1000 y nice -10,
wakelock activo, LMK relajado, Termux en whitelist/activo, alivia RAM de fondo
bajo umbral y relanza llama-server si muere.
Uso: matrix_guard.py daemon   (lo lanza matrix automaticamente)
"""
import os
import signal
import subprocess
import sys
import time

HOME = os.path.expanduser("~")
CFG_DIR = os.path.join(HOME, ".matrix")
PIDF = os.path.join(CFG_DIR, "guard.pid")
STOPF = os.path.join(CFG_DIR, "guard.stop")
MINFREE_ORIGF = os.path.join(CFG_DIR, "lmk.minfree.orig")
MINFREE = "8192,12288,16384,20480,24576,32768"
STATE = {"kills": 0, "restarts": 0, "last_alivio": 0.0}


def _sh(cmd, root=False, timeout=8):
    argv = ["su", "-c", cmd] if root else ["sh", "-c", cmd]
    try:
        r = subprocess.run(argv, capture_output=True, text=True, timeout=timeout)
        return ((r.stdout or "") + (r.stderr or "")).strip()
    except Exception:
        return ""


def _rd(path):
    try:
        return open(path).read().strip()
    except Exception:
        return ""


def _rd_root(path):
    v = _rd(path)
    if not v:
        v = _sh("cat %s 2>/dev/null" % path, root=True, timeout=5)
    return v


def _wr(path, val, root=False):
    if not root:
        try:
            with open(path, "w") as f:
                f.write(str(val))
            return True
        except Exception:
            pass
    _sh("echo %s > %s 2>/dev/null" % (val, path), root=True, timeout=5)
    return _rd_root(path) == str(val)


def mem():
    d = {}
    try:
        for l in open("/proc/meminfo"):
            k, v = l.split(":", 1)
            d[k] = int(v.split()[0]) // 1024
    except Exception:
        pass
    return {"total": d.get("MemTotal", 0), "avail": d.get("MemAvailable", 0),
            "free": d.get("MemFree", 0), "cache": d.get("Cached", 0),
            "swap_total": d.get("SwapTotal", 0), "swap_free": d.get("SwapFree", 0)}


def pids(pat="llama-server"):
    """Pids reales del proceso (excluye pgrep/sh -c que coinciden por -f)."""
    try:
        out = subprocess.run(["pgrep", "-f", pat], capture_output=True,
                             text=True, timeout=5).stdout.split()
    except Exception:
        return []
    res = []
    for x in out:
        if not x.isdigit():
            continue
        cl = _rd("/proc/%s/cmdline" % x).replace("\0", " ")
        if pat not in cl or "pgrep" in cl:
            continue
        res.append(int(x))
    return res


def _gcfg(cfg=None):
    return (cfg or {}).get("guardian", {})


def log(msg, cfg=None):
    lf = os.path.expanduser(_gcfg(cfg).get("log", "~/.matrix/guard.log"))
    try:
        if os.path.exists(lf) and os.path.getsize(lf) > 200000:
            os.replace(lf, lf + ".1")
        with open(lf, "a") as f:
            f.write("%s [%d] %s\n" % (time.strftime("%d-%m %H:%M:%S"),
                                      os.getpid(), msg))
    except Exception:
        pass


def prioridad(pid, adj=-1000, nice=-10):
    p = "/proc/%d/oom_score_adj" % pid
    if _rd(p) != str(adj):
        _wr(p, adj)
    if _rd_root(p) != str(adj):
        _wr(p, adj, root=True)
    _sh("renice -n %d -p %d >/dev/null 2>&1" % (nice, pid), root=True, timeout=5)
    return _rd_root(p) == str(adj)


def wakelock(on=True):
    return _sh("termux-wake-lock" if on else "termux-wake-unlock", timeout=6)


def tune(cfg):
    """Ajustes de sistema que dan prioridad total a Termux (idempotente)."""
    g = _gcfg(cfg)
    hechos = []
    if not g.get("root", True):
        return hechos
    cur = _rd_root("/sys/module/lowmemorykiller/parameters/minfree")
    if cur and cur != MINFREE:
        if not os.path.exists(MINFREE_ORIGF):
            try:
                open(MINFREE_ORIGF, "w").write(cur)
            except Exception:
                pass
        if _wr("/sys/module/lowmemorykiller/parameters/minfree", MINFREE, root=True):
            hechos.append("lmk minfree %s -> %s" % (cur, MINFREE))
        else:
            hechos.append("lmk minfree NO cambiable (SELinux?)")
    sw = g.get("swappiness")
    if sw:
        if _rd_root("/proc/sys/vm/swappiness") != str(sw):
            if _wr("/proc/sys/vm/swappiness", sw, root=True):
                hechos.append("swappiness=%s" % sw)
    for ap in ("RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND"):
        _sh("cmd appops set com.termux %s allow" % ap, root=True)
    _sh("cmd deviceidle whitelist +com.termux", root=True)
    _sh("cmd activity set-inactive com.termux false", root=True)
    _sh("am set-standby-bucket com.termux active", root=True)
    hechos.append("termux: appops allow + deviceidle whitelist + bucket active")
    return hechos


def aliviar(cfg, motivo=""):
    g = _gcfg(cfg)
    m = mem()
    _sh("am kill-all", root=True, timeout=15)
    _sh("am kill-all", timeout=15)
    for pkg in g.get("pesados", []):
        _sh("am force-stop %s" % pkg, root=True, timeout=10)
    if m["avail"] < int(g.get("critico", 150)) and g.get("drop_caches", True):
        _wr("/proc/sys/vm/drop_caches", 3, root=True)
        log("drop_caches (avail=%dMB)" % m["avail"], cfg)
    STATE["kills"] += 1
    STATE["last_alivio"] = time.time()
    log("alivio #%d (%s) avail=%dMB -> %dMB" % (
        STATE["kills"], motivo, m["avail"], mem()["avail"]), cfg)


def daemon_vivo():
    p = _rd(PIDF)
    if not p.isdigit():
        return 0
    pid = int(p)
    cl = _rd("/proc/%d/cmdline" % pid)
    return pid if "matrix_guard" in cl else 0


def daemon():
    os.makedirs(CFG_DIR, exist_ok=True)
    sys.path.insert(0, HOME)
    try:
        import matrix
        cfg = matrix.load_cfg()
    except Exception as e:
        log("daemon: no pude cargar matrix: %s" % e)
        return 1
    g = _gcfg(cfg)
    if os.path.exists(STOPF):
        os.remove(STOPF)
    try:
        open(PIDF, "w").write(str(os.getpid()))
    except Exception:
        pass
    signal.signal(signal.SIGTERM, lambda *a: sys.exit(0))
    for h in tune(cfg):
        log("tune: " + h, cfg)
    wakelock(True)
    prioridad(os.getpid())
    last_wake = time.time()
    log("daemon iniciado", cfg)
    while not os.path.exists(STOPF):
        try:
            ps = pids("llama-server")
            for p in ps:
                if _rd_root("/proc/%d/oom_score_adj" % p) != "-1000":
                    if prioridad(p):
                        log("llama pid %d -> oom -1000, nice -10" % p, cfg)
            if not ps and g.get("autorestart", True):
                try:
                    cfg = matrix.load_cfg()
                    g = _gcfg(cfg)
                    if str(cfg.get("model", "")).startswith("pak:"):
                        pass  # orchestrator.py gestiona el ciclo de vida (Nivel 1/2) de modelos pak:
                    else:
                        log("llama-server ausente: relanzando", cfg)
                        matrix.ensure_server(cfg)
                        STATE["restarts"] += 1
                        log("relanzado ok (total %d)" % STATE["restarts"], cfg)
                        for p in pids("llama-server"):
                            prioridad(p)
                except Exception as e:
                    log("fallo relanzando: %s" % e, cfg)
            if g.get("wakelock", True) and time.time() - last_wake > 60:
                wakelock(True)
                last_wake = time.time()
            m = mem()
            umbral = int(g.get("umbral", 250))
            if m["avail"] < umbral and time.time() - STATE["last_alivio"] > 60:
                aliviar(cfg, "avail=%dMB<%dMB" % (m["avail"], umbral))
        except Exception as e:
            log("daemon error: %s" % e, cfg)
        time.sleep(float(g.get("interval", 5)))
    log("daemon detenido", cfg)
    return 0


def estado(cfg=None):
    m = mem()
    ps = pids("llama-server")
    return {"on": bool(daemon_vivo()), "daemon_pid": daemon_vivo(),
            "llama_pids": ps,
            "adj": [_rd_root("/proc/%d/oom_score_adj" % p) for p in ps],
            "mem": m,
            "kills": STATE["kills"], "restarts": STATE["restarts"],
            "minfree": _rd_root("/sys/module/lowmemorykiller/parameters/minfree"),
            "minfree_orig": _rd(MINFREE_ORIGF),
            "wakelock": _sh("grep -io termux /sys/power/wake_lock 2>/dev/null"
                            " | head -1", root=True, timeout=5) or "-"}


def activar(cfg, restart=None):
    g = _gcfg(cfg)
    if not g.get("enabled", True):
        return "guardian desactivado en config (guardian.enabled=false)"
    if daemon_vivo():
        for p in pids("llama-server"):
            prioridad(p)
        return estado(cfg)
    if os.path.exists(STOPF):
        try:
            os.remove(STOPF)
        except Exception:
            pass
    logf = os.path.expanduser(g.get("log", "~/.matrix/guard.log"))
    try:
        with open(logf, "ab") as lf:
            subprocess.Popen([sys.executable, os.path.abspath(__file__), "daemon"],
                             stdout=lf, stderr=lf, stdin=subprocess.DEVNULL,
                             start_new_session=True, cwd=HOME)
    except Exception as e:
        return "no pude lanzar el daemon: %s" % e
    for _ in range(20):
        time.sleep(0.5)
        if daemon_vivo():
            break
    for p in pids("llama-server"):
        prioridad(p)
    prioridad(os.getpid())
    return estado(cfg)


def desactivar(cfg=None):
    try:
        open(STOPF, "w").write("stop")
    except Exception:
        pass
    pid = daemon_vivo()
    if pid:
        try:
            os.kill(pid, signal.SIGTERM)
        except Exception:
            pass
    wakelock(False)
    orig = _rd(MINFREE_ORIGF)
    if orig:
        _wr("/sys/module/lowmemorykiller/parameters/minfree", orig, root=True)
    for p in pids("llama-server"):
        _wr("/proc/%d/oom_score_adj" % p, 0)
    try:
        os.remove(PIDF)
    except Exception:
        pass
    return "guardian desactivado (pid %s, minfree=%s, wakelock suelto)" % (
        pid or "-", orig or "-")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "daemon":
        sys.exit(daemon())
    print(estado())
