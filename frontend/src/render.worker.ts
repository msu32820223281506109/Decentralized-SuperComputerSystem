/// <reference lib="webworker" />

import type { ComputedTile, TileTask } from './api';

const worker = self as unknown as DedicatedWorkerGlobalScope;

worker.onmessage = ({ data }: MessageEvent<TileTask>) => {
  const { tile, render } = data;
  const started = performance.now();
  const bytes = new Uint8Array(tile.width * tile.height * 2);
  const counts = new DataView(bytes.buffer);
  for (let row = 0; row < tile.height; row++) {
    const imaginary = render.minImaginary
      + (tile.y + row + 0.5) * (render.maxImaginary - render.minImaginary) / render.height;
    for (let column = 0; column < tile.width; column++) {
      const real = render.minReal + (tile.x + column + 0.5) * (render.maxReal - render.minReal) / render.width;
      let zReal = 0;
      let zImaginary = 0;
      let count = 0;
      while (count < render.maxIterations && zReal * zReal + zImaginary * zImaginary <= 4) {
        const nextReal = zReal * zReal - zImaginary * zImaginary + real;
        zImaginary = 2 * zReal * zImaginary + imaginary;
        zReal = nextReal;
        count++;
      }
      counts.setUint16((row * tile.width + column) * 2, count, true);
    }
  }
  const result: ComputedTile = {
    elapsedMillis: Math.max(1, Math.ceil(performance.now() - started)),
    iterations: btoa(String.fromCharCode(...bytes)),
  };
  worker.postMessage(result);
};
