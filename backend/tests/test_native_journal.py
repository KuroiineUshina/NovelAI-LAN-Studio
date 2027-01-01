import io
import json
import uuid
from pathlib import Path
import pytest
from fastapi.testclient import TestClient
from PIL import Image
from backend.app.main import create_app

def uid():return str(uuid.uuid4())

@pytest.fixture
def client(tmp_path):
    with TestClient(create_app(tmp_path,start_workers=False),client=("127.0.0.1",2814)) as cli:
        cli.sid=cli.get("/api/native/identity").json()["server"]
        yield cli

def push(c,key,action="put",base="",data=None,**kw):
    return c.post("/api/native/change",json=dict(server=c.sid,key=key,action=action,base=base,data=data or {},op=uid())|kw)

def send(*args,**kw):
    r=push(*args,**kw)
    assert r.is_success,r.text
    assert "item" in r.json() and "conflict" not in r.json(),r.text
    return r.json()["item"]

def page(c,after=0,limit=100):
    r=c.get("/api/native/pull",params=dict(server_id=c.sid,after=after,limit=limit))
    assert r.is_success,r.text
    return r.json()

def test_two_replicas_replay_and_delete(client):
    a=client
    key="style/"+uid()
    op=uid()
    style={"name":"fog","prompt":"clouds","settings":{"steps":22}}
    v=send(a,key,data=style,op=op)
    assert send(a,key,data=style,op=op)==v
    assert push(a,key,data={**style,"name":"other"},op=op).status_code==409
    seen=page(a)
    assert seen["items"]==[v]
    v2=send(a,key,base=v["rev"],data={**style,"prompt":"blue"})
    assert "conflict" in push(a,key,"delete",v["rev"]).json()
    assert page(a,seen["cursor"])["items"]==[v2]
    removed=send(a,key,"delete",v2["rev"])
    assert removed["removed"] and removed["trash"]["root"]==key
    assert page(a,seen["cursor"])["items"]==[removed]
    assert "conflict" in push(a,key,data=style).json()
    assert send(a,key,data=style,op=op)==removed
    assert "conflict" in push(a,key,"restore","stale").json()
    restored=send(a,key,"restore",removed["trash"]["token"])
    assert restored["data"]==v2["data"] and restored["rev"]!=v2["rev"]
    assert not a.get("/api/native/trash").json()["items"]
    assert "conflict" in push(a,key,"delete",v2["rev"]).json()
    assert not page(a,page(a)["cursor"])["items"]

def test_paging_keeps_post_page_mutations_and_pc_deletes(client):
    a=client
    rows=[a.post("/api/quality-presets",json=dict(name=f"s{i}",prompt="ink")).json() for i in range(5)]
    first=page(a,0,2)
    assert first["more"] and len(first["items"])==2
    assert a.put("/api/quality-presets/"+rows[0]["id"],json={"name":"S0","prompt":"ink2"}).is_success
    assert a.delete("/api/quality-presets/"+rows[2]["id"]).is_success
    items=list(first["items"])
    p=first
    while p["more"]:
        p=page(a,p["cursor"],2)
        items.extend(p["items"])
    by_key={i["key"]:i for i in items}
    assert len(by_key)==5
    assert by_key["style/"+rows[0]["id"]]["data"]["prompt"]=="ink2"
    assert by_key["style/"+rows[2]["id"]]["removed"]
    assert page(a,p["cursor"]+100)["reset"]

