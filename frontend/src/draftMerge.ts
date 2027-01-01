import type { CharacterPreset, QualityPromptPreset, GenerationDraft, GenerationDraftSyncEnvelope } from "./types.ts";

export const groupNames:Record<string,string>={
  quality_preset_id:"그림체 선택", description_prompt:"묘사", description_negative_prompt:"묘사 네거티브", quality_prompt:"품질 프롬프트와 그림체",
  character_preset_ids:"선택한 인물과 의상", model:"모델", nsfw_enabled:"NSFW 옵션",
  "parameters.width":"가로", "parameters.height":"세로", "parameters.guidance":"가이던스",
  "parameters.guidance_rescale":"가이던스 리스케일", "parameters.sampler":"샘플러",
  "parameters.noise_schedule":"노이즈 스케줄","parameters.seed":"시드","parameters.steps":"스텝",
  "parameters.count":"생성 수","parameters.quality":"품질 태그","parameters.strength":"강도","parameters.noise":"노이즈"
};
const groups:Record<string,string[]>={
  quality_prompt:["quality_prompt","quality_negative_prompt","quality_preset_id"],
  character_preset_ids:["character_preset_ids","character_outfit_ids"],
  nsfw_enabled:["nsfw_enabled","nsfw_prompt"]
};
export function groupValue(
  draft:GenerationDraft,field:string,presets:CharacterPreset[]=[],styles:QualityPromptPreset[]=[]
):string {
  const unknown=(id:string)=>"미등록 "+id.slice(0,6);
  const style=draft.quality_preset_id;
  const styleName=style ? styles.find(s=>s.id===style)?.name??unknown(style) : "선택 안 함";
  if(field==="quality_preset_id")return styleName;
  if(field==="quality_prompt"){
    return [styleName,draft.quality_prompt,"네거티브  "+(draft.quality_negative_prompt||"없음")].join("\n");
  }
  if(field==="character_preset_ids"){
    return draft.character_preset_ids.map((id,i)=>{
      const person=presets.find(p=>p.id===id);
      const outfitId=draft.character_outfit_ids?.[id];
      const outfit=outfitId ? person?.outfits.find(o=>o.id===outfitId)?.name??unknown(outfitId) : "기본 의상";
      return (i+1)+". "+(person?.name??unknown(id))+" / "+outfit;
    }).join("\n")||"선택 안 함";
  }
  if(field==="nsfw_enabled")return [draft.nsfw_enabled?"켬":"끔",draft.nsfw_prompt].filter(Boolean).join("\n");
  if(field==="parameters.seed" && draft.parameters.seed==null)return "무작위";
  if(field==="parameters.quality")return draft.parameters.quality?"켬":"끔";
  const keys=groups[field]??[field];
  return keys.map(k=>{
    const value=k.startsWith("parameters.")?draft.parameters[k.slice(11) as keyof GenerationDraft["parameters"]]:draft[k as keyof GenerationDraft];
    return typeof value==="string"?value:JSON.stringify(value);
  }).join("\n")||"(비어 있음)";
}

export function combineChoices(local:GenerationDraft,result:GenerationDraftSyncEnvelope,mine:string[]):GenerationDraft{
  const merged=result.merged??result.draft;
  const next={...merged,parameters:{...merged.parameters}};
  for(const field of mine){
    if(result.unavailable?.includes(field))continue;
    if(field.startsWith("parameters.")){
      const key=field.slice(11) as keyof GenerationDraft["parameters"];
      Object.assign(next.parameters,{[key]:local.parameters[key]});
    }else{
      for(const key of groups[field]??[field])Object.assign(next,{[key]:local[key as keyof GenerationDraft]});
    }
  }
  return next;
}
