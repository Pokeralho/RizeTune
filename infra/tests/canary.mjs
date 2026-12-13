// Canary for the extension sandbox probe (ext-probe.html): logs every request it receives on 127.0.0.1:8799.
// A sandboxed extension must never reach it. Usage: node infra/tests/canary.mjs  (Ctrl+C prints the count)
import http from 'node:http';
let hits = 0;
http.createServer((req, res) => {
  hits++;
  console.log(new Date().toISOString(), 'HIT', req.method, req.url, req.headers.origin ?? '');
  res.writeHead(200, { 'Access-Control-Allow-Origin': '*', 'Content-Type': 'text/plain' }); res.end('canary');
}).on('upgrade', (req, sock) => { hits++; console.log(new Date().toISOString(), 'HIT upgrade', req.url); sock.destroy(); })
  .listen(8799, '127.0.0.1', () => console.log('canary listening on 127.0.0.1:8799'));
process.on('SIGINT', () => { console.log(`canary: ${hits} request(s)`); process.exit(0); });
