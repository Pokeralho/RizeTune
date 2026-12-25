// Listens to a song outside the page's thread (hear.js): { id, left, right } → { id, voice, start }.
import { hearVoice, readNet } from './hear.js';

let net = null;
onmessage = async ({ data: { id, left, right } }) => {
  try {
    net ??= await fetch(new URL('./voice.bin', import.meta.url)).then((r) => r.arrayBuffer()).then(readNet);
    const h = hearVoice(net, left, right ?? left);
    postMessage({ id, ...h }, [h.voice.buffer, h.start.buffer]);
  } catch (e) { postMessage({ id, error: String(e?.message ?? e) }); }
};