def test_cascade_guard_restore_and_surviving_set(client):
    a=client
    people=[]
    for name in ("a","b","c"):
        people.append(send(a,"person/"+uid(),data=dict(name=name,prompt=name,tag_name=name)))
    ids=[p["key"].split("/")[1] for p in people]
    outfit=send(a,"outfit/"+uid(),data=dict(preset_id=ids[0],name="cape",prompt="cloak"))
    duo=send(a,"set/"+uid(),data=dict(name="duo",preset_ids=ids[:2]))
    trio=send(a,"set/"+uid(),data=dict(name="trio",preset_ids=ids))
    person=people[0]
    assert "conflict" in push(a,person["key"],"delete",person["rev"]).json()
    deps={x["key"]:x["rev"] for x in [outfit,duo,trio]}
    deleted=send(a,person["key"],"delete",person["rev"],related=deps)
    items={x["key"]:x for x in page(a)["items"]}
    assert items[duo["key"]]["trash"]["root"]==person["key"]
    assert items[trio["key"]]["data"]["preset_ids"]==ids[1:]
    send(a,person["key"],"restore",deleted["trash"]["token"])
    items={x["key"]:x for x in page(a)["items"]}
    for x in [outfit,duo,trio,person]:
        assert items[x["key"]]["data"]==x["data"]
    assert a.delete("/api/presets/"+ids[0]).is_success
    assert len(a.get("/api/native/trash").json()["items"])==1

@pytest.mark.parametrize("member_count,order",[(2,[0,1]),(2,[1,0]),(3,[0,1]),(3,[1,0])])
def test_restore_two_people_in_either_order(client,member_count,order):
    people = [uid() for _ in range(member_count)]
    for i,person in enumerate(people):
        name="member"+str(i)
        send(client,"person/"+person,data={"name":name, "prompt":name,"tag_name":name})
    group = send(client,"set/"+uid(),data=dict(name="partners",preset_ids=people))
    for person in people[:2]:
        assert client.delete("/api/presets/"+person).is_success
    for i in order:
        key="person/"+people[i]
        trash = {item["key"]:item for item in client.get("/api/native/trash").json()["items"]}
        send(client,key,"restore",trash[key]["token"])
    items = {x["key"]:x for x in page(client)["items"]}
    assert items[group["key"]]["data"]["preset_ids"] == people
    assert not client.get("/api/native/trash").json()["items"]


@pytest.mark.parametrize("purge",[True,False])
def test_recovering_one_person_does_not_undo_a_later_explicit_set_deletion(client,purge):
    people=[uid() for _ in range(3)]
    for person in people:
        send(client,"person/"+person,data={"name":person,"prompt":"sample","tag_name":person})
    group=send(client,"set/"+uid(),data={"name":"three","preset_ids":people})["key"]
    assert client.delete("/api/presets/"+people[0]).is_success
    assert client.delete("/api/character-sets/"+group.split("/")[1]).is_success
    trash={item["key"]:item["token"] for item in client.get("/api/native/trash").json()["items"]}
    if purge:
        assert client.post("/api/admin/native/purge",json={"server":client.sid,"key":group,"token":trash[group]}).is_success
    key="person/"+people[0]
    send(client,key,"restore",trash[key])
    items={x["key"]:x for x in page(client)["items"]}
    assert items[group]["removed"] is True
    if not purge:
        restored=send(client,group,"restore",trash[group])
        assert restored["data"]["preset_ids"] == people[1:]


@pytest.mark.parametrize("running",[False,True])
def test_queue_reserves_sources_references_and_masks(client,icon_bytes,running):
    svc=client.app.state.services
    db=svc.database
    images=[]
    for _ in range(2):
        i=uid()
        reply=client.post("/api/native/image",data={"server_id":client.sid,"image_id":i,"metadata":"{}"},
            files={"file":("png",icon_bytes)})
        assert reply.is_success,reply.text
        images.append(i)
    up=client.post("/api/uploads",files={"file":("source.png",icon_bytes,"image/png")})
    assert up.is_success,up.text
    ref=up.json()["id"]
    mask=uid()
    db.create_mask(mask,"masks/"+mask+".png",images[0])
    job=db.create_job({"mode":"inpaint","source_asset_id":images[0],"mask_asset_id":mask,
        "character_references":[{"asset_id":images[1]}],"vibe_references":[{"asset_id":ref}]},uid())
    if running:
        db.set_job_running(job["id"])
    with db.connect() as c,c:
        for table in ("images","uploads"):
            c.execute(f"UPDATE {table} SET expires_at='2020-01-01'")
        c.execute("UPDATE masks SET created_at='2020-01-01' WHERE id=?",(mask,))
    assert client.delete("/api/uploads/"+ref).status_code==409
    for i in images:
        assert client.delete("/api/images/"+i).status_code==409
    assert svc.jobs.cleanup_once()=={"images":0,"uploads":0,"masks":0}
    assert db.get_mask(mask) and db.get_upload(ref)
    with db.connect() as c,c:
        c.execute("UPDATE jobs SET status='cancelled' WHERE id=?", (job["id"],))
    assert svc.jobs.cleanup_once()=={"images":2,"uploads":1,"masks":1}


