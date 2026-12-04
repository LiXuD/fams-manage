import test from "node:test";
import assert from "node:assert/strict";
import { createRepairPage } from "../src/repair-pages.ts";
import { MiniRequestError } from "../src/session.ts";
const event = value => ({currentTarget:{dataset:value}});
const field = (field,value) => ({...event({field}),detail:{value}});
function fixture() {
 const asset={id:"9007199254740993",assetCode:"R-001",name:"实际维修资产",version:6,locationId:"9007199254740995",locationName:"原办公室"};
 const detail={id:"9",source:asset,status:"PENDING_ADMIN_DECISION",version:3,assetVersion:6,ownershipVersion:2,lockVersion:7,actions:{approve:true,cancel:true,claim:false,acceptInPlace:false,completeInPlace:false,addFaultPhoto:true},photos:[{objectId:"00000000-0000-4000-8000-000000000001",filename:"实际故障.png",contentType:"image/png"}]};
 const calls=[],discards=[];let key=0;
 const sessions={identity:{accountId:"1",bindingId:"2"},async request(method,path,body,mutation){calls.push(structuredClone({method,path,body,mutation}));if(method==="POST")return path.endsWith("download-grant")?{url:`/api/v1/mini/repairs/9/photos/${detail.photos[0].objectId}/content?grant=valid`}:structuredClone(detail);return path.includes("eligible")?{items:[asset],total:1}:/repairs\/9$/.test(path)?structuredClone(detail):{items:[detail],total:1};},async uploadEvidence(...args){calls.push({upload:structuredClone(args)});return {repairId:"9",objectId:detail.photos[0].objectId,version:4};},async downloadRepairPhoto(url,mime){calls.push({download:{url,mime}});return "/owned/readonly-photo.png";},discardInventoryPhoto(path){discards.push(path);}};
 const services={sessions,createKey:()=>`00000000-0000-4000-8000-${String(++key).padStart(12,"0")}`,confirm:async()=>true,chooseInventoryPhoto:async()=>({path:"/temp/actual.png",name:"actual.png",size:100})};
 const page=createRepairPage(()=>services);page.data=structuredClone(page.data);page.setData=x=>Object.assign(page.data,x);page.onLoad({id:"9"});return {page,sessions,services,calls,detail,discards};
}
const writes=f=>f.calls.filter(row=>row.method==="POST"&&!row.path.endsWith("download-grant"));
test("department asset link preselects only an asset returned by current repair eligibility", async () => {
    const f = fixture();
    const id = "9007199254740993";
    f.page.onLoad({ assetId: id });
    await f.page.onShow();
    assert.ok(f.calls.some(row => row.path.includes(`&assetId=${id}`)));
    assert.equal(f.page.data.selectedAsset, id);
    await f.page.onShowAllAssets();
    assert.equal(f.page.data.assetFocused, false);

    const forbidden = fixture();
    forbidden.page.onLoad({ assetId: "9223372036854775807" });
    await forbidden.page.onShow();
    assert.equal(forbidden.page.data.selectedAsset, "");
});
test("private factory navigation requires the current server capability and no write in flight",async()=>{const f=fixture(),routes=[];f.services.navigate=p=>routes.push(p);await f.page.onShow();f.page.onFactory();assert.deepEqual(routes,[]);f.detail.actions.manageFactory=true;await f.page.onShow();f.page.onFactory();assert.deepEqual(routes,["/pages/repair-factory/index?id=9"]);f.page.data.busy=true;f.page.onFactory();assert.equal(routes.length,1);});
async function reason(f){await f.page.onShow();f.page.onField(field("reason","核对实际故障，批准内部零费用处理"));}
test("initial factory scope is one explicit administrator decision, with the original request frozen",async()=>{const f=fixture();await reason(f);f.page.onApprovalMethod({detail:{value:"1"}});await f.page.onAction(event({action:"approve"}));assert.equal(writes(f)[0].body.allowedMethod,"INTERNAL_OR_FACTORY");assert.equal(writes(f)[0].body.reason,"核对实际故障，批准内部零费用处理");});
test("same-account credential replacement during approval cancels the old decision",async()=>{const f=fixture();f.sessions.identityRevision=0;await reason(f);f.services.confirm=async()=>{f.sessions.identityRevision++;return true;};await f.page.onAction(event({action:"approve"}));assert.equal(writes(f).length,0);assert.equal(f.page.data.detail,null);});
test("direct detail entry survives first identity initialization and sends actual approval enum",async()=>{const f=fixture();await reason(f);assert.equal(f.page.data.detail.id,"9");await f.page.onAction(event({action:"approve"}));assert.equal(writes(f)[0].body.result,"APPROVE");assert.equal(writes(f)[0].mutation.version,3);});
test("lost committed reply keeps exact original UUID, version and body through hide and reread",async()=>{const f=fixture(),request=f.sessions.request;let lost=true;f.sessions.request=async(...args)=>{const result=await request(...args);if(args[0]==="POST"&&lost){lost=false;f.detail.version=99;throw new Error("lost reply");}return result;};await reason(f);await f.page.onAction(event({action:"approve"}));assert.equal(f.page.data.retry,true);f.page.onHide();await f.page.onShow();await f.page.onRetry();assert.deepEqual(writes(f)[0],writes(f)[1]);assert.equal(f.page.data.retry,false);});
test("identity change during SDK confirmation hides private facts and submits nothing",async()=>{const f=fixture();await reason(f);f.services.confirm=async()=>{f.sessions.identity={accountId:"2",bindingId:"3"};return true;};await f.page.onAction(event({action:"approve"}));assert.equal(writes(f).length,0);assert.equal(f.page.data.detail,null);});
test("role revocation before original retry clears private data and pending operation",async()=>{const f=fixture();await reason(f);f.sessions.request=async()=>{throw new MiniRequestError(403,"REPAIR_ADMIN_REQUIRED");};await f.page.onAction(event({action:"approve"}));assert.equal(f.page.data.detail,null);assert.equal(f.page.data.retry,false);});
test("physical repair completion requires explicit code/location/never-left/evidence",async()=>{const f=fixture();f.detail.actions={completeInPlace:true};await f.page.onShow();await f.page.onAction(event({action:"complete"}));assert.equal(writes(f).length,0);f.page.onField(field("observedCode","R-001"));f.page.onField(field("evidence","实际维修完成并核对恢复正常使用，原位置未变"));f.page.onPhysical({detail:{value:["location","neverLeft"]}});await f.page.onAction(event({action:"complete"}));assert.deepEqual(writes(f)[0].body,{assetVersion:6,ownershipVersion:2,lockVersion:7,observedCode:"R-001",actualLocationId:"9007199254740995",neverLeftCustodian:true,evidence:"实际维修完成并核对恢复正常使用，原位置未变"});});
test("photo uses server url and clears readonly file on hide",async()=>{const f=fixture();await f.page.onShow();await f.page.onPhoto(event({id:f.detail.photos[0].objectId}));assert.equal(f.page.data.photoPath,"/owned/readonly-photo.png");assert.match(f.calls.find(x=>x.download).download.url,/content\?grant=valid$/);f.page.onHide();assert.deepEqual(f.discards,["/owned/readonly-photo.png"]);assert.equal(f.page.data.photoPath,"");});
test("late photo download for replaced identity is immediately discarded",async()=>{const f=fixture();await f.page.onShow();f.sessions.downloadRepairPhoto=async()=>{f.sessions.identity={accountId:"7",bindingId:"8"};return "/owned/late.png";};await f.page.onPhoto(event({id:f.detail.photos[0].objectId}));assert.deepEqual(f.discards,["/owned/late.png"]);assert.equal(f.page.data.detail,null);});
test("opaque upload failure retains exact original file, UUID and version",async()=>{const f=fixture();await f.page.onShow();let first=true,original=f.sessions.uploadEvidence;f.sessions.uploadEvidence=async(...args)=>{const reply=await original(...args);if(first){first=false;throw new Error("lost");}return reply;};await f.page.onUpload();assert.equal(f.page.data.retry,true);f.page.onHide();await f.page.onShow();await f.page.onRetry();assert.deepEqual(f.calls.filter(x=>x.upload)[0],f.calls.filter(x=>x.upload)[1]);assert.equal(f.page.data.retry,false);});
test("same department shared or own asset uses exact large ids from eligible response",async()=>{const f=fixture();await f.page.onShow();f.page.onAsset(event({id:"9007199254740993"}));f.page.onField(field("fault","实物电源故障无法正常启动"));f.page.onField(field("occurredAt","2026-10-21T09:00:00+08:00"));await f.page.onSubmit();assert.equal(writes(f)[0].body.assetId,"9007199254740993");assert.equal(writes(f)[0].body.assetVersion,6);});

