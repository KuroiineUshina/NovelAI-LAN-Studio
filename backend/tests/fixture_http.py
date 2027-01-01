"""Loopback-only contract fixture. Temporary DB, no workers, no provider authentication."""
import os
import socket
import sys
import threading
import tempfile
import uuid
from pathlib import Path
import uvicorn

os.environ["NOVELAI_STUDIO_TESTING"]="1"
os.environ.pop("NOVELAI_API_TOKEN",None)
os.environ["NOVELAI_STUDIO_CREDENTIAL_SERVICE"]="LAN-Studio-Contract-Tests"
from backend.app.main import create_app

def run(*, web: bool = False, bulk: bool = False, pair: bool = False):
    with tempfile.TemporaryDirectory() as root, socket.socket() as listener, socket.socket() as mobile:
        listener.bind(("127.0.0.1",0))
        listener.listen(64)
        os.environ["NOVELAI_STUDIO_CLAUDE_HOME"] = str(Path(root) / "claude")
        os.environ["NOVELAI_STUDIO_CLAUDE_CONFIG"] = str(Path(root) / "claude.json")
        app=create_app(Path(root),start_workers=False,local_client_addresses=set())
        # Workers never start. Do not consult the host credential store.
        from types import SimpleNamespace
        fake = SimpleNamespace(
            get_token=lambda: None if web else "test-only-local-token",
            get_discord_webhook_url=lambda _id: None,
        )
        app.state.services.credentials = fake
        app.state.services.jobs.credentials = fake
        if bulk:
            from backend.app.database import iso
            now = iso()
            with app.state.services.database.connect() as conn, conn:
                conn.executemany(
                    "INSERT INTO quality_prompt_presets(id,name,prompt,created_at,updated_at) VALUES(?,?,?,?,?)",
                    ((str(uuid.uuid4()), f"테스트 {i:05}", "수채화 "*(7900 if i < 42 else 24), now, now)
                     for i in range(5003))
                )
        sockets = [listener]
        if pair:
            # Both sockets stay on loopback. The second one exercises the regular
            # remote-device policy in the real app, with a synthetic LAN client.
            mobile.bind(("127.0.0.1",0))
            mobile.listen(64)
            sockets.append(mobile)
        async def access(scope, receive, send):
            if pair and scope["type"] == "http" and scope["server"][1] == mobile.getsockname()[1]:
                scope = {**scope,"client":("192.168.0.87",scope["client"][1])}
            await app(scope,receive,send)
        server=uvicorn.Server(uvicorn.Config(access,access_log=False,log_level="error"))
        for channel in sockets:
            print(channel.getsockname()[1],flush=True)
        def stop_when_parent_finishes():
            sys.stdin.buffer.read(1)
            server.should_exit=True
        threading.Thread(target=stop_when_parent_finishes, daemon=True).start()
        if sys.platform == "win32":
            # Android clients deliberately close keepalive connections mid-test.
            # Use a socket-only loop so Windows does not double-close a reset socket
            # in the Proactor transport's connection_lost callback.
            import asyncio
            from contextlib import closing
            with closing(asyncio.SelectorEventLoop()) as loop:
                try:
                    loop.run_until_complete(server.serve(sockets=sockets))
                finally:
                    loop.run_until_complete(loop.shutdown_asyncgens())
                    loop.run_until_complete(loop.shutdown_default_executor())
        else:
            server.run(sockets=sockets)

if __name__=="__main__":
    run(web="--web" in sys.argv or "--bulk" in sys.argv, bulk="--bulk" in sys.argv, pair="--pair" in sys.argv)

