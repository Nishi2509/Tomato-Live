from q import *
AD=login("admin@tomato.test")["access_token"]
NEAR=(22.5726,88.3639)
_,A=eval_actors(1,1,2,NEAR,2); RB_=A["restaurants"][0]; C1,C2=A["customers"]; RIDER=A["riders"][0]
_,A2=eval_actors(0,1,0,NEAR,2); RC=A2["restaurants"][0]
RA=RB_
cust=lambda: C1["token"]
# --- restaurants list
for name,tok in (("customer",C1["token"]),("restaurant",RA["token"]),("rider",RIDER["token"]),("admin",AD)):
    s,j,_,_=call("GET","/api/restaurants",tok); chk(f"AC-015.1 GET /api/restaurants as {name} 200",s==200 and "items" in j,(s,str(j)[:100]))
s,j,_,_=call("GET","/api/restaurants"); chk("restaurants list anonymous 401",s==401,(s,j))
s,j,_,_=call("GET","/api/restaurants",C1["token"]); L=j["items"]
chk("restaurant list fields id,name,lat,lng,default_prep_minutes", all(all(k in x for k in("id","name","lat","lng","default_prep_minutes")) for x in L),L[:1])
names=[x["name"] for x in L]; chk("restaurant list sorted by name (case-insens.)",names==sorted(names,key=str.lower) or names==sorted(names),names)
chk("list includes demo + eval restaurants", {"Demo Biryani House","Demo Pizza Corner"}<=set(names) and RA["id"] in [x["id"] for x in L],names)
# --- menu management
M=f"/api/restaurants/{RA['id']}/menu/items"
s,j,_,_=call("GET",M,RA["token"]); chk("AC-016 owner lists managed menu 200",s==200 and j.get("items"),(s,j))
base=j["items"]; chk("managed item has id,name,price,available", all(k in base[0] for k in("id","name","price","available")),base[0])
s,j,_,_=call("GET",M,RC["token"]); chk("AC-016.1 other restaurant list 403",s==403,(s,j))
s,j,_,_=call("GET",M,C1["token"]); chk("customer list managed menu 403",s==403,(s,j))
s,j,_,_=call("GET",M,RIDER["token"]); chk("rider managed menu 403",s==403,(s,j))
s,j,_,_=call("GET",M); chk("anon managed menu 401",s==401,(s,j))
s,j,_,_=call("GET",M,AD); chk("admin managed menu (403 or 200) documented",s in(200,403),(s,j)); admin_menu=s
s,j,h,_=call("POST",M,RA["token"],{"name":"  Test Dosa  ","price":120.5}); chk("add item 201 + Location, name trimmed",s==201 and j["name"]=="Test Dosa" and abs(float(j["price"])-120.5)<.001 and j["available"] is True and "location" in h,(s,j,h.get("location")))
dosa=j["id"]
s,j,_,_=call("POST",M,RC["token"],{"name":"Hack","price":10}); chk("AC-016.1 other restaurant add 403",s==403,(s,j))
s,j,_,_=call("POST",M,C1["token"],{"name":"Hack","price":10}); chk("customer add 403",s==403,(s,j))
s,j,_,_=call("POST",M,None,{"name":"Hack","price":10}); chk("anon add 401",s==401,(s,j))
for nm,body in (("empty name",{"name":"","price":10}),("blank name",{"name":"   ","price":10}),("81-char name",{"name":"a"*81,"price":10}),("missing name",{"price":10}),("price 0",{"name":"z","price":0}),("price negative",{"name":"z","price":-5}),("price 100000.01",{"name":"z","price":100000.01}),("price 100001",{"name":"z","price":100001}),("price 1e9",{"name":"z","price":1000000000}),("3 decimals",{"name":"z","price":1.234}),("missing price",{"name":"z"}),("price string",{"name":"z","price":"abc"}),("price null",{"name":"z","price":None})):
    s,j,_,_=call("POST",M,RA["token"],body); chk(f"AC-016 add validation: {nm} -> 400 problem",s==400 and j and j.get("status")==400,(s,j))
