from q import *
NEAR=(13.0827,80.2707)
s,A=eval_actors(2,1,2,NEAR,2)
R=A["riders"]; REST=A["restaurants"][0]; C1,C2=A["customers"]
AD=login("admin@tomato.test")["access_token"]
s,mj,_,_=call("GET",f"/api/restaurants/{REST['id']}/menu",C1["token"]); items=mj["items"]
s,lst,_,_=call("GET","/api/restaurants",C1["token"]); ri=[x for x in lst["items"] if x["id"]==REST["id"]][0]; rlat,rlng=ri["lat"],ri["lng"]
def pingall(): 
    for r,o in zip(R,(0.001,0.003)): ping(r["id"],r["token"],rlat+o,rlng)
pingall()
def mk(c,qty=1):
    s,o,_,_=call("POST","/api/orders",c["token"],{"restaurant_id":REST["id"],"items":[{"item_id":items[0]["id"],"quantity":qty}]},headers={"Idempotency-Key":uuid.uuid4().hex}); assert s==201,(s,o); return o
def st(tok,oid,status,**kw):
    s,j,_,_=call("POST",f"/api/orders/{oid}/status",tok,dict(status=status,**kw)); return s,j
def pay(oid): return call("POST",f"/api/admin/mock-payments/{oid}",AD)
def ready(o):
    s,j,_,_=pay(o["id"]); assert s==200,(s,j)
    assert st(REST["token"],o["id"],"ACCEPTED")[0]==200
    assert st(REST["token"],o["id"],"READY")[0]==200
def offers(r):
    s,j,_,_=call("GET",f"/api/riders/{r['id']}/offers",r["token"]); return j["offers"] if s==200 else None
def wait_offer(r,oid=None,secs=10):
    t0=time.time()
    while time.time()-t0<secs:
        o=[x for x in (offers(r) or []) if oid is None or x["order_id"]==oid]
        if o: return o
        pingall(); time.sleep(0.4)
    return []
def rider_info(r): return call("GET",f"/api/riders/{r['id']}",r["token"])[1]
# admin mock payment
o=mk(C1); s,j,_,_=pay(o["id"]); chk("AC-007.5 admin mock payment 200 PAID",s==200,(s,j))
s,j,_,_=call("GET",f"/api/orders/{o['id']}",C1["token"]); chk("mock payment marks PAID",j["payment_status"]=="PAID",j)
s,j,_,_=pay(o["id"]); chk("mock payment repeat -> no error / ALREADY_PAID",s in(200,409),(s,j))
s,j,_,_=call("POST",f"/api/admin/mock-payments/{o['id']}",C1["token"]); chk("mock payment as customer 403",s==403,(s,j))
s,j,_,_=call("POST",f"/api/admin/mock-payments/{o['id']}"); chk("mock payment anonymous 401",s==401,(s,j))
s,j,_,_=pay(str(uuid.uuid4())); chk("mock payment unknown order 404",s==404,(s,j))
# cancel rules
o=mk(C1); s,j=st(C2["token"],o["id"],"CANCELLED"); chk("AC-003.5 other customer cancel PLACED 403",s==403,(s,j))
s,j=st(R[0]["token"],o["id"],"CANCELLED"); chk("rider cancel PLACED 403",s==403,(s,j))
s,j=st(C1["token"],o["id"],"CANCELLED"); chk("AC-003.5 customer cancel PLACED 200",s==200 and j["status"]=="CANCELLED",(s,j))
s,j=st(C1["token"],o["id"],"CANCELLED"); chk("cancel twice 409",s==409,(s,j))
s,j=st(REST["token"],o["id"],"ACCEPTED"); chk("accept after cancel 409",s==409,(s,j))
o=mk(C1); s,j=st(REST["token"],o["id"],"CANCELLED"); chk("restaurant cancel PLACED 200",s==200,(s,j))
o=mk(C1); pay(o["id"]); st(REST["token"],o["id"],"ACCEPTED")
s,j=st(C1["token"],o["id"],"CANCELLED"); chk("customer cancel ACCEPTED denied",s in(403,409),(s,j))
s,j=st(REST["token"],o["id"],"CANCELLED"); chk("restaurant cancel ACCEPTED 200",s==200,(s,j))
# READY with open offer then cancel
pingall(); o=mk(C1); ready(o)
off=wait_offer(R[0],o["id"]); chk("offer on READY",bool(off),off)
s,j=st(REST["token"],o["id"],"CANCELLED"); chk("restaurant cancel READY denied (403/409)",s in(403,409),(s,j))
s,j=st(AD,o["id"],"CANCELLED"); chk("AC-003.5 admin cancel READY 200",s==200,(s,j))
time.sleep(1)
chk("cancel withdraws open offer", not [x for x in (offers(R[0]) or []) if x["order_id"]==o["id"]], offers(R[0]))
s,j,_,_=call("POST",f"/api/riders/{R[0]['id']}/offers/{off[0]['offer_id']}/accept",R[0]["token"]); chk("AC-005.6 accept withdrawn offer 409/410",s in(409,410),(s,j))
# assigned rider cancel frees capacity
pingall(); o=mk(C1); ready(o); off=wait_offer(R[0],o["id"])
s,j,_,_=call("POST",f"/api/riders/{R[0]['id']}/offers/{off[0]['offer_id']}/accept",R[0]["token"]); chk("accept 200",s==200,(s,j))
ri0=rider_info(R[0]); chk("rider load 1 after accept",ri0.get("active_load")==1,ri0)
s,j=st(AD,o["id"],"CANCELLED"); chk("admin cancel assigned order 200",s==200,(s,j))
time.sleep(0.5); ri0=rider_info(R[0]); chk("cancel frees rider capacity (load 0)",ri0.get("active_load")==0,ri0)
# capacity: one rider only (R[1] offline by not pinging... simply make three orders and decline for R[1])
os_=[]
for i in range(3):
    o=mk(C1); ready(o); os_.append(o)
