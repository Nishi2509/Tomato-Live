from q import *
import random
NEAR=(19.0760,72.8777)
s,A=eval_actors(3,1,2,NEAR,2)
chk("AC-009.1 eval actors 200 with ids+tokens", s==200 and len(A["riders"])==3 and A["restaurants"][0].get("token") and A["customers"][0].get("id"), s)
R=A["riders"]; REST=A["restaurants"][0]; C1,C2=A["customers"]
def me(tok): return call("GET","/api/auth/me",tok)
s,j,_,_=me(C1["token"]); chk("AC-001.2 eval token works as bearer (me)", s==200 and j.get("role")=="CUSTOMER", (s,j))
s,j,_,_=me(R[0]["token"]); chk("eval rider token role RIDER", s==200 and j.get("role")=="RIDER", (s,j))
s,j,_,_=me(REST["token"]); chk("eval rest token role RESTAURANT", s==200 and j.get("role")=="RESTAURANT", (s,j))
# auth basics
s,j,h,_=call("GET","/api/auth/me"); chk("AC-001.1 no token 401", s==401 and "problem+json" in h.get("content-type",""), (s,h.get("content-type")))
s,j,h,_=call("GET","/api/auth/me","garbage.token.x"); chk("AC-001.1 invalid token 401 problem json", s==401 and j and j.get("status")==401 and j.get("type"), (s,j))
s,j,_,_=call("POST","/api/auth/login",body={"email":"customer1@tomato.test","password":"wrong"}); chk("login wrong password 401", s==401,(s,j))
s,j,_,_=call("POST","/api/auth/login",body={"email":"","password":""}); chk("AC-001.3 login validation 400 w/ errors[]", s==400 and j.get("errors"),(s,j))
# ping riders: rider0 closest to restaurant lat/lng
rl=A["restaurants"][0]
s,mj,_,_=call("GET",f"/api/restaurants/{REST['id']}/menu",C1["token"]); items=mj["items"]
chk("menu has items", s==200 and len(items)>=2,(s,mj))
# restaurant location from list
s,lst,_,_=call("GET","/api/restaurants",C1["token"])
rest_info=[x for x in lst["items"] if x["id"]==REST["id"]][0]; rlat,rlng=rest_info["lat"],rest_info["lng"]
def pingall(offsets=(0.001,0.004,0.008)):
    for r,o in zip(R,offsets):
        s,_,_,_=ping(r["id"],r["token"],rlat+o,rlng)
        if s not in (200,202,204): print("PING FAIL",s)
pingall()
chk("AC-004.1 ping accepted 202/204", ping(R[0]["id"],R[0]["token"],rlat+0.001,rlng)[0] in (202,204))
s,j,_,_=ping(R[1]["id"],R[0]["token"],rlat,rlng); chk("ping other rider id 403", s==403,(s,j))
s,j,_,_=ping(R[0]["id"],C1["token"],rlat,rlng); chk("ping as customer 403", s==403,(s,j))
s,j,_,_=call("POST",f"/api/riders/{R[0]['id']}/location",R[0]["token"],{"lat":95,"lng":0}); chk("AC-001.3 ping lat 95 -> 400",s==400,(s,j))
s,j,_,_=call("POST",f"/api/riders/{R[0]['id']}/location",R[0]["token"],{"lat":12,"lng":200}); chk("ping lng 200 -> 400",s==400,(s,j))
# ---------- order create / idempotency
def mk(cust, key, qty=2, item=None, rid=None):
    it=item or items[0]
    return call("POST","/api/orders",cust["token"],{"restaurant_id":rid or REST["id"],"items":[{"item_id":it["id"],"quantity":qty}]},headers={"Idempotency-Key":key})