test("initial cumulative expense approval keeps original decimal policy through lost response and reread",async()=>{
 const f=fixture(),request=f.sessions.request;let lost=true,confirmation="";f.services.confirm=async(_title,text)=>{confirmation=text;return true;};
 f.sessions.request=async(...args)=>{const result=await request(...args);if(args[0]==="POST"&&lost){lost=false;f.detail.version=99;throw new Error("lost paid approval");}return result;};
 await reason(f);f.page.onApprovalMethod({detail:{value:"1"}});f.page.onFactoryCostPolicy({detail:{value:"1"}});f.page.onField(field("factoryCostLimit","105.01"));await f.page.onAction(event({action:"approve"}));assert.match(confirmation,/105.01/);assert.equal(f.page.data.retry,true);
 f.page.onHide();await f.page.onShow();assert.equal(f.page.data.factoryCostPolicyIndex,1);assert.equal(f.page.data.factoryCostLimit,"105.01");await f.page.onRetry();assert.deepEqual(writes(f)[1],writes(f)[0]);assert.equal(writes(f)[0].body.factoryCostPolicy,"LIMITED");assert.equal(writes(f)[0].body.factoryCostLimit,"105.01");
});
test("initial fee policy rejects a zero or imprecise cumulative budget before confirmation",async()=>{
 const f=fixture();let confirms=0;f.services.confirm=async()=>{confirms++;return true;};await reason(f);f.page.onApprovalMethod({detail:{value:"1"}});f.page.onFactoryCostPolicy({detail:{value:"1"}});
 for(const amount of ["0.00","1.001","1e2","-1","01.00"]){f.page.onField(field("factoryCostLimit",amount));await f.page.onAction(event({action:"approve"}));}assert.equal(confirms,0);assert.equal(writes(f).length,0);
});

