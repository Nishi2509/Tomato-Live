from q import *
def reg(body, pace=13):
    time.sleep(pace); return call("POST","/api/auth/register",body=body)
suffix=uuid.uuid4().hex[:8]
E=f"newcust_{suffix}@example.com"; PW="Passw0rd!x"
s,j,h,_=reg({"email":E,"password":PW,"name":"New Cust"},pace=0)
chk("AC-017 register 201 with login-like body", s==201 and j.get("access_token") and j.get("role")=="CUSTOMER" and j.get("actor_id") and j.get("token_type"),(s,j))
tok=j["access_token"]
s,me,_,_=call("GET","/api/auth/me",tok); chk("AC-017 token works on /api/auth/me as CUSTOMER",s==200 and me.get("role")=="CUSTOMER",(s,me))
s,l,_,_=call("POST","/api/auth/login",body={"email":E,"password":PW}); chk("registered user can log in",s==200 and l["role"]=="CUSTOMER",(s,l))
s,l,_,_=call("POST","/api/auth/login",body={"email":E.upper(),"password":PW}); chk("login email case-insensitive",s==200,(s,l))
s,j,_,_=call("POST","/api/orders",tok,{"restaurant_id":str(uuid.uuid4()),"items":[{"item_id":"x","quantity":1}]},headers={"Idempotency-Key":uuid.uuid4().hex}); chk("new customer can reach order API (404 unknown restaurant, not 403)",s in(404,400),(s,j))
s,j,_,_=call("GET","/api/admin/dispatch/stats",tok); chk("new customer cannot use admin API 403",s==403,(s,j))
s,j,_,_=reg({"email":E,"password":PW,"name":"Dup"}); chk("AC-017 duplicate email 409 problem",s==409 and j.get("status")==409,(s,j))
s,j,_,_=reg({"email":E.upper(),"password":PW,"name":"Dup"}); chk("duplicate email upper-case 409",s==409,(s,j))
s,j,_,_=reg({"email":"  "+E.title()+" ","password":PW,"name":"Dup"}); chk("duplicate email mixed case + whitespace 409",s==409,(s,j))
s,j,_,_=reg({"email":"customer1@tomato.test","password":PW,"name":"Dup"}); chk("duplicate of seeded demo email 409",s==409,(s,j))
s,j,_,_=reg({"email":f"weak1_{suffix}@example.com","password":"short1","name":"x"}); chk("AC-017 password too short 400 errors[]",s==400 and j.get("errors"),(s,j))
s,j,_,_=reg({"email":f"weak2_{suffix}@example.com","password":"onlyletters","name":"x"}); chk("password without digit 400",s==400,(s,j))
s,j,_,_=reg({"email":f"weak3_{suffix}@example.com","password":"12345678","name":"x"}); chk("password without letter 400",s==400,(s,j))
s,j,_,_=reg({"email":"not-an-email","password":PW,"name":"x"}); chk("bad email 400",s==400 and j.get("errors"),(s,j))
s,j,_,_=reg({"email":f"inj_{suffix}@example.com","password":PW,"name":"Inj","role":"ADMIN","roles":["ADMIN"],"authorities":["ROLE_ADMIN"]})
chk("role injection ignored -> 201 CUSTOMER",s==201 and j.get("role")=="CUSTOMER",(s,j))
if s==201:
    s2,j2,_,_=call("GET","/api/admin/dispatch/stats",j["access_token"]); chk("injected-role account is not admin (403)",s2==403,(s2,j2))
s,j,_,_=reg({"email":f"nn_{suffix}@example.com","password":PW}); chk("missing name 400",s==400,(s,j))
s,j,_,_=reg({"email":f"hl_{suffix}@example.com","password":PW,"name":"x","home_lat":12.9}); chk("home_lat without home_lng 400",s==400,(s,j))
s,j,_,_=reg({"email":f"hv_{suffix}@example.com","password":PW,"name":"x","home_lat":120,"home_lng":10}); chk("home_lat out of range 400",s==400,(s,j))
s,j,_,_=reg({"email":f"ok2_{suffix}@example.com","password":PW,"name":"With Home","home_lat":19.1,"home_lng":72.9}); chk("register with home location 201",s==201,(s,j))
s,j,_,_=reg({"email":f"pw72_{suffix}@example.com","password":"a1"+"b"*71,"name":"x"}); chk("password 73 chars 400",s==400,(s,j))
# rate limit
time.sleep(70)
codes=[]
for i in range(8):
    s,j,h,_=call("POST","/api/auth/register",body={"email":f"rl{i}_{suffix}@example.com","password":PW,"name":"RL"}); codes.append((s,h.get("retry-after")))
chk("AC-017 rate limit: 429 with Retry-After after 5 quick calls",codes[:5]==[(201,None)]*5 and codes[5][0]==429 and codes[5][1],codes)
s,j,h,_=call("POST","/api/auth/register",body={"email":"x@example.com","password":PW,"name":"RL"}); chk("429 is problem+json",s==429 and "problem" in h.get("content-type",""),(s,h.get("content-type")))
json.dump(RESULTS,open("res_reg.json","w"))
print("TOTAL",len(RESULTS),"FAIL",sum(1 for r in RESULTS if not r[1]))
