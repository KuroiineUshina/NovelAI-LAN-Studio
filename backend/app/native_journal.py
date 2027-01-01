"""Incremental replication and a recoverable trash for paired LAN Studio libraries.

One sequence per entity keeps the journal bounded by the number of IDs ever seen.
The SQLite triggers also run for old desktop clients and background cleanup.
Only fields selected in public_data leave the PC.
"""
from __future__ import annotations

import json
import sqlite3
import uuid
from datetime import timedelta
from typing import Any, Literal

from fastapi import HTTPException, Query, Depends
from .security import require_local_machine
from pydantic import BaseModel, Field, ValidationError

from .database import active_asset_ids, iso, utc_now
from .native_sync import TABLES, put, rev, update_tags
from .schemas import GenerationDraft

ALL_TABLES = {**TABLES, "image": "images"}
KEY_PATTERN = r"^(person|outfit|set|style|image)/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"


def touch(c, key):
    c.execute("INSERT OR REPLACE INTO native_journal(key) VALUES(?)", (key,))


def initialize(db):
    with db._write_lock, db.connect() as c, c:
        c.execute("BEGIN IMMEDIATE")
        c.execute("""CREATE TABLE IF NOT EXISTS native_journal(
            seq INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT UNIQUE NOT NULL)""")
        # A restored backup can reuse a sequence number. Keep opaque per-change
        # stamps for all live rows and a bounded window of old checkpoints.
        c.execute("""CREATE TABLE IF NOT EXISTS native_stamps(
            seq INTEGER PRIMARY KEY, stamp TEXT NOT NULL)""")
        c.execute("""INSERT INTO native_stamps SELECT seq,lower(hex(randomblob(16))) FROM native_journal j
            WHERE NOT EXISTS(SELECT 1 FROM native_stamps s WHERE s.seq=j.seq)""")
        c.execute("""CREATE TRIGGER IF NOT EXISTS native_stamp_insert AFTER INSERT ON native_journal BEGIN
              INSERT INTO native_stamps VALUES(NEW.seq, lower(hex(randomblob(16))));
            END""")
        c.execute("""CREATE TRIGGER IF NOT EXISTS native_stamp_trim AFTER INSERT ON native_journal
            WHEN NEW.seq%4096=0 BEGIN
              DELETE FROM native_stamps WHERE seq<NEW.seq-32768
                AND NOT EXISTS(SELECT 1 FROM native_journal j WHERE j.seq=native_stamps.seq);
            END""")
        c.execute("CREATE TABLE IF NOT EXISTS native_accepted(op TEXT PRIMARY KEY, revision TEXT NOT NULL)")
        c.execute("""CREATE TABLE IF NOT EXISTS native_trash(
            key TEXT PRIMARY KEY, token TEXT NOT NULL, title TEXT NOT NULL, deleted TEXT NOT NULL,
            bundle TEXT NOT NULL)""")
        c.execute("""CREATE TABLE IF NOT EXISTS native_deleted(
            key TEXT PRIMARY KEY, root TEXT NOT NULL, token TEXT NOT NULL)""")
        c.execute("CREATE INDEX IF NOT EXISTS native_deleted_root ON native_deleted(root)")
        c.execute("""CREATE TABLE IF NOT EXISTS native_checkpoint(
            singleton INTEGER PRIMARY KEY, epoch TEXT NOT NULL)""")
        first = c.execute("SELECT 1 FROM native_checkpoint").fetchone() is None
        if first:
            c.execute("INSERT INTO native_checkpoint VALUES(1,?)", (str(uuid.uuid4()),))
        sources = [(kind, table, "id") for kind, table in ALL_TABLES.items()]
        sources += [("set", "character_set_members", "set_id"), ("image", "image_tags", "image_id")]
        for kind, table, field in sources:
            if first and field == "id":
                c.execute(f"INSERT OR IGNORE INTO native_journal(key) SELECT '{kind}/'||id FROM {table} ORDER BY rowid")
            # Explicit DELETE then INSERT also works inside an outer ON CONFLICT clause.
            for action in ("INSERT", "UPDATE", "DELETE"):
                ref = "OLD" if action == "DELETE" else "NEW"
                k = f"'{kind}/'||{ref}.{field}"
                c.execute(f"""CREATE TRIGGER IF NOT EXISTS journal_{table}_{action}
                    AFTER {action} ON {table} BEGIN
                    DELETE FROM native_journal WHERE key={k};
                    INSERT INTO native_journal(key) VALUES({k});
                    END""")
        return c.execute("SELECT epoch FROM native_checkpoint").fetchone()[0]


