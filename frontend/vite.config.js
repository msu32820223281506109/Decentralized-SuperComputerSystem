import { defineConfig } from 'vite';

export default defineConfig({
  server: {
    proxy: {
      '/api': process.env.WORKMESH_BACKEND ?? 'http://127.0.0.1:8080',
    },
  },
});
