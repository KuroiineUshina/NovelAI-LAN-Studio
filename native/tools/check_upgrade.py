"""Compatibility smoke test. Run only on isolated, synthetic, newly-created application data."""
from __future__ import annotations
import argparse
import os
import sqlite3
import subprocess
import sys
import tempfile
import uuid
from contextlib import closing
from pathlib import Path
from datetime import timedelta

def run_library(mode):
    from fastapi.testclient import TestClient
    from backend.app.main import create_app
    from backend.app.database import iso,utc_now
    from backend.app.config import AppPaths
    from types import SimpleNamespace
    base=Path(os.environ["NOVELAI_STUDIO_DATA_DIR"])
    assert mode in {"create", "read", "restart"} and os.environ["NOVELAI_STUDIO_TESTING"]=="1"
    assert base.parent.resolve()==Path.cwd().resolve() and base.name=="테스트 자료"
    path=AppPaths(base).database
    if mode=="create":
        assert not path.exists()
    if mode=="read":
        from start_native import backup_existing
        backup=backup_existing(path)
        with closing(sqlite3.connect(backup)) as old:
            assert old.execute("PRAGMA quick_check").fetchone()[0]=="ok"
            assert old.execute("SELECT count(*) FROM images").fetchone()[0]==1
            assert old.execute("SELECT count(*) FROM character_presets").fetchone()[0]==2
            assert old.execute("SELECT count(*) FROM sqlite_master WHERE name LIKE 'native_%'").fetchone()[0]==0
    app=create_app(base,start_workers=False,start_mcp=False)
    state=app.state.services
    fake=SimpleNamespace(get_token=lambda:None,get_discord_webhook_url=lambda _:None)
    state.credentials=fake
    state.jobs.credentials=fake
    def ok(r):
        if not r.is_success:raise AssertionError((r.status_code,r.text[:240]))
        return r.json()
    icon=(Path(os.environ["FRESH_PC"])/"assets/app-icon.png").read_bytes()
    with TestClient(app,client=("127.0.0.1", 9000)) as c:
        if mode=="create":
            def person(name):
                return ok(c.post("/api/presets",json={"name":name,"tag_name":name,"prompt":"portrait","subject_type":"other"}))["id"]
            p1,p2=person("소나무"),person("파도")
            clothes=ok(c.post(f"/api/presets/{p1}/outfits",json={"name":"재킷","prompt":"blue jacket"}))["id"]
            style=ok(c.post("/api/quality-presets",json={"name":"풍경","prompt":"watercolor","negative_prompt":"flat","settings":{"steps":23}}))["id"]
            ok(c.post("/api/character-sets",json={"name":"둘","preset_ids":[p2,p1]}))
            draft=ok(c.get("/api/generation-draft"))
            draft.update(description_prompt="바다 산책",quality_prompt="watercolor",quality_negative_prompt="flat",quality_preset_id=style,
                character_preset_ids=[p2,p1],character_outfit_ids={p1:clothes})
            ok(c.put("/api/generation-draft",json=draft))
            db=state.database
            job=db.create_job({"model":"nai-diffusion-5-full","mode":"txt2img","parameters":draft["parameters"]},str(uuid.uuid4()))
            uid=str(uuid.uuid4())
            row=state.storage.save_generated(icon,uid)
            db.create_image(dict(row,id=uid,job_id=job["id"],mode="txt2img",model="nai-diffusion-5-full",prompt="watercolor, 바다 산책",
                description_prompt="바다 산책",quality_prompt="watercolor",negative_prompt="flat",
                settings=draft["parameters"],character_snapshot=[],created_at=iso(),expires_at=iso(utc_now()+timedelta(days=7)),seed=123),[])
            ok(c.patch(f"/api/images/{uid}/favorite",json={"favorite":True}))
            print("OK  old 1.11 data created in temporary storage")
        else:
            server=ok(c.get("/api/native/identity"))["server"]
            page=ok(c.get("/api/native/pull",params={"server_id":server}))
            items=page["items"]
            names={item["data"].get("name"):item for item in items}
            assert len(items)==6 and not page["more"]
            assert sorted(i["key"].split("/")[0] for i in items)==["image","outfit","person","person","set","style"]
            image=next(i for i in items if i["key"].startswith("image/"))
            assert image["data"]["favorite"] and image["data"]["seed"]==123
            file=state.storage.absolute(state.database.get_image(image["key"].split("/")[1])["file_path"])
            assert file.read_bytes()==icon
            def ident(name):return names[name]["key"].split("/")[1]
            ids=[ident("파도"),ident("소나무")]
            assert names["둘"]["data"]["preset_ids"]==ids
            assert names["재킷"]["data"]["preset_id"]==ids[1]
            assert names["풍경"]["data"]["settings"]["steps"]==23
            draft=ok(c.get("/api/generation-draft"))
            assert draft["description_prompt"]=="바다 산책" and draft["character_preset_ids"]==ids
            assert draft["character_outfit_ids"]=={ids[1]:ident("재킷")} and draft["quality_preset_id"]==ident("풍경")
            if mode=="read":
                old=names["풍경"]
                record=dict(old["data"],prompt="phone edit")
                resp=ok(c.post("/api/native/change",json=dict(server=server,key=old["key"],op=str(uuid.uuid4()),base=old["rev"],
                      action="put",data=record)))
                assert not resp.get("conflict")
                assert ok(c.get("/api/quality-presets"))["items"][0]["prompt"]=="phone edit"
                (base.parent/"server").write_text(server)
                print("OK  pristine backup, all six entries, draft refs and favorite bytes intact, phone -> PC")
            else:
                assert names["풍경"]["data"]["prompt"]=="phone edit"
                assert server==(base.parent/"server").read_text()
                print("OK  re-open after upgrade, stable server identity, references and changed values intact")
        with closing(sqlite3.connect(path)) as conn:
            assert conn.execute("PRAGMA quick_check").fetchone()[0]=="ok"
            assert conn.execute("PRAGMA foreign_key_check").fetchall()==[]

