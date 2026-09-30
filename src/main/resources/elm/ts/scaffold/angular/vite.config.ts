import { defineConfig } from "vite";

// No Angular build plugin: the components here carry no external templates or styles, so esbuild's
// decorator support plus Angular's runtime (JIT) compiler is enough, and the toolchain stays the
// same plain Vite the other targets use.
export default defineConfig({
  resolve: {
    alias: {
      "@": "/src",
    },
  },
});