def record(c, key):
    kind, uid = key.split("/", 1)
    r = c.execute(f"SELECT * FROM {ALL_TABLES[kind]} WHERE id=?", (uid,)).fetchone()
    if r is None:
        return None
    if kind == "image" and json.loads(r["settings_json"]).get("hidden_from_gallery"):
        return None
    return dict(r)


def public_data(c, key, row):
    kind, uid = key.split("/", 1)
    if kind == "image":
        tags = [r[0] for r in c.execute("""SELECT t.name FROM tags t JOIN image_tags it
            ON t.id=it.tag_id WHERE it.image_id=? ORDER BY t.normalized""", (uid,))]
        config = json.loads(row["settings_json"])
        return dict(
            prompt=row["description_prompt"], negative=row["description_negative_prompt"],
            quality_prompt=row["quality_prompt"], quality_negative_prompt=row["quality_negative_prompt"],
            seed=row["seed"], favorite=bool(row["favorite_at"]), favorite_at=row["favorite_at"], created=row["created_at"],
            expires=row["expires_at"], model=row["model"], nsfw=bool(config.get("nsfw_enabled")),
            mode=row["mode"], width=row["width"], height=row["height"], mime=row["mime_type"],
            settings=config, characters=json.loads(row["character_snapshot_json"]), tags=tags,
        )
    data = {k:v for k,v in row.items() if k not in ("id","created_at","updated_at")}
    if kind == "style":
        data["settings"] = json.loads(data.pop("settings_json"))
    elif kind == "person":
        data["tag_name"] = c.execute("SELECT name FROM tags WHERE id=?", (data.pop("tag_id"),)).fetchone()[0]
    elif kind == "set":
        data["preset_ids"] = [r[0] for r in c.execute(
            "SELECT preset_id FROM character_set_members WHERE set_id=? ORDER BY position", (uid,))]
    return data


def envelope(c, key):
    r = c.execute("SELECT stamp FROM native_journal JOIN native_stamps USING(seq) WHERE key=?", (key,)).fetchone()
    row = record(c, key)
    if row is None:
        trash = c.execute("""SELECT d.root, d.token, t.title, t.deleted FROM native_deleted d
             JOIN native_trash t ON t.key=d.root AND t.token=d.token WHERE d.key=?""", (key,)).fetchone()
        return {"key":key,"removed":True, "trash":dict(trash) if trash else None}
    data = public_data(c, key, row)
    legacy = data
    if key.startswith("image/"):
        legacy = {k:data[k] for k in ("prompt","model","seed","favorite","created","nsfw","negative","tags")}
    return {"key":key,"rev":str(r[0]) if r else rev(data), "legacy":rev(legacy), "data":data}


def dependents(c, person):
    ids = ["outfit/"+r[0] for r in c.execute("SELECT id FROM character_outfits WHERE preset_id=?", (person,))]
    ids += ["set/"+r[0] for r in c.execute(
        "SELECT set_id FROM character_set_members WHERE preset_id=?", (person,))]
    return ids


