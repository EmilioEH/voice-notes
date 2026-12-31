# The dictionary in the app

`app/src/main/assets/words.bin` holds the meanings shown when a word is held on the page. It's made from the
[Open English WordNet](https://github.com/globalwordnet/english-wordnet) (CC BY 4.0, itself from Princeton
WordNet; see `licenses/dictionary`), plus the short words that WordNet leaves out (`extra.tsv`, written for this app).

    python3 build.py path/to/english-wordnet ../../app/src/main/assets/words.bin

It keeps single words only, with up to eight meanings for each part of speech, one example and three similar words.
The words are sorted and packed in small blocks, so the app looks one up by unpacking a single block.
