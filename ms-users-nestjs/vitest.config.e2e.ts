import { defineConfig } from 'vitest/config';

export default defineConfig({
  resolve: { tsconfigPaths: true },
  test: {
    globals: true,
    root: './',
    include: ['**/*.e2e-spec.ts'],
    // Starting Postgres may need to pull the image on a cold machine.
    hookTimeout: 180_000,
    testTimeout: 60_000,
  },
});