def test_mobile_preview_never_falls_back_to_the_original(client, icon_bytes):
    from hashlib import sha256
    image_id = uid()
    result = client.post("/api/native/image",data=dict(server_id=client.sid,image_id=image_id,metadata="{}"),
        files={"file":("demo.png",icon_bytes,"image/png")})
    assert result.is_success
    path="/api/native/previews/"+image_id
    params={"server_id":client.sid}
    assert client.get(path,params={"server_id":uid()}).status_code==409
    small=client.get(path,params=params)
    assert small.is_success and small.content!=icon_bytes
    assert small.headers["X-Studio-SHA256"]==sha256(small.content).hexdigest()
    with Image.open(io.BytesIO(small.content)) as parsed:
        assert max(parsed.size)<=640
    with client.app.state.services.database.connect() as c,c:
        c.execute("UPDATE images SET settings_json=? WHERE id=?",(json.dumps({"hidden_from_gallery":True}),image_id))
    assert client.get(path,params=params).status_code==404
    with client.app.state.services.database.connect() as c,c:
        c.execute("UPDATE images SET settings_json='{}', thumbnail_path=NULL WHERE id=?",(image_id,))
    assert client.get(path,params=params).status_code==404
    assert client.get("/api/images/"+image_id+"/download").content==icon_bytes


def test_image_recovery_and_tag_replay(client):
    a=client
    buf=io.BytesIO()
    Image.new("RGB",(64,64),"blue").save(buf,format="PNG")
    i=uid()
    data=dict(server_id=a.sid,image_id=i,metadata=json.dumps(dict(
        mode="inpaint",model="nai-diffusion-5-full",nsfw_enabled=True,
        parameters={"seed":4},description_prompt="waves",characters=[{"tag_name":"sea"}])))
    files={"file":("a.png",buf.getvalue())}
    assert a.post("/api/native/image",data=data,files=files).is_success
    key="image/"+i
    row=page(a)["items"][0]
    assert row["data"]["mode"]=="inpaint"
    assert "file_path" not in json.dumps(row)
    op=uid()
    delta=dict(add=["lake"],favorite=True)
    v=send(a,key,"annotate",row["rev"],delta,op=op)
    assert v["data"]["favorite"] and set(v["data"]["tags"])=={"sea","lake"}
    assert a.patch(f"/api/images/{i}/favorite",json={"favorite":False}).is_success
    assert not send(a,key,"annotate",row["rev"],delta,op=op)["data"]["favorite"]
    assert a.delete(f"/api/images/{i}").status_code==204
    assert a.get(f"/api/images/{i}/download").status_code==404
    gone=page(a)["items"][0]
    assert a.post("/api/native/image",data=data,files=files).is_success
    assert page(a)["items"][0]["removed"]
    v=send(a,key,"restore",gone["trash"]["token"])
    assert set(v["data"]["tags"])=={"sea","lake"}
    assert a.get(f"/api/images/{i}/download").content==buf.getvalue()
    with a.app.state.services.database.connect() as c:
        assert c.execute("SELECT SUM(count) FROM daily_statistics").fetchone()[0]==1

