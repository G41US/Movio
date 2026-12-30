import fs from 'node:fs';
import vm from 'node:vm';
import assert from 'node:assert/strict';
const code=fs.readFileSync('web/app.js','utf8');
const ctx=vm.createContext({srcStats:{Club:{ok:90,bad:0}},AbortController,clearTimeout,setTimeout,EMBED:{},sleep:async()=>{}});
for(const name of ['rankSources','firstReady','viaHelper','lookup','shown','OWN','isRecentFilm','playbackOrder']){
  const section=code.match(new RegExp('^(?:(?:async )?function '+name+'[(][^]*?^}|const '+name+' = .*?$)','m'));
  assert.ok(section,name);
  vm.runInContext(section[0],ctx);
}
for(const kind of ['movie','tv']) for(const year of [null,'1999',new Date().getFullYear()]){
  ctx.t={kind,year};
  const options=vm.runInContext('playbackOrder(t)',ctx);
  assert.ok(options.length);
  assert.ok(!options.some(x=>['Club','Rift','Flixify'].includes(x)));
  assert.equal(options[0]==='Amber',kind==='movie'&&!!year&&year!=='1999');
}
ctx.srcStats.Mist={ok:100,bad:0};
ctx.srcStats.Main={ok:0,bad:8};
assert.equal(vm.runInContext('playbackOrder({kind:"tv"})[0]',ctx),'Nova');
for (const [status,body,expected] of [[false,{ok:true,url:'u'},false],[true,{ok:true},false],[true,{ok:true,url:'u'},true]]) {
 ctx.fetch=async()=>({ok:status,json:async()=>body});
 assert.equal((await ctx.lookup('mock')).ok,expected);
}
ctx.fetch=async()=>{throw Error('offline')};
assert.equal((await ctx.lookup('mock')).ok,false);
const old={order:['Main'],pre:{}};
ctx.P={};
assert.equal(await ctx.firstReady(old),null);
ctx.P={...old,source:'Nova'};
assert.equal(await ctx.firstReady(ctx.P),null);
console.log('Playback routing checks passed');

let resolve;
const delayed = new Promise(done => { resolve = done; });
const calls=[];
Object.assign(ctx, {finding(){}, footer(){}, play(url){calls.push(url)}, next(){calls.push("next")}});
ctx.P={t:{kind:'movie',id:1},source:'Main',pre:{Main:delayed},request:{}};
const pending=ctx.viaHelper(ctx.P.request);
ctx.P.request={};
resolve({ok:true,url:'old'});
await pending;
assert.deepEqual(calls,[]);
ctx.P.pre.Main=Promise.resolve({ok:true,url:'current'});
await ctx.viaHelper(ctx.P.request);
assert.deepEqual(calls,['current']);
console.log('Late completion checks passed');