if __name__=='__main__':
    if len(sys.argv)==3 and sys.argv[1]=="--fixture":
        run_library(sys.argv[2])
    else:
        parser=argparse.ArgumentParser(description=__doc__)
        parser.add_argument("original",type=Path,help="Trusted, unmodified LAN Studio 1.11.0 Python source directory")
        args=parser.parse_args()
        previous=args.original.resolve()
        current=Path(__file__).resolve().parents[2]
        if previous == current or not (previous/"backend/app/main.py").is_file() or (previous/"VERSION").read_text().strip()!="1.11.0":
            parser.error("Choose the original LAN Studio 1.11.0 source directory.")
        with tempfile.TemporaryDirectory(prefix="lan-upgrade-check-") as tmp:
            root=Path(tmp)
            env=dict(os.environ,PYTHONDONTWRITEBYTECODE="1",PYTHONUTF8="1",LOCALAPPDATA=tmp,NOVELAI_STUDIO_TESTING="1",
                 NOVELAI_STUDIO_DATA_DIR=str(root/"테스트 자료"),NOVELAI_STUDIO_CREDENTIAL_SERVICE="isolated-upgrade-check",
                 NOVELAI_STUDIO_CLAUDE_HOME=str(root/"claude"),NOVELAI_STUDIO_CLAUDE_CONFIG=str(root/"claude.json"),FRESH_PC=str(current))
            env.pop("NOVELAI_API_TOKEN",None)
            for mode,source in (("create",previous),("read",current),("restart",current)):
                subprocess.run([sys.executable,"-B",str(Path(__file__).resolve()),"--fixture",mode],cwd=tmp,check=True,env=dict(env,PYTHONPATH=str(source)),timeout=45)
