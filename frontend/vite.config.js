import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// nginx serves the built SPA and proxies /api to the gateway from the same
// origin, so no CORS is involved in production. nginx/Dockerfile builds it in
// its own Node stage with --outDir dist; the outDir below is only a default
// for a bare `npm run build`.
export default defineConfig({
  plugins: [react()],
  build: {
    outDir: 'dist',
    emptyOutDir: true,
  },
  server: {
    port: 3000,
    // Proxying keeps dev requests same-origin, so CORS never enters the picture
    // locally either. :8080 is the gateway (docker compose up publishes it);
    // point this at the EC2 host instead to develop against the deployed API.
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
});
