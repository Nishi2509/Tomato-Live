from q import *
NEAR=(28.6139,77.2090)
AD=login("admin@tomato.test")["access_token"]
sfx=uuid.uuid4().hex[:8]
# 1 sign up (wait for the register bucket)
s,j,_,_=call("GET","/actuator/health")
for _ in range(10):
    s,j,h,_=call("POST","/api/auth/register",body={"email":f"mix_{sfx}@example.com","password":"Passw0rd1","name":"Mix Customer","home_lat":NEAR[0]+0.02,"home_lng":NEAR[1]+0.02})
    if s!=429: break
    time.sleep(15)
chk("MIX 1 new customer signs up 201",s==201,(s,j)); CT=j["access_token"]; CID=j["actor_id"]
# 2 riders near
_,A=eval_actors(2,0,0,NEAR,2); R=A["riders"]
# 3 admin registers restaurant
body={"email":f"mixrest_{sfx}@example.com","password":"Passw0rd1","name":"Mix Kitchen "+sfx,"lat":NEAR[0],"lng":NEAR[1],"default_prep_minutes":5,"menu_items":[{"name":"Starter A","price":80},{"name":"Starter B","price":120}]}
s,NR,_,_=call("POST","/api/admin/restaurants",AD,body); chk("MIX 2 admin registers restaurant 201",s==201,(s,NR))
lg=login(body["email"],"Passw0rd1"); RT=lg["access_token"]; RID=NR["id"]
chk("MIX 3 restaurant logs in",lg["role"]=="RESTAURANT" and lg["actor_id"]==RID,lg)
# 4 menu edits
M=f"/api/restaurants/{RID}/menu/items"
s,m,_,_=call("GET",M,RT); byname={x["name"]:x for x in m["items"]}
s,j,_,_=call("POST",M,RT,{"name":"Chef Special","price":180}); chk("MIX 4a add item",s==201,(s,j)); chef=j
s,j,_,_=call("PATCH",f"{M}/{byname['Starter A']['id']}",RT,{"price":90}); chk("MIX 4b reprice",s==200 and float(j["price"])==90,(s,j))
s,j,_,_=call("PATCH",f"{M}/{byname['Starter B']['id']}",RT,{"available":False}); chk("MIX 4c hide",s==200,(s,j))
# 5 customer lists restaurants, sees new one, public menu
s,l,_,_=call("GET","/api/restaurants",CT); mine=[x for x in l["items"] if x["id"]==RID]
chk("MIX 5 customer sees new restaurant in list",s==200 and mine and mine[0]["name"]==body["name"],(s,mine))
s,pm,_,_=call("GET",f"/api/restaurants/{RID}/menu",CT); pn={x["name"]:x for x in pm["items"]}
chk("MIX 5b public menu: A@90, Chef@180, B hidden",set(pn)=={"Starter A","Chef Special"} and float(pn["Starter A"]["price"])==90,pm)
s,j,_,_=call("POST","/api/orders",CT,{"restaurant_id":RID,"items":[{"item_id":byname["Starter B"]["id"],"quantity":1}]},headers={"Idempotency-Key":uuid.uuid4().hex}); chk("MIX 6 hidden item rejected 400",s==400,(s,j))
s,o,_,_=call("POST","/api/orders",CT,{"restaurant_id":RID,"items":[{"item_id":pn["Starter A"]["id"],"quantity":2},{"item_id":pn["Chef Special"]["id"],"quantity":1}]},headers={"Idempotency-Key":uuid.uuid4().hex})
chk("MIX 7 order placed, total 2*90+180=360",s==201 and float(o["total"])==360 and o["status"]=="PLACED",(s,o)); oid=o["id"]
EVS,ST,T=sse(f"/api/orders/{oid}/track",CT,maxsec=200); time.sleep(1)
chk("MIX 8 SSE open snapshot",ST["status"]==200 and EVS and EVS[0][1]=="snapshot",(ST,EVS))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",RT,{"status":"ACCEPTED"}); chk("MIX 9 accept unpaid 409",s==409,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/pay",CT); chk("MIX 10 Pay now 200",s==200,(s,j))
s,l,_,_=call("GET","/api/orders",RT); chk("MIX 11 restaurant sees the order in its list",s==200 and oid in json.dumps(l),(s,str(l)[:200]))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",RT,{"status":"ACCEPTED","prep_minutes":2}); chk("MIX 12 accept",s==200,(s,j))
def pingall():
    for r,o in zip(R,(0.002,0.004)): ping(r["id"],r["token"],NEAR[0]+o,NEAR[1])
