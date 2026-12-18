import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react()],
  server: {
    host: '127.0.0.1',
    strictPort: true,
    // Browsers connect through the gateway, which preserves the request origin.
    hmr: { path: '/__vite_hmr' },
    fs: { strict: true },
  },
});
