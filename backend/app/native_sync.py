"""Offline library exchange. No provider keys, PC paths or queued jobs on the wire."""
import hashlib
import json
import sqlite3
import uuid
from datetime import timedelta
from fastapi import HTTPException, Request, UploadFile, Form
from pydantic import BaseModel, Field, ValidationError
from .database import iso, normalize_tag, utc_now
from .schemas import CharacterPresetInput, CharacterOutfitInput, CharacterSetInput, QualityPromptPresetInput

TABLES = {"style":"quality_prompt_presets","person":"character_presets","outfit":"character_outfits","set":"character_sets"}
MODELS = dict(zip(TABLES,(QualityPromptPresetInput,CharacterPresetInput,CharacterOutfitInput,CharacterSetInput)))

def rev(data):
    return hashlib.sha256(json.dumps(data,sort_keys=True).encode()).hexdigest()

def snapshot(c):
    rows = {}
    for kind, table in TABLES.items():
        for r in c.execute(f"SELECT * FROM {table}"):
            d = dict(r)
            key = kind + "/" + d.pop("id")
            d.pop("created_at")
            d.pop("updated_at")
            if kind=="style":
                d["settings"]=json.loads(d.pop("settings_json"))
            elif kind=="person":
                d["tag_name"]=c.execute("SELECT name FROM tags WHERE id=?",(d.pop("tag_id"),)).fetchone()[0]
            elif kind=="set":
                d["preset_ids"]=[v[0] for v in c.execute("SELECT preset_id FROM character_set_members WHERE set_id=? ORDER BY position",(r["id"],))]
            rows[key]=d
    tags={}
    for image_id,name in c.execute("""SELECT it.image_id,t.name FROM image_tags it
            JOIN tags t ON it.tag_id=t.id ORDER BY t.normalized"""):
        tags.setdefault(image_id,[]).append(name)
    for r in c.execute("""SELECT id,description_prompt,model,seed,favorite_at,created_at,
            json_extract(settings_json,'$.nsfw_enabled'),description_negative_prompt FROM images
            WHERE COALESCE(json_extract(settings_json,'$.hidden_from_gallery'),0)=0 ORDER BY created_at DESC"""):
        rows["image/"+r["id"]]={"prompt":r[1],"model":r[2],"seed":r[3],"favorite":bool(r[4]),"created":r[5],
            "nsfw":bool(r[6]),"negative":r[7],"tags":tags.get(r[0],[])}
    return rows

class Change(BaseModel):
    key:str=Field(pattern=r"^(person|outfit|set|style)/[a-f0-9-]{36}$")
    base:str=""
    op:uuid.UUID
    data:dict

class TagEdit(BaseModel):
    server:str
    op:uuid.UUID
    add:list[str]=Field(max_length=100)
    remove:list[str]=Field(max_length=100)

def update_tags(c,uid,add,remove):
    incoming={normalize_tag(t):t.strip() for t in add}
    outgoing={normalize_tag(t) for t in remove}
    if incoming.keys() & outgoing or any(not t or len(t)>80 for t in incoming.keys()|outgoing) or any(len(v)>80 for v in incoming.values()):
        raise HTTPException(422,"태그 입력 확인")
    for norm in outgoing:
        c.execute("DELETE FROM image_tags WHERE image_id=? AND tag_id IN (SELECT id FROM tags WHERE normalized=?)",(uid,norm))
    for norm,name in incoming.items():
        c.execute("INSERT OR IGNORE INTO tags(id,name,normalized,created_at) VALUES(?,?,?,?)",(str(uuid.uuid4()),name,norm,iso()))
        c.execute("INSERT OR IGNORE INTO image_tags(image_id,tag_id) SELECT ?,id FROM tags WHERE normalized=?",(uid,norm))

class Batch(BaseModel):
    server:str
    known:dict[str,str]
    changes:list[Change]=Field(max_length=500)

def put(c,change):
    kind,uid=change.key.split("/")
    table=TABLES[kind]
    uuid.UUID(uid)
    d=MODELS[kind].model_validate(change.data).model_dump(exclude_none=True)
    if not d["name"] or (kind!="set" and not d["prompt"]): raise ValueError()
    members=d.pop("preset_ids",[])
    if kind=="style":
        d["settings_json"]=json.dumps(d.pop("settings",{}))
    if kind=="person":
        tag=d.pop("tag_name")
        if not tag: raise ValueError()
        c.execute("INSERT OR IGNORE INTO tags VALUES(?,?,?,?)",(str(uuid.uuid4()),tag,normalize_tag(tag),iso()))
        d["tag_id"]=c.execute("SELECT id FROM tags WHERE normalized=?",(normalize_tag(tag),)).fetchone()[0]
    if kind=="outfit":
        d["preset_id"]=str(uuid.UUID(change.data["preset_id"]))
    d["updated_at"]=iso()
    if change.base:
        c.execute(f"UPDATE {table} SET "+",".join(k+"=?" for k in d)+" WHERE id=?",[*d.values(),uid])
    else:
        d.update(id=uid,created_at=iso())
        c.execute(f"INSERT INTO {table} ("+",".join(d)+") VALUES ("+",".join("?" for _ in d)+")",list(d.values()))
    if kind=="set":
        c.execute("DELETE FROM character_set_members WHERE set_id=?",(uid,))
        c.executemany("INSERT INTO character_set_members(set_id,preset_id,position) VALUES(?,?,?)",
                      [(uid,p,i) for i,p in enumerate(members)])

