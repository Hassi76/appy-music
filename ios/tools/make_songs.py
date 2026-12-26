"""Two songs with a known tempo, so a test can tell a mix on the beat from one that is near it.  python make_songs.py <folder>"""
import pathlib, sys, wave
import numpy as np

RATE = 44100
out = pathlib.Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
noise = np.random.default_rng(7)

def song(name, bpm, bars, root, pattern):
    beat = 60 / bpm
    total = int((bars * 4 * beat + 1) * RATE)
    x = np.zeros((total, 2))
    def put(at, sound, left=1.0, right=1.0):
        i = int(round(at * RATE)); n = min(len(sound), total - i)
        x[i:i+n, 0] += sound[:n] * left; x[i:i+n, 1] += sound[:n] * right
    t = np.arange(int(0.35 * RATE)) / RATE
    kick = np.sin(2*np.pi*(48*t + 9*(1-np.exp(-t*30)))) * np.exp(-t*11) * 0.85
    t = np.arange(int(0.2 * RATE)) / RATE
    snare = (noise.normal(size=len(t))*0.35 + np.sin(2*np.pi*190*t)*0.4) * np.exp(-t*22) * 0.6
    t = np.arange(int(0.05 * RATE)) / RATE
    hat = np.diff(noise.normal(size=len(t)+1)) * np.exp(-t*90) * 0.12
    for bar in range(bars):
        start = bar * 4 * beat
        chord = root * 2 ** (pattern[bar % 4] / 12)
        full = 4 <= bar < bars - 4
        for b in range(4):
            put(start + b*beat, kick)
            if b % 2: put(start + b*beat, snare)
            for half in (0, .5): put(start + (b+half)*beat, hat, 0.8, 1.0)
            if full:
                t = np.arange(int(beat*0.9*RATE)) / RATE
                put(start + b*beat, np.sign(np.sin(2*np.pi*chord/2*t)) * np.exp(-t*3) * 0.12)
        t = np.arange(int(4*beat*RATE)) / RATE
        env = np.minimum(1, np.minimum(t/0.05, (4*beat-t)/0.05))
        minor = 3 if pattern[bar % 4] in (9, 4, 2) else 4
        pad = sum(np.sin(2*np.pi*chord*2**(k/12)*2*t) for k in (0, minor, 7)) * env * (0.07 if full else 0.045)
        put(start, pad, 1.0, 0.8)
        if full and bar % 2:
            for i, k in enumerate((12, 7, 16, 12)):
                t = np.arange(int(beat*0.45*RATE)) / RATE
                put(start + (i+0.5)*beat, np.sin(2*np.pi*chord*2**(k/12)*2*t) * np.exp(-t*6) * 0.1, 0.6, 1.0)
    x = np.tanh(x * 0.9)
    with wave.open(str(out / name), "wb") as w:
        w.setnchannels(2); w.setsampwidth(2); w.setframerate(RATE)
        w.writeframes((x * 32000).astype("<i2").tobytes())

song("Test Band - First Light 124.wav", 124, 48, 110.0, (0, 9, 5, 7))
song("Test Band - Second Sun 120.wav", 120, 48, 110.0, (0, 7, 9, 5))
