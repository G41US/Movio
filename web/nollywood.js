(() => {
  const remote = 'https://raw.githubusercontent.com/G41US/Movio/nollywood-data/films.json';
  let library, updated = 0, task, ticket = 0, area = 'Latest', filter = '';
  const key = 'movio.ng.viewer';
  let saved = {};
  try { saved = JSON.parse(localStorage.getItem(key)) || {}; } catch {}
  const record = id => saved[id] || {};
  function change(id, patch) {
    saved[id] = {...record(id), ...patch};
    try { localStorage.setItem(key, JSON.stringify(saved)); } catch {}
  }
  async function read(url) {
    const ctrl = new AbortController(), timer = setTimeout(() => ctrl.abort(), 12000);
    try {
      const response = await fetch(url, {signal:ctrl.signal});
      if (!response.ok) throw Error();
      const films = (await response.json()).filter(f => /^[\w-]{11}$/.test(f.id) && f.title && f.channel);
      if (!films.length) throw Error();
      return films;
    } finally { clearTimeout(timer); }
  }
  const thumb = f => 'https://i.ytimg.com/vi/' + f.id + '/hqdefault.jpg';
  const label = f => f.title + (f.part ? ' · Part ' + f.part : '');
  function node(tag, text, cls) {
    const el = document.createElement(tag);
    if (cls) el.className = cls;
    if (text) el.textContent = text;
    return el;
  }
  function button(text, action, cls='chip') {
    const b = node('button',text,cls); b.type='button'; b.onclick=action; return b;
  }
  let api;
  function loadYT() {
    if (window.YT?.Player) return Promise.resolve();
    if (!api) api = new Promise((resolve,reject) => {
      const script=node('script'), prev=window.onYouTubeIframeAPIReady;
      window.onYouTubeIframeAPIReady=()=>{ resolve(); prev?.(); };
      script.src='https://www.youtube.com/iframe_api';
      script.onerror=reject;
      document.head.append(script);
      setTimeout(reject,15000);
    }).catch(e=>{api=null;throw e;});
    return api;
  }
  function details(f, render) {
    const box=node('dialog','','ngDialog'), stage=node('div','','ngStage');
    const open=node('a','Open on YouTube','chip');
    open.href='https://www.youtube.com/watch?v='+f.id; open.target='_blank'; open.rel='noopener noreferrer';
    let player, ticker, timeout;
    function save() {
      if (![1,2].includes(player?.getPlayerState?.())) return;
      const t=Math.floor(player.getCurrentTime());
      change(f.id,{seen:Date.now(),pos:t>=player.getDuration()-30?0:t});
    }
    function fail() {
      clearTimeout(timeout); clearInterval(ticker);
      player?.destroy(); player=null;
      stage.replaceChildren(node('p','Playback unavailable here.'),open);
    }
    async function play() {
      stage.replaceChildren(node('p','Loading YouTube…'));
      try {
        await loadYT();
        if (!box.open) return;
        const mount=node('div'); stage.replaceChildren(mount);
        timeout=setTimeout(fail,18000);
        player=new YT.Player(mount,{width:'100%',height:'100%',videoId:f.id,
          playerVars:{origin:location.origin,playsinline:1,autoplay:1,start:record(f.id).pos||0},
          events:{onReady:()=>clearTimeout(timeout),onError:fail,onStateChange:e=>{
            if(e.data===2) save();
            if(e.data===1) change(f.id,{seen:Date.now()});
            if(e.data===0) change(f.id,{seen:Date.now(),pos:0});
          }}});
        ticker=setInterval(save,5000);
      } catch { fail(); }
    }
    const art=node('img');art.src=thumb(f);art.alt='';
    stage.append(art,button(record(f.id).pos?'Resume':'Play',play,'btn white'));
    const fav=button('',()=>{change(f.id,{fav:!record(f.id).fav});update();});
    function update(){fav.textContent=record(f.id).fav?'Remove from favourites':'Add to favourites';}
    update();
    box.append(button('Close',()=>box.close()),node('h2',label(f)),node('p','YouTube · '+f.channel+
      (f.release?' · Released '+f.release:f.date?' · Uploaded '+f.date:'')+(f.rating?' · TMDB '+f.rating+'/10':'')),stage,fav);
    const choose=x=>{box.close();details(x,render);};
    if(f.part) for(const x of library.filter(x=>x.channel===f.channel&&x.title===f.title&&x.part).sort((a,b)=>a.part-b.part))
      box.append(button('Part '+x.part,()=>choose(x),x.id===f.id?'chip on':'chip'));
    if(f.overview) box.append(node('p',f.overview));
    if(f.cast) box.append(node('p','Cast · '+f.cast));
    const suggestions=library.filter(x=>x.title!==f.title&&(x.channel===f.channel||x.tags?.some(t=>f.tags?.includes(t)))).slice(0,4);
    if(suggestions.length) box.append(node('h3','Watch next'));
    suggestions.forEach(x=>box.append(button(label(x),()=>choose(x))));
    const leave=()=>box.close();
    window.addEventListener('hashchange',leave);
    box.onclose=()=>{save();clearTimeout(timeout);clearInterval(ticker);player?.destroy();box.remove();window.removeEventListener('hashchange',leave);render();};
    document.body.append(box);box.showModal();
  }
  let refreshTimer;
  window.nigerianCinema=async (root, active, q, yr)=>{
    clearTimeout(refreshTimer);
    const mine=++ticket;
    if(!root) return;
    root.replaceChildren();
    if(!active){area='Latest';filter='';return;}
    let limit=48;
    function render(){
      if(!root.isConnected||mine!==ticket)return;
      root.replaceChildren();
      const chips=node('div','','filters');
      for(const name of ['Latest','Continue watching','Favourites','History','Popular this week','Most watched','Romance','Comedy','Epic','Drama','Thriller','Yoruba','Igbo','Hausa','Actors','Studios']){
        chips.append(button(name,()=>{area=name;filter='';limit=48;render();},name===area?'chip on':'chip'));
      }
      root.append(chips);const activeChip=chips.querySelector('.on');chips.scrollLeft=activeChip.offsetLeft-chips.offsetLeft-16;
      let rows=library.filter(f=>{
        const year=+(f.release||f.date||'').slice(0,4);
        return (!yr||(year>=yr[0]&&year<=yr[1]))&&[f.title,f.channel,f.group,f.cast,f.tags,'Nollywood','YouTube'].join(' ').toLowerCase().includes(q.toLowerCase());
      });
      if(area==='Actors'||area==='Studios'){
        const names=f=>area==='Studios'?[f.channel]:(f.cast||'').split(', ');
        const select=node('select');select.setAttribute('aria-label',area);select.add(new Option('All '+area.toLowerCase(),''));
        for(const name of [...new Set(library.flatMap(names))].filter(Boolean).sort())select.add(new Option(name,name));
        select.value=filter;select.onchange=()=>{filter=select.value;limit=48;render();};root.append(select);
        if(filter)rows=rows.filter(f=>names(f).includes(filter));
      }else if(area==='History'||area==='Continue watching'){
        rows=rows.filter(f=>area==='History'?record(f.id).seen:record(f.id).pos).sort((a,b)=>record(b.id).seen-record(a.id).seen);
      }else if(area==='Favourites')rows=rows.filter(f=>record(f.id).fav);
      else if(area==='Most watched'||area==='Popular this week'){
        if(area==='Popular this week') rows=rows.filter(f=>Date.parse(f.date)>=Date.now()-604800000);
        rows.sort((a,b)=>b.views-a.views);
      }else if(area!=='Latest') rows=rows.filter(f=>f.group===area||f.tags?.includes(area));
      if(!['History','Continue watching','Favourites'].includes(area)){
        const groups=new Map();
        for(const f of rows){const id=f.part?f.channel+'|'+f.title:f.id;if(!groups.has(id)||groups.get(id).part>f.part)groups.set(id,f);}
        rows=[...groups.values()];
      }
      function tile(f,hero=false){
        const b=button('',()=>details(f,render),hero?'ngHero':'ngTile'),image=node('img');
        image.loading='lazy';image.alt='';
        image.src=!hero&&f.poster?(f.poster.startsWith('https://')?f.poster:'https://image.tmdb.org/t/p/w342'+f.poster):thumb(f);
        image.onerror=()=>{image.onerror=null;image.style.opacity='1';image.src=thumb(f);};
        b.append(image,node('strong',label(f)),node('small','YouTube · '+f.channel));return b;
      }
      if(area==='Latest'&&!q&&!yr&&rows.length)root.append(tile(rows.slice(0,24).sort((a,b)=>b.views-a.views)[0],true));
      root.append(node('h2','Nollywood on YouTube · '+rows.length));
      const grid=node('div','','grid');rows.slice(0,limit).forEach(f=>grid.append(tile(f)));root.append(grid);
      if(limit<rows.length)root.append(button('Show more',()=>{limit+=48;render();}));
      if(!rows.length)root.append(node('p','No matches here. Try Latest or change the filters.'));
    }
    if(!library)try{library=await read('nollywood-seed.json');}catch{library=[];}
    render();
    refreshTimer=setTimeout(()=>{if(root.isConnected&&!document.querySelector(".ngDialog"))window.nigerianCinema(root,active,q,yr);},1801000);
    if(Date.now()-updated>1800000){
      task ||= read(remote).then(list=>{library=list;updated=Date.now();}).catch(()=>{updated=Date.now()-1740000;}).finally(()=>{task=null;});
      await task;render();
    }
  };
})();