s,j,_,_=call("POST",M,RA["token"],{"name":"a"*80,"price":100000}); chk("add 80-char name + price 100000 boundary 201",s==201,(s,j))
s,j,_,_=call("POST",M,RA["token"],{"name":"Cheap","price":0.01}); chk("add price 0.01 boundary 201",s==201,(s,j))
s,j,_,_=call("POST",M,RA["token"],raw=b"{bad",headers={"Content-Type":"application/json"}); chk("add malformed JSON 400",s==400,(s,j))
s,j,_,_=call("POST",M,RA["token"],{"name":"Role","price":10,"restaurant_id":RC["id"],"available":False}); chk("add ignores extra fields (restaurant_id)",s==201,(s,j))
s,j2,_,_=call("GET",f"/api/restaurants/{RC['id']}/menu/items",RC["token"]); chk("extra restaurant_id did not leak item to other restaurant","Role" not in [x["name"] for x in j2["items"]],j2)
# public menu has dosa
def pub(tok=None): return call("GET",f"/api/restaurants/{RA['id']}/menu",tok or C1["token"])[1]["items"]
chk("new item in public menu",dosa in [x["id"] for x in pub()],pub())
# patch
P=f"{M}/{dosa}"
s,j,_,_=call("PATCH",P,RA["token"],{"price":150}); chk("AC-016 PATCH price",s==200 and float(j["price"])==150 and j["name"]=="Test Dosa",(s,j))
s,j,_,_=call("PATCH",P,RA["token"],{"name":"Masala Dosa"}); chk("PATCH name",s==200 and j["name"]=="Masala Dosa" and float(j["price"])==150,(s,j))
s,j,_,_=call("PATCH",P,RA["token"],{}); chk("PATCH empty body 400",s==400,(s,j))
s,j,_,_=call("PATCH",P,RA["token"],{"price":0}); chk("PATCH price 0 400",s==400,(s,j))
s,j,_,_=call("PATCH",P,RA["token"],{"price":100001}); chk("PATCH price>100000 400",s==400,(s,j))
s,j,_,_=call("PATCH",P,RA["token"],{"name":""}); chk("PATCH empty name 400",s==400,(s,j))
s,j,_,_=call("PATCH",P,RA["token"],{"available":"maybe"}); chk("PATCH available non-bool 400",s==400,(s,j))
s,j,_,_=call("PATCH",P,RC["token"],{"price":1}); chk("AC-016.1 other restaurant PATCH my item (via my path) 403",s==403,(s,j))
s,j,_,_=call("PATCH",f"/api/restaurants/{RC['id']}/menu/items/{dosa}",RC["token"],{"price":1}); chk("AC-016.1 other restaurant PATCH foreign item via own path 404",s==404,(s,j))
s,j,_,_=call("PATCH",f"/api/restaurants/{RC['id']}/menu/items/{dosa}",RA["token"],{"price":1}); chk("RA patches via RC path 403",s==403,(s,j))
s,j,_,_=call("PATCH",P,C1["token"],{"price":1}); chk("customer PATCH 403",s==403,(s,j))
s,j,_,_=call("PATCH",P,None,{"price":1}); chk("anon PATCH 401",s==401,(s,j))
s,j,_,_=call("PATCH",f"{M}/{uuid.uuid4()}",RA["token"],{"price":1}); chk("PATCH unknown item 404",s==404,(s,j))
s,j,_,_=call("PATCH",f"{M}/not-a-uuid",RA["token"],{"price":1}); chk("PATCH malformed item id 400/404",s in(400,404),(s,j))
s,j,_,_=call("DELETE",P,RA["token"]); chk("no delete (405/404)",s in(404,405),(s,j))
s,j,_,_=call("GET",f"/api/restaurants/{uuid.uuid4()}/menu/items",RA["token"]); chk("managed menu unknown restaurant 403/404",s in(403,404),(s,j))
# price change doesn't alter existing orders
def order(c,items,rid=None,key=None): return call("POST","/api/orders",c["token"],{"restaurant_id":rid or RA["id"],"items":items},headers={"Idempotency-Key":key or uuid.uuid4().hex})
s,o,_,_=order(C1,[{"item_id":dosa,"quantity":2}]); chk("order with item at price 150 -> total 300",s==201 and float(o["total"])==300,(s,o))
call("PATCH",P,RA["token"],{"price":99.99})
s,o_after,_,_=call("GET",f"/api/orders/{o['id']}",C1["token"]); chk("AC-016.3 price change leaves existing order total",float(o_after["total"])==300,o_after)
s,o2,_,_=order(C1,[{"item_id":dosa,"quantity":2}]); chk("new order uses new price 199.98",s==201 and abs(float(o2["total"])-199.98)<.001,(s,o2))
# hide
s,j,_,_=call("PATCH",P,RA["token"],{"available":False}); chk("AC-016 hide item",s==200 and j["available"] is False,(s,j))
chk("AC-016.2 hidden item absent from public menu",dosa not in [x["id"] for x in pub()],pub())
s,j,_,_=call("GET",M,RA["token"]); chk("hidden item still in owner's managed list",dosa in [x["id"] for x in j["items"]],j)
s,j,_,_=order(C1,[{"item_id":dosa,"quantity":1}]); chk("AC-016.2 order with hidden item id -> 400 problem",s==400 and j.get("status")==400,(s,j))
s,j,_,_=order(C1,[{"name":"Masala Dosa","quantity":1,"price":1}]); chk("order with hidden item by name -> 400",s==400,(s,j))
s,j,_,_=order(C1,[{"name":"MASALA DOSA","quantity":1}]); chk("hidden by name upper-case -> 400",s==400,(s,j))
vis=pub()[0]
s,j,_,_=order(C1,[{"item_id":vis["id"],"quantity":1},{"item_id":dosa,"quantity":1}]); chk("mixed visible+hidden order -> 400, no order created",s==400,(s,j))
s,j,_,_=order(C1,[{"name":"Mystery Dish","quantity":2,"price":55}]); chk("AC-016.2 unknown item with client price keeps fallback",s==201 and float(j["total"])==110,(s,j))
s,j,_,_=order(C1,[{"name":"Mystery Dish","quantity":1}]); chk("unknown item no price -> default 199",s==201 and float(j["total"])==199,(s,j))
s,j,_,_=order(C1,[{"item_id":vis["id"],"quantity":1}]); chk("visible item still orderable",s==201,(s,j))
s,j,_,_=call("PATCH",P,RA["token"],{"available":True,"price":100}); chk("show item again",s==200 and j["available"] is True,(s,j))
chk("shown item back in public menu",dosa in [x["id"] for x in pub()],pub())
s,j,_,_=order(C1,[{"item_id":dosa,"quantity":1}]); chk("shown item orderable at price 100",s==201 and float(j["total"])==100,(s,j))
# hidden item at other restaurant doesn't affect same-named at another
# --- admin restaurants
suffix=uuid.uuid4().hex[:8]
AR="/api/admin/restaurants"
body={"email":f"rest_{suffix}@example.com","password":"Passw0rd1","name":"QA Kitchen "+suffix,"lat":22.58,"lng":88.37,"default_prep_minutes":12,"menu_items":[{"name":"Starter A","price":80},{"name":"Starter B","price":120.5}]}
s,j,_,_=call("POST",AR,AD,body); chk("AC-018 admin creates restaurant 201 id,name,email",s==201 and j.get("id") and j.get("name")==body["name"] and j.get("email")==body["email"],(s,j)); NR=j
for nm,tok in (("anon",None),("customer",C1["token"]),("restaurant",RA["token"]),("rider",RIDER["token"])):
    b2=dict(body,email=f"x{nm}_{suffix}@example.com"); s,j,_,_=call("POST",AR,tok,b2); chk(f"AC-018 {nm} POST admin/restaurants -> {401 if tok is None else 403}",s==(401 if tok is None else 403),(s,j))
