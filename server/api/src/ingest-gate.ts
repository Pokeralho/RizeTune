// "Caçar" (web ingestion with yt-dlp) is optional and OFF by default: INGEST_ENABLED=true turns it on.
// When off, every route that searches, streams or downloads from third-party sites answers 403, and the worker
// only runs local analysis (ReplayGain, Waveseek, BPM) and lyrics. Local library, uploads and everything else work.
import type { FastifyReply, FastifyRequest } from 'fastify';
import { config } from './config.ts';

const INGEST_ROUTES = [
  /^\/api\/discover(?:\/[a-z-]+)?(?:[/?]|$)/,               // catalog / YouTube search
  /^\/api\/(?:ingest|remote)(?:[/?]|$)/,                     // queue a download, play-now from the web
  /^\/api\/youtube\/[a-z-]+(?:[/?]|$)/,                      // play a YouTube playlist
  /^\/api\/radio\/similar(?:[/?]|$)/,                        // web-based similar-songs radio
  /^\/api\/playlists\/import(?:[/?]|$)/,                     // import a Spotify / YouTube playlist
  /^\/api\/imports\/(?:\d+|:id)\/(?:sync|retry)(?:[/?]|$)/,          // (read-only import lists stay open)
  /^\/api\/tracks\/(?:\d+|:id)\/(?:materialize|override)(?:[/?]|$)/,  // save a streamed track / replace its source
];

export const INGEST_DISABLED = { error: 'Caçar (ingestão da web) está desativado neste servidor', code: 'INGEST_DISABLED' } as const;

export function isIngestRoute(url: string): boolean {
  return INGEST_ROUTES.some((r) => r.test(url));
}

/**
 * Global onRequest hook: refuse ingestion routes while the feature is disabled.
 * Checks the route Fastify matched, not just the raw URL: the router decodes the path, so "/api/%69ngest" reaches
 * /api/ingest while the raw string matches none of the patterns above.
 */
export async function ingestGate(req: FastifyRequest, reply: FastifyReply) {
  if (config.ingestEnabled) return;
  const route = req.routeOptions.url;
  if ((route && isIngestRoute(route)) || isIngestRoute(req.url)) return reply.code(403).send(INGEST_DISABLED);
}
