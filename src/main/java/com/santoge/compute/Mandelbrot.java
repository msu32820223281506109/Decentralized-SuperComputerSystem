package com.santoge.compute;

import java.util.concurrent.ThreadLocalRandom;

import com.santoge.compute.ComputeApi.RenderSpec;
import com.santoge.compute.ComputeApi.TileRegion;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class Mandelbrot {

    private static final int TILE_SIZE = 32;

    private Mandelbrot() {
    }

    static RenderSpec renderSpec(int width, int height, int maxIterations) {
        return new RenderSpec(width, height, maxIterations, -2.5, 1.0, -1.25, 1.25);
    }

    static int tileCount(int width, int height) {
        return columns(width) * columns(height);
    }

    static TileRegion region(RenderSpec render, int index) {
        int columns = columns(render.width());
        int x = index % columns * TILE_SIZE;
        int y = index / columns * TILE_SIZE;
        return new TileRegion(index, x, y, Math.min(TILE_SIZE, render.width() - x),
                Math.min(TILE_SIZE, render.height() - y));
    }

    static void verify(RenderSpec render, TileRegion tile, byte[] iterations) {
        int pixels = tile.width() * tile.height();
        if (iterations.length != pixels * 2) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Expected two bytes per pixel for this tile.");
        }
        for (int pixel = 0; pixel < pixels; pixel++) {
            int count = iterationCount(iterations, pixel);
            if (count < 1 || count > render.maxIterations()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "An iteration count falls outside the job's range.");
            }
            if (pixels <= 8) {
                verifyPixel(render, tile, iterations, pixel);
            }
        }
        if (pixels > 8) {
            verifyPixel(render, tile, iterations, 0);
            verifyPixel(render, tile, iterations, pixels - 1);
            for (int sample = 0; sample < 4; sample++) {
                verifyPixel(render, tile, iterations, ThreadLocalRandom.current().nextInt(1, pixels - 1));
            }
        }
    }

    private static int columns(int size) {
        return (size + TILE_SIZE - 1) / TILE_SIZE;
    }

    private static int iterationCount(byte[] iterations, int pixel) {
        return Byte.toUnsignedInt(iterations[pixel * 2]) | (Byte.toUnsignedInt(iterations[pixel * 2 + 1]) << 8);
    }

    private static void verifyPixel(RenderSpec render, TileRegion tile, byte[] iterations, int pixel) {
        int x = tile.x() + pixel % tile.width();
        int y = tile.y() + pixel / tile.width();
        double real = render.minReal() + (x + 0.5) * (render.maxReal() - render.minReal()) / render.width();
        double imaginary = render.minImaginary()
                + (y + 0.5) * (render.maxImaginary() - render.minImaginary()) / render.height();
        double zReal = 0;
        double zImaginary = 0;
        int count = 0;
        while (count < render.maxIterations() && zReal * zReal + zImaginary * zImaginary <= 4) {
            double nextReal = zReal * zReal - zImaginary * zImaginary + real;
            zImaginary = 2 * zReal * zImaginary + imaginary;
            zReal = nextReal;
            count++;
        }
        if (count != iterationCount(iterations, pixel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The submitted tile failed a Mandelbrot spot check.");
        }
    }
}
