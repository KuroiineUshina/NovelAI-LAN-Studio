import io,json,uuid
import pytest
from fastapi.testclient import TestClient
from PIL import Image
from backend.app.main import create_app

def uid(): return str(uuid.uuid4())

@pytest.fixture
def client(tmp_path):
    with TestClient(create_app(tmp_path,start_workers=False),client=("127.0.0.1",1234)) as c:
        yield c

def sync(c,changes=[],known={}):
    server=c.get("/api/native/identity").json()["server"]
    r=c.post("/api/native/exchange",json=dict(server=server,changes=changes,known=known))
    assert r.status_code==200,r.text
    return r.json()

def edit(kind,name,**kw):
    return dict(op=uid(),key=kind+"/"+uid(),data=dict(name=name,prompt="original",**kw))

def test_merge(client):
    a=edit("style","ink",settings=dict(steps=22))
    b=edit("person","one",tag_name="one")
    c=edit("person","two",tag_name="two")
    ids=[v["key"].split("/")[1] for v in [b,c]]
    batch=[a,b,c,edit("outfit","blue",preset_id=ids[0]),edit("set","duo",preset_ids=ids)]
    x=sync(client,batch)
    assert len(x["ack"])==5,x
    assert len(sync(client,batch)["items"])==5
    known={k:v["rev"] for k,v in x["items"].items()}
    assert not sync(client,[],known)["items"]
    key=a["key"]
    path="/api/quality-presets/"+key.split("/")[1]
    pc=dict(a["data"],prompt="pc")
    r=client.put(path,json=pc)
    assert r.is_success,r.text
    y=sync(client,[dict(a,base=known[key],op=uid())],known)
    assert key in y["conflicts"] and y["items"][key]["data"]["prompt"]=="pc"
    assert client.delete(path).is_success
    assert key in sync(client,[],known)["removed"]
    assert key not in sync(client,[a])["items"]

def test_image(client):
    data=io.BytesIO()
    Image.new("RGB",(64,64)).save(data,"PNG")
    server=client.get("/api/native/identity").json()["server"]
    i=uid()
    def send():
        return client.post("/api/native/image",data=dict(server_id=server,image_id=i,
            metadata=json.dumps(dict(description_prompt="rain"))),files={"file":("x.png",data.getvalue())})
    for _ in range(2):
        r=send()
        assert r.is_success,r.text
    assert len(sync(client)["items"])==1
    original=client.get("/api/images/"+i+"/download")
    assert original.content==data.getvalue()
    partial=client.get("/api/images/"+i+"/download",headers={"Range":"bytes=14-","If-Range":original.headers["etag"]})
    assert partial.status_code==206 and partial.content==data.getvalue()[14:]
    assert client.patch("/api/images/"+i+"/favorite",json={"favorite":True}).is_success
    assert sync(client)["items"]["image/"+i]["data"]["favorite"]
    assert client.get("/api/images").json()["items"][0]["id"]==i

def test_guard(tmp_path,client):
    assert client.post("/api/native/exchange",json=dict(server="other",known={},changes=[])).status_code==409
    with TestClient(create_app(tmp_path,start_workers=False,local_client_addresses=set()),client=("192.168.1.52",123)) as c:
        assert c.get("/api/native/identity").status_code==401


def test_scene(client):
    path="/api/generation-draft/sync"
    before=client.get(path).json()
    url="/api/native/scene/"+str(before["revision"])
    fields=dict(description_prompt="rain",description_negative_prompt="blur")
    assert client.post(url,json=fields).is_success
    assert client.post(url,json=fields).status_code==409
    assert client.get(path).json()["draft"]==dict(before["draft"],**fields)

def test_phone_approval_and_edit(client):
    phone=TestClient(client.app,client=("192.168.1.99",123))
    auth=dict(device_id=uid(),pairing_secret=(uid()+uid()).replace("-",""))
    assert phone.post("/api/device-auth/request",json=dict(auth,display_name="Native")).is_success
    assert client.post("/api/admin/devices/"+auth["device_id"]+"/approve").is_success
    assert phone.post("/api/device-auth/poll",json=auth).json()["status"]=="approved"
    row=edit("style","summer")
    x=sync(phone,[row])
    other=dict(row,base=x["items"][row["key"]]["rev"],op=uid(),data=dict(row["data"],prompt="new"))
    assert sync(phone,[other])["ack"]==[other["op"]]
    assert sync(client)["items"][row["key"]]["data"]["prompt"]=="new"
    bad=edit("style","SUMMER")
    ok=edit("person","pony",tag_name="pony")
    result=sync(phone,[bad,ok])
    assert bad["key"] in result["conflicts"] and ok["op"] in result["ack"]

def test_offline_tags(client):
    data=io.BytesIO()
    Image.new("RGB",(64,64)).save(data,"PNG")
    server=client.get("/api/native/identity").json()["server"]
    i=uid()
    meta=dict(nsfw_enabled=True,characters=[dict(tag_name="snow")],description_negative_prompt="blur")
    r=client.post("/api/native/image",data=dict(server_id=server,image_id=i,metadata=json.dumps(meta)),files={"file":("x.png",data.getvalue())})
    assert r.is_success,r.text
    def current():
        return sync(client)["items"]["image/"+i]["data"]
    assert current()["nsfw"] and current()["negative"]=="blur" and current()["tags"]==["snow"]
    path="/api/native/tags/"+i
    pc=dict(server=server,op=uid(),add=["beach"],remove=[])
    phone=dict(server=server,op=uid(),add=["Summer","summer"],remove=["snow"])
    assert client.post(path,json=pc).is_success
    assert client.post(path,json=phone).is_success
    assert {x.lower() for x in current()["tags"]}=={"summer","beach"}
    assert client.post(path,json=dict(pc,op=uid(),add=["snow"])).is_success
    assert client.post(path,json=phone).is_success
    assert "snow" in current()["tags"]
    assert client.post(path,json=dict(pc,add=["different"])).status_code==409
    assert client.post(path,json=dict(pc,op=uid(),remove=["BEACH"])).status_code==422
    assert client.post(path,json=dict(pc,op=uid(),server="other")).status_code==409