def test_merge_draft_and_conflict(client):
    a=client
    path="/api/generation-draft/sync"
    def get():return a.get(path).json()
    base=get()["draft"]
    pc={**base,"description_prompt":"pc","parameters":{**base["parameters"],"steps":33}}
    assert a.put(path,json=dict(client_id="desktop-v1",draft=pc)).is_success
    phone={**base,"quality_prompt":"mobile","parameters":{**base["parameters"],"seed":42}}
    event=dict(server=a.sid,op=uid(),base=base,draft=phone)
    first=a.post("/api/native/draft",json=event).json()
    assert first["conflicts"]==[]
    assert first["draft"]["description_prompt"]=="pc"
    assert first["draft"]["quality_prompt"]=="mobile"
    assert first["draft"]["parameters"]["steps"]==33
    assert first["draft"]["parameters"]["seed"]==42
    assert a.post("/api/native/draft",json=event).json()==first
    bad={**event,"op":uid(),"draft":{**phone,"description_prompt":"other"}}
    assert a.post("/api/native/draft",json=bad).json()["conflicts"]==["description_prompt"]
    assert get()["draft"]==first["draft"]

@pytest.mark.parametrize("native", [True,False])
def test_draft_keeps_unrelated_text_when_selected_links_are_missing(client,native):
    path="/api/generation-draft/sync"
    base=client.get(path).json()
    changed={**base["draft"], "description_prompt":"keep my scene", "quality_prompt":"keep my style",
             "quality_preset_id":uid(), "character_preset_ids":[uid()],
             "parameters":{**base["draft"]["parameters"], "seed":17}}
    def send_draft(changes):
        fields={"base":base["draft"],"draft":changes}
        if native:
            reply=client.post("/api/native/draft",json={**fields,"server":client.sid,"op":uid()})
        else:
            reply=client.post(path,json={**fields,"client_id":"desktop-client"})
        assert reply.is_success,reply.text
        return reply.json()
    reply=send_draft(changed)
    assert set(reply["conflicts"])=={"quality_preset_id","character_preset_ids"}
    assert reply["unavailable"]==reply["conflicts"]
    assert client.get(path).json()==base
    repaired=reply["merged"]
    assert repaired["quality_preset_id"] is None
    assert repaired["character_preset_ids"]==[]
    assert repaired["quality_prompt"]=="keep my style"
    assert repaired["description_prompt"]=="keep my scene"
    assert repaired["parameters"]["seed"]==17
    applied=send_draft(repaired)
    assert applied["draft"]==repaired


def test_desktop_tab_rejects_a_different_library(client):
    path="/api/generation-draft/sync"
    now=client.get(path, params={"server_id_hint":client.sid}).json()
    wrong=uid()
    assert client.get(path,params={"server_id_hint":wrong}).status_code==409
    draft={**now["draft"],"description_prompt":"local edits"}
    body=dict(client_id="browser-client",base=now["draft"],draft=draft,server=wrong)
    assert client.post(path,json=body).status_code==409
    assert client.get(path).json()==now
    assert client.put(path,json={**body,"server":client.sid}).json()["draft"]==draft


def test_reopen_and_approval(tmp_path):
    app=create_app(tmp_path,start_workers=False,local_client_addresses=set())
    with TestClient(app,client=("127.0.0.1",1234)) as a:
        a.sid=a.get("/api/native/identity").json()["server"]
        row=send(a,"style/"+uid(),data={"name":"fog","prompt":"rain"})
    with TestClient(create_app(tmp_path,start_workers=False),client=("127.0.0.1",1234)) as b:
        b.sid=a.sid
        assert page(b)["items"]==[row]
    with TestClient(app,client=("192.168.0.2",1234)) as phone:
        assert phone.get("/api/native/pull",params=dict(server_id=a.sid)).status_code==401
        assert phone.get("/api/native/trash").status_code==401
        assert phone.post("/api/native/change",json={}).status_code==401