acc=0; seen=set(); t0=time.time()
while time.time()-t0<25:
    pingall()
    for r in R:
        for x in offers(r) or []:
            if x["offer_id"] in seen: continue
            seen.add(x["offer_id"])
            s,j,_,_=call("POST",f"/api/riders/{r['id']}/offers/{x['offer_id']}/accept",r["token"])
            if s==200: acc+=1
    time.sleep(0.5)
l0,l1=rider_info(R[0])["active_load"],rider_info(R[1])["active_load"]
chk("NFR-001 capacity: 3 orders, 2 riders cap 2 -> loads <=2 and total accepted>=2",l0<=2 and l1<=2 and acc>=2,(l0,l1,acc))
for o in os_: st(AD,o["id"],"CANCELLED")
# admin may drive transitions
o=mk(C1); pay(o["id"]); s1,_=st(AD,o["id"],"ACCEPTED"); s2,_=st(AD,o["id"],"READY"); chk("AC-003.3 admin ACCEPTED/READY",s1==200 and s2==200,(s1,s2)); st(AD,o["id"],"CANCELLED")
# ---- support ask
o=mk(C1)
s,j,_,_=call("POST","/api/support/ask",C1["token"],{"question":"Where is my order?","order_id":o["id"]}); chk("AC-008.1 ask where is my order 200 w/ answer",s==200 and j.get("answer"),(s,j))
chk("AC-008.4 provider none -> deterministic answer", j.get("provider")=="none" and j.get("tools_used"), j)
chk("AC-008.2 answer mentions real status PLACED", "placed" in json.dumps(j).lower() or "not been paid" in json.dumps(j).lower() or "payment" in json.dumps(j).lower(), j)
s,j2,_,_=call("POST","/api/support/ask",C1["token"],{"question":"Why is it late?","order_id":o["id"]}); chk("ask why late 200",s==200 and j2.get("answer"),(s,j2))
s,j,_,_=call("POST","/api/support/ask",C2["token"],{"question":"Where is my order?","order_id":o["id"]}); chk("ask other's order 403/404",s in(403,404),(s,j))
s,j,_,_=call("POST","/api/support/ask",REST["token"],{"question":"hi","order_id":o["id"]}); chk("ask as restaurant 403",s==403,(s,j))
s,j,_,_=call("POST","/api/support/ask",None,{"question":"hi"}); chk("ask anonymous 401",s==401,(s,j))
s,j,_,_=call("POST","/api/support/ask",C1["token"],{"question":""}); chk("ask empty question 400",s==400,(s,j))
s,j,_,_=call("POST","/api/support/ask",C1["token"],{"question":"x","order_id":str(uuid.uuid4())}); chk("ask unknown order 404",s==404,(s,j))
# admin views
for p in ("/api/admin/dispatch/stats","/api/admin/surge","/api/admin/delays"):
    s,j,_,_=call("GET",p,AD); chk(f"admin GET {p} 200",s==200,(s,str(j)[:100]))
    s,j,_,_=call("GET",p,C1["token"]); chk(f"customer GET {p} 403",s==403,(s,j))
    s,j,_,_=call("GET",p); chk(f"anon GET {p} 401",s==401,(s,j))
