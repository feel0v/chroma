(() => {
  const token=window.__CHROMA_TOKEN;
  if(!token)return;
  delete window.__CHROMA_TOKEN;
  const rpc=(method,...args)=>{
    const x=new XMLHttpRequest();
    x.open('POST','/rpc',false); x.setRequestHeader('Content-Type','application/json');x.setRequestHeader('X-Chroma-Token',token);
    x.send(JSON.stringify({method,args}));
    if(x.status!==200)throw Error('Local service unavailable');
    return JSON.parse(x.responseText);
  };
  const emit=e=>window.nativeEvent?.(JSON.stringify(e));
  const native=async(method,...args)=>{
    if(!window.pywebview?.api)throw Error('Native window unavailable');
    return await window.pywebview.api[method](...args);
  };
  window.ChromaNative={
    initialize:()=>JSON.stringify(rpc('initialize')),
    takeColdStart:()=>rpc('cold'),
    saveHistory:data=>JSON.stringify(rpc('save_history',data)),
    saveProvider:data=>JSON.stringify(rpc('save_provider',data)),
    complete:(id,data)=>JSON.stringify(rpc('complete',id,data)),
    jobs:()=>JSON.stringify(rpc('jobs')),
    ackJob:id=>rpc('ack',id),
    cancel:id=>rpc('cancel',id),
    setSystemTheme:()=>{},
    testProvider:(id,t)=>fetch('/rpc',{method:'POST',headers:{'Content-Type':'application/json','X-Chroma-Token':token},body:JSON.stringify({method:'test_provider',args:[id]})}).then(r=>r.json()).then(r=>emit({type:'providerTest',token:t,...r})).catch(()=>emit({type:'providerTest',token:t,ok:false,message:'Не удалось проверить подключение'})),
    copy:text=>navigator.clipboard.writeText(text).then(()=>window.notice?.('Скопировано')).catch(()=>native('copy',text)),
    pickFiles:()=>native('pick_files').then(emit).catch(()=>emit({type:'attachments',error:'Не удалось выбрать файлы'})),
    pickWorkspace:()=>native('pick_workspace').then(emit).catch(()=>emit({type:'workspace',error:'Не удалось выбрать папку'})),
    forgetWorkspace:()=>{rpc('forget_workspace');emit({type:'workspace',name:''});},
    list:path=>JSON.stringify(rpc('list',path)),
    read:path=>JSON.stringify(rpc('read',path)),
    write:(id,path,content)=>native('confirm_write',path,content).then(r=>emit({type:'write',id,...r})).catch(()=>emit({type:'write',id,ok:false,error:'Запись отменена'}))
  };
})();