s,j,_,_=call("POST",AR,AD,body); chk("AC-018 duplicate email 409",s==409,(s,j))
s,j,_,_=call("POST",AR,AD,dict(body,email=body["email"].upper())); chk("duplicate email upper-case 409",s==409,(s,j))
s,j,_,_=call("POST",AR,AD,dict(body,email="customer1@tomato.test")); chk("duplicate of customer email 409",s==409,(s,j))
def vb(**kw): 
    b=dict(body,email=f"v{uuid.uuid4().hex[:8]}@example.com"); b.update(kw); return b
for nm,kw in (("lat 85.06",dict(lat=85.06)),("lat -85.06",dict(lat=-85.06)),("lat 91",dict(lat=91)),("lng 180.1",dict(lng=180.1)),("lng -181",dict(lng=-181)),("missing lat",dict(lat=None)),("missing lng",dict(lng=None)),("bad email",dict(email="nope")),("weak password",dict(password="abc")),("no digit pw",dict(password="abcdefghij")),("missing name",dict(name="")),("prep 0",dict(default_prep_minutes=0)),("prep 121",dict(default_prep_minutes=121)),("menu price 100001",dict(menu_items=[{"name":"x","price":100001}])),("menu price 200000",dict(menu_items=[{"name":"x","price":200000}])),("menu price 0",dict(menu_items=[{"name":"x","price":0}])),("menu price negative",dict(menu_items=[{"name":"x","price":-1}])),("menu item no name",dict(menu_items=[{"price":5}])),("51 menu items",dict(menu_items=[{"name":f"i{i}","price":5} for i in range(51)]))):
    b=vb(**kw)
    if "email" in kw: pass
    s,j,_,_=call("POST",AR,AD,b); chk(f"AC-018 validation: {nm} -> 400 problem",s==400 and j and j.get("status")==400,(s,str(j)[:200]))
