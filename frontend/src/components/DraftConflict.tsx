import { useEffect, useRef, useState } from "react";
import type { CharacterPreset, QualityPromptPreset, GenerationDraft, GenerationDraftSyncEnvelope } from "../types";
import { combineChoices, groupNames, groupValue } from "../draftMerge";

export function DraftConflict({ result, local, presets, styles, resolve }: {
  presets: CharacterPreset[];
  styles: QualityPromptPreset[];
  result: GenerationDraftSyncEnvelope;
  local: GenerationDraft;
  resolve: (next: GenerationDraft) => void;
}){
  const ref=useRef<HTMLDialogElement>(null);
  const [mine,setMine]=useState<string[]>([]);
  useEffect(()=>{
    const element=ref.current;
    element?.showModal();
    return ()=>element?.close();
  },[]);
  return <dialog className="dialog draft-conflict" ref={ref} aria-labelledby="draft-conflict-title"
    onCancel={e=>e.preventDefault()}>
    <h2 id="draft-conflict-title">같은 항목을 두 곳에서 수정했어요</h2>
    <p>겹치지 않은 변경은 함께 반영돼요. 아래에서 사용할 값을 선택해 주세요.</p>
    {result.conflicts?.map(field=><fieldset key={field}>
      <legend>{groupNames[field]??field}</legend>
      {result.unavailable?.includes(field) && <p>PC에 없는 인물, 의상 또는 그림체예요. 공유 초안의 선택을 사용하고 나중에 다시 고를 수 있어요.</p>}
      {[true,false].map(useLocal=><label key={String(useLocal)}>
        <input type="radio" name={field} disabled={useLocal && result.unavailable?.includes(field)} checked={mine.includes(field)===useLocal}
          onChange={()=>setMine(now=>useLocal?[...now,field]:now.filter(v=>v!==field))}/>
        <span>{useLocal?"이 화면":"공유 초안"}</span>
        <pre>{groupValue(useLocal?local:result.draft,field,presets,styles)}</pre>
      </label>)}
    </fieldset>)}
    <div className="form-actions">
      <button type="button" className="button primary" onClick={()=>resolve(combineChoices(local,result,mine))}>선택한 값으로 합치기</button>
    </div>
  </dialog>;
}
