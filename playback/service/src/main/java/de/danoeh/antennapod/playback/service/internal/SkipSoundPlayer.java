package de.danoeh.antennapod.playback.service.internal;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SkipSoundPlayer {
    private static final String TAG = "SkipSoundPlayer";
    private static final int SAMPLE_RATE = 24000;
    private static final int NOTE_ONE_MS = 65;
    private static final int GAP_MS = 15;
    private static final int NOTE_TWO_MS = 85;
    private static final double NOTE_ONE_HZ = 659.25;
    private static final double NOTE_TWO_HZ = 880.0;
    private static final double NOTE_ONE_AMPLITUDE = 0.22;
    private static final double NOTE_TWO_AMPLITUDE = 0.24;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile short[] cachedPcm;

    private SkipSoundPlayer() {
    }

    public static void playSkipChime() {
        EXECUTOR.execute(() -> {
            AudioTrack track = null;
            try {
                short[] pcm = getOrCreateChimePcm();
                int bufferBytes = pcm.length * 2;
                AudioAttributes attributes = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                AudioFormat format = new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build();
                track = new AudioTrack.Builder()
                        .setAudioAttributes(attributes)
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(bufferBytes)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build();
                if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                    return;
                }
                track.write(pcm, 0, pcm.length);
                track.play();
                Thread.sleep(NOTE_ONE_MS + GAP_MS + NOTE_TWO_MS + 60L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                Log.w(TAG, "Failed to play skip chime", t);
            } finally {
                if (track != null) {
                    try {
                        track.stop();
                    } catch (IllegalStateException e) {
                        Log.d(TAG, "Skip chime stop ignored", e);
                    }
                    track.release();
                }
            }
        });
    }

    static short[] getOrCreateChimePcm() {
        short[] existing = cachedPcm;
        if (existing != null) {
            return existing;
        }
        int noteOneSamples = SAMPLE_RATE * NOTE_ONE_MS / 1000;
        int gapSamples = SAMPLE_RATE * GAP_MS / 1000;
        int noteTwoSamples = SAMPLE_RATE * NOTE_TWO_MS / 1000;
        short[] pcm = new short[noteOneSamples + gapSamples + noteTwoSamples];
        writeNote(pcm, 0, noteOneSamples, NOTE_ONE_HZ, NOTE_ONE_AMPLITUDE);
        writeNote(pcm, noteOneSamples + gapSamples, noteTwoSamples, NOTE_TWO_HZ, NOTE_TWO_AMPLITUDE);
        cachedPcm = pcm;
        return pcm;
    }

    private static void writeNote(short[] buffer, int offset, int length, double freqHz, double amplitude) {
        double twoPiFreq = 2.0 * Math.PI * freqHz / SAMPLE_RATE;
        for (int i = 0; i < length; i++) {
            double envelope = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (length - 1)));
            double sample = Math.sin(twoPiFreq * i) * envelope * amplitude;
            buffer[offset + i] = (short) Math.round(sample * Short.MAX_VALUE);
        }
    }
}