def install(app,state,draft_envelope):
    db=state.database
    with db.connect() as c,c:
        c.execute("CREATE TABLE IF NOT EXISTS native_receipts(op TEXT PRIMARY KEY, fingerprint TEXT NOT NULL)")
        c.execute("CREATE TABLE IF NOT EXISTS native_identity(slot INTEGER PRIMARY KEY,server TEXT NOT NULL)")
        c.execute("INSERT OR IGNORE INTO native_identity VALUES(1,?)",(str(uuid.uuid4()),))
        server=c.execute("SELECT server FROM native_identity WHERE slot=1").fetchone()[0]

    from . import native_journal, native_draft
    epoch=native_journal.register(app,state,server)
    native_draft.register(app,state,server,draft_envelope)

    @app.get("/api/native/identity")
    def identity():
        return {"server":server,"version":3,"epoch":epoch}

    @app.post("/api/native/tags/{image_id}")
    def tags(image_id:uuid.UUID,edit:TagEdit):
        if edit.server!=server:
            raise HTTPException(409,"다른 PC입니다")
        uid=str(image_id)
        op="tags/"+str(edit.op)
        fingerprint=rev([uid,edit.model_dump(mode="json")])
        with db._write_lock,db.connect() as c,c:
            c.execute("BEGIN IMMEDIATE")
            prior=c.execute("SELECT fingerprint FROM native_receipts WHERE op=?",(op,)).fetchone()
            if prior:
                if prior[0]!=fingerprint:
                    raise HTTPException(409,"작업 번호 충돌")
                return {"id":uid}
            if not c.execute("""SELECT 1 FROM images WHERE id=? AND
                COALESCE(json_extract(settings_json,'$.hidden_from_gallery'),0)=0""",(uid,)).fetchone():
                raise HTTPException(404,"원본 없음")
            update_tags(c,uid,edit.add,edit.remove)
            c.execute("INSERT INTO native_receipts VALUES(?,?)",(op,fingerprint))
            return {"id":uid}

    @app.post("/api/native/exchange")
    def exchange(batch:Batch):
        if batch.server!=server:
            raise HTTPException(409,"PC가 다릅니다.")
        with db._write_lock,db.connect() as c,c:
            c.execute("BEGIN IMMEDIATE")
            rows=snapshot(c)
            ack=[]
            conflicts={}
            touched=set()
            for ch in batch.changes:
                op=str(ch.op)
                fingerprint=rev(ch.model_dump(mode="json"))
                old=c.execute("SELECT fingerprint FROM native_receipts WHERE op=?",(op,)).fetchone()
                if old:
                    if old[0]!=fingerprint:
                        raise HTTPException(409,"작업 번호 중복")
                    ack.append(op)
                    continue
                current=rev(rows[ch.key]) if ch.key in rows else ""
                if ch.key in touched or ch.base!=current:
                    conflicts[ch.key]="PC에서 변경 또는 삭제됨"
                    continue
                c.execute("SAVEPOINT edit")
                try:
                    put(c,ch)
                    c.execute("INSERT INTO native_receipts VALUES(?,?)",(op,fingerprint))
                    ack.append(op)
                    touched.add(ch.key)
                except (KeyError,TypeError,AttributeError,AssertionError,ValueError,ValidationError,sqlite3.IntegrityError):
                    c.execute("ROLLBACK TO edit")
                    conflicts[ch.key]="이름 중복, 입력값 또는 연결된 인물 확인"
                finally:
                    c.execute("RELEASE edit")
            if touched:
                rows=snapshot(c)
            return {"server":server,"ack":ack,"conflicts":conflicts,
                    "removed":sorted(batch.known.keys()-rows.keys()),
                    "items":{k:{"rev":rev(v),"data":v} for k,v in rows.items()
                             if k in touched or k in conflicts or batch.known.get(k)!=rev(v)}}

    @app.post("/api/native/image")
    def image(server_id:str=Form(), image_id:uuid.UUID=Form(), metadata:str=Form(), file:UploadFile=None, checksum:str=Form("")):
        if server_id!=server or not file:
            raise HTTPException(409,"PC 또는 파일 확인")
        data=file.file.read(20*1024*1024+1)
        if len(data)>20*1024*1024:
            raise HTTPException(413,"20MB 제한")
        digest=hashlib.sha256(data).hexdigest()
        if checksum and checksum!=digest:
            raise HTTPException(422,"전송한 원본이 일치하지 않습니다")
        try:
            d=json.loads(metadata)
            if not isinstance(d,dict): raise ValueError()
        except ValueError:
            raise HTTPException(422,"이미지 정보 확인")
        if len(metadata)>512000 or not isinstance(d.get("model",""),str):
            raise HTTPException(422,"이미지 설정 확인")
        mode=d.get("mode","txt2img")
        if mode not in ("txt2img","img2img","inpaint","director","upscale"):
            raise HTTPException(422,"잘못된 생성 모드")
        d.update(mode=mode,character_snapshot=d.get("characters",[]))
        
        uid=str(image_id)
        op="image/"+uid
        fingerprint=hashlib.sha256(data+metadata.encode()).hexdigest()
        with state.storage_gate.activity(),db._write_lock,db.connect() as c,c:
            c.execute("BEGIN IMMEDIATE")
            old=c.execute("SELECT fingerprint FROM native_receipts WHERE op=?",(op,)).fetchone()
            if old:
                if old[0]!=fingerprint:
                    raise HTTPException(409,"이미지 정보 충돌")
                return {"id":uid, **({"checksum":digest} if checksum else {})}
            if c.execute("SELECT 1 FROM native_journal WHERE key=?",(op,)).fetchone():
                raise HTTPException(409,"기존 원본과 충돌합니다. 복구를 확인하세요.")
            if c.execute("SELECT 1 FROM images WHERE id=?",(uid,)).fetchone():
                raise HTTPException(409,"이미지 ID 충돌")
            job=str(uuid.uuid4())
            now=iso()
            desc=str(d.get("description_prompt",""))
            quality=str(d.get("quality_prompt",""))
            neg=str(d.get("description_negative_prompt",""))
            qneg=str(d.get("quality_negative_prompt",""))
            params=d.get("parameters",{})
            if not isinstance(params,dict) or not isinstance(d.get("characters",[]),list):
                raise HTTPException(422,"잘못된 설정")
            from .schemas import GenerationParameters
            from datetime import datetime, timezone
            try:
                params=GenerationParameters.model_validate(params).model_dump()
                created=datetime.fromisoformat(d.get("created",now).replace("Z","+00:00")).astimezone(timezone.utc)
                if created>utc_now()+timedelta(minutes=10) or created.year<2000:
                    created=utc_now()
            except (TypeError,AttributeError,ValueError):
                raise HTTPException(422,"생성 설정 또는 시각 확인")
            params["nsfw_enabled"]=bool(d.get("nsfw_enabled"))
            for field in ("nsfw_prompt","director","quality_preset","vibe_references","character_references"):
                if d.get(field):
                    params[field]=d[field]
            for ch in d.get("characters",[]):
                if not isinstance(ch,dict):
                    raise HTTPException(422,"인물 정보 확인")
            initial_tags=[str(ch.get("tag_name","")) for ch in d.get("characters",[]) if isinstance(ch,dict) and ch.get("tag_name")]
            c.execute("""INSERT INTO jobs(id,mode,status,request_json,output_count,completed_requests,created_at,finished_at)
                      VALUES(?,?,'succeeded',?,1,1,?,?)""",(job,mode,json.dumps(d),iso(created),now))
            c.execute("INSERT INTO native_receipts VALUES(?,?)",(op,fingerprint))
            saved=state.storage.save_generated(data,uid)
            try:
                c.execute("""INSERT INTO images(id,job_id,file_path,thumbnail_path,mime_type,width,height,mode,model,
                        prompt,quality_prompt,description_prompt,quality_negative_prompt,description_negative_prompt,
                        negative_prompt,settings_json,character_snapshot_json,seed,created_at,expires_at)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                        (uid,job,saved["file_path"],saved["thumbnail_path"],saved["mime_type"],saved["width"],saved["height"],mode,
                         d.get("model","nai-diffusion-5-full"),", ".join(filter(None,[quality,desc])),quality,desc,qneg,neg,
                         ", ".join(filter(None,[qneg,neg])),json.dumps(params),json.dumps(d.get("characters",[])),
                         params.get("seed"),iso(created),iso(utc_now()+timedelta(hours=168))))
                c.execute("""INSERT INTO daily_statistics(local_date,mode,count) VALUES(?,?,1)
                    ON CONFLICT(local_date,mode) DO UPDATE SET count=count+1""",
                    (created.astimezone().date().isoformat(),mode))
                update_tags(c,uid,initial_tags,[])
                c.commit()
            except Exception:
                for key in ("file_path","thumbnail_path"):
                    state.storage.absolute(saved[key]).unlink(missing_ok=True)
                raise
            return {"id":uid, **({"checksum":digest} if checksum else {})}

    return server
