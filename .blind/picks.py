# Picked Dec 30 before any of them was run. The 8 used while building: Gutenberg 11, 1661, 2701, 84, 55, 98, 1342, 16.
G="https://www.gutenberg.org/ebooks/%d.epub3.images"
G2="https://www.gutenberg.org/ebooks/%d.epub.noimages"
WS="https://ws-export.wmcloud.org/?format=epub-3&lang=%s&page=%s"
SE="se:%s"   # Standard Ebooks: their public source on GitHub, zipped the way an EPUB is
ID="https://github.com/IDPF/epub3-samples/releases/download/20230704/%s"
A=[ # first set, scored on 0.2.125 as it is
 ("dracula","novel",G%345),("dorian","novel",G%174),("crime","novel in parts",G%2554),("treasure","novel in parts",G%120),
 ("jekyll","short novel",G%43),("dubliners","stories",G%2814),("grimm","stories",G%2591),("wallpaper","one story",G2%1952),
 ("wealth","nonfiction in books",G%3300),("origin","nonfiction",G%1228),("walden","essays",G2%205),
 ("hamlet","play",G%1524),("earnest","play",G%844),("leaves","poetry",G%1322),
 ("miserables1-fr","French novel",G%17489),("faust-de","German play",G%2229),("quijote-es","Spanish novel",G%2000),("verwandlung-de","German story",G%22367),
 ("se-styles","novel, other maker",SE%"agatha-christie_the-mysterious-affair-at-styles"),("se-tom","novel, other maker",SE%"mark-twain_the-adventures-of-tom-sawyer"),
 ("se-chekhov","stories, other maker",SE%"anton-chekhov_short-fiction_constance-garnett"),("se-dollshouse","play, other maker",SE%"henrik-ibsen_a-dolls-house_william-archer"),
 ("ws-candide-fr","French, Wikisource",WS%("fr","Candide,_ou_l%E2%80%99Optimisme/Garnier_1877")),("ws-timemachine","Wikisource",WS%("en","The_Time_Machine_(Heinemann_text)")),
 ("idpf-children","modern sample",ID%"childrens-literature.epub"),("idpf-wasteland","poem sample",ID%"wasteland.epub"),("idpf-accessible","modern how-to",ID%"accessible_epub_3.epub"),("idpf-kusamakura","Japanese sample",ID%"kusamakura-japanese-vertical-writing.epub"),
 ("progit","modern tech",'gh:progit/progit2:.epub'),("sicp","modern textbook",'gh:sarabander/sicp-epub:.epub'),("eloquentjs","modern tech","https://eloquentjavascript.net/Eloquent_JavaScript.epub"),
 ("pdf-thinkpython","PDF textbook","https://greenteapress.com/thinkpython2/thinkpython2.pdf"),("pdf-rms","PDF essays","https://www.gnu.org/philosophy/fsfs/rms-essays.pdf"),
 ("pdf-littlebrother","PDF novel","https://craphound.com/littlebrother/Cory_Doctorow_-_Little_Brother.pdf"),("pdf-911","PDF report","https://www.9-11commission.gov/report/911Report.pdf"),
]
B=[ # second set, not touched until a fix is made
 ("worlds","novel in books",G%36),("sense","novel",G%161),("carol","short novel, staves",G%46),("expectations","novel",G%1400),("warpeace","novel in books",G%2600),
 ("meditations","nonfiction in books",G2%2680),("odyssey","poem in books",G%1727),("bovary-fr","French novel",G%14155),("republic","dialogue",G%1497),("romeo","play",G%1513),
 ("poirot","stories",G%61262),("siddhartha-de","German novel",G%2499),("se-heart","other maker",SE%"joseph-conrad_heart-of-darkness"),("se-innocence","other maker",SE%"edith-wharton_the-age-of-innocence"),
 ("se-aurelius","other maker",SE%"marcus-aurelius_meditations_george-long"),("ws-jungle","Wikisource",WS%("en","The_Jungle_Book_(1894)")),
 ("producingoss","modern tech","https://producingoss.com/en/producingoss.epub"),("pdf-thinkstats","PDF textbook","https://greenteapress.com/thinkstats2/thinkstats2.pdf"),
 ("pdf-ods","PDF textbook","https://opendatastructures.org/ods-java.pdf"),("pdf-progit","PDF tech",'gh:progit/progit2:.pdf'),
 # added before set B was ever run, once set A showed poems, odd tags and PDFs without bookmarks were the weak spots
 ("paradise","poem in books",G%20),("sonnets","poems",G%1041),("shelley","poems",G%4800),("wind-willows","novel",G%289),("agnes-fr","French play",G%2130),
 ("idpf-algebra","textbook sample",ID%"linear-algebra.epub"),("idpf-israel","Hebrew sample",ID%"israelsailing.epub"),("idpf-cancer","Arabic sample",ID%"regime-anticancer-arabic.epub"),
 ("pdf-freeculture","PDF book","https://www.free-culture.cc/freeculture.pdf"),("pdf-publicdomain","PDF book","https://thepublicdomain.org/thepublicdomain1.pdf"),
 ("pdf-content","PDF essays","https://craphound.com/content/Cory_Doctorow_-_Content.pdf"),("pdf-fcic","PDF report","https://fcic-static.law.stanford.edu/cdn_media/fcic-reports/fcic_final_report_full.pdf"),
]

C=[ # third set, picked before looking, after the second one showed what PDFs still missed
 ("janeeyre","novel",G%1260),("montecristo-fr","French novel",G%17989),("germinal-fr","French novel",G%5711),("regenta-es","Spanish novel",G%17073),
 ("ulysses","novel",G%4300),("karamazov","novel",G%28054),("leviathan","nonfiction",G%3207),("comedy","poem",G%8800),("beowulf","poem",G%16328),
 ("poe2","stories",G%2148),("princess-mars","novel",G%62),("trial","novel",G%7849),("macbeth","play",G%1533),("buddenbrooks-de","German novel",G%34811),
 ("idpf-georgia","reference sample",ID%"georgia-pls-ssml.epub"),("idpf-moby","novel sample",ID%"moby-dick.epub"),
 ("pdf-eloquentjs","PDF manual","https://eloquentjavascript.net/Eloquent_JavaScript.pdf"),("pdf-thinkbayes","PDF textbook","https://greenteapress.com/thinkbayes/thinkbayes.pdf"),
 ("pdf-benkler","PDF book","http://www.benkler.org/Benkler_Wealth_Of_Networks.pdf"),("pdf-mackay","PDF textbook","https://www.inference.org.uk/itprnn/book.pdf"),
 ("pdf-downandout","PDF novel","https://craphound.com/down/Cory_Doctorow_-_Down_and_Out_in_the_Magic_Kingdom.pdf"),
 ("pdf-someone","PDF novel","https://craphound.com/someone/Cory_Doctorow_-_Someone_Comes_to_Town_Someone_Leaves_Town.pdf"),
]
A=A+[("z-"+n,"used while building",G%i) for n,i in [("alice",11),("holmes",1661),("moby",2701),("frankenstein",84),("oz",55),("twocities",98),("pride",1342),("pan",16)]]
B=C+B+A
