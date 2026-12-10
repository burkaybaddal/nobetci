package io.burkay.kesif;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;

/**
 * SurfaceTexture -> GL -> hedef Surface koprusu.
 * BYD AVMCamera bir SurfaceTexture'e yazar; MediaCodec ise Surface ister.
 * Bu sinif ikisini baglar (ekransiz calisir).
 */
public final class GlBridge {

    private final int outW;
    private final int outH;

    private EGLDisplay display;
    private EGLContext context;
    private EGLSurface window;
    private int program;
    private int texture;
    private SurfaceTexture input;
    private HandlerThread thread;
    private Handler handler;
    private final Surface target;
    private volatile boolean enabled = false;
    private volatile boolean closed = false;

    private FloatBuffer vertexBuf;
    private final float[] transform = new float[16];
    private int aPos, aTex, uTransform;
    private long prevNs = 0;

    public GlBridge(Surface target, int outW, int outH) {
        this.target = target;
        this.outW = outW & ~1;
        this.outH = outH & ~1;
    }

    /** GL thread'de EGL kurar, SurfaceTexture'i uretir ve dondurur. */
    public SurfaceTexture start() {
        final SurfaceTexture[] out = new SurfaceTexture[1];
        final CountDownLatch latch = new CountDownLatch(1);
        thread = new HandlerThread("gl-bridge");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> {
            try {
                initGl();
                out[0] = new SurfaceTexture(texture);
                out[0].setDefaultBufferSize(outW, outH);
                input = out[0];
                input.setOnFrameAvailableListener(st -> {
                    if (!enabled || closed) return;
                    try {
                        input.updateTexImage();
                        input.getTransformMatrix(transform);
                        long ts = input.getTimestamp();
                        if (ts <= 0) ts = System.nanoTime();
                        if (ts <= prevNs) ts = prevNs + 1;
                        prevNs = ts;
                        draw();
                        EGLExt.eglPresentationTimeANDROID(display, window, ts);
                        EGL14.eglSwapBuffers(display, window);
                    } catch (Throwable ignored) {
                    }
                }, handler);
            } catch (Throwable ignored) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await();
        } catch (InterruptedException ignored) {
        }
        return out[0];
    }

    public void enable() {
        enabled = true;
    }

    private void initGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        EGL14.eglInitialize(display, ver, 0, ver, 1);

        int[] attrib = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        EGL14.eglChooseConfig(display, attrib, 0, configs, 0, 1, num, 0);
        EGLConfig cfg = configs[0];

        int[] ctxAttr = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        context = EGL14.eglCreateContext(display, cfg, EGL14.EGL_NO_CONTEXT, ctxAttr, 0);
        int[] surfAttr = {EGL14.EGL_NONE};
        window = EGL14.eglCreateWindowSurface(display, cfg, target, surfAttr, 0);
        EGL14.eglMakeCurrent(display, window, window, context);

        texture = createExternalTexture();
        program = buildProgram();
        aPos = GLES20.glGetAttribLocation(program, "aPosition");
        aTex = GLES20.glGetAttribLocation(program, "aTexCoord");
        uTransform = GLES20.glGetUniformLocation(program, "uTransform");

        float[] quad = {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f};
        vertexBuf = ByteBuffer.allocateDirect(quad.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        vertexBuf.put(quad).position(0);
    }

    private int createExternalTexture() {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t[0]);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return t[0];
    }

    private int buildProgram() {
        String vs = "attribute vec4 aPosition; attribute vec4 aTexCoord; uniform mat4 uTransform; varying vec2 vTex;\n"
                + "void main(){ gl_Position=aPosition; vTex=(uTransform*aTexCoord).xy; }";
        String fs = "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES sTex; varying vec2 vTex;\n"
                + "void main(){ gl_FragColor=texture2D(sTex,vTex); }";
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        return p;
    }

    private int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }

    private void draw() {
        GLES20.glViewport(0, 0, outW, outH);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture);
        GLES20.glUniformMatrix4fv(uTransform, 1, false, transform, 0);
        GLES20.glEnableVertexAttribArray(aPos);
        vertexBuf.position(0);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vertexBuf);
        GLES20.glEnableVertexAttribArray(aTex);
        vertexBuf.position(0);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, vertexBuf);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aPos);
        GLES20.glDisableVertexAttribArray(aTex);
    }

    public void stop() {
        closed = true;
        enabled = false;
        if (handler != null) {
            handler.post(() -> {
                try {
                    if (input != null) input.release();
                } catch (Throwable ignored) {
                }
                try {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    if (window != null) EGL14.eglDestroySurface(display, window);
                    if (context != null) EGL14.eglDestroyContext(display, context);
                    EGL14.eglTerminate(display);
                } catch (Throwable ignored) {
                }
            });
        }
        try {
            if (thread != null) thread.quitSafely();
        } catch (Throwable ignored) {
        }
    }
}