K="k-"+uuid.uuid4().hex
s,o1,h,_=mk(C1,K)
chk("AC-002.1 create 201 PLACED with id,status,total", s==201 and o1["status"]=="PLACED" and o1["id"] and o1["total"], (s,o1))
chk("AC-002.5 total = price*qty server-side", abs(float(o1["total"])-2*items[0]["price"])<0.01,(o1["total"],items[0]["price"]))
s,o1b,h,_=mk(C1,K); chk("AC-002.2 replay same key+body -> same order", s in(200,201) and o1b["id"]==o1["id"],(s,o1b))
s,j,_,_=mk(C1,K,qty=3); chk("AC-002.3 same key diff body -> 409/422 problem", s in(409,422) and j.get("status")==s,(s,j))
s,j,_,_=call("POST","/api/orders",C1["token"],{"restaurant_id":REST["id"],"items":[{"item_id":items[0]["id"],"quantity":1}]}); chk("AC-002.4 missing key 400",s==400,(s,j))
# concurrent same key
K2="k-"+uuid.uuid4().hex; res=[]
ths=[threading.Thread(target=lambda: res.append(mk(C1,K2))) for _ in range(10)]
[t.start() for t in ths]; [t.join() for t in ths]
ids={r[1]["id"] for r in res if r[1] and "id" in r[1]}
chk("AC-002.2 10 concurrent same key -> one order", len(ids)==1 and all(r[0] in(200,201) for r in res),([r[0] for r in res],ids))
s,j,_,_=call("POST","/api/orders",C1["token"],{"restaurant_id":REST["id"],"items":[{"item_id":items[0]["id"],"quantity":-1}]},headers={"Idempotency-Key":"k-"+uuid.uuid4().hex}); chk("AC-001.3 negative qty 400 errors[]", s==400 and j.get("errors"),(s,j))
s,j,_,_=call("POST","/api/orders",C1["token"],{"restaurant_id":REST["id"],"items":[]},headers={"Idempotency-Key":"k-"+uuid.uuid4().hex}); chk("empty items 400",s==400,(s,j))
s,j,_,_=call("POST","/api/orders",REST["token"],{"restaurant_id":REST["id"],"items":[{"item_id":items[0]["id"],"quantity":1}]},headers={"Idempotency-Key":"k-"+uuid.uuid4().hex}); chk("restaurant cannot place order 403",s==403,(s,j))
s,j,_,_=call("POST","/api/orders",C1["token"],{"restaurant_id":str(uuid.uuid4()),"items":[{"item_id":items[0]["id"],"quantity":1}]},headers={"Idempotency-Key":"k-"+uuid.uuid4().hex}); chk("unknown restaurant 404/400",s in(404,400),(s,j))
# client total ignored
s,j,_,_=call("POST","/api/orders",C1["token"],{"restaurant_id":REST["id"],"total":1,"items":[{"item_id":items[1]["id"],"quantity":1,"price":0.01}]},headers={"Idempotency-Key":"k-"+uuid.uuid4().hex}); chk("AC-002.5 client total/price ignored for menu item", s==201 and abs(float(j["total"])-items[1]["price"])<0.01,(s,j))
# GET ownership
oid=o1["id"]
s,j,_,_=call("GET",f"/api/orders/{oid}",C1["token"]); chk("AC-003.7 GET own order",s==200 and j["id"]==oid and "items" in j,(s,j))
s,j,_,_=call("GET",f"/api/orders/{oid}",C2["token"]); chk("GET other customer's order 403",s==403,(s,j))
s,j,_,_=call("GET",f"/api/orders/{oid}",REST["token"]); chk("GET by own restaurant 200",s==200,(s,j))
s,j,_,_=call("GET",f"/api/orders/{oid}",R[0]["token"]); chk("GET by unassigned rider 403",s==403,(s,j))
s,j,_,_=call("GET",f"/api/orders/{uuid.uuid4()}",C1["token"]); chk("GET unknown order 404 problem",s==404 and j.get("status")==404,(s,j))
s,j,_,_=call("GET",f"/api/orders/not-a-uuid",C1["token"]); chk("GET malformed id 400/404 problem",s in(400,404) and j,(s,j))
adm=login("admin@tomato.test"); AD=adm["access_token"]
s,j,_,_=call("GET",f"/api/orders/{oid}",AD); chk("GET admin 200",s==200,(s,j))
s,j,_,_=call("GET","/api/orders?page=0&size=5",C1["token"]); chk("list own orders",s==200,(s,str(j)[:100]))
# accept before payment
s,j,_,_=call("POST",f"/api/orders/{oid}/status",REST["token"],{"status":"ACCEPTED"}); chk("AC-003.4 accept before pay 409",s==409,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",REST["token"],{"status":"READY"}); chk("AC-003.2 skip PLACED->READY 409",s==409,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",C1["token"],{"status":"ACCEPTED"}); chk("customer cannot accept 403",s==403,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",REST["token"],{"status":"BOGUS"}); chk("bogus status 400",s==400,(s,j))
# ----- webhook
tot=o1["total"]
s,j,h,_=webhook(oid,tot,sig="t=1,v1=zz"); chk("AC-007.2 forged/stale sig 401",s==401,(s,j))
s,j,_,_=webhook(oid,tot,sig="garbage"); chk("AC-007.2 malformed header 400",s==400,(s,j))
body=json.dumps({"id":"e1","type":"payment.succeeded","data":{"order_id":oid,"amount":tot}}).encode()
s,j,_,_=call("POST","/api/payments/webhook",raw=body,headers={"X-Signature":sign(body,secret="wrongsecret")}); chk("AC-007.2 wrong secret 401",s==401,(s,j))
s,j,_,_=call("POST","/api/payments/webhook",raw=body); chk("missing sig header 400/401",s in(400,401),(s,j))
s,j,_,_=webhook(oid,tot,t=int(time.time())-3600); chk("AC-007.3 stale timestamp 401",s==401,(s,j))
s,j,_,_=webhook(oid,tot,t=int(time.time())+3600); chk("future timestamp 401",s==401,(s,j))
big=b'{"id":"big","type":"payment.succeeded","pad":"'+b"a"*70000+b'"}'
s,j,_,_=call("POST","/api/payments/webhook",raw=big,headers={"X-Signature":sign(big),"Content-Type":"application/json"}); chk("webhook >64KB -> 413",s==413,(s,j))
s,j,_,_=webhook(oid,float(tot)+5); chk("webhook wrong amount 422",s==422,(s,j))
s,j,_,_=call("GET",f"/api/orders/{oid}",C1["token"]); chk("order still unpaid after bad webhooks",j.get("payment_status") in("UNPAID",None,"PENDING"),(j.get("payment_status")))
s,j,_,_=webhook(str(uuid.uuid4()),10); chk("webhook unknown order 404",s==404,(s,j))
EV="evt_"+uuid.uuid4().hex
s,j,_,_=webhook(oid,tot,evt=EV); chk("AC-007.4 valid webhook 200 PAID",s==200 and j.get("payment_status")=="PAID",(s,j))
s,j,_,_=webhook(oid,tot,evt=EV); chk("AC-007.3 replay event id 409",s==409,(s,j))
s,j,_,_=call("GET",f"/api/orders/{oid}",C1["token"]); chk("order payment_status PAID",j.get("payment_status")=="PAID",j.get("payment_status"))
# ---- SSE access checks (before the delivery)
ev,st,t=sse(f"/api/orders/{oid}/track",C2["token"],maxsec=5); t.join(6); chk("AC-006.1 SSE other customer 403",st["status"]==403,st)
ev,st,t=sse(f"/api/orders/{oid}/track",None,maxsec=5); t.join(6); chk("SSE no token 401",st["status"]==401,st)
ev,st,t=sse(f"/api/orders/{uuid.uuid4()}/track",C1["token"],maxsec=5); t.join(6); chk("SSE unknown order 404",st["status"]==404,st)
ev,st,t=sse(f"/api/orders/{oid}/track",REST["token"],maxsec=5); t.join(6); chk("SSE restaurant 403",st["status"]==403,st)
# main stream via access_token query
EVS,ST,T=sse(f"/api/orders/{oid}/track",None,query_token=C1["token"],maxsec=240)
time.sleep(1.5)
chk("AC-006.2 SSE access_token query ok, snapshot first", ST["status"]==200 and "text/event-stream" in (ST.get("ctype") or "") and EVS and EVS[0][1]=="snapshot",(ST,EVS[:1]))
# accept with prep
s,j,_,_=call("POST",f"/api/orders/{oid}/status",REST["token"],{"status":"ACCEPTED","prep_minutes":10}); chk("AC-003.3 restaurant ACCEPTED w/ prep",s==200 and j["status"]=="ACCEPTED",(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",REST["token"],{"status":"ACCEPTED"}); chk("repeat ACCEPTED 409",s==409,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",REST["token"],{"status":"PLACED"}); chk("backwards 409",s==409,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",C1["token"],{"status":"CANCELLED"}); chk("AC-003.5 customer cancel ACCEPTED not allowed (403/409)",s in(403,409),(s,j))
pingall()
s,j,_,_=call("POST",f"/api/orders/{oid}/status",REST["token"],{"status":"READY"}); chk("restaurant READY 200",s==200 and j["status"]=="READY",(s,j))
def offers(r):
    s,j,_,_=call("GET",f"/api/riders/{r['id']}/offers",r["token"]); return j["offers"] if s==200 else None
def wait_offer(r,secs=8):
    t0=time.time()
    while time.time()-t0<secs:
        o=offers(r)
        if o: return o
        time.sleep(0.3)
    return []
# nearest rider is R[0]
o=wait_offer(R[0],10); chk("AC-005.2/NFR-002 nearest rider offered, shape offer_id/order_id", bool(o) and o[0]["order_id"]==oid and o[0].get("offer_id"),(o))
chk("farther riders not offered yet", not offers(R[1]) and not offers(R[2]), (offers(R[1]),offers(R[2])))
s,j,_,_=call("GET",f"/api/riders/{R[0]['id']}/offers",R[1]["token"]); chk("other rider cannot read offers 403",s==403,(s,j))
s,j,_,_=call("POST",f"/api/riders/{R[1]['id']}/offers/{o[0]['offer_id']}/accept",R[1]["token"]); chk("wrong rider accept 403/404/409",s in(403,404,409),(s,j))
off0=o[0]["offer_id"]; t_off0=time.time()
s,j,_,_=call("POST",f"/api/riders/{R[0]['id']}/offers/{off0}/decline",R[0]["token"]); chk("decline 200/204",s in(200,204),(s,j))
s,j,_,_=call("POST",f"/api/riders/{R[0]['id']}/offers/{off0}/accept",R[0]["token"]); chk("AC-005.6 accept declined offer 409/410",s in(409,410),(s,j))
pingall()
o=wait_offer(R[1],10); chk("re-offer to next rider after decline", bool(o) and o[0]["order_id"]==oid,o)
off1=o[0]["offer_id"]; t1=time.time()
# let it expire 30s (keep pinging so riders stay online)
for _ in range(7):
    time.sleep(5); pingall()
    if time.time()-t1>33: break
o=wait_offer(R[2],8); chk("AC-005.5 expired offer -> next rider offered", bool(o) and o[0]["order_id"]==oid,o)
s,j,_,_=call("POST",f"/api/riders/{R[1]['id']}/offers/{off1}/accept",R[1]["token"]); chk("AC-005.6 accept after 30s -> 410",s==410,(s,j))
off2=o[0]["offer_id"]
s,j,_,_=call("POST",f"/api/riders/{R[2]['id']}/offers/{off2}/accept",R[2]["token"]); chk("AC-005.4 accept -> assigned",s==200 and j.get("rider_id")==R[2]["id"],(s,j))
s,j,_,_=call("POST",f"/api/riders/{R[2]['id']}/offers/{off2}/accept",R[2]["token"]); chk("accept twice 409",s==409,(s,j))
s,j,_,_=call("GET",f"/api/orders/{oid}",C1["token"]); chk("order shows assigned rider",bool(j.get("rider")),j.get("rider"))
# pickup by wrong rider
s,j,_,_=call("POST",f"/api/orders/{oid}/status",R[0]["token"],{"status":"PICKED_UP"}); chk("AC-003.3 unassigned rider PICKED_UP 403",s==403,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",REST["token"],{"status":"PICKED_UP"}); chk("restaurant PICKED_UP 403",s==403,(s,j))
for i in range(3):
    ping(R[2]["id"],R[2]["token"],rlat+0.003-i*0.001,rlng); time.sleep(0.6)
s,j,_,_=call("POST",f"/api/orders/{oid}/status",R[2]["token"],{"status":"DELIVERED"}); chk("skip READY->DELIVERED 409",s==409,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",R[2]["token"],{"status":"PICKED_UP"}); chk("rider PICKED_UP",s==200 and j["status"]=="PICKED_UP",(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",AD,{"status":"CANCELLED"}); chk("AC-003.5 admin cancel after PICKED_UP 409",s==409,(s,j))
for i in range(4):
    ping(R[2]["id"],R[2]["token"],rlat-0.002*i,rlng+0.003*i); time.sleep(0.7)
s,j,_,_=call("POST",f"/api/orders/{oid}/status",R[2]["token"],{"status":"DELIVERED"}); chk("rider DELIVERED",s==200 and j["status"]=="DELIVERED",(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",AD,{"status":"CANCELLED"}); chk("cancel after DELIVERED 409",s==409,(s,j))
T.join(15)
kinds=[e[1] for e in EVS if e[1]!="comment"]
chk("AC-006.5 SSE stream closed with end", ST["closed"] and kinds[-1]=="end",(kinds[-5:],ST))
for k in ("snapshot","status","location","eta"): chk(f"AC-006.2 SSE has {k}",k in kinds,kinds)
ids=[int(e[0]) for e in EVS if e[0] and e[0].isdigit()]
chk("SSE ids never go backwards", ids==sorted(ids),ids)
sts=[json.loads(e[2]).get("status") for e in EVS if e[1]=="status"]
chk("SSE statuses include READY, PICKED_UP, DELIVERED", {"READY","PICKED_UP","DELIVERED"}<=set(sts),sts)
etas=[json.loads(e[2])["eta_seconds"] for e in EVS if e[1]=="eta"]
chk("AC-006.3 ETA never negative", etas and min(etas)>=0,etas[:20])
# after-end connect to a delivered order still works (snapshot+end)
EV2,ST2,T2=sse(f"/api/orders/{oid}/track",C1["token"],maxsec=10); T2.join(11)
chk("connect to delivered order gets snapshot then closes", ST2["status"]==200 and ST2["closed"] and EV2 and EV2[0][1]=="snapshot",( ST2,[e[1] for e in EV2]))
json.dump({"A":A},open("actors_core1.json","w"))
json.dump(RESULTS,open("res_core1.json","w"))
print("TOTAL",len(RESULTS),"FAIL",sum(1 for r in RESULTS if not r[1]))
