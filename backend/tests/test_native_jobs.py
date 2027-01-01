"""No provider workers run in these tests."""
import io
import uuid
import pytest
from PIL import Image
from fastapi.testclient import TestClient


def request_for(pc, **options):
    return dict(server=pc.get("/api/native/identity").json()["server"], op=str(uuid.uuid4()),
                job=dict(mode="txt2img", description_prompt="morning sky", repeat_count=3,
                         parameters={"seed":0}) | options)


def test_paired_phone_registers_once_and_can_stop(app, authorize_remote):
    app.state.services.credentials.set_token("fake-key-for-test")
    with TestClient(app, client=("192.168.1.57", 40301)) as phone:
        assert phone.post("/api/native/jobs",json={}).status_code == 401
        authorize_remote(phone)
        payload = request_for(phone)
        receipt = "/api/native/jobs/receipt/"+payload["op"]+"?server_id="+payload["server"]
        assert not phone.get(receipt).json()["accepted"]
        accepted = phone.post("/api/native/jobs",json=payload)
        assert accepted.status_code == 202, accepted.text
        job = accepted.json()["id"]
        assert phone.get(receipt).json() == accepted.json()
        assert phone.post("/api/native/jobs",json=payload).json() == accepted.json()
        assert app.state.services.jobs.queue.qsize() == 1
        assert app.state.services.database.active_job_count() == 1
        assert phone.get("/api/jobs/"+job).json()["request"]["parameters"]["seed"] == 0
        payload["job"]["repeat_count"] = 5
        assert phone.post("/api/native/jobs",json=payload).status_code == 409
        url = "/api/native/jobs?server_id="+payload["server"]
        info = phone.get(url).json()["items"][0]
        assert info["request"]["repeat_count"] == 3
        assert info["status"] == "queued"
        assert phone.post("/api/jobs/"+job+"/cancel").is_success
        assert phone.get(url).json()["items"][0]["status"] == "cancelled"
        assert phone.get("/api/native/jobs?server_id=other").status_code == 409
        assert "fake-key" not in phone.get(url).text


def test_pc_submission_requires_current_snapshot_and_account(client, app):
    style = client.post("/api/quality-presets", json={"name":"snow","prompt":"cold"}).json()
    payload = request_for(client, quality_preset_id=style["id"], quality_prompt="winter")
    assert client.post("/api/native/jobs",json=payload).status_code == 409
    row = client.get("/api/native/pull", params={"server_id":payload["server"]}).json()["items"][0]
    payload["expected"] = {row["key"]:row["rev"]}
    assert client.post("/api/native/jobs",json=payload).status_code == 409
    app.state.services.credentials.set_token("fake-key-for-test")
    client.put("/api/quality-presets/"+style["id"], json={"name":"storm","prompt":"rain"})
    assert client.post("/api/native/jobs",json=payload).status_code == 409
    assert app.state.services.database.active_job_count() == 0
    row = client.get("/api/native/pull", params={"server_id":payload["server"]}).json()["items"][0]
    payload["expected"] = {row["key"]:row["rev"]}
    accepted = client.post("/api/native/jobs",json=payload)
    assert accepted.status_code == 202, accepted.text
    job = client.get("/api/jobs/"+accepted.json()["id"]).json()["request"]
    assert job["quality_preset"]["name"] == "storm"
    assert job["quality_preset"]["modified"]


@pytest.mark.parametrize("mode",["img2img","inpaint","upscale","director"])
def test_remote_source_and_mask(client, app, mode):
    app.state.services.credentials.set_token("fake-key-for-test")
    buf = io.BytesIO()
    Image.new("RGB",(128,128),"white").save(buf,"PNG")
    files = {"file":("sample.png",buf.getvalue(),"image/png")}
    source = client.post("/api/uploads",files=files).json()["id"]
    data = dict(mode=mode,source_asset_id=source)
    if mode=="director":
        data["director"]={"tool":"lineart"}
    if mode=="inpaint":
        data["mask_asset_id"]=client.post("/api/masks",data={"source_asset_id":source},files=files).json()["id"]
    if mode=="img2img":
        data["character_references"]=[{"asset_id":source}]
    payload=request_for(client,**data)
    response=client.post("/api/native/jobs",json=payload)
    assert response.status_code==202,response.text
    job=client.get("/api/jobs/"+response.json()["id"]).json()["request"]
    assert job["source_asset_id"]==source
    assert job["mode"]==mode



def test_recent_sources_are_checked_and_deduplicated(client):
    import hashlib
    buf=io.BytesIO()
    Image.new("RGBA",(64,64),"teal").save(buf,"PNG")
    raw=buf.getvalue()
    files={"file":("input.png",raw,"image/png")}
    data={"server_id":client.get("/api/native/identity").json()["server"],"checksum":hashlib.sha256(raw).hexdigest()}
    assert client.post("/api/native/inputs",data=data|{"checksum":"mismatch"},files=files).status_code==422
    first=client.post("/api/native/inputs",data=data,files=files)
    assert first.is_success,first.text
    assert client.post("/api/native/inputs",data=data,files=files).json()==first.json()
    assert len(client.get("/api/uploads").json()["items"])==1
    asset=first.json()["id"]
    url="/api/assets/"+asset+"/content?integrity=true"
    transfer=client.get(url)
    assert transfer.content==raw
    assert transfer.headers["X-Studio-SHA256"]==data["checksum"]
    tail=client.get(url,headers={"Range":"bytes=19-","If-Range":transfer.headers["ETag"]})
    assert tail.status_code==206 and tail.content==raw[19:]
    assert client.delete("/api/uploads/"+asset).status_code==204
    assert client.post("/api/native/inputs",data=data,files=files).json()["id"]!=asset
    assert client.get("/api/images").json()["items"]==[]
