package io.burkay.kesif;

import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * Ekransiz kayit: MediaCodec giris yuzeyi + GlBridge.
 * start() bir SurfaceTexture dondurur; bunu AVMCamera.addTexture(surfaceTexture, kanal)
 * ile baglayip startPreview cagirinca kayit baslar. Ekran gerekmez.
 */
public final class SurfaceRecorder {

    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;

    private final File file;
    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;

    private MediaCodec codec;
    private MediaMuxer muxer;
    private GlBridge bridge;
    private Surface inputSurface;
    private int track = -1;
    private boolean muxerStarted = false;
    private volatile boolean running = false;
    private volatile boolean stopFlag = false;
    private Thread drain;
    private long lastPts = 0;

    public SurfaceRecorder(File file, int width, int height, int fps, int bitrate) {
        this.file = file;
        this.width = width & ~1;
        this.height = height & ~1;
        this.fps = fps;
        this.bitrate = bitrate;
    }

    /** SurfaceTexture dondurur (AVM'ye vermek icin); basarisizsa null. */
    public SurfaceTexture start() {
        try {
            MediaFormat f = MediaFormat.createVideoFormat(MIME, width, height);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            codec = MediaCodec.createEncoderByType(MIME);
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = codec.createInputSurface();

            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            muxer = new MediaMuxer(file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            codec.start();

            running = true;
            stopFlag = false;
            drain = new Thread(this::drainLoop, "sr-drain");
            drain.setDaemon(true);
            drain.start();

            bridge = new GlBridge(inputSurface, width, height);
            SurfaceTexture st = bridge.start();
            bridge.enable();
            return st;
        } catch (Throwable t) {
            release();
            return null;
        }
    }

    private void drainLoop() {
        try {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (running) {
                int out = codec.dequeueOutputBuffer(info, 5000);
                if (out == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (stopFlag) break;
                    continue;
                } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (out >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(out);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }
                    if (info.size > 0 && muxerStarted && ob != null) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        if (info.presentationTimeUs <= lastPts) {
                            info.presentationTimeUs = lastPts + 1000;
                        }
                        lastPts = info.presentationTimeUs;
                        muxer.writeSampleData(track, ob, info);
                    }
                    codec.releaseOutputBuffer(out, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public synchronized void stop() {
        stopFlag = true;
        try {
            if (bridge != null) bridge.stop();
        } catch (Throwable ignored) {
        }
        try {
            if (codec != null) codec.signalEndOfInputStream();
        } catch (Throwable ignored) {
        }
        try {
            if (drain != null) drain.join(1500);
        } catch (InterruptedException ignored) {
        }
        running = false;
        release();
    }

    private void release() {
        running = false;
        try {
            if (inputSurface != null) inputSurface.release();
        } catch (Throwable ignored) {
        }
        inputSurface = null;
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
}