def drop_selection(c, kind, uid):
    """Retain prompt text even when its associated preset is no longer available."""
    if kind not in ("person","outfit","style"):
        return
    saved = dict(c.execute("SELECT key,value FROM app_settings WHERE key IN ('generation_draft','generation_draft_revision')"))
    if not saved.get("generation_draft"):
        return
    try:
        draft = GenerationDraft.model_validate_json(saved["generation_draft"])
    except ValidationError:
        return
    previous = draft.model_dump_json()
    if kind=="style" and draft.quality_preset_id==uid:
        draft.quality_preset_id=None
    if kind=="person":
        draft.character_preset_ids=[i for i in draft.character_preset_ids if i!=uid]
        draft.character_outfit_ids.pop(uid,None)
    if kind=="outfit":
        draft.character_outfit_ids={k:v for k,v in draft.character_outfit_ids.items() if v!=uid}
    if previous!=draft.model_dump_json():
        revision=int(saved.get("generation_draft_revision","0"))+1
        c.executemany("INSERT OR REPLACE INTO app_settings(key,value) VALUES(?,?)",[
            ("generation_draft",draft.model_dump_json()),("generation_draft_revision",str(revision)),
            ("generation_draft_client_id","library-delete")])

def archive(c, key):
    """Detach records, keeping their original image files in managed storage until purged."""
    kind, uid = key.split("/", 1)
    row = record(c, key)
    if row is None:
        return False
    related = dependents(c, uid) if kind == "person" else []
    rows = {k:record(c,k) for k in [key]+related}
    members = {k:public_data(c,k,v)["preset_ids"] for k,v in rows.items() if k.startswith("set/")}
    bundle = {"rows":rows, "members":members}
    if kind == "image":
        if uid in active_asset_ids(c):
            raise HTTPException(409,"사용 중인 원본입니다. 작업이 끝나면 다시 시도하세요.")
        bundle["tags"] = public_data(c,key,row)["tags"]
        bundle["children"] = [r[0] for r in c.execute("SELECT id FROM images WHERE parent_image_id=?", (uid,))]
    c.execute(f"DELETE FROM {ALL_TABLES[kind]} WHERE id=?", (uid,))
    for k, ids in members.items():
        if k != key and len(ids) <= 2:
            c.execute("DELETE FROM character_sets WHERE id=?", (k.split("/")[1],))
    drop_selection(c,kind,uid)
    title = (row.get("name") or row.get("description_prompt") or uid)[:140]
    token = str(uuid.uuid4())
    c.execute("INSERT INTO native_trash VALUES(?,?,?,?,?)",
              (key,token,title,iso(),json.dumps(bundle,ensure_ascii=False)))
    for k in rows:
        if record(c,k) is None:
            c.execute("INSERT OR REPLACE INTO native_deleted VALUES(?,?,?)", (k,key,token))
            touch(c,k)
    return True


def desktop_delete(state, kind, uid):
    db = state.database
    with db._write_lock, db.connect() as c, c:
        c.execute("BEGIN IMMEDIATE")
        return archive(c,kind+"/"+uid)


def deferred_set(c, parent, token, key, bundle):
    """Restore a shared dependency only for its current owner in the trash.

    A surviving trio can later be removed explicitly, or disappear when a second
    person is removed. A restore must never resurrect a separately deleted set.
    """
    if key == parent or not parent.startswith("person/"):
        return False
    owner = c.execute("SELECT root,token FROM native_deleted WHERE key=?", (key,)).fetchone()
    if owner and (owner["root"], owner["token"]) == (parent, token):
        # If the other member of an archived duo is missing, the last person to
        # return will restore the duo. A permanently purged member cannot return.
        members = bundle["members"][key]
        missing = next((i for i in members if i != parent.split("/")[1] and not record(c,"person/"+i)), None)
        if not missing:
            return False
        next_parent = "person/" + missing
        next_trash = c.execute("SELECT bundle,token FROM native_trash WHERE key=?", (next_parent,)).fetchone()
        if next_trash:
            other = json.loads(next_trash["bundle"])
            other["rows"][key] = bundle["rows"][key]
            other["members"][key] = members
            c.execute("UPDATE native_trash SET bundle=? WHERE key=? AND token=?",
                (json.dumps(other,ensure_ascii=False), next_parent, next_trash["token"]))
            c.execute("UPDATE native_deleted SET root=?,token=? WHERE key=?",
                (next_parent, next_trash["token"], key))
        touch(c,key)
        return True
    if owner and owner["root"].startswith("person/"):
        later = c.execute("SELECT bundle FROM native_trash WHERE key=? AND token=?",
            (owner["root"], owner["token"])).fetchone()
        if later:
            other = json.loads(later["bundle"])
            people = other["members"].get(key, [])
            person = parent.split("/")[1]
            if people and person not in people and len(people) < 22:
                people.insert(min(bundle["members"][key].index(person), len(people)), person)
                c.execute("UPDATE native_trash SET bundle=? WHERE key=? AND token=?",
                    (json.dumps(other,ensure_ascii=False), owner["root"], owner["token"]))
    # A separate set deletion or purge takes precedence over this older snapshot.
    return True


