"""Explicit desktop generation from a paired handset, independent of replication."""
from __future__ import annotations

import uuid

from fastapi import HTTPException, Request
from pydantic import BaseModel, Field

from .native_journal import envelope
from .native_sync import rev
from .schemas import GenerationRequest


class DesktopJob(BaseModel):
    server: str
    op: uuid.UUID
    expected: dict[str, str] = Field(default_factory=dict, max_length=45)
    job: GenerationRequest


def check_inputs(db, submission: DesktopJob):
    job = submission.job
    people = set(job.character_preset_ids)
    if len(people) != len(job.character_preset_ids) or not set(job.character_outfit_ids).issubset(people):
        raise HTTPException(422, "인물과 의상을 다시 선택해 주세요.")
    keys = {"person/" + x for x in people}
    if job.quality_preset_id:
        keys.add("style/" + job.quality_preset_id)
    outfits = {"outfit/" + v: k for k, v in job.character_outfit_ids.items()}
    keys.update(outfits)
    if keys != set(submission.expected):
        raise HTTPException(409, "선택한 항목을 먼저 동기화해 주세요.")
    with db.connect() as c:
        for key, revision in submission.expected.items():
            current = envelope(c, key)
            if current.get("rev") != revision or (
                key in outfits and current["data"].get("preset_id") != outfits[key]
            ):
                raise HTTPException(409, "PC에 변경된 항목이 있어요. 다시 동기화해 주세요.")
    assets = {r.asset_id for r in [*job.vibe_references, *job.character_references]}
    if job.source_asset_id:
        assets.add(job.source_asset_id)
    for asset in assets:
        if not (db.get_upload(asset) or db.get_image(asset)):
            raise HTTPException(409, "원본 또는 레퍼런스를 다시 확인해 주세요.")
    if job.mask_asset_id:
        mask = db.get_mask(job.mask_asset_id)
        if not mask or mask["source_asset_id"] != job.source_asset_id:
            raise HTTPException(409, "원본에 맞는 마스크를 다시 선택해 주세요.")


def install(app, state, server, submit):
    db = state.database
    with db._write_lock, db.connect() as c, c:
        c.execute("""CREATE TABLE IF NOT EXISTS native_job_receipts(
            op TEXT PRIMARY KEY, digest TEXT NOT NULL, job_id TEXT NOT NULL UNIQUE)""")

    def find(op):
        with db.connect() as c:
            return c.execute("SELECT digest,job_id FROM native_job_receipts WHERE op=?", (str(op),)).fetchone()

    def verify(value):
        if value != server:
            raise HTTPException(409, "다른 PC입니다.")

    @app.get("/api/native/jobs/receipt/{op}")
    def receipt(op: uuid.UUID, server_id: str):
        verify(server_id)
        row = find(op)
        return {"accepted": row is not None, "id": row["job_id"] if row else None}

    @app.post("/api/native/jobs", status_code=202)
    async def schedule(submission: DesktopJob, request: Request):
        verify(submission.server)
        digest = rev(submission.model_dump(mode="json"))
        with db._write_lock:
            old = find(submission.op)
            if old:
                if digest != old["digest"]:
                    raise HTTPException(409, "다른 작업에 사용한 요청 번호입니다.")
                return {"id": old["job_id"], "accepted": True}
            check_inputs(db, submission)
            if not state.credentials.get_token():
                raise HTTPException(409, "PC에서 NovelAI API 키를 확인해 주세요.")
            state.rate_limiter.check(request)
            try:
                job = submit(state, submission.job, receipt=(str(submission.op), digest))
            except LookupError as ex:
                raise HTTPException(409, "선택한 프리셋을 다시 동기화해 주세요.") from ex
            except OverflowError as ex:
                raise HTTPException(429, "PC 대기열이 가득 찼어요.") from ex
        await state.jobs.enqueue(job["id"])
        return {"id": job["id"], "accepted": True}

    @app.get("/api/native/jobs")
    def recent(server_id: str):
        verify(server_id)
        result = []
        for job in db.list_jobs(60):
            body = job["request"]
            if body.get("hidden_from_gallery"):
                continue
            # The activity view needs no file paths, reference snapshots or credentials.
            result.append({
                "id": job["id"], "status": job["status"],
                "completed": job["completed_requests"], "images": job["output_count"],
                "cancelled": bool(job["cancel_requested"]), "created": job["created_at"],
                "request": {
                    "description_prompt": str(body.get("description_prompt") or "")[:150],
                    "mode": job["mode"], "model": body.get("model"),
                    "repeat_count": body.get("repeat_count", 1),
                },
            })
        return {"items": result}

