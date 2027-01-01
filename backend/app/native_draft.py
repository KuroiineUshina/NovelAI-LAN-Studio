"""Three-way merge of editable fields, isolated from jobs and device credentials."""
from __future__ import annotations

import uuid
from fastapi import HTTPException
from pydantic import BaseModel
from .schemas import GenerationDraft
from .native_sync import rev

class DraftExchange(BaseModel):
    server:str
    op:uuid.UUID
    base:GenerationDraft | None = None
    draft:GenerationDraft | None = None

def merge(base, local, remote):
    if local is None or local==remote:
        return remote.copy(), []
    if base is None:
        if remote==GenerationDraft().model_dump():
            return local.copy(),[]
        return remote,["first_connection"]
    merged=remote.copy()
    conflicts=[]
    # Each group is an indivisible selection; unrelated inputs remain mergeable.
    for keys in [
        ("quality_prompt","quality_negative_prompt","quality_preset_id"),
        ("character_preset_ids","character_outfit_ids"),
        ("description_prompt",),("description_negative_prompt",),
        ("nsfw_enabled","nsfw_prompt"),("model",)
    ]:
        def values(d):
            return tuple(d[k] for k in keys)
        if values(local)==values(base) or values(local)==values(remote):
            continue
        if values(remote)!=values(base):
            conflicts.append(keys[0])
        else:
            merged.update({k:local[k] for k in keys})
    params=remote["parameters"].copy()
    for k,v in local["parameters"].items():
        if v==base["parameters"][k] or v==params[k]:
            continue
        if params[k]!=base["parameters"][k]:
            conflicts.append("parameters."+k)
        else:
            params[k]=v
    merged["parameters"]=params
    return merged,conflicts


def validate_links(c, merged, remote):
    """Exclude unavailable references without losing other changes in this same draft."""
    unavailable = []
    style = merged["quality_preset_id"]
    if style and style != remote["quality_preset_id"] and not c.execute(
            "SELECT 1 FROM quality_prompt_presets WHERE id=?", (style,)).fetchone():
        # Keep the actual prompt, even when the linked style has been deleted.
        unavailable.append("quality_preset_id")
        merged["quality_preset_id"] = remote["quality_preset_id"]
    ids = merged["character_preset_ids"]
    outfits = merged["character_outfit_ids"]
    if ids != remote["character_preset_ids"] or outfits != remote["character_outfit_ids"]:
        missing = len(set(ids)) != len(ids) or any(
            not c.execute("SELECT 1 FROM character_presets WHERE id=?", (i,)).fetchone() for i in ids)
        if missing or any(person not in ids or not c.execute(
                "SELECT 1 FROM character_outfits WHERE preset_id=? AND id=?", (person, outfit)).fetchone()
                for person, outfit in outfits.items()):
            unavailable.append("character_preset_ids")
            merged["character_preset_ids"] = remote["character_preset_ids"]
            merged["character_outfit_ids"] = remote["character_outfit_ids"]
    return unavailable


def register(app,state,server,envelope):
    @app.get("/api/native/draft/receipt/{op}")
    def draft_receipt(op: uuid.UUID, server_id: str):
        if server_id != server:
            raise HTTPException(409, "다른 PC입니다.")
        with state.database.connect() as c:
            found = c.execute("SELECT 1 FROM native_receipts WHERE op=?", ("draft/"+str(op),)).fetchone()
        return {"accepted": bool(found)}

    @app.post("/api/native/draft")
    async def sync_draft(body:DraftExchange):
        if body.server!=server:
            raise HTTPException(409,"다른 PC입니다")
        async with state.draft_access():
            now=envelope(state)
            remote=now["draft"]
            local=body.draft.model_dump() if body.draft else None
            base=body.base.model_dump() if body.base else None
            fingerprint=rev(body.model_dump(mode="json"))
            op="draft/"+str(body.op)
            with state.database._write_lock,state.database.connect() as c,c:
                c.execute("BEGIN IMMEDIATE")
                prior=c.execute("SELECT fingerprint FROM native_receipts WHERE op=?",(op,)).fetchone()
                if prior:
                    if prior[0]!=fingerprint:
                        raise HTTPException(409,"초안 요청 충돌")
                    return {**now,"conflicts":[]}
                result,conflicts=merge(base,local,remote)
                unavailable=validate_links(c,result,remote)
                if conflicts or unavailable:
                    return {**now,"conflicts":conflicts+unavailable,"merged":result,"unavailable":unavailable}
                if result!=remote:
                    now={"revision":now["revision"]+1,"source_client_id":"native-mobile","draft":result}
                    for k,v in [("generation_draft",GenerationDraft.model_validate(result).model_dump_json()),
                                ("generation_draft_revision",str(now["revision"])),
                                ("generation_draft_client_id",now["source_client_id"])]:
                        c.execute("INSERT OR REPLACE INTO app_settings(key,value) VALUES(?,?)",(k,v))
                if local is not None:
                    c.execute("INSERT INTO native_receipts VALUES(?,?)",(op,fingerprint))
                return {**now,"conflicts":[]}

