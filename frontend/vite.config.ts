/// <reference types="vitest/config" />
import { fileURLToPath } from 'node:url';
import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';

// Content-Security-Policy for the built site: the browser will only run scripts and styles that
// come from our own origin, so injected <script> tags or inline event handlers can't execute.
// Only applied to production builds, because the dev server needs inline scripts for hot reload.
// The only outside domains allowed are YouTube's thumbnail server and its privacy-enhanced player
// (see components/VideoCard.tsx), and Wikimedia Commons' upload server for Quick read pictures
// (see components/CommonsPicture.tsx; the backend only ever sends addresses on it). Add specific
// domains only, never wildcards like https:.
const CSP = [
  "default-src 'self'",
  "script-src 'self'",
  "style-src 'self'",
  "img-src 'self' data: https://i.ytimg.com https://upload.wikimedia.org",
  "frame-src https://www.youtube-nocookie.com",
  "connect-src 'self'",
  "object-src 'none'",
  "base-uri 'self'",
  "form-action 'self'",
].join('; ');

// A <meta> CSP can't stop other sites from framing the page (clickjacking), so these go out as real
// headers. The dev server (what docker compose runs) can't use the full CSP because hot reload
// needs inline scripts, but these parts don't get in its way. `vite preview` serves the built site,
// so it gets everything.
const BASE_HEADERS = {
  'X-Content-Type-Options': 'nosniff',
  'Referrer-Policy': 'strict-origin-when-cross-origin',
};
const DEV_HEADERS = {
  ...BASE_HEADERS,
  'Content-Security-Policy': "frame-ancestors 'none'; object-src 'none'; base-uri 'self'",
};
const PREVIEW_HEADERS = {
  ...BASE_HEADERS,
  'Content-Security-Policy': `${CSP}; frame-ancestors 'none'`,
};

function contentSecurityPolicy(): Plugin {
  return {
    name: 'content-security-policy',
    apply: 'build',
    transformIndexHtml: () => [
      { tag: 'meta', attrs: { 'http-equiv': 'Content-Security-Policy', content: CSP }, injectTo: 'head-prepend' },
    ],
  };
}

// During `npm run dev`, the browser loads everything from http://localhost:5173, and Vite forwards
// any /api/... request to the Javalin backend. Since the browser only sees one origin, cookies
// work and no CORS setup is needed. A production deployment needs a web server that does the same
// forwarding. The backend is the only thing that talks to the database.
//
// Both settings below are set by docker-compose.yml; the defaults are for running without Docker.
// Where the backend is: "http://backend:7070" inside Docker, localhost otherwise.
const apiProxyTarget = process.env.API_PROXY_TARGET ?? 'http://localhost:7070';
// Docker on Windows doesn't pass file-change events into containers, so Vite must poll there.
const usePolling = process.env.VITE_USE_POLLING === 'true';

export default defineConfig({
  // Tailwind compiles to a normal CSS file at build time, so it works with the strict style-src above.
  plugins: [react(), tailwindcss(), contentSecurityPolicy()],
  // "@/components/ui/button" instead of "../../components/ui/button". This is the shadcn/ui
  // convention, so components copied from its docs work without changing their imports.
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
  },
  server: {
    port: 5173,
    // Fail instead of silently switching to another port, because the backend's ALLOWED_ORIGINS
    // expects exactly http://localhost:5173.
    strictPort: true,
    headers: DEV_HEADERS,
    watch: usePolling ? { usePolling: true, interval: 300 } : undefined,
    proxy: {
      // xfwd adds X-Forwarded-For, so the backend can see the real client's IP. The backend only
      // believes it from addresses in TRUSTED_PROXIES (see ClientIp.java).
      '/api': { target: apiProxyTarget, xfwd: true },
    },
  },
  preview: {
    headers: PREVIEW_HEADERS,
  },
  test: {
    setupFiles: ['./src/test/setup.ts'],
  },
});
