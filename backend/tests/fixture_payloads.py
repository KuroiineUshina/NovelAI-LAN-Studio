"""Offline Kotlin/Python contract check. Read synthetic requests only."""
import base64
import io
import json
import sys
from PIL import Image
from backend.app.novelai import NovelAIClient


def compare(item):
    job, phone = item["job"], item["actual"]
    job["character_snapshot"] = job.pop("characters")
    source = base64.b64decode(item["source"])
    mask = base64.b64decode(item["mask"])
    desktop = NovelAIClient.build_generation_payload(job, source, mask)
    if job["mode"] == "inpaint":
        def rgba(payload):
            value = payload["parameters"].pop("mask")
            with Image.open(io.BytesIO(base64.b64decode(value))) as im:
                return im.size, im.convert("RGBA").tobytes()
        assert rgba(desktop) == rgba(phone), "mask pixels"
    if phone != desktop:
        def diff(a, b, prefix=""):
            if isinstance(a, dict) and isinstance(b, dict):
                for key in (a.keys() | b.keys()):
                    if key not in a or key not in b or a[key] != b[key]:
                        diff(a.get(key), b.get(key), prefix+"."+key)
            else:
                print(job["model"],job["mode"],prefix,str(a)[:280],str(b)[:280])
        diff(desktop, phone)
        return False
    return True


if __name__ == "__main__":
    rows = json.load(sys.stdin)
    verdicts = [compare(item) for item in rows]
    if not all(verdicts):
        sys.exit(1)
    print(len(rows))

