/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// 开发时 /api 代理到本机 8080 的后端，浏览器看到的是同源请求，后端不用开 CORS。
// 后端地址可以用环境变量 FAIRDROP_API 改，比如 FAIRDROP_API=http://127.0.0.1:18080 npm run dev
const backend = process.env.FAIRDROP_API ?? 'http://127.0.0.1:8080';

export default defineConfig({
  plugins: [react()],
  server: {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy: {
      '/api': { target: backend, changeOrigin: false },
    },
  },
  preview: {
    host: '127.0.0.1',
    port: 4173,
    proxy: {
      '/api': { target: backend, changeOrigin: false },
    },
  },
  build: {
    // React 单独成块，业务代码改了浏览器缓存里的还能用。Ant Design 不手动分块：
    // 让打包工具按页面拆，管理端才用的表格、日期选择器跟着管理端的懒加载块走，用户端首屏不下载
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [{ name: 'react', test: /node_modules[\\/](react|react-dom|scheduler|react-router)[\\/]/ }],
        },
      },
    },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    css: false,
    restoreMocks: true,
    testTimeout: 15000,
  },
});
