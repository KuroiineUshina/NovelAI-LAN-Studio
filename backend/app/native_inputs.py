"""Idempotent uploads of explicitly chosen editing sources. They are never gallery entries."""
from __future__ import annotations

import hashlib
import uuid
from fastapi.responses import FileResponse
from datetime import timedelta
from pathlib import Path
from typing import Annotated

from fastapi import File, Form, UploadFile, HTTPException

from .database import iso, utc_now
from .config import MAX_UPLOAD_BYTES


def integrity_headers(path: Path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(131072), b""):
            digest.update(block)
    return {"X-Studio-SHA256":digest.hexdigest(),"ETag":'"'+digest.hexdigest()+'"',
            "Cache-Control":"private, no-store"}


def install(app,state,server):
    db=state.database
    with db._write_lock, db.connect() as c, c:
        c.execute("""CREATE TABLE IF NOT EXISTS native_inputs(
            digest TEXT PRIMARY KEY, upload_id TEXT NOT NULL UNIQUE REFERENCES uploads(id) ON DELETE CASCADE)""")

    @app.get("/api/native/previews/{image_id}")
    def mobile_preview(image_id:uuid.UUID,server_id:str):
        if server_id != server:
            raise HTTPException(409,"다른 PC입니다.")
        image = db.get_image(str(image_id))
        if (not image or image.get("settings", {}).get("hidden_from_gallery")
                or not image.get("thumbnail_path") or image["thumbnail_path"] == image["file_path"]):
            raise HTTPException(404,"미리보기 없음")
        path = state.storage.absolute(image["thumbnail_path"])
        if not path.is_file() or not 0 < path.stat().st_size <= 2*1024*1024:
            raise HTTPException(410,"미리보기 없음")
        return FileResponse(path, media_type="image/webp", headers=integrity_headers(path))

    @app.post("/api/native/inputs")
    def copy_source(server_id:Annotated[str,Form()],checksum:Annotated[str,Form()],file:UploadFile=File(...)):
        if server_id!=server:
            raise HTTPException(409,"다른 PC입니다.")
        data=file.file.read(MAX_UPLOAD_BYTES+1)
        if len(data)>MAX_UPLOAD_BYTES:
            raise HTTPException(413,"편집 원본은 최대 20MB까지 가능해요.")
        if hashlib.sha256(data).hexdigest()!=checksum:
            raise HTTPException(422,"편집 원본이 일치하지 않아요.")
        saved=None
        with db._write_lock, db.connect() as c:
            try:
                with c:
                    c.execute("BEGIN IMMEDIATE")
                    old=c.execute("""SELECT u.id,u.file_path FROM native_inputs n
                        JOIN uploads u ON u.id=n.upload_id WHERE n.digest=? AND u.expires_at>?""",
                        (checksum,iso())).fetchone()
                    if old:
                        path=state.storage.absolute(old["file_path"])
                        if path.is_file() and integrity_headers(path)["X-Studio-SHA256"]==checksum:
                            return {"id":old["id"],"checksum":checksum}
                    c.execute("DELETE FROM native_inputs WHERE digest=?",(checksum,))
                    saved=state.storage.save_upload(data,"mobile-input.png")
                    created=utc_now()
                    c.execute("""INSERT INTO uploads(id,file_path,thumbnail_path,original_name,mime_type,
                        width,height,created_at,expires_at) VALUES(?,?,?,?,?,?,?,?,?)""",(
                        saved["id"],saved["file_path"],saved["thumbnail_path"],saved["original_name"],
                        saved["mime_type"],saved["width"],saved["height"],
                        iso(created),iso(created+timedelta(days=7)),
                    ))
                    c.execute("INSERT INTO native_inputs VALUES(?,?)",(checksum,saved["id"]))
            except Exception:
                if saved:
                    state.storage.delete_paths(saved["file_path"],saved["thumbnail_path"])
                raise
        return {"id":saved["id"],"checksum":checksum}



    @app.post("/api/native/masks")
    def output_mask(server_id:Annotated[str,Form()],source_asset_id:Annotated[str,Form()],
                    checksum:Annotated[str,Form()],file:UploadFile=File(...)):
        # Mobile paints on the output grid. The desktop browser paints on the source grid.
        # Keep the existing browser endpoint strict, and avoid two lossy resizes on mobile.
        if server_id!=server:
            raise HTTPException(409,"다른 PC입니다.")
        if not (db.get_upload(source_asset_id) or db.get_image(source_asset_id)):
            raise HTTPException(404,"마스크를 적용할 원본이 없어요.")
        data=file.file.read(MAX_UPLOAD_BYTES+1)
        if len(data)>MAX_UPLOAD_BYTES or hashlib.sha256(data).hexdigest()!=checksum:
            raise HTTPException(422,"마스크 전송을 다시 확인해 주세요.")
        saved=state.storage.save_mask(data,source_asset_id)
        try:
            w,h=saved["width"],saved["height"]
            if min(w,h)<64 or max(w,h)>8192 or w%64 or h%64 or w*h>3145728:
                raise HTTPException(422,"마스크 출력 크기를 확인해 주세요.")
            db.create_mask(mask_id=saved["id"],file_path=saved["file_path"],source_asset_id=source_asset_id)
        except Exception:
            state.storage.delete_paths(saved["file_path"])
            raise
        return {"id":saved["id"],"source_asset_id":source_asset_id,"checksum":checksum}
