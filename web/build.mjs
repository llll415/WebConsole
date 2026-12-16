import { build } from 'esbuild';

await build({
  entryPoints: ['src/main.js'],
  bundle: true,
  minify: true,
  sourcemap: false,
  legalComments: 'none',
  format: 'iife',
  target: ['es2020'],
  outfile: '../src/main/resources/web/app.js',
  loader: {
    '.css': 'css'
  }
});