def restore(c, key, token, storage):
    trash = c.execute("SELECT bundle FROM native_trash WHERE key=? AND token=?", (key,token)).fetchone()
    if trash is None:
        raise ValueError("휴지통이 변경되었습니다")
    bundle = json.loads(trash[0])
    for k,row in bundle["rows"].items():
        kind, uid = k.split("/")
        if kind == "set" and record(c,k) is not None:
            # A surviving set may have changed. Preserve those edits and reinsert
            # only the recovered member at its old position.
            members = public_data(c,k,record(c,k))["preset_ids"]
            person = key.split("/")[1]
            if person not in members:
                if len(members) >= 22:
                    raise ValueError("세트 인원 제한")
                members.insert(min(bundle["members"][k].index(person),len(members)),person)
            c.execute("DELETE FROM character_set_members WHERE set_id=?", (uid,))
        else:
            if kind == "set":
                if deferred_set(c,key,token,k,bundle):
                    continue
                if any(not record(c,"person/"+i) for i in bundle["members"][k]):
                    raise ValueError("세트에 들어 있는 인물을 먼저 복구해 주세요")
            if kind == "outfit" and not record(c, "person/"+row["preset_id"]):
                raise ValueError("의상의 인물을 먼저 복구해 주세요")
            if kind == "image":
                if not storage.absolute(row["file_path"]).is_file():
                    raise ValueError("원본 파일이 없습니다")
                if not row["favorite_at"]:
                    row["expires_at"] = iso(utc_now()+timedelta(days=7))
                if row["parent_image_id"] and not record(c,"image/"+row["parent_image_id"]):
                    row["parent_image_id"]=None
            # Only columns from the local trusted database are accepted here.
            cols=[r[1] for r in c.execute(f"PRAGMA table_info({ALL_TABLES[kind]})") if r[1] in row]
            c.execute(f"INSERT INTO {ALL_TABLES[kind]} ("+",".join(cols)+") VALUES ("+
                      ",".join("?" for _ in cols)+")",[row[col] for col in cols])
            members=bundle["members"].get(k,[])
        if kind=="set":
            c.executemany("INSERT INTO character_set_members VALUES(?,?,?)",
                          [(uid,person,i) for i,person in enumerate(members)])
        if kind=="image":
            update_tags(c,uid,bundle["tags"],[])
            c.executemany("UPDATE images SET parent_image_id=? WHERE id=? AND parent_image_id IS NULL",
                          [(uid,child) for child in bundle["children"]])
    c.execute("DELETE FROM native_deleted WHERE root=? AND token=?", (key,token))
    c.execute("DELETE FROM native_trash WHERE key=? AND token=?", (key,token))


class Purge(BaseModel):
    server: str
    key: str = Field(pattern=KEY_PATTERN)
    token: uuid.UUID


class Mutation(BaseModel):
    server: str
    key: str = Field(pattern=KEY_PATTERN)
    op: uuid.UUID
    action: Literal["put","delete","restore","annotate"]
    base: str = ""
    data: dict[str,Any] = Field(default_factory=dict)
    related: dict[str,str] = Field(default_factory=dict)


