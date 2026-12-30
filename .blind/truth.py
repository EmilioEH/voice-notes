# What each book's own files say, read by a separate program.
import sys,os,json,zipfile,re,posixpath,urllib.parse
from bs4 import BeautifulSoup as B
src,out=sys.argv[1:]
def txt(e): return re.sub(r'\s+',' ',e.get_text(' ',strip=True)) if e else ''
for f in sorted(os.listdir(src)):
    n=os.path.splitext(f)[0]; o={}
    if f.endswith('.epub'):
        try:
            z=zipfile.ZipFile(src+'/'+f); names=set(z.namelist())
            rd=lambda p: B(z.read(p),'xml')
            opfp=rd('META-INF/container.xml').find('rootfile')['full-path']; base=posixpath.dirname(opfp); opf=rd(opfp)
            res=lambda b,h: posixpath.normpath(posixpath.join(b,urllib.parse.unquote(h.split('#')[0])))
            items={i['id']:i for i in opf.find_all('item')}
            o['maker']=[(m.get('name') or m.get('property') or '')+':'+(m.get('content') or m.get_text())[:60] for m in opf.find_all('meta') if 'enerator' in str(m)][:2]
            sp=[(res(base,items[r['idref']]['href']),r.get('linear')) for r in opf.find('spine').find_all('itemref') if r['idref'] in items]
            toc=[];nav=[i for i in items.values() if 'nav' in (i.get('properties') or '').split()]
            if nav:
                p=res(base,nav[0]['href']); d=B(z.read(p),'html.parser')
                t=[x for x in d.find_all('nav') if 'toc' in (x.get('epub:type') or '')] or d.find_all('nav')[:1]
                for a in (t[0].find_all(['a','span']) if t else []):
                    if a.name=='span' and (a.find_parent('a') or a.find('a')): continue
                    lv=len(a.find_parents('ol'))-1; h=a.get('href')
                    toc.append([lv,txt(a),res(posixpath.dirname(p),h) if h else None,h.split('#')[1] if h and '#' in h else None])
            o['navtoc']=len(toc)
            ncx=[i for i in items.values() if i.get('media-type')=='application/x-dtbncx+xml']
            if ncx:
                p=res(base,ncx[0]['href']); d=rd(p); k=[]
                for a in d.find_all('navPoint'):
                    h=a.find('content')['src']; k.append([len(a.find_parents('navPoint')),txt(a.find('navLabel')),res(posixpath.dirname(p),h),h.split('#')[1] if '#' in h else None])
                o['ncxtoc']=len(k); toc=toc or k
            o['toc']=toc; o['spine']=[]
            for p,l in sp:
                if p not in names: continue
                d=B(z.read(p),'html.parser'); b=d.body or d
                o['spine'].append([p,l,len(txt(b)),txt(b)[:80],[(h.name,txt(h)[:80]) for h in b.find_all(re.compile('^h[1-6]$'))][:80]])
        except Exception as e: o['error']=repr(e)
    json.dump(o,open(out+'/'+n+'.truth.json','w'),ensure_ascii=False)
