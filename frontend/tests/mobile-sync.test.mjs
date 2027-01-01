import test from "node:test";
import assert from "node:assert/strict";
import { groupValue, combineChoices } from "../src/draftMerge.ts";

test("desktop and mobile keep disjoint draft fields when resolving conflicts",()=>{
  const local={quality_prompt:"a", quality_negative_prompt:"n",quality_preset_id:"first", description_prompt:"local",parameters:{seed:7,steps:27}};
  const result={draft:{description_prompt:"from phone"},merged:{quality_prompt:"b",quality_negative_prompt:"other",quality_preset_id:"second",description_prompt:"from phone",parameters:{seed:9,steps:21}}};
  const picked=combineChoices(local,result,["quality_prompt","parameters.seed"]);
  assert.equal(picked.description_prompt,"from phone");
  assert.equal(picked.quality_negative_prompt,"n");
  assert.equal(picked.quality_preset_id,"first");
  assert.equal(picked.parameters.steps,21);
  assert.equal(picked.parameters.seed,7);
  assert.equal(groupValue(picked,"parameters.steps"),"21");
  assert.equal(result.merged.parameters.seed,9);
});

test("draft choices show names and do not reattach unavailable items",()=>{
  const local={character_preset_ids:["a"],character_outfit_ids:{a:"b"},quality_preset_id:"q",parameters:{seed:null}};
  const names=[{id:"a",name:"유리",outfits:[{id:"b",name:"봄옷"}]}];
  assert.equal(groupValue(local,"character_preset_ids",names),"1. 유리 / 봄옷");
  assert.equal(groupValue(local,"quality_preset_id",[],[{id:"q",name:"연필"}]),"연필");
  assert.equal(groupValue(local,"parameters.seed"),"무작위");
  const merged={...local,description_prompt:"보존",quality_preset_id:null};
  const chosen=combineChoices(local,{merged,unavailable:["quality_preset_id"]},["quality_preset_id"]);
  assert.equal(chosen.quality_preset_id,null);
  assert.equal(chosen.description_prompt,"보존");
});
