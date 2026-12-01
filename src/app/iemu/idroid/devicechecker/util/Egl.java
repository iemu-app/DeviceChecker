// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.view.Surface;

/**
 * An OpenGL ES 3 context on the calling thread, drawing into a pbuffer or into
 * a Surface such as an encoder's input. The display is never terminated: other
 * code in the process may share it.
 */
public final class Egl implements AutoCloseable {
    public final EGLDisplay display;
    public final EGLConfig config;
    public final EGLContext context;
    private EGLSurface mSurface = EGL14.EGL_NO_SURFACE;

    /** @param recordable whether the surface feeds a video encoder (EGL_RECORDABLE_ANDROID) */
    public Egl(boolean window, boolean recordable) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw error("eglInitialize");
        int[] attributes = {
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, window ? EGL14.EGL_WINDOW_BIT : EGL14.EGL_PBUFFER_BIT,
            recordable ? EGLExt.EGL_RECORDABLE_ANDROID : EGL14.EGL_NONE, recordable ? 1 : EGL14.EGL_NONE,
            EGL14.EGL_NONE,
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            throw new IllegalStateException("no RGBA8888 OpenGL ES 3 EGL config for a " + (window ? "window" : "pbuffer"));
        }
        config = configs[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
        if (context == null || context == EGL14.EGL_NO_CONTEXT) throw error("eglCreateContext");
    }

    public void pbuffer(int width, int height) {
        mSurface = EGL14.eglCreatePbufferSurface(display, config,
                new int[] {EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE}, 0);
        if (mSurface == null || mSurface == EGL14.EGL_NO_SURFACE) throw error("eglCreatePbufferSurface");
        makeCurrent();
    }

    public void window(Surface surface) {
        mSurface = EGL14.eglCreateWindowSurface(display, config, surface, new int[] {EGL14.EGL_NONE}, 0);
        if (mSurface == null || mSurface == EGL14.EGL_NO_SURFACE) throw error("eglCreateWindowSurface");
        makeCurrent();
    }

    public void makeCurrent() {
        if (!EGL14.eglMakeCurrent(display, mSurface, mSurface, context)) throw error("eglMakeCurrent");
    }

    public void presentationTime(long nanos) {
        EGLExt.eglPresentationTimeANDROID(display, mSurface, nanos);
    }

    public void swap() {
        if (!EGL14.eglSwapBuffers(display, mSurface)) throw error("eglSwapBuffers");
    }

    public String query(int name) {
        return EGL14.eglQueryString(display, name);
    }

    @Override
    public void close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        if (mSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, mSurface);
        EGL14.eglDestroyContext(display, context);
        EGL14.eglReleaseThread();
    }

    private static IllegalStateException error(String call) {
        return new IllegalStateException(call + " failed: EGL error 0x" + Integer.toHexString(EGL14.eglGetError()));
    }
}