s,j,_,_=call("GET","/api/admin/dispatch/stats",AD); chk("stats double_assignments 0 & over_capacity 0",j.get("double_assignments")==0 and j.get("riders_over_capacity")==0,j)
# error format
s,j,h,_=call("GET","/api/nope",AD); chk("AC-001.4 404 problem+json fields",s==404 and "problem+json" in h.get("content-type","") and all(k in j for k in("type","title","status","detail","instance")),(s,j))
s,j,h,_=call("PUT","/api/orders",C1["token"],{}); chk("405 problem+json",s==405 and "problem+json" in h.get("content-type",""),(s,h.get("content-type")))
s,j,h,_=call("POST","/api/orders",C1["token"],raw=b"{bad json",headers={"Content-Type":"application/json","Idempotency-Key":"x"+uuid.uuid4().hex}); chk("malformed JSON 400 problem",s==400 and "problem+json" in h.get("content-type",""),(s,j))
s,j,h,b=call("POST","/api/orders",C1["token"],{"restaurant_id":"x","items":"y"},headers={"Idempotency-Key":"x"+uuid.uuid4().hex}); chk("no stack trace in errors", b'Exception' not in b and b'\tat ' not in b and s in(400,422),(s,b[:200]))
# health/docs
for p,ctype in (("/actuator/health","json"),("/docs",""),("/v3/api-docs","json"),("/docs/openapi.json","json")):
    s,j,h,b=call("GET",p,headers={"Accept":"application/json"} if ctype else {}); chk(f"GET {p} 200",s==200,(s,h.get("content-type")))
s,j,h,b=call("GET","/docs"); chk("AC-001.5 /docs 200 anonymous browser",s==200,(s,h.get("content-type")))
s,j,_,_=call("GET","/actuator/metrics"); chk("actuator metrics anon 401",s in(401,403),s)
s,j,_,_=call("GET","/actuator/metrics",AD); chk("actuator metrics admin 200",s==200,s)
s,j,_,_=call("POST","/api/eval/actors",body={"riders":0,"restaurants":0,"customers":0,"near":{"lat":1,"lng":1}}); chk("eval actors 0 counts ok/400",s in(200,400),(s,j))
s,j,_,_=call("POST","/api/eval/actors",body={"riders":1,"near":{"lat":999,"lng":1}}); chk("eval actors bad near 400",s==400,(s,j))
# rate limit: ask
codes=[]; ra=None
for i in range(14):
    s,j,h,_=call("POST","/api/support/ask",C2["token"],{"question":"Where is my order?"}); codes.append(s)
    if s==429: ra=h.get("retry-after"); ctype=h.get("content-type"); body429=j; break
chk("REQ-012 rate limit 429 with Retry-After + problem json",429 in codes and ra and "problem" in ctype,(codes,ra))
json.dump(RESULTS,open("res_core2.json","w"))
print("TOTAL",len(RESULTS),"FAIL",sum(1 for r in RESULTS if not r[1]))