def annotate(c, state, event, undo):
    uid=event.key.split("/")[1]
    row=record(c,event.key)
    if row is None:
        raise ValueError("삭제된 이미지")
    d=event.data
    for field in ("add","remove"):
        tags=d.get(field,[])
        if not isinstance(tags,list) or len(tags)>100 or not all(isinstance(t,str) for t in tags):
            raise ValueError("태그 입력")
    update_tags(c,uid,d.get("add",[]),d.get("remove",[]))
    if "favorite" in d:
        flag=d["favorite"]
        if not isinstance(flag,bool):
            raise ValueError("즐겨찾기")
        if flag!=bool(row["favorite_at"]):
            path,thumb=state.storage.move_favorite(row,flag)
            undo.append(({**row,"file_path":path,"thumbnail_path":thumb},not flag))
            c.execute("""UPDATE images SET file_path=?,thumbnail_path=?,favorite_at=?,expires_at=?,
                cleanup_error=NULL WHERE id=?""",(path,thumb,iso() if flag else None,
                None if flag else iso(utc_now()+timedelta(days=7)),uid))


def apply(c, state, event, undo):
    key = event.key
    kind,uid=key.split("/")
    before=envelope(c,key)
    old_rev=before.get("rev","")
    if event.action=="restore":
        restore(c,key,event.base,state.storage)
    elif event.action=="annotate" and kind=="image":
        annotate(c,state,event,undo)
    else:
        if event.base not in (old_rev,before.get("legacy",old_rev)):
            raise ValueError("다른 기기에서 변경됨")
        if event.action=="delete":
            if kind=="person":
                deps=dependents(c,uid)
                if set(deps)!=event.related.keys() or any(
                        event.related[k] not in (e["rev"],e["legacy"])
                        for k in deps for e in [envelope(c,k)]):
                    raise ValueError("연결된 의상이나 세트가 변경됨")
            if not old_rev or not archive(c,key):
                raise ValueError("이미 삭제됨")
        elif event.action=="put" and kind!="image":
            if not old_rev and c.execute("SELECT 1 FROM native_journal WHERE key=?",(key,)).fetchone():
                raise ValueError("삭제 기록이 있어 복구가 필요합니다")
            put(c,event)
        else:
            raise ValueError("지원하지 않는 변경")


