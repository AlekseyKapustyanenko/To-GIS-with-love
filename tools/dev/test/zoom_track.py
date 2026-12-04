#!/usr/bin/env python3
"""Оценивает масштаб карты по кадрам видео с часов: для соседних кадров ищет коэффициент s
(масштаб вокруг центра экрана), при котором кадр i лучше всего совпадает с кадром i+1.
Печатает накопленный масштаб по времени и считает «откаты» — смены направления зума.
Использование: zoom_track.py video.mp4 [fps]"""
import subprocess, sys, numpy as np
from PIL import Image, ImageFilter

def frames(path, fps):
    import imageio_ffmpeg
    ff = imageio_ffmpeg.get_ffmpeg_exe()
    raw = subprocess.run([ff, '-v', 'error', '-i', path, '-vf', f'fps={fps},scale=227:227,format=gray', '-f', 'rawvideo', '-'],
                         capture_output=True, check=True).stdout
    n = len(raw) // (227 * 227)
    return [np.frombuffer(raw[i*227*227:(i+1)*227*227], np.uint8).reshape(227, 227) for i in range(n)]

def scaled(img, s):
    """Масштаб вокруг центра, без сдвига."""
    im = Image.fromarray(img)
    w = img.shape[1]; nw = max(8, int(round(w * s)))
    r = im.resize((nw, nw), Image.BILINEAR)
    out = Image.new('L', (w, w), 0)
    out.paste(r, ((w - nw) // 2, (w - nw) // 2))
    return np.asarray(out, dtype=np.float32), (w - nw) // 2, nw

def best_scale(a, b):
    a = np.asarray(Image.fromarray(a).filter(ImageFilter.GaussianBlur(1.5)), np.float32)
    b = np.asarray(Image.fromarray(b).filter(ImageFilter.GaussianBlur(1.5)), np.float32)
    c0, c1 = 57, 170  # центральная область, без круглой маски часов
    best = (1.0, 1e18)
    for s in np.exp(np.linspace(np.log(0.35), np.log(2.9), 121)):
        sa, off, nw = scaled(a, s)
        lo, hi = max(c0, off + 2), min(c1, off + nw - 2)
        if hi - lo < 40: continue
        d = sa[lo:hi, lo:hi] - b[lo:hi, lo:hi]
        e = float(np.mean(d * d))
        if e < best[1]: best = (s, e)
    return best

def main():
    path = sys.argv[1]; fps = float(sys.argv[2]) if len(sys.argv) > 2 else 15
    fr = frames(path, fps)
    z = 0.0; prev_dir = 0; reversals = 0; track = []
    for i in range(1, len(fr)):
        if np.mean(np.abs(fr[i].astype(int) - fr[i-1].astype(int))) < 0.8:
            track.append((i / fps, z, 1.0)); continue
        s, e = best_scale(fr[i-1], fr[i])
        step = float(np.log2(s))
        if abs(step) < 0.04: step = 0.0
        z += step
        d = (step > 0) - (step < 0)
        if d and prev_dir and d != prev_dir: reversals += 1
        if d: prev_dir = d
        track.append((i / fps, z, s))
    for t, zz, s in track:
        if abs(s - 1) > 0.03: print(f"t={t:5.2f}s  step=x{s:5.3f}  zoom={zz:+.2f} ур.")
    print(f"смен направления зума: {reversals}")

main()
