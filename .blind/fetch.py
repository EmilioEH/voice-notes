import sys,os,subprocess,json,urllib.request,zipfile,re
from picks import A,B
out=sys.argv[1]; which={'A':A,'B':B}[sys.argv[2]]; os.makedirs(out,exist_ok=True)
def get(u):
    r=urllib.request.Request(u,headers={'User-Agent':'Mozilla/5.0 (outline check)'})
    return urllib.request.urlopen(r,timeout=90).read()
for name,kind,src in which:
    try:
        if src.startswith('se:'):
            d='/tmp/se/'+name; subprocess.run(['git','clone','-q','--depth','1','https://github.com/standardebooks/'+src[3:]+'.git',d],check=True,env={**os.environ,'GIT_TERMINAL_PROMPT':'0'})
            p=out+'/'+name+'.epub'
            with zipfile.ZipFile(p,'w',zipfile.ZIP_DEFLATED) as z:
                for r,_,fs in os.walk(d+'/src'):
                    for f in fs: q=os.path.join(r,f); z.write(q,os.path.relpath(q,d+'/src'))
            data=open(p,'rb').read()
        else:
            if src.startswith('gh:'):
                _,repo,ext=src.split(':'); rel=json.loads(get('https://api.github.com/repos/'+repo+'/releases?per_page=5'))
                src=[a['browser_download_url'] for r in rel for a in r['assets'] if a['name'].endswith(ext)][0]
            data=get(src); ext='.pdf' if data[:4]==b'%PDF' else '.epub' if data[:2]==b'PK' else '.bad'
            open(out+'/'+name+ext,'wb').write(data)
        print('GOT',name,len(data),data[:4])
    except Exception as e: print('MISS',name,type(e).__name__,str(e)[:150])