test("linked scrap retains exact versions through hide and original retry without selecting the scrap as repair", async () => {
 const f=fixture(),request=f.sessions.request;let lost=true;
 f.detail.actions={requestScrap:true};
 f.sessions.request=async(...args)=>{
  const result=await request(...args);
  if(args[0]!=="POST")return result;
  if(lost){lost=false;f.detail.version=4;f.detail.actions={};throw Error("committed reply lost");}
  return {id:"9007199254740999"};
 };
 await f.page.onShow();
 for(const[name,value]of Object.entries({scrapReason:"原机无法继续维修",scrapCondition:"现场核对原机实物及原责任事实",scrapMethod:"实物待处置"}))f.page.onField(field(name,value));
 await f.page.onScrap();assert.equal(f.page.data.retry,true);
 f.page.onHide();await f.page.onShow();await f.page.onRetry();
 assert.deepEqual(writes(f)[0],writes(f)[1]);
 assert.equal(writes(f)[0].path,"/api/v1/mini/scrap-requests/from-repair/9");
 assert.equal(writes(f)[0].mutation.version,3);
 assert.deepEqual(writes(f)[0].body,{assetVersion:6,ownershipVersion:2,lockVersion:7,reason:"原机无法继续维修",observedCondition:"现场核对原机实物及原责任事实",proposedDisposition:"实物待处置"});
 assert.equal(f.page.data.detail.id,"9");assert.equal(f.page.data.scrapReceiptId,"9007199254740999");
 assert.equal(f.calls.some(item=>item.path==="/api/v1/mini/repairs/9007199254740999"),false);
});