pingall()
s,j,_,_=call("POST",f"/api/orders/{oid}/status",RT,{"status":"READY"}); chk("MIX 13 ready",s==200,(s,j))
off=None; t0=time.time()
while time.time()-t0<12 and not off:
    pingall()
    for r in R:
        o_=call("GET",f"/api/riders/{r['id']}/offers",r["token"])[1]["offers"]
        if o_: off=(r,o_[0]); break
    time.sleep(0.4)
chk("MIX 14 a rider is offered the new restaurant's order",bool(off) and off[1]["order_id"]==oid,off)
r,of=off
s,j,_,_=call("POST",f"/api/riders/{r['id']}/offers/{of['offer_id']}/accept",r["token"]); chk("MIX 15 rider accepts",s==200,(s,j))
for i in range(3): ping(r["id"],r["token"],NEAR[0]+0.002-i*0.0007,NEAR[1]); time.sleep(0.6)
s,j,_,_=call("POST",f"/api/orders/{oid}/status",r["token"],{"status":"PICKED_UP"}); chk("MIX 16 picked up",s==200,(s,j))
for i in range(4): ping(r["id"],r["token"],NEAR[0]+0.005*i,NEAR[1]+0.005*i); time.sleep(0.7)
s,j,_,_=call("POST",f"/api/orders/{oid}/status",r["token"],{"status":"DELIVERED"}); chk("MIX 17 delivered",s==200 and j["status"]=="DELIVERED",(s,j))
T.join(15); kinds=[e[1] for e in EVS if e[1]!="comment"]
chk("MIX 18 customer SSE ends with end DELIVERED",ST["closed"] and kinds[-1]=="end" and json.loads(EVS[-1][2]).get("status")=="DELIVERED",(kinds,ST))
chk("MIX 18b SSE had location+eta+status",{"location","eta","status"}<=set(kinds),kinds)
ids=[int(e[0]) for e in EVS if e[0] and e[0].isdigit()]; chk("MIX 18c SSE ids non-decreasing",ids==sorted(ids),ids)
s,g,_,_=call("GET",f"/api/orders/{oid}",CT); chk("MIX 19 order DELIVERED, PAID, 360, rider shown",g["status"]=="DELIVERED" and g["payment_status"]=="PAID" and float(g["total"])==360 and g.get("rider") and g.get("delivered_at"),g)
s,rs,_,_=call("GET",f"/api/riders/{r['id']}",r["token"]); chk("MIX 19b rider load back to 0",rs["active_load"]==0,rs)
s,st_,_,_=call("GET","/api/admin/dispatch/stats",AD); chk("MIX 20 admin stats invariants 0/0",st_["double_assignments"]==0 and st_["riders_over_capacity"]==0,st_)
s,sg,_,_=call("GET","/api/admin/surge",AD); chk("MIX 20b admin surge 200",s==200,(s,str(sg)[:100]))
s,dl,_,_=call("GET","/api/admin/delays",AD); chk("MIX 20c admin delays 200",s==200,(s,str(dl)[:100]))
s,ad,_,_=call("GET",f"/api/orders/{oid}",AD); chk("MIX 20d admin sees the order",s==200 and ad["status"]=="DELIVERED",s)
s,aj,_,_=call("POST","/api/support/ask",CT,{"question":"Where is my order?","order_id":oid}); chk("MIX 21 support ask on delivered order mentions DELIVERED",s==200 and aj.get("status")=="DELIVERED",(s,aj))
# old-price orders unaffected after re-price
call("PATCH",f"{M}/{pn['Starter A']['id']}",RT,{"price":10})
s,g,_,_=call("GET",f"/api/orders/{oid}",CT); chk("MIX 22 re-price after delivery leaves old order total",float(g["total"])==360,g)
# customer's home location used for drop (drop near home)
drop=g.get("drop") or g.get("delivery") or g.get("dropoff"); print("order keys",list(g.keys()))
json.dump(RESULTS,open("res_mixed.json","w"))
print("TOTAL",len(RESULTS),"FAIL",sum(1 for r in RESULTS if not r[1]))
