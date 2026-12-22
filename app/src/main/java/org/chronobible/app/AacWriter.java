package org.chronobible.app;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;

/** Encodes mono 16-bit audio into an AAC .m4a file (about 21 MB per hour at 48 kbps). */
final class AacWriter {
    private static final String MIME = MediaFormat.MIMETYPE_AUDIO_AAC;
    private final MediaCodec codec;
    private final MediaMuxer muxer;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final int sampleRate;
    private int track = -1;
    private boolean muxing;
    private long samplesIn;
    private boolean done;

    AacWriter(File out, int sampleRate) throws Exception {
        this.sampleRate = sampleRate;
        MediaFormat f = MediaFormat.createAudioFormat(MIME, sampleRate, 1);
        f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        f.setInteger(MediaFormat.KEY_BIT_RATE, 48000);
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
        codec = MediaCodec.createEncoderByType(MIME);
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();
        muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    int sampleRate() { return sampleRate; }

    /** Milliseconds of audio written so far. */
    long durationMs() { return samplesIn * 1000L / sampleRate; }

    /** Writes samples in [-1, 1]; resamples if they come at a different rate. */
    void write(float[] samples, int rate) throws Exception {
        float[] s = rate == sampleRate ? samples : resample(samples, rate, sampleRate);
        short[] pcm = new short[s.length];
        for (int i = 0; i < s.length; i++) {
            float v = Math.max(-1f, Math.min(1f, s[i]));
            pcm[i] = (short) (v * 32767f);
        }
        writePcm(pcm);
    }

    void silence(int ms) throws Exception {
        writePcm(new short[sampleRate * ms / 1000]);
    }

    private void writePcm(short[] pcm) throws Exception {
        int pos = 0;
        while (pos < pcm.length) {
            int idx = codec.dequeueInputBuffer(10000);
            if (idx >= 0) {
                ByteBuffer b = codec.getInputBuffer(idx);
                b.clear();
                int n = Math.min(b.remaining() / 2, pcm.length - pos);
                for (int i = 0; i < n; i++) {
                    short v = pcm[pos + i];
                    b.put((byte) (v & 0xff));
                    b.put((byte) ((v >> 8) & 0xff));
                }
                long pts = samplesIn * 1000000L / sampleRate;
                codec.queueInputBuffer(idx, 0, n * 2, pts, 0);
                samplesIn += n;
                pos += n;
            }
            drain(false);
        }
    }

    private void drain(boolean untilEnd) {
        long waited = 0;
        while (true) {
            int out = codec.dequeueOutputBuffer(info, 10000);
            if (out == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!untilEnd) return;
                waited += 10;
                if (waited > 5000) return;
                continue;
            }
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
                muxing = true;
                continue;
            }
            if (out < 0) continue;
            ByteBuffer buf = codec.getOutputBuffer(out);
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
            if (info.size > 0 && muxing && buf != null) {
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                muxer.writeSampleData(track, buf, info);
            }
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            codec.releaseOutputBuffer(out, false);
            if (eos) return;
        }
    }

    void finish() throws Exception {
        if (done) return;
        done = true;
        while (true) {
            int idx = codec.dequeueInputBuffer(10000);
            if (idx >= 0) {
                long pts = samplesIn * 1000000L / sampleRate;
                codec.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                break;
            }
            drain(false);
        }
        drain(true);
        release();
    }

    void release() {
        try { codec.stop(); } catch (Exception ignored) { }
        try { codec.release(); } catch (Exception ignored) { }
        try { if (muxing) muxer.stop(); } catch (Exception ignored) { }
        try { muxer.release(); } catch (Exception ignored) { }
    }

    private static float[] resample(float[] in, int from, int to) {
        int n = (int) ((long) in.length * to / from);
        float[] out = new float[n];
        double step = (double) from / to;
        for (int i = 0; i < n; i++) {
            double x = i * step;
            int a = (int) x;
            int b = Math.min(a + 1, in.length - 1);
            double t = x - a;
            out[i] = (float) (in[Math.min(a, in.length - 1)] * (1 - t) + in[b] * t);
        }
        return out;
    }
}
