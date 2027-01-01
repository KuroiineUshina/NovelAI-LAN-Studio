import { useCallback, useEffect, useState } from "react";
import { api, errorMessage } from "../api";

interface Trashed {
  key: string;
  token: string;
  title: string;
  deleted: string;
}
interface Trash { server: string; items: Trashed[] }
const labels: Record<string, string> = {
  style: "그림체", person: "인물", outfit: "의상", set: "인물 세트", image: "이미지",
};
function operationId() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const id = Array.from(bytes, x => x.toString(16).padStart(2, "0")).join("");
  return [id.slice(0,8), id.slice(8,12), id.slice(12,16), id.slice(16,20), id.slice(20)].join("-");
}

export function NativeTrash({ notify }: { notify: (message: string) => void }) {
  const [trash, setTrash] = useState<Trash | null>(null);
  const [busy, setBusy] = useState(false);
  const [take, setTake] = useState(10);
  const reload = useCallback(async () => setTrash(await api<Trash>("/api/native/trash")), []);
  useEffect(() => {
    const refresh = () => void reload().catch(() => undefined);
    refresh();
    window.addEventListener("studio-library-updated", refresh);
    return () => window.removeEventListener("studio-library-updated", refresh);
  }, [reload]);
  const purge = async (item: Trashed) => {
    if (!trash || busy || !window.confirm("PC에서 이 항목과 연결된 휴지통 자료를 영구 삭제할까요? PC에서는 복구할 수 없어요. 휴대폰에 보관된 사본은 남을 수 있어요.\n\n" + item.title)) return;
    setBusy(true);
    try {
      const result = await api<{ file_cleanup_pending: number }>("/api/admin/native/purge", {
        method: "POST", body: JSON.stringify({ server: trash.server, key: item.key, token: item.token }),
      });
      notify(result.file_cleanup_pending ? "삭제했지만 일부 파일 정리를 마치지 못했어요." : "PC에서 영구 삭제했어요.");
      await reload();
    } catch (error) { notify(errorMessage(error)); }
    finally { setBusy(false); }
  };
  const restore = async (item: Trashed) => {
    if (!trash || busy) return;
    setBusy(true);
    try {
      const result = await api<{ conflict?: string }>("/api/native/change", {
        method: "POST",
        body: JSON.stringify({ server: trash.server, key: item.key, action: "restore", base: item.token, op: operationId() }),
      });
      notify(result.conflict ?? "복구했어요. 연결된 기기에 다음 동기화 때 반영돼요.");
      await reload();
    } catch (error) {
      notify(errorMessage(error));
    } finally {
      setBusy(false);
    }
  };
  return <section className="panel">
    <div className="panel-header">
      <h2>공유 휴지통 {trash?.items.length ?? ""}</h2>
      <button className="button weak" type="button" disabled={busy} onClick={() => void reload().catch(e => notify(errorMessage(e)))}>새로고침</button>
    </div>
    <p className="caption settings-note">직접 삭제한 항목을 보관해요. 인물을 복구하면 연결된 의상과 세트도 돌아와요. 자동 만료된 이미지는 제외돼요.</p>
    {trash?.items.slice(0,take).map(item => <div className="list-item" key={item.key}>
      <div className="list-item-body" style={{ minWidth: 0, flex: 1 }}>
        <strong style={{ overflowWrap: "anywhere" }}>{item.title}</strong>
        <p className="list-item-detail">{labels[item.key.split("/")[0]]} / {new Date(item.deleted).toLocaleString("ko-KR")}</p>
      </div>
      <button className="button weak" type="button" disabled={busy} onClick={() => void restore(item)}>복구</button>
      <button className="button weak" type="button" disabled={busy} onClick={() => void purge(item)}>영구 삭제</button>
    </div>)}
    {trash && trash.items.length > take && <button className="button weak" type="button" onClick={() => setTake(t => t+20)}>더 보기</button>}
    {trash?.items.length === 0 && <p className="empty-inline">휴지통이 비어 있어요</p>}
  </section>;
}
