package main

import (
	"image"
	"sync"
)

// toBottomUpRGBA converts to 8-bit RGBA with the last row first, which is the
// row order the virtual camera expects. dst must hold w*h*4 bytes.
func toBottomUpRGBA(src *image.YCbCr, dst []byte) {
	w, h := src.Rect.Dx(), src.Rect.Dy()
	const workers = 4
	var wg sync.WaitGroup
	for i := range workers {
		wg.Add(1)
		go func(from, to int) {
			defer wg.Done()
			for y := from; y < to; y++ {
				convertRow(src, y, dst[(h-1-y)*w*4:][:w*4])
			}
		}(h*i/workers, h*(i+1)/workers)
	}
	wg.Wait()
}

func convertRow(src *image.YCbCr, y int, out []byte) {
	w := src.Rect.Dx()
	ys := src.Y[y*src.YStride:][:w]
	c0 := src.COffset(src.Rect.Min.X, src.Rect.Min.Y+y)
	shift := 0
	switch src.SubsampleRatio {
	case image.YCbCrSubsampleRatio420, image.YCbCrSubsampleRatio422:
		shift = 1
	case image.YCbCrSubsampleRatio410, image.YCbCrSubsampleRatio411:
		shift = 2
	}
	n := (w-1)>>shift + 1
	cbs, crs := src.Cb[c0:][:n], src.Cr[c0:][:n]
	for x, yy := range ys {
		c := x >> shift
		yv := int32(yy) * 0x10101
		cb, cr := int32(cbs[c])-128, int32(crs[c])-128
		p := out[x*4 : x*4+4 : x*4+4]
		p[0] = clamp8(yv + 91881*cr)
		p[1] = clamp8(yv - 22554*cb - 46802*cr)
		p[2] = clamp8(yv + 116130*cb)
		p[3] = 255
	}
}

func clamp8(v int32) byte {
	if uint32(v)&0xff000000 == 0 {
		return byte(v >> 16)
	}
	return byte(^(v >> 31))
}
