// Japanese tokenizer worker: loads kuromoji + its IPADIC dictionary (~18 MB, gzipped, cached by the service worker)
// off the main thread and returns the tokens ja.js turns into romaji. Only started for songs with Japanese lyrics.
/* global kuromoji */
importScripts('/assets/vendor/kuromoji/kuromoji.js');

const ready = new Promise((resolve, reject) => {
  kuromoji.builder({ dicPath: '/assets/vendor/kuromoji/dict/' }).build((err, tokenizer) => (err ? reject(err) : resolve(tokenizer)));
});

onmessage = async ({ data: { id, lines } }) => {
  try {
    const tok = await ready;
    const tokens = lines.map((s) => tok.tokenize(String(s).normalize('NFKC'))
      .map((t) => ({ surface_form: t.surface_form, reading: t.reading, pos: t.pos, pos_detail_1: t.pos_detail_1 })));
    postMessage({ id, tokens });
  } catch (e) {
    postMessage({ id, error: String(e?.message ?? e) });
  }
};
