'use strict';
// Run from repository root: node work/web-tests/lifecycle-smoke.cjs
// No server, dependencies, accounts or network requests are used.
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),assert=require('node:assert/strict');
const root=path.resolve(__dirname,'../../..');
const source=fs.readFileSync(path.join(root,'src/main/resources/web/app.js'),'utf8');
new vm.Script(source);
const nodes=new Map(),listeners={},requests=[];
function node(selector){if(!nodes.has(selector))nodes.set(selector,{innerHTML:'',textContent:'',hidden:false,open:false,disabled:false,classList:{toggle(){}},showModal(){this.open=true;},close(){this.open=false;}});return nodes.get(selector);}
let reports=[],claims=[],detailReport,patchGate;
const context=vm.createContext({console,URLSearchParams,Date,setTimeout(){return 1;},clearTimeout(){},document:{querySelector:node,querySelectorAll(){return [];},addEventListener(type,fn){listeners[type]=fn;}},fetch:async(url,options)=>{requests.push({url,options});if(options.method==='PATCH'&&patchGate)await patchGate;let data=url.includes('/stats')?{open:1,claimed:2,returned:3,legacyResolved:4,pending:5}:url.match(/\/reports\/\d+$/)?{report:detailReport}:url.startsWith('/api/claims')?{claims}:{reports,total:30};return {ok:true,status:200,json:async()=>data};}});
const run=code=>vm.runInContext(code,context);
// Skip automatic sign-in/bootstrap; tests control all state and fake responses.
vm.runInContext(source.slice(0,source.lastIndexOf('(async()=>')),context);
run("state.user={id:2,name:'Test member',role:'USER'}");
function card(c){context.testClaim=c;return run('claimCard(testClaim)');}
const c={id:10,reportId:20,reportOwnerId:1,claimantId:2,claimantName:'Member',reportTitle:'Keys',status:'APPROVED',reportStatus:'CLAIMED',evidence:'<script>alert(1)</script>'};
(async()=>{
let html=card(c);assert.match(html,/Claim: Ownership approved/);assert.match(html,/Report: Claimed/);assert.match(html,/data-action="return"/);assert.ok(!html.includes('<script>'));assert.match(html,/&lt;script&gt;/);
for(const status of ['RETURNED','RESOLVED','REJECTED','OPEN'])assert.ok(!card({...c,reportStatus:status}).includes('data-action="return"'));
assert.ok(!card({...c,reportStatus:undefined}).includes('data-action="return"'));
assert.match(card({...c,reportStatus:undefined}),/status unavailable/);
run("state.user.role='ADMIN'");
html=card({...c,status:'PENDING',reportStatus:'OPEN'});assert.ok(!html.includes('claim-approve'));assert.ok(!html.includes('claim-reject'));assert.match(html,/cannot decide your own claim/);
html=card({...c,claimantId:3,status:'PENDING',reportStatus:'OPEN'});assert.match(html,/claim-approve/);assert.match(html,/Approve ownership/);assert.ok(!card({...c,claimantId:3,status:'PENDING',reportStatus:'CLAIMED'}).includes('claim-approve'));
run("state.user={id:1,name:'Owner',role:'USER'}");assert.match(card({...c,status:'PENDING',reportStatus:'OPEN'}),/data-action="return"/);
for(const role of ['USER','ADMIN']){run("state.user={id:1,name:'Owner',role:'"+role+"'}");assert.ok(!card({...c,status:'PENDING',reportStatus:'PENDING'}).includes('data-action="return"'));}
run("state.user={id:2,name:'Admin',role:'ADMIN'}");
detailReport={id:20,ownerId:1,status:'OPEN',kind:'FOUND',title:'Keys',description:'A detailed description',category:'Keys',location:'Library',ownerName:'Owner'};
await run('detail(20)');assert.match(node('#detailContent').innerHTML,/id="claimForm"/);assert.match(node('#detailContent').innerHTML,/data-action="return"/);
run('state.user.id=1');detailReport.status='PENDING';await run('detail(20)');assert.match(node('#detailContent').innerHTML,/await administrator publication/);assert.ok(!node('#detailContent').innerHTML.includes('data-action="return"'));assert.match(node('#detailContent').innerHTML,/data-action="moderate-open"/);assert.ok(!node('#detailContent').innerHTML.includes('id="claimForm"'));
for(const status of ['RETURNED','RESOLVED','REJECTED']){detailReport.status=status;await run('detail(20)');assert.ok(!node('#detailContent').innerHTML.includes('data-action="return"'));}
run("state.view='browse';state.status='CLAIMED';state.offset=12");await run('loadView()');assert.ok(requests.some(x=>x.url.includes('status=CLAIMED')&&x.url.includes('offset=12')));assert.match(node('#view').innerHTML,/Legacy|legacy/);assert.match(node('#view').innerHTML,/Returned/);
await listeners.change({target:{id:'statusFilter',value:'RETURNED'}});assert.equal(run('state.offset'),0);
run("state.view='admin';state.adminTab='reports';state.adminStatus='PENDING';state.adminOffset=12");await run('loadView()');assert.ok(requests.some(x=>x.url.startsWith('/api/admin/reports?')&&x.url.includes('offset=12')));assert.match(node('#view').innerHTML,/admin-next/);
await listeners.change({target:{id:'adminStatusFilter',value:'CLAIMED'}});assert.equal(run('state.adminOffset'),0);
// Confirm return twice concurrently: only one PATCH is permitted by the click handler.
run("confirmAction=async()=>true;state.view='claims'");let release;patchGate=new Promise(resolve=>release=resolve);
const button={dataset:{action:'return',id:'20'},disabled:false};const event={target:{closest(){return button;}}};
const before=requests.filter(x=>x.options.method==='PATCH').length;
const first=listeners.click(event),second=listeners.click(event);await new Promise(resolve=>setImmediate(resolve));assert.equal(requests.filter(x=>x.options.method==='PATCH').length-before,1);release();await Promise.all([first,second]);
const patch=requests.filter(x=>x.options.method==='PATCH').at(-1);assert.equal(patch.url,'/api/reports/20');assert.deepEqual(JSON.parse(patch.options.body),{status:'RETURNED'});assert.equal(patch.options.credentials,'same-origin');assert.equal(patch.options.headers['X-Requested-With'],'CampusLoop');assert.equal(run('state.writeBusy'),false);
console.log('Browser lifecycle smoke checks passed (mock DOM/fetch; no live writes).');
})().catch(error=>{console.error(error);process.exitCode=1;});