def test_web_preserves_unrelated_phone_changes_and_prompts_for_intersection(client):
    path="/api/generation-draft/sync"
    initial=client.get(path).json()["draft"]
    mobile={**initial,"quality_prompt":"navy","description_prompt":"hills"}
    r=client.post("/api/native/draft",json=dict(server=client.sid,op=uid(),base=initial,draft=mobile))
    assert r.is_success
    simultaneous={**initial,"description_prompt":"trees","parameters":{**initial["parameters"],"steps":44}}
    conflict=client.put(path,json=dict(client_id="desktop-v3",draft=simultaneous,base=initial)).json()
    assert conflict["conflicts"]==["description_prompt"]
    assert conflict["merged"]["parameters"]["steps"]==44
    assert conflict["merged"]["quality_prompt"]=="navy"
    assert client.get(path).json()["draft"]==mobile
    resolved=client.put(path,json=dict(client_id="desktop-v3",draft=conflict["merged"],base=mobile)).json()
    assert resolved["draft"]["parameters"]["steps"]==44
    assert resolved["draft"]["quality_prompt"]=="navy"
    assert resolved["draft"]["description_prompt"]=="hills"
    edit={**initial,"nsfw_prompt":"text kept while disabled"}
    result=client.put(path,json=dict(client_id="desktop-v3",draft=edit,base=initial)).json()
    assert result["draft"]["parameters"]["steps"]==44
    assert result["draft"]["nsfw_prompt"]=="text kept while disabled"


def test_checkpoint_and_replay_after_another_edit(client):
    key="style/"+uid()
    op=uid()
    payload=dict(name="one",prompt="morning")
    row=send(client,key,data=payload,op=op)
    first=page(client)
    state=client.get("/api/native/check",params=dict(server_id=client.sid)).json()
    assert state["proof"]==first["proof"]==row["rev"]
    bad=client.get("/api/native/pull",params=dict(server_id=client.sid,after=first["cursor"],proof="stale")).json()
    assert bad.get("reset") is True
    updated=send(client,key,base=row["rev"],data={**payload,"prompt":"afternoon"})
    again=push(client,key,data=payload,op=op).json()
    assert again["item"]==updated
    assert again["accepted_rev"]==row["rev"]
    normal=client.get("/api/native/pull",params=dict(server_id=client.sid,after=first["cursor"],proof=first["proof"])).json()
    assert normal["items"]==[updated] and normal["proof"]==updated["rev"]


def test_original_verified_and_resumable(client):
    import hashlib
    buf=io.BytesIO()
    Image.new("RGB",(128,128),"green").save(buf,format="PNG")
    raw=buf.getvalue()
    expected=hashlib.sha256(raw).hexdigest()
    image_id=uid()
    body=dict(server_id=client.sid,image_id=image_id,metadata="{}",checksum="incorrect")
    files={"file":("test.png",raw)}
    assert client.post("/api/native/image",data=body,files=files).status_code==422
    assert not page(client)["items"]
    body["checksum"]=expected
    for _ in range(2):
        response=client.post("/api/native/image",data=body,files=files)
        assert response.json()["checksum"]==expected
    path=f"/api/images/{image_id}/download?integrity=true"
    full=client.get(path)
    assert full.content==raw and full.headers["x-studio-sha256"]==expected
    partial=client.get(path,headers={"Range":"bytes=12-","If-Range":full.headers["etag"]})
    assert partial.status_code==206 and partial.content==raw[12:]
    assert partial.headers["x-studio-sha256"]==expected
    assert client.get("/api/stats").json()["lifetime"]==1


def test_delete_unlinks_draft_without_erasing_prompt_and_purge_checks_token(client):
    style=send(client,"style/"+uid(),data=dict(name="ink",prompt="black and white"))
    person=send(client,"person/"+uid(),data=dict(name="reader",tag_name="reader",prompt="coat"))
    p=person["key"].split("/")[1]
    outfit=send(client,"outfit/"+uid(),data=dict(name="hat",preset_id=p,prompt="hat"))
    draft=dict(quality_preset_id=style["key"].split("/")[1],quality_prompt="retain this",character_preset_ids=[p],
               character_outfit_ids={p:outfit["key"].split("/")[1]})
    client.put("/api/generation-draft",json=draft).raise_for_status()
    before=client.get("/api/generation-draft/sync").json()
    trash=send(client,style["key"],"delete",style["rev"])["trash"]
    send(client,person["key"],"delete",person["rev"],related={outfit["key"]:outfit["rev"]})
    after=client.get("/api/generation-draft/sync").json()
    assert after["revision"]==before["revision"]+2
    assert after["draft"]["quality_preset_id"] is None
    assert after["draft"]["quality_prompt"]=="retain this"
    assert after["draft"]["character_preset_ids"]==[]
    assert after["draft"]["character_outfit_ids"]=={}
    path="/api/admin/native/purge"
    body=dict(server=client.sid,key=style["key"],token=trash["token"])
    assert client.post(path,json={**body,"token":uid()}).status_code==409
    assert client.post(path,json=body).is_success
    assert "conflict" in push(client,style["key"],"restore",trash["token"]).json()
    assert page(client)["items"][-1]["trash"] is None


