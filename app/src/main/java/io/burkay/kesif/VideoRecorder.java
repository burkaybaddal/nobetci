package io.burkay.kesif;

import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;

/** TextureView karelerini H.264 MP4'e yazar (yazilim yolu, ByteBuffer input). */
public final class VideoRecorder {

    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;

    private MediaCodec codec;
    private MediaMuxer muxer;
    private int track = -1;
    private boolean muxerStarted = false;
    private boolean closed = false;
    private long frames = 0;
    private byte[] nv12;
    private File outFile;

    public VideoRecorder(File outFile, int width, int height, int fps, int bitrate) {
        this.outFile = outFile;
        this.width = width & ~1;
        this.height = height & ~1;
        this.fps = fps;
        this.bitrate = bitrate;
        this.nv12 = new byte[this.width * this.height * 3 / 2];
    }

    public boolean start() {
        try {
            MediaFormat f = MediaFormat.createVideoFormat(MIME, width, height);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            codec = MediaCodec.createEncoderByType(MIME);
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            muxer = new MediaMuxer(outFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            codec.start();
            return true;
        } catch (Throwable t) {
            release();
            return false;
        }
    }

    public synchronized void addFrame(Bitmap bmp) {
        if (codec == null || closed) return;
        try {
            Bitmap src = bmp;
            if (src.getWidth() != width || src.getHeight() != height) {
                src = Bitmap.createScaledBitmap(bmp, width, height, true);
            }
            argbToNv12(src, nv12, width, height);

            int inIndex = codec.dequeueInputBuffer(6000);
            if (inIndex >= 0) {
                ByteBuffer ib = codec.getInputBuffer(inIndex);
                ib.clear();
                ib.put(nv12);
                long pts = frames * 1_000_000L / fps;
                codec.queueInputBuffer(inIndex, 0, nv12.length, pts, 0);
                frames++;
            }
            drain(false);
        } catch (Throwable ignored) {
        }
    }

    public synchronized void stop() {
        if (closed) return;
        closed = true;
        try {
            if (codec != null) {
                int inIndex = codec.dequeueInputBuffer(10000);
                if (inIndex >= 0) {
                    long pts = frames * 1_000_000L / fps;
                    codec.queueInputBuffer(inIndex, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                }
                drain(true);
            }
        } catch (Throwable ignored) {
        }
        release();
    }

    private void drain(boolean end) {
        try {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                int outIndex = codec.dequeueOutputBuffer(info, end ? 10000 : 0);
                if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!end) return;
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (outIndex >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(outIndex);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }
                    if (info.size > 0 && muxerStarted) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        muxer.writeSampleData(track, ob, info);
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void release() {
        try {
            if (codec != null) codec.stop();
        } catch (Throwable ignored) {
        }
        try {
            if (codec != null) codec.release();
        } catch (Throwable ignored) {
        }
        codec = null;
        try {
            if (muxer != null && muxerStarted) muxer.stop();
        } catch (Throwable ignored) {
        }
        try {
            if (muxer != null) muxer.release();
        } catch (Throwable ignored) {
        }
        muxer = null;
        muxerStarted = false;
    }

    public long frameCount() {
        return frames;
    }

    private static void argbToNv12(Bitmap bmp, byte[] out, int w, int h) {
        int[] argb = new int[w * h];
        bmp.getPixels(argb, 0, w, 0, 0, w, h);
        int ySize = w * h;
        int uvOff = ySize;
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int c = argb[j * w + i];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                out[j * w + i] = (byte) clamp(y);
                if ((j & 1) == 0 && (i & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    int idx = (j / 2) * (w / 2) + (i / 2);
                    out[uvOff + idx * 2] = (byte) clamp(u);
                    out[uvOff + idx * 2 + 1] = (byte) clamp(v);
                }
            }
        }
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}
