import json, hmac, hashlib, time, uuid, threading, http.client, urllib.parse, sys
BASE_HOST, BASE_PORT = "localhost", 8081
SECRET = "whsec_local_example"
RESULTS = []
def call(method, path, token=None, body=None, headers=None, raw=None, timeout=30, port=None):
    h = dict(headers or {})
    if token: h["Authorization"] = "Bearer " + token
    data = None
    if raw is not None: data = raw
    elif body is not None:
        data = json.dumps(body).encode(); h.setdefault("Content-Type", "application/json")
    c = http.client.HTTPConnection(BASE_HOST, port or BASE_PORT, timeout=timeout)
    try:
        c.request(method, path, body=data, headers=h)
        r = c.getresponse(); b = r.read()
        try: j = json.loads(b) if b else None
        except Exception: j = None
        return r.status, j, dict((k.lower(), v) for k, v in r.getheaders()), b
    finally: c.close()
def chk(name, cond, info=""):
    RESULTS.append((name, bool(cond), str(info)[:300]))
    print(("PASS " if cond else "FAIL ") + name + ("" if cond else "  <<< " + str(info)[:300]), flush=True)
def login(email, pw="Demo@12345"):
    s, j, _, _ = call("POST", "/api/auth/login", body={"email": email, "password": pw})
    return j if s == 200 else None
def sign(body_bytes, t=None, secret=SECRET):
    t = int(time.time()) if t is None else t
    sig = hmac.new(secret.encode(), f"{t}.".encode() + body_bytes, hashlib.sha256).hexdigest()
    return f"t={t},v1={sig}"
def webhook(order, amount, evt=None, t=None, secret=SECRET, sig=None):
    body = json.dumps({"id": evt or "evt_" + uuid.uuid4().hex, "type": "payment.succeeded", "data": {"order_id": order, "amount": amount}}).encode()
    return call("POST", "/api/payments/webhook", raw=body, headers={"Content-Type": "application/json", "X-Signature": sig or sign(body, t, secret)})
def sse(path, token=None, query_token=None, maxsec=60, out=None):
    """returns list of (id,event,data) collected until closed or maxsec; also status."""
    ev = [] if out is None else out
    st = {"status": None, "closed": False}
    def run():
        p = path + (("?access_token=" + query_token) if query_token else "")
        c = http.client.HTTPConnection(BASE_HOST, BASE_PORT, timeout=maxsec)
        h = {"Accept": "text/event-stream"}
        if token: h["Authorization"] = "Bearer " + token
        try:
            c.request("GET", p, headers=h); r = c.getresponse(); st["status"] = r.status
            st["ctype"] = r.getheader("Content-Type")
            if r.status != 200:
                st["body"] = r.read(); st["closed"] = True; return
            cur = {}
            while True:
                line = r.readline()
                if not line: break
                line = line.decode().rstrip("\r\n")
                if line == "":
                    if "event" in cur or "data" in cur: ev.append((cur.get("id"), cur.get("event"), cur.get("data")))
                    cur = {}
                elif line.startswith(":"): ev.append((None, "comment", line))
                elif ":" in line:
                    k, v = line.split(":", 1); cur[k] = v.lstrip()
        except Exception as e: st["err"] = repr(e)
        finally: st["closed"] = True; c.close()
    t = threading.Thread(target=run, daemon=True); t.start()
    return ev, st, t
def ping(rid, tok, lat, lng):
    return call("POST", f"/api/riders/{rid}/location", tok, {"lat": lat, "lng": lng})
def eval_actors(n_r=2, n_rest=1, n_c=2, near=(12.9716, 77.5946), cap=2):
    s, j, _, _ = call("POST", "/api/eval/actors", body={"riders": n_r, "restaurants": n_rest, "customers": n_c, "near": {"lat": near[0], "lng": near[1]}, "rider_capacity": cap})
    return s, j
