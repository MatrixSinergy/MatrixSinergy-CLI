"""Orquestador de memoria de matrix en dos capas.

FLASH (~/.matrix/flash.json): memoria de trabajo volatil.
  Guarda la tarea en curso, la ultima interaccion y la ultima salida de shell.
  Se inyecta al modelo solo si queda una tarea sin cerrar (arranque nuevo) y
  se borra en cuanto la tarea se completa.

LOG (~/.matrix/log.jsonl): traza en tiempo real para debug.
  Una linea JSON por evento con flush inmediato. Nunca se envia al modelo.
"""
import json
import os
import time

HOME = os.path.expanduser("~")
DIR = os.path.join(HOME, ".matrix")
FLASH = os.path.join(DIR, "flash.json")
LOGF = os.path.join(DIR, "log.jsonl")
MAX_LOG = 1000000


def _short(t, n):
    t = " ".join(str(t or "").split())
    return t if len(t) <= n else t[:n - 1] + "..."


def flash_get():
    try:
        with open(FLASH, encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def flash_set(**kv):
    try:
        os.makedirs(DIR, exist_ok=True)
    except Exception:
        pass
    d = flash_get()
    d.update({k: v for k, v in kv.items() if v is not None})
    d["ts"] = time.strftime("%d-%m %H:%M:%S")
    try:
        tmp = FLASH + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(d, f, ensure_ascii=False, indent=1)
        os.replace(tmp, FLASH)
    except Exception:
        pass
    return d


def flash_shell(cmd, out, tag="sh"):
    """Guarda la ultima respuesta de shell (resumida) en la flash."""
    o = (out or "").lower()
    err = any(x in o for x in ("command not found", "no such file",
                               "permission denied", "traceback",
                               "error:", "not found"))
    return flash_set(shell={"tag": tag, "cmd": _short(cmd, 200),
                            "out": _short(out, 500),
                            "estado": "error" if err else "ok"})


def flash_clear(motivo=""):
    """Borra la flash al completar la tarea (deja copia .last para debug)."""
    try:
        if os.path.exists(FLASH):
            os.replace(FLASH, FLASH + ".last")
    except Exception:
        try:
            os.remove(FLASH)
        except Exception:
            pass
    log("flash_clear", motivo=motivo)


def flash_ctx(limit=900):
    """Texto breve que recuerda al modelo una tarea sin cerrar."""
    d = flash_get()
    if not d or not (d.get("tarea") or d.get("shell")):
        return ""
    L = ["Memoria flash (trabajo pendiente de una sesion anterior):"]
    if d.get("tarea"):
        L.append("- pedido: " + _short(d["tarea"], 300))
    sh = d.get("shell") or {}
    if sh:
        L.append("- ultimo comando (%s): %s" % (sh.get("tag", "sh"),
                                                _short(sh.get("cmd", ""), 160)))
        L.append("  salida: " + _short(sh.get("out", ""), 400))
    if d.get("ultima_respuesta"):
        L.append("- ultima respuesta: " + _short(d["ultima_respuesta"], 200))
    L.append("Si ya estaba resuelto, dilo; si no, continua desde ahi.")
    return "\n".join(L)[:limit]


def log(event, **kv):
    """Evento de debug en tiempo real (append + flush)."""
    try:
        os.makedirs(DIR, exist_ok=True)
    except Exception:
        pass
    rec = {"t": time.strftime("%H:%M:%S"), "ev": event}
    rec.update(kv)
    try:
        if os.path.exists(LOGF) and os.path.getsize(LOGF) > MAX_LOG:
            os.replace(LOGF, LOGF + ".1")
        with open(LOGF, "a", encoding="utf-8") as f:
            f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            f.flush()
    except Exception:
        pass


def log_tail(n=12):
    try:
        with open(LOGF, encoding="utf-8") as f:
            lines = f.read().splitlines()[-n:]
    except Exception:
        return []
    out = []
    for l in lines:
        try:
            out.append(json.loads(l))
        except Exception:
            pass
    return out


def log_clear():
    try:
        os.replace(LOGF, LOGF + ".last")
    except Exception:
        pass
