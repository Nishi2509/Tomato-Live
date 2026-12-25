from q import *
AD=login("admin@tomato.test")["access_token"]
sfx=uuid.uuid4().hex[:8]
time.sleep(60)
# concurrent register same email
res=[]; E=f"race_{sfx}@example.com"
ths=[threading.Thread(target=lambda: res.append(call("POST","/api/auth/register",body={"email":E,"password":"Passw0rd1","name":"R"}))) for _ in range(5)]
[t.start() for t in ths]; [t.join() for t in ths]
codes=sorted(r[0] for r in res); chk("concurrent register same email -> one 201, rest 409, no 5xx",codes==[201,409,409,409,409],codes)
# concurrent admin restaurant same email
res=[]; E2=f"racer_{sfx}@example.com"
b={"email":E2,"password":"Passw0rd1","name":"Race R","lat":10,"lng":10}
ths=[threading.Thread(target=lambda: res.append(call("POST","/api/admin/restaurants",AD,b))) for _ in range(8)]
[t.start() for t in ths]; [t.join() for t in ths]
codes=sorted(r[0] for r in res); chk("concurrent admin-register same email -> one 201 rest 409",codes==[201]+[409]*7,codes)
# unicode password bytes
time.sleep(13)
s,j,_,_=call("POST","/api/auth/register",body={"email":f"uni_{sfx}@example.com","password":"é1"*20,"name":"U"}); chk("80-byte multibyte password 400 (BCrypt 72 byte guard)",s==400,(s,j))
time.sleep(13)
s,j,_,_=call("POST","/api/auth/register",body={"email":f"xss_{sfx}@example.com","password":"Passw0rd1","name":"<img src=x onerror=alert(1)>'; DROP TABLE app_user;--"}); chk("name with HTML/SQL stored safely 201",s==201,(s,j))
time.sleep(13)
s,j,_,_=call("POST","/api/auth/register",raw=b'{"email":"a@b.co","password":"Passw0rd1","name":"'+b"A"*200000+b'"}',headers={"Content-Type":"application/json"}); chk("register oversized name 400 (no 5xx)",s in(400,413),(s,str(j)[:100]))
time.sleep(13)
s,j,_,_=call("POST","/api/auth/register",raw=b'[]',headers={"Content-Type":"application/json"}); chk("register array body 400",s==400,(s,j))
time.sleep(13)
s,j,_,_=call("POST","/api/auth/register",raw=b'{"email":"a@b.co","password":"Passw0rd1","name":"x"}',headers={"Content-Type":"text/plain"}); chk("register wrong content type 415/400 not 5xx",s in(400,415),(s,j))
# security headers
s,j,h,_=call("GET","/actuator/health"); print({k:v for k,v in h.items() if k in("x-content-type-options","x-frame-options","cache-control","strict-transport-security","content-security-policy")})
chk("security header X-Content-Type-Options present",h.get("x-content-type-options")=="nosniff",h)
# customer home location used as drop
_,A=eval_actors(0,1,0,(11,77)); RT=A["restaurants"][0]
time.sleep(13)
s,j,_,_=call("POST","/api/auth/register",body={"email":f"home_{sfx}@example.com","password":"Passw0rd1","name":"H","home_lat":11.5,"home_lng":77.5}); CT=j["access_token"]
s,mj,_,_=call("GET",f"/api/restaurants/{RT['id']}/menu",CT)
s,o,_,_=call("POST","/api/orders",CT,{"restaurant_id":RT["id"],"items":[{"item_id":mj["items"][0]["id"],"quantity":1}]},headers={"Idempotency-Key":uuid.uuid4().hex})
d=o.get("delivery"); chk("order drop uses signed-up customer's home location",d and abs(d["lat"]-11.5)<1e-6 and abs(d["lng"]-77.5)<1e-6,d)
# customer with no home location can still order
time.sleep(13)
s,j,_,_=call("POST","/api/auth/register",body={"email":f"nohome_{sfx}@example.com","password":"Passw0rd1","name":"NH"}); CT2=j["access_token"]
s,o,_,_=call("POST","/api/orders",CT2,{"restaurant_id":RT["id"],"items":[{"item_id":mj["items"][0]["id"],"quantity":1}]},headers={"Idempotency-Key":uuid.uuid4().hex})
chk("customer without home location can order (201)",s==201,(s,o)); print("delivery of no-home customer:",o.get("delivery"))
# concurrent patch + hide while ordering
M=f"/api/restaurants/{RT['id']}/menu/items"; it=mj["items"][0]["id"]
res=[]
def pat(i): res.append(call("PATCH",f"{M}/{it}",RT["token"],{"price":10+i}))
ths=[threading.Thread(target=pat,args=(i,)) for i in range(10)]; [t.start() for t in ths]; [t.join() for t in ths]
chk("10 concurrent PATCH all 200 (last write wins)",all(r[0]==200 for r in res),[r[0] for r in res])
# token tampering
tok=CT[:-3]+("AAA" if CT[-3:]!="AAA" else "BBB"); s,j,_,_=call("GET","/api/auth/me",tok); chk("tampered JWT 401",s==401,s)
# alg none
import base64
def b64(d): return base64.urlsafe_b64encode(json.dumps(d).encode()).rstrip(b"=").decode()
none=b64({"alg":"none","typ":"JWT"})+"."+b64({"sub":str(uuid.uuid4()),"role":"ADMIN","actor_id":str(uuid.uuid4()),"exp":int(time.time())+999})+"."
s,j,_,_=call("GET","/api/admin/dispatch/stats",none); chk("alg=none JWT rejected 401",s==401,s)
json.dump(RESULTS,open("res_expl.json","w")); print("TOTAL",len(RESULTS),"FAIL",sum(1 for r in RESULTS if not r[1]))
