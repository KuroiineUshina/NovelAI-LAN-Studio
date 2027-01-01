// Run against the checked-in web build and a throwaway server only.
// Needs playwright-core and an installed Chrome or Edge. No account or PC library is used.
const { spawn } = require("node:child_process");
const { existsSync } = require("node:fs");
const { randomUUID } = require("node:crypto");
const path = require("node:path");
const { createInterface } = require("node:readline");
const { once } = require("node:events");
const assert = require("node:assert/strict");
const { chromium } = require("playwright-core");

async function run(){
  const executablePath=[process.env.CHROME,
    "C:/Program Files/Google/Chrome/Application/chrome.exe",
    "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe",
    "/usr/bin/google-chrome", "/usr/bin/chromium"].find(p=>p && existsSync(p));
  assert.ok(executablePath, "Set CHROME to a Chrome or Edge executable");
  const pc=spawn(process.env.PYTHON || "python", ["-u","-m","backend.tests.fixture_http","--web"],{
    cwd:path.join(__dirname,"..",".."), windowsHide:true, stdio:["pipe","pipe","inherit"],
    env:{...process.env,PYTHONDONTWRITEBYTECODE:"1",PYTHONUTF8:"1",NOVELAI_API_TOKEN:""}
  });
  const ready=createInterface({input:pc.stdout});
  let browser, page;
  try {
    const abort=AbortSignal.timeout(20000);
    const [line]=await once(ready,"line",{signal:abort});
    assert.match(line,/^\d+$/);
    const root="http://127.0.0.1:"+line;
    const api=async (url, body)=>{
      const response=await fetch(root+"/api/"+url,{
        headers:{"Content-Type":"application/json",Origin:root},
        method:body!==undefined?"POST":"GET",body:JSON.stringify(body),signal:AbortSignal.timeout(5000)
      });
      assert.ok(response.ok, url+" HTTP "+response.status);
      return response.json();
    };
    const {server}=await api("native/identity");
    const get=async()=> (await api("generation-draft/sync")).draft;
    const send=async patch=>{
      const base=await get();
      const result=await api("native/draft",{server,op:randomUUID(),base,draft:{...base,...patch}});
      assert.deepEqual(result.conflicts,[]);
      return result.draft;
    };
    const faults=[];
    browser=await chromium.launch({executablePath,headless:true,args:[
      "--disable-background-networking","--disable-component-update","--no-first-run"
    ]});
    const context=await browser.newContext({viewport:{width:1440,height:960},locale:"ko-KR",serviceWorkers:"block"});
    await context.route("**/*",route=>{
      const u=route.request().url();
      if(!u.startsWith(root+"/") || u.startsWith(root+"/api/jobs") && route.request().method()!=="GET"){
        faults.push("unexpected browser request "+new URL(u).pathname);
        return route.abort();
      }
      return route.continue();
    });
    page=await context.newPage();
    page.setDefaultTimeout(10000);
    page.on("pageerror",error=>faults.push(error.message));
    page.on("response",r=>{if(r.status()>=500)faults.push(r.url()+" "+r.status())});
    await page.goto(root);
    const main=page.locator(".main-prompt");
    const neg=page.getByLabel("묘사 네거티브",{exact:true});
    const waitMain=txt=>page.waitForFunction(s=>document.querySelector(".main-prompt")?.value===s,txt);
    const waitPost=()=>page.waitForResponse(r=>r.url()===root+"/api/generation-draft/sync" &&
      ["POST","PUT"].includes(r.request().method()) && r.ok());
    await main.waitFor({state:"visible"});
    await send({description_prompt:"휴대폰에서 보낸 장면"});
    await waitMain("휴대폰에서 보낸 장면");
    await Promise.all([waitPost(),main.fill("PC에서 이어 쓴 장면")]);
    const pulled=await api("native/draft",{server,op:randomUUID()});
    assert.equal(pulled.draft.description_prompt,"PC에서 이어 쓴 장면");
    console.log("OK  phone -> browser -> phone");

    let intervene;
    await page.route("**/api/generation-draft/sync",async route=>{
      if(intervene && ["POST","PUT"].includes(route.request().method())){
        const edit=intervene;
        intervene=null;
        try { await send(edit); } catch(e){ faults.push(e.message); }
      }
      await route.continue();
    });
    intervene={description_prompt:"폰 장면 두 번째"};
    await page.locator(".negative-disclosure summary").click();
    await Promise.all([waitPost(),neg.fill("PC 제외 단어")]);
    await waitMain("폰 장면 두 번째");
    assert.equal((await get()).description_negative_prompt,"PC 제외 단어");
    console.log("OK  disjoint fields merged");
    for(const mine of [false,true]){
      const phone="폰 동시 수정 "+Number(mine),local="브라우저 동시 수정 "+Number(mine);
      intervene={description_prompt:phone};
      await main.fill(local);
      const dialog=page.getByRole("dialog",{name:"같은 항목을 두 곳에서 수정했어요"});
      await dialog.waitFor({state:"visible"});
      await dialog.getByText(phone,{exact:true}).waitFor();
      await dialog.getByText(local,{exact:true}).waitFor();
      assert.equal((await get()).description_prompt,phone);
      if(mine){
        await page.reload();
        await dialog.waitFor({state:"visible"});
        await dialog.getByText(local,{exact:true}).waitFor();
        await dialog.getByText(phone,{exact:true}).waitFor();
        console.log("OK  unsaved conflicting edit survived tab refresh");
        await dialog.getByText("이 화면",{exact:true}).click();
      }
      await Promise.all([waitPost(),dialog.getByRole("button",{name:"선택한 값으로 합치기"}).click()]);
      await waitMain(mine?local:phone);
      assert.equal((await get()).description_prompt,mine?local:phone);
      await dialog.waitFor({state:"hidden"});
      console.log("OK  conflicting edits, chose "+(mine?"browser":"phone"));
    }

    const key="style/"+randomUUID();
    const item={key,op:randomUUID(),data:{name:"공유 복구 테스트",prompt:"sample"}};
    const added=await api("native/exchange",{server,known:{},changes:[item]});
    assert.equal(added.ack[0],item.op);
    const removal=await api("native/change",{server,key,action:"delete",op:randomUUID(),base:added.items[key].rev});
    assert.ok(!removal.conflict);
    await page.getByRole("navigation",{name:"주 메뉴"}).getByRole("button",{name:"설정"}).click();
    const row=page.locator(".list-item").filter({hasText:"공유 복구 테스트"});
    await row.getByRole("button",{name:"복구",exact:true}).click();
    await row.waitFor({state:"hidden"});
    const restored=await api("native/exchange",{server,known:{},changes:[]});
    assert.equal(restored.items[key].data.name,item.data.name);
    console.log("OK  phone deletion and PC trash recovery");
    assert.deepEqual(faults,[]);
  } catch(e) {
    if(page)console.error((await page.locator("body").innerText()).slice(0,580));
    throw e;
  } finally {
    ready.close();
    try {await browser?.close();}finally{
      pc.stdin.end();
      if(pc.exitCode===null){
        const fallback=setTimeout(()=>pc.kill(),6000);
        await once(pc,"exit").finally(()=>clearTimeout(fallback));
      }
    }
  }
}
run().catch(error=>{console.error(error);process.exitCode=1});

