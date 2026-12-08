import math
import os
import random
import struct
import wave

OUT_PATH = os.path.abspath("app/src/main/res/raw/shutter_leaf.wav")
os.makedirs(os.path.dirname(OUT_PATH), exist_ok=True)

SAMPLE_RATE = 44100
DURATION_SEC = 0.048
NUM_SAMPLES = int(SAMPLE_RATE * DURATION_SEC)

rng = random.Random(42)
samples = []

# Soft acoustic leaf-shutter whisper:
# - First micro-click at 0ms (blades closing)
# - Warm damped body resonance (~1.1kHz + 2.4kHz)
# - Subtle secondary leaf settle pulse at 15ms
lp = 0.0
for i in range(NUM_SAMPLES):
    t = i / SAMPLE_RATE
    # Primary blade impulse
    env1 = math.exp(-t / 0.0042) * (1.0 - math.exp(-t / 0.00035))
    # Secondary leaf settle
    t2 = t - 0.015
    env2 = math.exp(-t2 / 0.0055) * (1.0 - math.exp(-t2 / 0.0004)) if t2 > 0 else 0.0

    # Filtered crisp click + warm mechanical body tone
    noise = rng.uniform(-1.0, 1.0)
    lp = lp * 0.72 + noise * 0.28
    body1 = math.sin(2.0 * math.pi * 1120.0 * t) * 0.55 + math.sin(2.0 * math.pi * 2380.0 * t) * 0.28
    body2 = math.sin(2.0 * math.pi * 920.0 * max(0.0, t2)) * 0.45

    val = env1 * (0.60 * lp + 0.40 * body1) + 0.48 * env2 * (0.55 * lp + 0.45 * body2)
    # Soft fade-out tail on last 6ms to guarantee zero click at end
    if t > DURATION_SEC - 0.006:
        val *= max(0.0, (DURATION_SEC - t) / 0.006)
    samples.append(max(-1.0, min(1.0, val * 0.75)))

with wave.open(OUT_PATH, "wb") as wf:
    wf.setnchannels(1)
    wf.setsampwidth(2)
    wf.setframerate(SAMPLE_RATE)
    pcm = b"".join(struct.pack("<h", int(round(s * 32767))) for s in samples)
    wf.writeframes(pcm)

print(f"Generated {OUT_PATH} ({os.path.getsize(OUT_PATH)} bytes)")