def test_image_purge_only_archived_id(client):
    data=io.BytesIO()
    Image.new("RGB",(64,64),"black").save(data,format="PNG")
    for i in range(2):
        client.post("/api/native/image",data=dict(server_id=client.sid,image_id=uid(),metadata="{}"),
                    files={"file":("test.png",data.getvalue())}).raise_for_status()
    first,second=page(client)["items"]
    old=send(client,first["key"],"delete",first["rev"])["trash"]
    body=dict(server=client.sid,key=first["key"],token=old["token"])
    assert client.post("/api/admin/native/purge",json=body).json()=={"removed":True,"file_cleanup_pending":0}
    assert client.get("/api/images/"+second["key"].split("/")[1]+"/download").content==data.getvalue()
    assert client.post("/api/admin/native/purge",json=body).status_code==409


def test_repeated_approval_preserves_existing_phone(app, authorize_remote):
    with TestClient(app, client=("192.168.1.62", 1234)) as phone:
        uid, secret = authorize_remote(phone)
        original = app.state.services.database.get_device_approval(uid)
        body = {"device_id":uid,"pairing_secret":secret,"display_name":"retry"}
        # Roaming to another LAN can change the phone's source address.
        with TestClient(app, client=("192.168.2.62", 1255)) as roaming:
            approval = roaming.post("/api/device-auth/request", json=body)
        assert approval.status_code == 202
        assert approval.json()["status"] == "approved"
        assert "credential_hash" not in approval.json()
        assert app.state.services.database.get_device_approval(uid) == original
        with TestClient(app, client=("192.168.1.63", 1235)) as second:
            denied = second.post("/api/device-auth/request",json={**body,"pairing_secret":"1"*64})
            assert denied.status_code == 409
        assert phone.get("/api/native/identity").is_success


def test_approval_and_revocation_guard_native_read_write_and_admin(app, authorize_remote):
    with TestClient(app, client=("192.168.1.57", 43100)) as phone:
        assert phone.get("/api/native/identity").status_code == 401
        device, _ = authorize_remote(phone)
        phone.sid = phone.get("/api/native/identity").json()["server"]
        assert phone.get("/api/native/check", params={"server_id": phone.sid}).is_success
        style = send(phone, "style/"+uid(), data={"name":"Day","prompt":"daylight"})
        assert page(phone)["items"] == [style]
        deleted = send(phone,style["key"],"delete",style["rev"])
        purge = dict(server=phone.sid,key=style["key"],token=deleted["trash"]["token"])
        assert phone.post("/api/admin/native/purge",json=purge).status_code == 403
        with TestClient(app) as desktop:
            assert desktop.delete(f"/api/admin/devices/{device}").status_code == 204
            assert phone.get("/api/native/identity").status_code == 401
            assert phone.get("/api/native/pull",params={"server_id":phone.sid}).status_code == 401
            assert phone.get("/api/native/check",params={"server_id":phone.sid}).status_code == 401
            assert phone.get("/api/native/trash").status_code == 401
            assert push(phone,style["key"],"restore",purge["token"]).status_code == 401
            assert phone.post("/api/native/draft",json={}).status_code == 401
            assert phone.post("/api/native/image").status_code == 401
            assert len(desktop.get("/api/native/trash").json()["items"]) == 1
