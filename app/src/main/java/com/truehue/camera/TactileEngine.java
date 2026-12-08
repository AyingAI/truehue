package com.truehue.camera;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.os.CombinedVibration;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.HapticFeedbackConstants;
import android.view.View;

/** Precision tactile haptics and gentle acoustic leaf-shutter micro-sound. */
final class TactileEngine {
    private final VibratorManager vibratorManager;
    private final Vibrator vibrator;
    private final AudioManager audioManager;
    private final SoundPool soundPool;
    private final int shutterSoundId;
    private final boolean hasLowTick, hasClick;
    private boolean soundLoaded;

    TactileEngine(Context context) {
        Context app = context.getApplicationContext();
        vibratorManager = app.getSystemService(VibratorManager.class);
        vibrator = vibratorManager != null ? vibratorManager.getDefaultVibrator() : app.getSystemService(Vibrator.class);
        audioManager = app.getSystemService(AudioManager.class);

        boolean lowTick = false;
        boolean click = false;
        if (vibrator != null && vibrator.hasVibrator()) {
            boolean[] supported = vibrator.arePrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                    VibrationEffect.Composition.PRIMITIVE_CLICK);
            if (supported.length >= 2) {
                lowTick = supported[0];
                click = supported[1];
            }
        }
        hasLowTick = lowTick;
        hasClick = click;

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        soundPool = new SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attrs).build();
        soundPool.setOnLoadCompleteListener((pool, id, status) -> {
            if (status == 0) soundLoaded = true;
        });
        shutterSoundId = soundPool.load(app, R.raw.shutter_leaf, 1);
    }

    void shutterHalfPress(View view) {
        if (hasLowTick) {
            playEffect(VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.32f)
                    .compose());
        } else if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    void shutterRelease(View view) {
        if (hasClick && hasLowTick) {
            playEffect(VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.70f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.28f, 16)
                    .compose());
        } else if (hasClick) {
            playEffect(VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.68f)
                    .compose());
        } else if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }

    void dialTick(View view) {
        if (hasLowTick) {
            playEffect(VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.30f)
                    .compose());
        } else if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    void filterSnap(View view) {
        if (hasClick) {
            playEffect(VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.45f)
                    .compose());
        } else if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    void developComplete(View view) {
        if (hasLowTick) {
            playEffect(VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.38f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.22f, 55)
                    .compose());
        } else if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        }
    }

    void playLeafShutter(boolean enabled) {
        if (!enabled || !soundLoaded) return;
        if (audioManager != null && audioManager.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return;
        soundPool.play(shutterSoundId, 0.42f, 0.42f, 1, 0, 1.0f);
    }

    void release() {
        soundPool.release();
    }

    private void playEffect(VibrationEffect effect) {
        if (vibratorManager != null) {
            vibratorManager.vibrate(CombinedVibration.createParallel(effect));
        } else if (vibrator != null) {
            vibrator.vibrate(effect);
        }
    }
}