def register(app,state,server):
    db=state.database
    epoch=initialize(db)

    def checkpoint(c,seq):
        r=c.execute("SELECT stamp FROM native_stamps WHERE seq=?", (seq,)).fetchone()
        return r[0] if r else ""

    @app.get("/api/native/check")
    def status(server_id:str):
        if server_id!=server:
            raise HTTPException(409,"다른 PC입니다.")
        with db.connect() as c:
            c.execute("BEGIN")
            head=c.execute("SELECT COALESCE(MAX(seq),0) FROM native_journal").fetchone()[0]
            r=c.execute("SELECT value FROM app_settings WHERE key='generation_draft_revision'").fetchone()
            return dict(server=server,epoch=epoch,cursor=head,proof=checkpoint(c,head),revision=int(r[0]) if r else 0)

    @app.get("/api/native/pull")
    def pull(server_id:str, after:int=Query(0,ge=0), limit:int=Query(100,ge=1,le=250), proof:str=Query("",max_length=64)):
        if server!=server_id:
            raise HTTPException(409,"다른 PC입니다.")
        with db.connect() as c:
            c.execute("BEGIN")
            head=c.execute("SELECT COALESCE(MAX(seq),0) FROM native_journal").fetchone()[0]
            if after>head or (after and proof and proof!=checkpoint(c,after)):
                return {"reset":True,"epoch":epoch,"server":server}
            records=c.execute("SELECT seq,key FROM native_journal WHERE seq>? ORDER BY seq LIMIT ?",
                              (after,limit+1)).fetchall()
            items=[]
            size=0
            cursor=after
            for seq,key in records[:limit]:
                item=envelope(c,key)
                items.append(item)
                cursor=seq
                size+=len(json.dumps(item,ensure_ascii=False))
                if size>=1_000_000:
                    break
            return {"epoch":epoch,"server":server,"cursor":cursor,"proof":checkpoint(c,cursor),"more":len(records)>len(items),"items":items}

    @app.post("/api/native/change")
    def change(event:Mutation):
        if event.server!=server:
            raise HTTPException(409,"다른 PC입니다.")
        op="v3/"+str(event.op)
        fingerprint=rev(event.model_dump(mode="json"))
        undo=[]
        with db._write_lock, db.connect() as c:
            try:
                with c:
                    c.execute("BEGIN IMMEDIATE")
                    old=c.execute("SELECT fingerprint FROM native_receipts WHERE op=?",(op,)).fetchone()
                    if old:
                        if old[0]!=fingerprint:
                            raise HTTPException(409,"작업 번호가 이미 사용되었습니다.")
                    else:
                        apply(c,state,event,undo)
                        c.execute("INSERT INTO native_receipts VALUES(?,?)",(op,fingerprint))
                    item=envelope(c,event.key)
                    if not old:
                        c.execute("INSERT INTO native_accepted VALUES(?,?)",(op,item.get("rev","")))
                    accepted=c.execute("SELECT revision FROM native_accepted WHERE op=?",(op,)).fetchone()
                    return {"op":str(event.op),"item":item,"accepted_rev":accepted[0] if accepted else ""}
            except (ValueError, KeyError, TypeError, AttributeError, sqlite3.IntegrityError, HTTPException) as exc:
                for row,flag in undo:
                    state.storage.move_favorite(row,flag)
                if isinstance(exc,HTTPException) and exc.status_code!=422:
                    raise
                message=str(exc) if type(exc) is ValueError else "이름 중복 또는 연결된 항목 확인"
                return {"conflict":message,"item":envelope(c,event.key)}
            except Exception:
                for row,flag in undo:
                    state.storage.move_favorite(row,flag)
                raise

    @app.post("/api/admin/native/purge",dependencies=[Depends(require_local_machine)])
    def purge(event:Purge):
        if event.server!=server:
            raise HTTPException(409,"다른 PC입니다.")
        token=str(event.token)
        renamed=[]
        with state.storage_gate.activity(),db._write_lock,db.connect() as c:
            try:
                with c:
                    c.execute("BEGIN IMMEDIATE")
                    found=c.execute("SELECT bundle FROM native_trash WHERE key=? AND token=?",
                                    (event.key,token)).fetchone()
                    if not found or record(c,event.key) is not None:
                        raise HTTPException(409,"휴지통이 변경되었습니다.")
                    if event.key.startswith("image/"):
                        row=json.loads(found[0])["rows"][event.key]
                        for field in ("file_path","thumbnail_path"):
                            if row[field]:
                                source=state.storage.absolute(row[field])
                                if source.is_file():
                                    pending=source.with_name(source.name+"."+token+".purge")
                                    if pending.exists():
                                        raise HTTPException(409,"이전 정리 작업을 확인해 주세요.")
                                    source.rename(pending)
                                    renamed.append((pending,source))
                    for (k,) in c.execute("SELECT key FROM native_deleted WHERE root=? AND token=?",(event.key,token)).fetchall():
                        touch(c,k)
                    c.execute("DELETE FROM native_deleted WHERE root=? AND token=?",(event.key,token))
                    c.execute("DELETE FROM native_trash WHERE key=? AND token=?",(event.key,token))
            except Exception:
                for pending,source in reversed(renamed):
                    pending.rename(source)
                raise
        remaining=0
        for pending,_ in renamed:
            try:
                pending.unlink(missing_ok=True)
            except OSError:
                remaining+=1
        return {"removed":True,"file_cleanup_pending":remaining}

    @app.get("/api/native/trash")
    def trash():
        with db.connect() as c:
            return {"server":server,"items":[dict(r) for r in c.execute(
                "SELECT key,token,title,deleted FROM native_trash ORDER BY deleted DESC")]}

    return epoch

