import type { GenerationDraft } from "./types";

// Only an unacknowledged text draft lives in this tab. A different PC at the
// same address must never see it. Do not keep tokens, image bytes or jobs here.
interface PendingDraft { base:GenerationDraft; draft:GenerationDraft }
const slot=(server:string)=>"studio-unsent-draft-v1/"+server;

function validDraft(d:GenerationDraft|undefined):d is GenerationDraft{
  return !!d && d.schema_version===4 && typeof d.description_prompt==="string" &&
    typeof d.quality_prompt==="string" && typeof d.quality_negative_prompt==="string" &&
    typeof d.description_negative_prompt==="string" && typeof d.nsfw_enabled==="boolean" &&
    typeof d.nsfw_prompt==="string" && typeof d.model==="string" &&
    Array.isArray(d.character_preset_ids) && d.character_preset_ids.every(id=>typeof id==="string") &&
    !!d.character_outfit_ids && typeof d.character_outfit_ids==="object" &&
    !!d.parameters && Number.isFinite(d.parameters.width) && Number.isFinite(d.parameters.height);
}

export function readPending(server:string):PendingDraft|null{
  if(!server)return null;
  try{
    const raw=window.sessionStorage.getItem(slot(server));
    if(!raw)return null;
    const saved=JSON.parse(raw) as Partial<PendingDraft>;
    if(!validDraft(saved.base) || !validDraft(saved.draft))return null;
    return {base:saved.base,draft:saved.draft};
  }catch{return null;}
}

export function savePending(server:string,base:GenerationDraft|null,draft:GenerationDraft){
  if(!server || !base)return;
  try{window.sessionStorage.setItem(slot(server),JSON.stringify({base,draft}));}
  catch{ /* In private browsing, keep the in-memory retry path. */ }
}

export function clearPending(server:string){
  if(!server)return;
  try{window.sessionStorage.removeItem(slot(server));}
  catch{ /* Storage access can be disabled by the browser. */ }
}