for nm,kw in (("lat 85.05",dict(lat=85.05)),("lat -85.05",dict(lat=-85.05)),("lng 180",dict(lng=180)),("lng -180",dict(lng=-180)),("prep 1",dict(default_prep_minutes=1)),("prep 120",dict(default_prep_minutes=120)),("menu price 100000",dict(menu_items=[{"name":"x","price":100000}])),("no menu / no prep",dict(menu_items=None,default_prep_minutes=None))):
    b=vb(**kw); b={k:v for k,v in b.items() if v is not None}
    s,j,_,_=call("POST",AR,AD,b); chk(f"AC-018 boundary ok: {nm} -> 201",s==201,(s,str(j)[:200]))
s,j,_,_=call("POST",AR,AD,raw=b"nonsense",headers={"Content-Type":"application/json"}); chk("admin restaurants malformed JSON 400",s==400,(s,j))
# new restaurant login + menu
lg=login(body["email"],"Passw0rd1"); chk("AC-018 new restaurant can log in as RESTAURANT with actor_id=id",lg and lg["role"]=="RESTAURANT" and lg["actor_id"]==NR["id"],lg)
NT=lg["access_token"]
s,l,_,_=call("GET","/api/restaurants",C1["token"]); me_=[x for x in l["items"] if x["id"]==NR["id"]]; chk("new restaurant in list with prep 12 & location",me_ and me_[0]["default_prep_minutes"]==12 and abs(me_[0]["lat"]-22.58)<1e-6,me_)
s,j,_,_=call("GET",f"/api/restaurants/{NR['id']}/menu",C1["token"]); chk("initial menu visible to customers",s==200 and sorted(x["name"] for x in j["items"])==["Starter A","Starter B"],(s,j))
s,j,_,_=call("POST",f"/api/restaurants/{NR['id']}/menu/items",NT,{"name":"Own Dish","price":55}); chk("new restaurant adds own menu item 201",s==201,(s,j))
s,j,_,_=call("POST",f"/api/restaurants/{NR['id']}/menu/items",RA["token"],{"name":"Own Dish","price":55}); chk("other restaurant cannot edit new restaurant menu 403",s==403,(s,j))
s,j,_,_=call("GET","/api/orders",NT); chk("new restaurant orders list 200",s==200,(s,j))
# --- customer pay
s,o,_,_=order(C1,[{"item_id":vis["id"],"quantity":1}]); oid=o["id"]
s,j,_,_=call("POST",f"/api/orders/{oid}/pay",None); chk("REQ-019 pay anonymous 401",s==401,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/pay",C2["token"]); chk("REQ-019 other customer 403",s==403,(s,j))
for nm,tok in (("restaurant",RA["token"]),("rider",RIDER["token"]),("admin",AD)):
    s,j,_,_=call("POST",f"/api/orders/{oid}/pay",tok); chk(f"REQ-019 {nm} pay 403",s==403,(s,j))
s,j,_,_=call("POST",f"/api/orders/{uuid.uuid4()}/pay",C1["token"]); chk("REQ-019 pay unknown order 404",s==404,(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/pay",C1["token"]); chk("REQ-019 owner pays 200 PAID result",s==200 and j.get("order_id")==oid and "ALREADY" not in json.dumps(j),(s,j))
s,g,_,_=call("GET",f"/api/orders/{oid}",C1["token"]); chk("order payment_status PAID after Pay now",g.get("payment_status")=="PAID",g)
s,j,_,_=call("POST",f"/api/orders/{oid}/pay",C1["token"]); chk("REQ-019 repeat -> ALREADY_PAID",s==200 and "ALREADY_PAID" in json.dumps(j),(s,j))
s,j,_,_=call("POST",f"/api/orders/{oid}/status",RA["token"],{"status":"ACCEPTED"}); chk("paid via Pay now -> restaurant can accept",s==200,(s,j))
s,o,_,_=order(C1,[{"item_id":vis["id"],"quantity":1}]); call("POST",f"/api/orders/{o['id']}/status",C1["token"],{"status":"CANCELLED"})
s,j,_,_=call("POST",f"/api/orders/{o['id']}/pay",C1["token"]); chk("REQ-019 pay cancelled order 409",s==409,(s,j))
s,o,_,_=order(C1,[{"item_id":vis["id"],"quantity":1}]); res=[]
ths=[threading.Thread(target=lambda: res.append(call("POST",f"/api/orders/{o['id']}/pay",C1["token"]))) for _ in range(8)]
[t.start() for t in ths]; [t.join() for t in ths]
paid=[r for r in res if r[0]==200 and "ALREADY_PAID" not in json.dumps(r[1])]; already=[r for r in res if r[0]==200 and "ALREADY_PAID" in json.dumps(r[1])]
chk("REQ-019 8 concurrent pays -> exactly one PAID, rest ALREADY_PAID",len(paid)==1 and len(already)==7,[(r[0],r[1]) for r in res][:3])
# pay vs webhook on same order
s,o,_,_=order(C1,[{"item_id":vis["id"],"quantity":1}])
s,j,_,_=webhook(o["id"],o["total"]); s2,j2,_,_=call("POST",f"/api/orders/{o['id']}/pay",C1["token"]); chk("pay after webhook payment -> ALREADY_PAID",s==200 and "ALREADY_PAID" in json.dumps(j2),(s,s2,j2))
# payments row: admin payments view? 
json.dump(RESULTS,open("res_feat.json","w"))
print("admin_menu_status",admin_menu)
print("TOTAL",len(RESULTS),"FAIL",sum(1 for r in RESULTS if not r[1]))
